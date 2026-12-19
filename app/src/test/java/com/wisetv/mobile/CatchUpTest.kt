package com.wisetv.mobile

import com.wisetv.mobile.data.CatchUp
import com.wisetv.mobile.data.db.ChannelEntity
import com.wisetv.mobile.data.xtream.XtreamApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatchUpTest {
    @Test fun serverTextBecomesTheAddressFormat() {
        assertEquals("2026-12-10:20-00", CatchUp.fromServerText("2026-12-10 20:00:00"))
        assertEquals("2026-01-02:03-04", CatchUp.fromServerText("2026-01-02T03:04:59"))
        assertNull(CatchUp.fromServerText("yesterday"))
    }

    @Test fun startIsGivenInTheServersClock() {
        val t = 1765396800000L // 2025-12-10 20:00 UTC
        assertEquals("2025-12-10:20-00", CatchUp.inZone(t, "UTC"))
        assertEquals("2025-12-10:15-00", CatchUp.inZone(t, "America/New_York"))
        assertEquals("2025-12-10:20-00", CatchUp.inZone(t, "")) // unknown: UTC
    }

    @Test fun onlyStartedProgramsWithinTheArchive() {
        val now = 1765396800000L
        val ch = ChannelEntity(playlistId = 1, streamKey = "1", name = "A", number = 1, groupName = "G", url = "u", archiveDays = 3)
        assertTrue(CatchUp.canWatch(ch, now - 60_000, now))
        assertTrue(CatchUp.canWatch(ch, now - 2 * CatchUp.DAY, now))
        assertFalse(CatchUp.canWatch(ch, now - 4 * CatchUp.DAY, now))
        assertFalse(CatchUp.canWatch(ch, now + 60_000, now))
        assertFalse(CatchUp.canWatch(ch.copy(archiveDays = 0), now - 60_000, now))
    }

    @Test fun aRefusalIsNotCalledAMissingProgram() {
        for (status in listOf(401, 403, 429)) assertTrue(CatchUp.problem(status).contains("connection limit"))
        for (status in listOf(0, 404, 500)) assertTrue(CatchUp.problem(status).contains("didn't have this program"))
    }

    @Test fun jumpsGoToAMinuteTheProviderHas() {
        val start = 1765396800000L
        val stop = start + 30 * 60_000
        val later = stop + CatchUp.DAY
        fun jump(from: Int, to: Int, now: Long = later) = CatchUp.jumpMinute(from * 1000L, to * 1000L, start, stop, now)
        assertEquals(1, jump(5, 15))            // forward: the next whole minute
        assertEquals(11, jump(600, 660))        // exactly on a minute
        assertEquals(12, jump(660, 661))
        assertEquals(10, jump(660, 655))        // back: the minute it's in
        assertEquals(0, jump(30, -30))
        assertEquals(10, jump(635, 635))        // staying: asks for the same minute again
        assertEquals(29, jump(600, 1800))       // not past the end
        assertNull(jump(1750, 1790))            // in the last minute there's nothing further on (and it doesn't go back)
    }

    @Test fun jumpsStopAtWhatIsSavedOfAProgramStillOn() {
        val start = 1765396800000L
        val stop = start + 60 * 60_000
        fun jump(from: Int, to: Int, onFor: Int) = CatchUp.jumpMinute(from * 1000L, to * 1000L, start, stop, start + onFor * 1000L)
        assertEquals(18, jump(60, 3500, 20 * 60 - 1)) // 19:59 in: minute 18 is the last whole one saved
        assertEquals(19, jump(60, 3500, 20 * 60))
        assertNull(jump(19 * 60, 3500, 20 * 60))
        assertEquals(0, jump(5, 5, 20))
    }

    @Test fun aJumpThatFailsIsNotCalledAMissingProgram() {
        assertTrue(CatchUp.problem(404, jumped = true).contains("isn't sending this part"))
        assertTrue(CatchUp.problem(403, jumped = true).contains("connection limit"))
    }

    private val t0 = 1765396800000L
    private val hour = 3_600_000L
    private fun listing(h: Double, marked: Boolean, title: String = "L$h", text: String = "") =
        XtreamApi.Listing(title, text, t0 + (h * hour).toLong(), t0 + ((h + 0.5) * hour).toLong(), "s$h", marked)
    private fun guide(h: Double) = CatchUp.Program("G$h", "", t0 + (h * hour).toLong(), t0 + ((h + 0.5) * hour).toLong())

    @Test fun recentProgramsTheProviderHasNotMarkedYetAreOffered() {
        // Marked up to 17:00, listed up to 18:30; it's 20:10 now.
        val listed = listOf(
            listing(15.0, false), // an older one that isn't marked really isn't there
            listing(16.0, true), listing(16.5, true), listing(17.0, true),
            listing(17.5, false), listing(18.0, false), listing(18.0, false, text = "fuller"),
            listing(23.0, false), // still to come
        )
        val guide = listOf(17.5, 18.0, 18.5, 19.0, 19.5, 20.0, 20.5).map { guide(it) }
        val rows = CatchUp.offered(listed, guide, t0, t0 + (20.17 * hour).toLong())
        assertEquals(listOf("G20.0", "G19.5", "G19.0", "G18.5", "L18.0", "L17.5", "L17.0", "L16.5", "L16.0"), rows.map { it.title })
        assertEquals("fuller", rows[4].description)
        assertEquals("s18.0", rows[4].serverStart)
        assertNull(rows[0].serverStart)
    }

    @Test fun aCompleteListIsLeftAsItIs() {
        val listed = listOf(listing(19.0, true), listing(19.5, true), listing(20.0, true))
        val rows = CatchUp.offered(listed, listOf(guide(19.9), guide(20.0)), t0, t0 + (20.17 * hour).toLong())
        assertEquals(listOf("L20.0", "L19.5", "L19.0"), rows.map { it.title })
        // Nothing from before the archive begins.
        assertEquals(1, CatchUp.offered(listed, emptyList(), t0 + (19.75 * hour).toLong(), t0 + (20.17 * hour).toLong()).size)
    }
}
