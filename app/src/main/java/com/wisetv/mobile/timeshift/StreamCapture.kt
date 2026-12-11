package com.wisetv.mobile.timeshift

import com.wisetv.mobile.data.Http
import okhttp3.Call
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Reads a live stream: plain MPEG-TS as it comes, or HLS segment by segment (including AES-128
 * encrypted segments). Used by recordings and by timeshift, so both read streams the same way.
 */
class StreamCapture(
    private val http: Http,
    private val done: () -> Boolean,
    /** Each request as it starts, so it can be cancelled when stopping. */
    private val onCall: (Call) -> Unit,
    private val write: (ext: String, buf: ByteArray, len: Int, publish: Boolean) -> Unit,
    /** The init section of an fMP4 (".mp4") HLS stream. */
    private val onInit: (ByteArray) -> Unit = {},
) {
    /** Reads the stream at [url] until it ends or [done]; plain TS is passed on as it comes, HLS segment by segment. */
    fun captureOnce(url: String, ua: String?) {
        val c = http.stream.newCall(http.request(url, ua))
        onCall(c)
        c.execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("the stream returned HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("empty response")
            val input = BufferedInputStream(body.byteStream(), 64 * 1024)
            val head = ByteArray(16)
            input.mark(head.size)
            val n = readSome(input, head)
            input.reset()
            if (Hls.isPlaylist(head, n, resp.header("Content-Type"))) {
                val text = String(readCapped(input, 2 * 1024 * 1024), Charsets.UTF_8)
                resp.close()
                captureHls(resp.request.url.toString(), text, ua)
            } else {
                val buf = ByteArray(64 * 1024)
                while (!done()) {
                    val r = input.read(buf)
                    if (r < 0) break
                    if (r > 0) write(".ts", buf, r, true)
                }
            }
        }
    }

    private fun captureHls(startUrl: String, firstText: String, ua: String?) {
        var url = startUrl
        var text: String? = firstText
        var lastSeq = -1L
        var lastProgress = System.currentTimeMillis()
        var mapWritten: String? = null
        val keys = HashMap<String, ByteArray>()
        while (!done()) {
            val body = text ?: String(fetch(url, ua, 2 * 1024 * 1024), Charsets.UTF_8)
            text = null
            when (val pl = Hls.parse(body, url)) {
                is Hls.Master -> {
                    url = pl.variants.maxByOrNull { it.bandwidth }?.url ?: throw IOException("the HLS playlist is empty")
                    continue
                }
                is Hls.Media -> {
                    val segs = pl.segments
                    if (lastSeq >= 0 && segs.isNotEmpty() && segs.last().seq < lastSeq) lastSeq = -1 // playlist restarted
                    val fresh = when {
                        lastSeq >= 0 -> segs.filter { it.seq > lastSeq }
                        pl.ended -> segs
                        else -> segs.takeLast(3)
                    }
                    for (s in fresh) {
                        if (done()) return
                        val ext = if (s.mapUrl != null) ".mp4" else ".ts"
                        if (s.mapUrl != null && s.mapUrl != mapWritten) {
                            val init = fetch(s.mapUrl, ua, 8 * 1024 * 1024)
                            onInit(init)
                            write(ext, init, init.size, false)
                            mapWritten = s.mapUrl
                        }
                        var data = fetch(s.url, ua, 96 * 1024 * 1024)
                        val key = s.key
                        if (key != null) {
                            if (key.method != "AES-128" || key.uri == null) {
                                throw IOException("this stream is protected (${key.method}) and can't be recorded")
                            }
                            val k = keys.getOrPut(key.uri) { fetch(key.uri, ua, 1024) }
                            data = Hls.decryptAes128(data, k, key.iv ?: Hls.sequenceIv(s.seq))
                        }
                        write(ext, data, data.size, true)
                        lastSeq = s.seq
                        lastProgress = System.currentTimeMillis()
                    }
                    if (pl.ended) return
                    if (System.currentTimeMillis() - lastProgress > 45_000) throw IOException("the stream stopped sending video")
                    pause((pl.targetDuration * 500).toLong().coerceIn(1_000, 5_000))
                }
            }
        }
    }

    fun fetch(url: String, ua: String?, cap: Int): ByteArray {
        val c = http.stream.newCall(http.request(url, ua))
        onCall(c)
        c.execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("the stream returned HTTP ${resp.code}")
            return readCapped(resp.body?.byteStream() ?: throw IOException("empty response"), cap)
        }
    }

    fun pause(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (!done() && System.currentTimeMillis() < end) Thread.sleep(200)
    }

    private fun readSome(input: InputStream, into: ByteArray): Int {
        var n = 0
        while (n < into.size) {
            val r = input.read(into, n, into.size - n)
            if (r < 0) break
            n += r
        }
        return n
    }

    private fun readCapped(input: InputStream, cap: Int): ByteArray {
        val bos = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val r = input.read(buf)
            if (r < 0) break
            bos.write(buf, 0, r)
            if (bos.size() > cap) throw IOException("response too large")
        }
        return bos.toByteArray()
    }
}
