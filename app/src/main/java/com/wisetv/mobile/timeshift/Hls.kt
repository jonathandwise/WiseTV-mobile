package com.wisetv.mobile.timeshift

import java.net.URI
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Just enough HLS to record a live stream: playlist parsing and AES-128 segment decryption. */
object Hls {
    class Key(val method: String, val uri: String?, val iv: ByteArray?)
    class Segment(val seq: Long, val url: String, val duration: Double, val key: Key?, val mapUrl: String?)
    class Variant(val url: String, val bandwidth: Long)

    sealed interface Playlist
    class Master(val variants: List<Variant>) : Playlist
    class Media(val targetDuration: Double, val segments: List<Segment>, val ended: Boolean) : Playlist

    private const val MAGIC = "#EXTM3U"

    /** True when a response is an HLS playlist rather than raw video. */
    fun isPlaylist(head: ByteArray, len: Int, contentType: String?): Boolean {
        if (contentType != null && contentType.contains("mpegurl", ignoreCase = true)) return true
        var i = 0
        if (len >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte()) i = 3
        while (i < len && (head[i] == ' '.code.toByte() || head[i] == '\n'.code.toByte() || head[i] == '\r'.code.toByte())) i++
        if (len - i < MAGIC.length) return false
        return MAGIC.indices.all { head[i + it] == MAGIC[it].code.toByte() }
    }

    fun parse(text: String, baseUrl: String): Playlist {
        val lines = text.removePrefix("﻿").lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
            val variants = ArrayList<Variant>()
            var bandwidth = 0L
            var pending = false
            for (l in lines) {
                if (l.startsWith("#EXT-X-STREAM-INF")) {
                    bandwidth = attr(l, "BANDWIDTH")?.toLongOrNull() ?: 0L
                    pending = true
                } else if (!l.startsWith("#") && pending) {
                    variants += Variant(resolve(baseUrl, l), bandwidth)
                    pending = false
                }
            }
            return Master(variants)
        }
        var seq = 0L
        var target = 6.0
        var duration = 0.0
        var key: Key? = null
        var map: String? = null
        var ended = false
        val segments = ArrayList<Segment>()
        for (l in lines) {
            when {
                l.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> seq = l.substringAfter(':').trim().toLongOrNull() ?: 0L
                l.startsWith("#EXT-X-TARGETDURATION:") -> target = l.substringAfter(':').trim().toDoubleOrNull() ?: 6.0
                l.startsWith("#EXTINF:") -> duration = l.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0
                l.startsWith("#EXT-X-KEY:") -> {
                    val method = attr(l, "METHOD") ?: "NONE"
                    key = if (method == "NONE") null else Key(method, attr(l, "URI")?.let { resolve(baseUrl, it) }, attr(l, "IV")?.let { hex(it) })
                }
                l.startsWith("#EXT-X-MAP:") -> map = attr(l, "URI")?.let { resolve(baseUrl, it) }
                l.startsWith("#EXT-X-ENDLIST") -> ended = true
                l.startsWith("#") -> Unit
                else -> {
                    segments += Segment(seq, resolve(baseUrl, l), duration, key, map)
                    seq++
                    duration = 0.0
                }
            }
        }
        return Media(target, segments, ended)
    }

    fun attr(line: String, name: String): String? {
        val m = Regex("(?:^|[:,])" + Regex.escape(name) + "=(\"([^\"]*)\"|[^,]*)").find(line) ?: return null
        return m.groups[2]?.value ?: m.groupValues[1]
    }

    fun resolve(base: String, ref: String): String {
        val r = ref.trim()
        return try {
            URI(base).resolve(r).toString()
        } catch (e: Exception) {
            if (r.startsWith("http://", true) || r.startsWith("https://", true)) r
            else base.substringBefore('?').substringBeforeLast('/') + "/" + r
        }
    }

    fun hex(s: String): ByteArray? {
        val h = s.trim().removePrefix("0x").removePrefix("0X").padStart(32, '0')
        if (h.length != 32) return null
        return try {
            ByteArray(16) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        } catch (e: NumberFormatException) {
            null
        }
    }

    /** Default IV when the playlist gives none: the segment's sequence number, big-endian. */
    fun sequenceIv(seq: Long): ByteArray {
        val iv = ByteArray(16)
        for (i in 0 until 8) iv[15 - i] = (seq ushr (8 * i)).toByte()
        return iv
    }

    fun decryptAes128(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }
}
