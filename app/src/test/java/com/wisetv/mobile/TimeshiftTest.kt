package com.wisetv.mobile

import com.wisetv.mobile.timeshift.TimeshiftBuffer
import com.wisetv.mobile.timeshift.TsSegmenter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files

/** Timeshift: cutting a live MPEG-TS stream into pieces, and the rolling buffer that keeps them. */
class TimeshiftTest {

    // ------------------------------------------------------------ a synthetic live stream

    /**
     * [seconds] of 25 fps "video", a keyframe every 2 s, PAT/PMT every second. Keyframes carry the
     * "random access" flag ([flag]), the H.264 headers that come before one ([headers]), both or neither.
     */
    private fun stream(seconds: Int, startPts: Long = 900_000, flag: Boolean = true, headers: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        val frames = seconds * 25
        for (f in 0 until frames) {
            if (f % 25 == 0) { out.write(pat()); out.write(pmt()) }
            val key = f % 50 == 0
            out.write(videoPacket(startPts + f * 3600L, keyframe = key && flag, cc = f and 15, start = if (key && headers) SPS else if (headers) SLICE else ByteArray(0)))
        }
        return out.toByteArray()
    }

    private fun packet(pid: Int, pusi: Boolean, cc: Int, body: ByteArray, adaptation: ByteArray? = null): ByteArray {
        val p = ByteArray(188) { 0xFF.toByte() }
        p[0] = 0x47
        p[1] = ((if (pusi) 0x40 else 0) or (pid shr 8)).toByte()
        p[2] = pid.toByte()
        var i = 4
        if (adaptation != null) {
            p[3] = (0x30 or cc).toByte()
            val afLen = 188 - 4 - 1 - body.size
            p[4] = afLen.toByte()
            adaptation.copyInto(p, 5)
            i = 5 + afLen
        } else {
            p[3] = (0x10 or cc).toByte()
        }
        body.copyInto(p, i)
        return p
    }

    private fun section(tableId: Int, idExt: Int, payload: ByteArray): ByteArray {
        val len = 5 + payload.size + 4
        val s = byteArrayOf(tableId.toByte(), (0xB0 or (len shr 8)).toByte(), len.toByte(), (idExt shr 8).toByte(), idExt.toByte(), 0xC1.toByte(), 0, 0) + payload
        val crc = crc32(s)
        return byteArrayOf(0) + s + byteArrayOf((crc shr 24).toByte(), (crc shr 16).toByte(), (crc shr 8).toByte(), crc.toByte())
    }

    private fun pat() = packet(0, true, 0, section(0, 1, byteArrayOf(0, 1, 0xF0.toByte(), 0x00)))

    private fun pmt() = packet(
        0x1000, true, 0,
        section(2, 1, byteArrayOf(0xE1.toByte(), 0x00, 0xF0.toByte(), 0x00, 0x1B, 0xE1.toByte(), 0x00, 0xF0.toByte(), 0x00)),
    )

    private val SLICE = byteArrayOf(0, 0, 0, 1, 0x09, 0xF0.toByte(), 0, 0, 1, 0x41)            // delimiter, ordinary picture
    private val SPS = byteArrayOf(0, 0, 0, 1, 0x09, 0xF0.toByte(), 0, 0, 0, 1, 0x67, 0x64, 0x00) // delimiter, stream headers

    private fun videoPacket(pts: Long, keyframe: Boolean, cc: Int, start: ByteArray = ByteArray(0)): ByteArray {
        val pes = byteArrayOf(
            0, 0, 1, 0xE0.toByte(), 0, 0, 0x80.toByte(), 0x80.toByte(), 5,
            (0x21 or ((pts shr 29) and 0x0E).toInt()).toByte(),
            (pts shr 22).toByte(),
            (((pts shr 14) and 0xFE) or 1).toByte(),
            (pts shr 7).toByte(),
            (((pts shl 1) and 0xFE) or 1).toByte(),
        ) + start + ByteArray(100) { 0x55 }
        return packet(0x100, true, cc, pes, adaptation = byteArrayOf(if (keyframe) 0x40 else 0x00))
    }

    private fun crc32(data: ByteArray): Int {
        var crc = -1
        for (b in data) {
            crc = crc xor ((b.toInt() and 0xFF) shl 24)
            repeat(8) { crc = if (crc and Int.MIN_VALUE != 0) (crc shl 1) xor 0x04C11DB7 else crc shl 1 }
        }
        return crc
    }

    private fun pid(p: ByteArray, at: Int) = ((p[at + 1].toInt() and 0x1F) shl 8) or (p[at + 2].toInt() and 0xFF)

    private fun cut(data: ByteArray, chunk: Int = 7_001, discontinuityAt: Int = -1, flush: Boolean = true): List<TsSegmenter.Segment> {
        val segs = ArrayList<TsSegmenter.Segment>()
        val seg = TsSegmenter { segs += it }
        var i = 0
        while (i < data.size) {
            if (discontinuityAt in i until i + chunk) seg.discontinuity()
            val n = minOf(chunk, data.size - i)
            seg.feed(data, i, n)
            i += n
        }
        if (flush) seg.flush()
        return segs
    }

    // ------------------------------------------------------------ the segmenter

    @Test fun piecesStartAtKeyframesWithPatAndPmt() {
        val segs = cut(stream(40))
        assertTrue("several pieces (${segs.size})", segs.size >= 10)
        for (s in segs) {
            assertEquals(0, s.data.size % 188)
            assertEquals("starts with the PAT", 0, pid(s.data, 0))
            assertEquals("then the PMT", 0x1000, pid(s.data, 188))
            // The first video packet of the piece is a keyframe.
            var at = 0
            while (pid(s.data, at) != 0x100) at += 188
            assertTrue("starts on a keyframe", s.data[at + 5].toInt() and 0x40 != 0)
            assertTrue("between 1 and 6 seconds (${s.durationSec})", s.durationSec in 0.9..6.1)
        }
        assertEquals("durations add up to the stream's length", 40.0, segs.sumOf { it.durationSec }, 2.1)
    }

    @Test fun reconnectMarksADiscontinuity() {
        val first = stream(12)
        val second = stream(12, startPts = 5_000_000) // a new connection: timestamps start over
        val segs = cut(first + second, discontinuityAt = first.size)
        assertEquals("exactly one piece marked", 1, segs.count { it.discontinuity })
        assertEquals(24.0, segs.sumOf { it.durationSec }, 3.0)
    }

    @Test fun keyframesAreFoundWithoutTheRandomAccessFlag() {
        val segs = cut(stream(40, flag = false, headers = true))
        assertEquals("the same pieces as with the flag", cut(stream(40, headers = true)).map { it.durationSec }, segs.map { it.durationSec })
        assertTrue("all on keyframes", segs.all { it.keyframe })
    }

    @Test fun aStreamWithNoRecognizableKeyframesStillPlays() {
        // What's there after 7 seconds (the player gives up on an empty buffer at 12).
        val early = cut(stream(7, flag = false), flush = false)
        assertTrue("two pieces within 7 seconds (${early.size})", early.size >= 2)
        val segs = cut(stream(40, flag = false))
        assertEquals("all but the first seconds", 36.0, segs.sumOf { it.durationSec }, 1.0)
        assertTrue("pieces of a few seconds", segs.drop(2).dropLast(1).all { it.durationSec in 1.9..6.1 })
    }

    @Test fun aReconnectDoesNotWaitForKeyframesAgain() {
        val first = stream(12, flag = false)
        val segs = cut(first + stream(12, startPts = 5_000_000, flag = false), chunk = 188 * 4, discontinuityAt = first.size)
        assertEquals(1, segs.count { it.discontinuity })
        assertEquals(20.0, segs.sumOf { it.durationSec }, 1.0)
    }

    // ------------------------------------------------------------ the buffer

    private class FlakyStore(val dir: File, override val label: String) : TimeshiftBuffer.Store {
        @Volatile var failing = false
        @Volatile var hangMs = 0L
        @Volatile var roomFor = Int.MAX_VALUE
        init { dir.mkdirs() }
        override fun hasRoom(bytes: Int) = count() < roomFor
        override fun write(name: String, data: ByteArray) {
            if (hangMs > 0) Thread.sleep(hangMs)
            if (failing) throw IOException("network gone")
            dir.mkdirs()
            File(dir, name).writeBytes(data)
        }
        override fun open(name: String): InputStream = File(dir, name).inputStream()
        override fun delete(name: String) { File(dir, name).delete() }
        override fun clear() { dir.deleteRecursively() }
        fun count() = dir.listFiles()?.size ?: 0
    }

    private fun waitFor(timeoutMs: Long = 5_000, ok: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) { if (ok()) return true; Thread.sleep(20) }
        return ok()
    }

    @Test fun keepsTheLimitFallsBackAndClears() {
        val tmp = Files.createTempDirectory("timeshift").toFile()
        val net = FlakyStore(File(tmp, "net"), "the network folder")
        val loc = FlakyStore(File(tmp, "local"), "the phone")
        val buf = TimeshiftBuffer(net, loc, networkMinutes = 1, localMinutes = 1, log = {})
        val seg = TsSegmenter { buf.add(it) }
        val data = stream(100)
        val second = data.size / 100 / 188 * 188
        val half = second * 50
        // Fed about as a live stream arrives (sped up), so the writer keeps up.
        fun feed(from: Int, to: Int) {
            var i = from
            while (i < to) { val n = minOf(second, to - i); seg.feed(data, i, n); i += n; Thread.sleep(15) }
        }

        feed(0, half)
        assertTrue("pieces go to the network folder", waitFor { net.count() > 8 })
        assertEquals(0, loc.count())
        assertFalse(buf.fellBack)

        net.failing = true
        feed(half, data.size)
        seg.flush()
        assertTrue("falls back to the phone when the network folder fails", waitFor { buf.fellBack && loc.count() > 3 })
        Thread.sleep(300)
        assertTrue("keeps about a minute (${buf.keptSec})", buf.keptSec in 50.0..66.0)

        val pl = buf.playlist()
        val seqs = Regex("""(\d+)\.ts""").findAll(pl).map { it.groupValues[1].toLong() }.toList()
        assertTrue(pl.contains("#EXT-X-MEDIA-SEQUENCE:${seqs.first()}"))
        for (q in seqs) assertNotNull("piece $q can be read back", buf.open(q)?.use { it.readBytes() })
        assertTrue("old pieces are deleted", waitFor { net.count() + loc.count() <= seqs.size + 2 })

        buf.close()
        assertTrue("closing clears the stored pieces", waitFor { !net.dir.exists() && !loc.dir.exists() })
        tmp.deleteRecursively()
    }

    private fun piece(kb: Int) = TsSegmenter.Segment(ByteArray(kb * 1024), 2.0, false, true)

    @Test fun closingNeverHoldsUpTheScreen() {
        for (hang in listOf(0L, 1_500L)) { // idle between pieces; stuck saving one
            val tmp = Files.createTempDirectory("timeshift").toFile()
            val net = FlakyStore(File(tmp, "net"), "the network folder").apply { hangMs = hang }
            val buf = TimeshiftBuffer(net, FlakyStore(File(tmp, "local"), "this device"), networkMinutes = 1, localMinutes = 1)
            buf.add(piece(10))
            Thread.sleep(200)
            val began = System.nanoTime()
            buf.close()
            val ms = (System.nanoTime() - began) / 1_000_000
            assertTrue("close() returned after $ms ms", ms < 100)
            assertTrue("and everything is still deleted afterwards", waitFor { !net.dir.exists() })
            Thread.sleep(200)
            assertFalse("for good", net.dir.exists())
            tmp.deleteRecursively()
        }
    }

    @Test fun piecesThatCannotBeSavedDoNotFillTheMemory() {
        val tmp = Files.createTempDirectory("timeshift").toFile()
        val loc = FlakyStore(File(tmp, "local"), "this device").apply { failing = true }
        val log = java.util.Collections.synchronizedList(ArrayList<String>())
        val buf = TimeshiftBuffer(null, loc, networkMinutes = 10, localMinutes = 10, maxUnsavedBytes = 2_000 * 1024, log = { log += it })
        repeat(100) { buf.add(piece(100)) }
        assertTrue("keeps 20 unsaved pieces and the newest 6 (${buf.keptSec} s)", waitFor { buf.keptSec == 52.0 })
        val seqs = Regex("""(\d+)\.ts""").findAll(buf.playlist()).map { it.groupValues[1].toLong() }.toList()
        assertEquals("the newest ones", (74L..99L).toList(), seqs)
        for (q in seqs) assertNotNull("piece $q plays", buf.open(q))
        assertTrue("said once, not for every piece ($log)", waitFor { log.size == 1 } && log.size == 1)
        // Saving works again: so does the full length.
        loc.failing = false
        repeat(100) { buf.add(piece(100)); Thread.sleep(2) }
        assertTrue("grows again (${buf.keptSec} s)", waitFor { buf.keptSec > 200 && loc.count() > 90 })
        buf.close()
        assertTrue(waitFor { !loc.dir.exists() })
        tmp.deleteRecursively()
    }

    @Test fun aNearlyFullDeviceKeepsAsMuchAsFits() {
        val tmp = Files.createTempDirectory("timeshift").toFile()
        val loc = FlakyStore(File(tmp, "local"), "this device").apply { roomFor = 15 }
        val buf = TimeshiftBuffer(null, loc, networkMinutes = 10, localMinutes = 10)
        repeat(100) { buf.add(piece(10)); Thread.sleep(3) }
        assertTrue("uses the room there is (${loc.count()})", waitFor { loc.count() == 15 })
        val seqs = Regex("""(\d+)\.ts""").findAll(buf.playlist()).map { it.groupValues[1].toLong() }.toList()
        assertEquals(15, seqs.size)
        assertEquals(99L, seqs.last())
        for (q in seqs) assertTrue("piece $q can be read back", buf.open(q)!!.use { it.readBytes() }.size == 10 * 1024)
        buf.close()
        assertTrue(waitFor { !loc.dir.exists() })
        tmp.deleteRecursively()
    }
}
