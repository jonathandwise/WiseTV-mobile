package com.wisetv.mobile

import com.wisetv.mobile.data.Http
import com.wisetv.mobile.timeshift.StreamCapture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Reading live HLS streams through dropped connections, stale playlists and streams that end. */
class HlsCaptureTest {
    /** A tiny HLS provider: the playlist is what [window] says at the moment it's asked for. */
    private class Provider : AutoCloseable {
        @Volatile var window = 0..5
        @Volatile var ended = false
        /** Called for every playlist request, before it's answered. */
        @Volatile var onPlaylist: () -> Unit = {}
        @Volatile var failOnce = -1
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${server.localPort}/live.m3u8"

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val s = runCatching { server.accept() }.getOrNull() ?: break
                    runCatching {
                        val r = s.getInputStream().bufferedReader()
                        val path = r.readLine().split(' ')[1]
                        while (!r.readLine().isNullOrEmpty()) Unit
                        var status = "200 OK"
                        val body = if (path.endsWith("m3u8")) {
                            onPlaylist()
                            "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:${window.first}\n" +
                                window.joinToString("") { "#EXTINF:1.0,\nseg$it.ts\n" } + if (ended) "#EXT-X-ENDLIST\n" else ""
                        } else {
                            val n = path.filter { it.isDigit() }.toInt()
                            if (n == failOnce) { failOnce = -1; status = "500 Oops"; "" } else "<$n>"
                        }
                        s.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                        s.getOutputStream().flush()
                    }
                    runCatching { s.close() }
                }
            }
        }

        override fun close() = server.close()
    }

    private val got = StringBuffer()
    private var finished = 0
    @Volatile private var stop = false
    private val capture = StreamCapture(Http(), { stop }, {}, { _, buf, len, _ -> got.append(String(buf, 0, len)) }, onFinished = { finished++ })
    private fun pieces() = Regex("<(\\d+)>").findAll(got).map { it.groupValues[1].toInt() }.toList()

    /** One connection, dropped (or ended) by the provider. */
    private fun connect(p: Provider) { runCatching { capture.captureOnce(p.url, null) } }

    @Test fun aDropNeitherRepeatsNorSkips() = Provider().use { p ->
        var asked = 0
        p.failOnce = 6
        p.onPlaylist = { if (++asked == 2) p.window = 1..6 }
        connect(p) // 3, 4, 5, then 6 fails
        assertEquals(listOf(3, 4, 5), pieces())
        // Back a little later: 6 and 7 are new, the rest isn't.
        p.window = 2..7
        p.onPlaylist = { if (++asked == 4) { p.window = 3..8; p.ended = true } }
        connect(p)
        assertEquals((3..8).toList(), pieces())
        // It has ended: nothing more, however often it's asked.
        repeat(3) { connect(p) }
        assertEquals((3..8).toList(), pieces())
        assertEquals("a live stream that ends isn't mistaken for a clip", 0, finished)
    }

    @Test fun anOlderCopyOfThePlaylistIsWaitedOut() = Provider().use { p ->
        var asked = 0
        p.onPlaylist = {
            when (++asked) {
                2 -> p.window = 0..4            // another server, a step behind
                3 -> { p.window = 1..6; p.ended = true }
            }
        }
        connect(p)
        assertEquals((3..6).toList(), pieces())
    }

    @Test fun afterALongGapOrNewNumberingItStartsNearTheNewest() = Provider().use { p ->
        p.ended = true
        connect(p)
        assertEquals((0..5).toList(), pieces())
        got.setLength(0)
        p.window = 500..900 // a playlist that goes back a long way
        connect(p)
        assertEquals(listOf(898, 899, 900), pieces())
        got.setLength(0)
        p.window = 0..9     // numbering started over, live again
        p.ended = false
        p.onPlaylist = { stop = got.isNotEmpty() }
        connect(p)
        assertEquals(listOf(7, 8, 9), pieces())
    }

    @Test fun aClipIsReadOnceAndReported() = Provider().use { p ->
        p.ended = true
        p.window = 0..4
        repeat(3) { connect(p) }
        assertEquals((0..4).toList(), pieces())
        assertTrue("reported ($finished)", finished == 1)
    }
}
