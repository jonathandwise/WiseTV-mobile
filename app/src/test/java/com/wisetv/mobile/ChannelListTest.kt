package com.wisetv.mobile

import com.wisetv.mobile.data.PlaylistRepository.ChannelListBuilder
import com.wisetv.mobile.data.db.ChannelEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelListTest {
    private fun ch(key: String, group: String = "News", id: Long = 0, favorite: Boolean = false) =
        ChannelEntity(id = id, playlistId = 1, streamKey = key, name = "Channel $key", number = 0, groupName = group, url = "http://x/$key.ts", favorite = favorite)

    @Test fun anEmptyAnswerIsRecognizedAsTrouble() {
        assertTrue(ChannelListBuilder(listOf(ch("1", id = 7))).lostEverything)
        // A new playlist, or a login with movies only, may well have no channels.
        assertFalse(ChannelListBuilder(emptyList()).lostEverything)
        assertFalse(ChannelListBuilder(listOf(ch("1", id = 7))).apply { add(ch("2")) }.lostEverything)
    }

    @Test fun channelsKeepTheirIdFavoriteAndGroup() {
        val b = ChannelListBuilder(listOf(ch("1", group = "Sports", id = 7, favorite = true)))
        assertEquals("Sports", b.oldGroup("1"))
        assertEquals(null, b.oldGroup("2"))
        b.add(ch("1"))
        assertEquals(7L, b.build().single().id)
        assertTrue(b.build().single().favorite)
    }
}
