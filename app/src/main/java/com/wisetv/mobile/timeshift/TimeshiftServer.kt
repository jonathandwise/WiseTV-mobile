package com.wisetv.mobile.timeshift

import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Serves timeshift buffers to the player as live HLS on 127.0.0.1 (the Fire TV app does this in its
 * RelayServer, which also relays recordings; the phone doesn't record).
 */
class TimeshiftServer {
    private var server: ServerSocket? = null
    private val buffers = ConcurrentHashMap<Long, TimeshiftBuffer>()

    fun add(id: Long, buffer: TimeshiftBuffer): String {
        buffers[id] = buffer
        return "http://127.0.0.1:${ensureStarted()}/ts/$id/live.m3u8"
    }

    fun remove(id: Long) {
        buffers.remove(id)
    }

    @Synchronized
    private fun ensureStarted(): Int {
        server?.takeIf { !it.isClosed }?.let { return it.localPort }
        val s = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        server = s
        thread(name = "timeshift-accept", isDaemon = true) {
            while (!s.isClosed) {
                try {
                    val sock = s.accept()
                    thread(name = "timeshift-client", isDaemon = true) { handle(sock) }
                } catch (e: Exception) {
                    if (s.isClosed) break
                }
            }
        }
        return s.localPort
    }

    private fun handle(sock: Socket) {
        try {
            sock.soTimeout = 15_000
            val input = sock.getInputStream()
            val requestLine = readLine(input) ?: return
            while (true) {
                val l = readLine(input) ?: break
                if (l.isEmpty()) break
            }
            serve(requestLine, sock.getOutputStream())
        } catch (_: Exception) {
        } finally {
            runCatching { sock.close() }
        }
    }

    private fun serve(requestLine: String, out: OutputStream) {
        val m = Regex("""/ts/(\d+)/(live\.m3u8|(\d+)\.ts)""").find(requestLine)
        val buf = m?.let { buffers[it.groupValues[1].toLong()] }
        fun notFound() {
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
        }
        if (m == null || buf == null) return notFound()
        if (m.groupValues[2] == "live.m3u8") {
            // The first request waits for something to play (a moment after tuning).
            buf.awaitPieces(2, 12_000)
            val body = buf.playlist().toByteArray()
            out.write(
                ("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nCache-Control: no-cache\r\n" +
                    "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray(),
            )
            out.write(body)
        } else {
            val data = buf.open(m.groupValues[3].toLong())?.use { it.readBytes() } ?: return notFound()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n".toByteArray())
            out.write(data)
        }
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
            if (sb.length > 8192) return null
        }
    }
}
