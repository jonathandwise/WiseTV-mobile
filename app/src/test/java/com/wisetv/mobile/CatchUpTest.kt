package com.wisetv.mobile

import com.wisetv.mobile.data.CatchUp
import com.wisetv.mobile.data.db.ChannelEntity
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
}
