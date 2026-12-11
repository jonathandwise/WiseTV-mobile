package com.wisetv.mobile.timeshift

import java.io.ByteArrayOutputStream

/**
 * Cuts a live MPEG-TS stream into short pieces for timeshift, each starting at a keyframe and with
 * the stream's PAT and PMT repeated at its start, so the player can start (or seek to) any piece.
 *
 * Durations come from the video timestamps (PTS). A stream with no usable timestamps is cut by
 * the time its data arrives instead (a live stream arrives in real time).
 *
 * Plain JVM code: fed bytes from the capture thread, it calls [onSegment] for each finished piece.
 */
class TsSegmenter(
    private val minSec: Double = 2.0,
    private val maxSec: Double = 6.0,
    /** The first pieces may be shorter, so playback can start sooner after tuning. */
    private val firstMinSec: Double = 1.0,
    private val firstCount: Int = 2,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onSegment: (Segment) -> Unit,
) {
    class Segment(val data: ByteArray, val durationSec: Double, val discontinuity: Boolean, val keyframe: Boolean)

    private val carry = ByteArray(PACKET)
    private var carryLen = 0

    private var patPacket: ByteArray? = null
    private var pmtPacket: ByteArray? = null
    private var pmtPid = -1
    private var videoPid = -1
    private var audioPid = -1
    private val timingPid get() = if (videoPid >= 0) videoPid else audioPid

    private var seg: ByteArrayOutputStream? = null
    private var segStartPts = -1L
    private var segStartWall = 0L
    private var segKeyframe = false
    private var segDiscontinuity = false
    private var lastPts = -1L
    private var emitted = 0
    private var pendingDiscontinuity = false

    /** Bytes seen without finding a PMT: past [NO_PMT_LIMIT], the stream is cut by arrival time. */
    private var bytesWithoutPmt = 0L
    private var wallClockMode = false

    /** The input restarted (reconnect): the next piece is marked as a discontinuity. */
    fun discontinuity() {
        finishSegment(estimated = true)
        pendingDiscontinuity = true
        lastPts = -1
        carryLen = 0
    }

    fun feed(buf: ByteArray, off: Int = 0, len: Int = buf.size) {
        var i = off
        val end = off + len
        // Complete a packet left over from the previous call.
        if (carryLen > 0) {
            val need = PACKET - carryLen
            val n = minOf(need, len)
            System.arraycopy(buf, i, carry, carryLen, n)
            carryLen += n
            i += n
            if (carryLen < PACKET) return
            if (carry[0] == SYNC) packet(carry, 0)
            carryLen = 0
        }
        while (i < end) {
            if (buf[i] != SYNC) {
                i++ // lost sync: look for the next packet start
                continue
            }
            if (end - i < PACKET) {
                System.arraycopy(buf, i, carry, 0, end - i)
                carryLen = end - i
                return
            }
            // Check the next packet starts where expected (when it's in this buffer), to avoid false syncs.
            if (i + PACKET < end && buf[i + PACKET] != SYNC) {
                i++
                continue
            }
            packet(buf, i)
            i += PACKET
        }
    }

    /** Emits what's been collected so far (the stream ended). */
    fun flush() = finishSegment(estimated = true)

    private fun packet(b: ByteArray, p: Int) {
        val pid = ((b[p + 1].toInt() and 0x1F) shl 8) or (b[p + 2].toInt() and 0xFF)
        val pusi = b[p + 1].toInt() and 0x40 != 0
        val afc = (b[p + 3].toInt() shr 4) and 3
        var payload = p + 4
        var rai = false
        if (afc and 2 != 0) {
            val afLen = b[p + 4].toInt() and 0xFF
            if (afLen > 0 && p + 5 < p + PACKET) rai = b[p + 5].toInt() and 0x40 != 0
            payload = p + 5 + afLen
        }
        val hasPayload = afc and 1 != 0 && payload < p + PACKET

        if (pid == 0 && pusi && hasPayload) {
            patPacket = b.copyOfRange(p, p + PACKET)
            parsePat(b, payload, p + PACKET)
        } else if (pid == pmtPid && pusi && hasPayload) {
            pmtPacket = b.copyOfRange(p, p + PACKET)
            parsePmt(b, payload, p + PACKET)
        }

        if (wallClockMode) {
            wallClockPacket(b, p)
            return
        }
        if (timingPid < 0) {
            bytesWithoutPmt += PACKET
            if (bytesWithoutPmt > NO_PMT_LIMIT) wallClockMode = true
            return // nothing usable before the stream layout is known
        }

        if (pid == timingPid && pusi && hasPayload) {
            val pts = readPts(b, payload, p + PACKET)
            val key = if (pid == videoPid) rai else true
            if (pts >= 0) {
                if (lastPts >= 0) {
                    val jump = ptsDiff(pts, lastPts)
                    if (jump < -90_000L || jump > 30L * 90_000L) {
                        // The clock jumped (stream restarted on the provider's side).
                        finishSegment(estimated = true)
                        pendingDiscontinuity = true
                    }
                }
                lastPts = pts
            }
            val cur = seg
            if (cur == null) {
                if (key) startSegment(pts, key)
            } else {
                val dur = if (pts >= 0 && segStartPts >= 0) ptsDiff(pts, segStartPts) / 90_000.0 else (clock() - segStartWall) / 1000.0
                val min = if (emitted < firstCount) firstMinSec else minSec
                if ((key && dur >= min) || dur >= maxSec) {
                    emit(dur)
                    startSegment(pts, key)
                }
            }
        }
        seg?.write(b, p, PACKET)
    }

    private fun wallClockPacket(b: ByteArray, p: Int) {
        if (seg == null) startSegment(-1, false)
        seg!!.write(b, p, PACKET)
        val dur = (clock() - segStartWall) / 1000.0
        if (dur >= minSec) {
            emit(dur)
            startSegment(-1, false)
        }
    }

    private fun startSegment(pts: Long, key: Boolean) {
        val s = ByteArrayOutputStream(512 * 1024)
        patPacket?.let { s.write(it) }
        pmtPacket?.let { s.write(it) }
        seg = s
        segStartPts = pts
        segStartWall = clock()
        segKeyframe = key
        segDiscontinuity = pendingDiscontinuity
        pendingDiscontinuity = false
    }

    private fun emit(durationSec: Double) {
        val s = seg ?: return
        seg = null
        onSegment(Segment(s.toByteArray(), durationSec.coerceAtLeast(0.1), segDiscontinuity, segKeyframe))
        emitted++
    }

    private fun finishSegment(estimated: Boolean) {
        val s = seg ?: return
        if (s.size() <= 2 * PACKET) {
            seg = null
            return
        }
        val dur = if (lastPts >= 0 && segStartPts >= 0) ptsDiff(lastPts, segStartPts) / 90_000.0 + 0.04
        else (clock() - segStartWall) / 1000.0
        if (estimated) emit(dur.coerceIn(0.1, maxSec * 2))
    }

    private fun section(b: ByteArray, payload: Int, end: Int): Int {
        // pointer_field, then the table
        val pointer = b[payload].toInt() and 0xFF
        return payload + 1 + pointer
    }

    private fun parsePat(b: ByteArray, payload: Int, end: Int) {
        val t = section(b, payload, end)
        if (t + 8 > end || b[t].toInt() != 0x00) return
        val sectionLength = ((b[t + 1].toInt() and 0x0F) shl 8) or (b[t + 2].toInt() and 0xFF)
        val last = minOf(end, t + 3 + sectionLength - 4) // minus CRC
        var i = t + 8
        while (i + 4 <= last) {
            val program = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
            val pid = ((b[i + 2].toInt() and 0x1F) shl 8) or (b[i + 3].toInt() and 0xFF)
            if (program != 0) {
                if (pmtPid != pid) {
                    pmtPid = pid
                    pmtPacket = null
                }
                return
            }
            i += 4
        }
    }

    private fun parsePmt(b: ByteArray, payload: Int, end: Int) {
        val t = section(b, payload, end)
        if (t + 12 > end || b[t].toInt() != 0x02) return
        val sectionLength = ((b[t + 1].toInt() and 0x0F) shl 8) or (b[t + 2].toInt() and 0xFF)
        val last = minOf(end, t + 3 + sectionLength - 4)
        val programInfoLength = ((b[t + 10].toInt() and 0x0F) shl 8) or (b[t + 11].toInt() and 0xFF)
        var i = t + 12 + programInfoLength
        var video = -1
        var audio = -1
        while (i + 5 <= last) {
            val type = b[i].toInt() and 0xFF
            val pid = ((b[i + 1].toInt() and 0x1F) shl 8) or (b[i + 2].toInt() and 0xFF)
            val esInfo = ((b[i + 3].toInt() and 0x0F) shl 8) or (b[i + 4].toInt() and 0xFF)
            if (video < 0 && type in VIDEO_TYPES) video = pid
            if (audio < 0 && type in AUDIO_TYPES) audio = pid
            i += 5 + esInfo
        }
        if (video >= 0 || audio >= 0) {
            videoPid = video
            audioPid = audio
        }
    }

    private fun readPts(b: ByteArray, payload: Int, end: Int): Long {
        val h = payload
        if (h + 14 > end) return -1
        if (b[h].toInt() != 0 || b[h + 1].toInt() != 0 || b[h + 2].toInt() != 1) return -1
        val flags = b[h + 7].toInt() and 0xFF
        if (flags and 0x80 == 0) return -1
        val p = h + 9
        return ((b[p].toLong() and 0x0E) shl 29) or
            ((b[p + 1].toLong() and 0xFF) shl 22) or
            ((b[p + 2].toLong() and 0xFE) shl 14) or
            ((b[p + 3].toLong() and 0xFF) shl 7) or
            ((b[p + 4].toLong() and 0xFE) shr 1)
    }

    companion object {
        const val PACKET = 188
        const val SYNC: Byte = 0x47
        private const val NO_PMT_LIMIT = 4L * 1024 * 1024
        private val VIDEO_TYPES = setOf(0x01, 0x02, 0x10, 0x1B, 0x24, 0x42, 0xEA)
        private val AUDIO_TYPES = setOf(0x03, 0x04, 0x0F, 0x11, 0x81, 0x82, 0x87)
        private const val WRAP = 1L shl 33

        /** a - b on the 33-bit PTS clock, allowing for wrap-around. */
        fun ptsDiff(a: Long, b: Long): Long {
            var d = (a - b) % WRAP
            if (d > WRAP / 2) d -= WRAP
            if (d < -WRAP / 2) d += WRAP
            return d
        }
    }
}
