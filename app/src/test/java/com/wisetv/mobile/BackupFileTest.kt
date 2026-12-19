package com.wisetv.mobile

import com.wisetv.mobile.data.BackupFile
import com.wisetv.mobile.data.BackupFile.Item
import com.wisetv.mobile.data.BackupFile.Known
import com.wisetv.mobile.data.BackupFile.Login
import com.wisetv.mobile.data.BackupFile.Playlist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupFileTest {
    private val xtream = Playlist(
        name = "Home", type = "xtream", address = "http://tv.example.com:8080", active = true, epgShiftMinutes = -60,
        hiddenGroups = mapOf("live" to listOf("Sports", "Kids"), "movie" to listOf("12")),
        favorites = listOf(Item("3", "News One HD", "News"), Item("1", "Movies", "Film", 2)),
        hiddenChannels = listOf(Item("9", "Shopping", "Other")),
        titles = listOf(BackupFile.Title("series", "77", "A Show", "4", 1_700_000_000_000)),
        rules = listOf(BackupFile.Rule("Evening News", "news.one", "News One HD", true, 5, 1, 10, false), BackupFile.Rule("Any", null, null, false, 0, 0, 0, true)),
        login = Login("jonny", "hunter2secret", "", "http://guide.example.com/xmltv.php?key=guidekey99", "AgentX"),
    )
    private val m3u = Playlist(
        name = "Link", type = "m3u", address = "lists.example.net",
        favorites = listOf(Item(null, "Channel A", "Local")),
        login = Login(url = "http://lists.example.net/get/annie/pw12345/list.m3u"),
    )
    private val free = Playlist(name = "Free", type = "m3u", address = "example.org", publicLink = "https://example.org/free.m3u", rules = emptyList(), login = Login(url = "https://example.org/free.m3u"))
    private val backup = BackupFile.Backup(
        device = "Fire TV", appVersion = "1.0.45", created = 1_766_000_000_000,
        shared = mapOf("epgDays" to "4"), own = mapOf("timeshiftMinutes" to "30"),
        playlists = listOf(xtream, m3u, free),
        network = BackupFile.Network("SERVER/Recordings", "winuser", "winpass77"),
    )
    private val secrets = listOf("jonny", "hunter2secret", "guidekey99", "AgentX", "annie", "pw12345", "winuser", "winpass77")

    @Test
    fun everythingComesBackWithThePassword() {
        val opened = BackupFile.unlock(BackupFile.read(BackupFile.write(backup, "open sesame")), " open sesame ")
        assertEquals(backup, opened)
        assertTrue(opened.playlists.all { it.complete })
    }

    @Test
    fun loginsAreNeverReadableInTheFile() {
        val locked = BackupFile.write(backup, "open sesame")
        val without = BackupFile.write(backup, "  ")
        for (s in secrets + "open sesame") {
            assertFalse("$s in the locked file", s in locked)
            assertFalse("$s in the file without logins", s in without)
        }
        val b = BackupFile.read(without)
        assertNull(b.locked)
        assertNull(b.network)
        assertEquals(listOf(false, false, true), b.playlists.map { it.complete })
        assertEquals(xtream.copy(login = null), b.playlists[0])
    }

    @Test
    fun aWrongPasswordIsRefused() {
        val b = BackupFile.read(BackupFile.write(backup, "open sesame"))
        val e = runCatching { BackupFile.unlock(b, "open sesamE") }.exceptionOrNull()
        assertTrue("$e", e is BackupFile.WrongPassword)
        // Still usable without the logins.
        assertEquals(2, b.playlists[0].favorites.size)
    }

    @Test
    fun opensABackupMadeOnWindows() {
        val locked = BackupFile.read(WINDOWS)
        assertEquals("Windows", locked.device)
        val b = BackupFile.unlock(locked, "correct horse \u00F1")
        val p = b.playlists[0]
        assertEquals("Caf\u00E9 TV", p.name)
        assertEquals(Login("jon", "p\u00E4\$\$word", "", "http://guide.example.com/x.xml?key=s3cret", ""), p.login)
        assertEquals(listOf(Item("3", "News One HD", "News"), Item("1", "Movies", "Film", 1)), p.favorites)
        assertEquals(listOf("Sports", "\u00DCn\u00EFcode"), p.hiddenGroups["live"])
        assertEquals(BackupFile.Rule("Evening News", "news.one", "News One HD", true, 5, 1, 5, false), p.rules!!.single())
        assertEquals(mapOf("epgDays" to "4", "liveFormat" to "ts"), b.shared)
        assertTrue(b.playlists[1].complete)
    }

    @Test
    fun otherFilesAreExplained() {
        fun problem(text: String) = runCatching { BackupFile.read(text) }.exceptionOrNull()?.let { (it as BackupFile.Problem).message }.orEmpty()
        for (t in listOf("", "hello", "[1,2]", "{}", "{\"a\":1}", "#EXTM3U")) assertEquals(t, "That isn't a WiseTV backup file.", problem(t))
        assertTrue(problem("{\"wisetvBackup\":2}").startsWith("This backup was made by a newer version"))
        assertTrue(problem("{\"wisetvBackup\":1,\"playlists\":[5]}").contains("damaged"))
        assertTrue(problem("{\"wisetvBackup\":1,\"logins\":{\"lock\":\"PBKDF2-SHA256/AES-256-GCM\",\"iterations\":999999999}}").contains("damaged"))
    }

    // ---------------------------------------------------------------- matching

    private data class Ch(val id: String?, val name: String, val group: String, val row: Int = 0)

    private fun find(items: List<Item>, all: List<Ch>) = BackupFile.find(items, all, { it.id }, { it.name }, { it.group })

    @Test
    fun channelsAreFoundAgain() {
        val now = listOf(Ch("1", "One", "News"), Ch("2", "Two renamed", "News"), Ch("30", "Three", "Film"), Ch("4", "Four", "New group"))
        val saved = listOf(Item("2", "Two", "News"), Item("3", "Three", "Film"), Item("44", "Four", "Film"), Item("5", "Five", "Film"))
        assertEquals(listOf("2", "30", "4", null), find(saved, now).map { it?.id })
    }

    @Test
    fun m3uChannelsWithTheSameNameAreToldApart() {
        val all = listOf(Ch(null, "News", "US", 1), Ch(null, "News", "UK", 2), Ch(null, "News", "US", 3), Ch(null, "Film", "US", 4))
        val items = BackupFile.items(all, listOf(all[2], all[3], all[0]), { it.id }, { it.name }, { it.group })
        assertEquals(listOf(1, 0, 0), items.map { it.nth })
        assertEquals(listOf(3, 4, 1), find(items, all).map { it?.row })
        // Two saved channels never end up as the same one.
        assertEquals(listOf(1, null), find(listOf(Item(null, "News", "US"), Item(null, "News", "US", 1)), listOf(all[0])).map { it?.row })
    }

    @Test
    fun playlistsAlreadyHereAreRecognized() {
        val here = listOf(
            Known(1, "Home", "xtream", "https://TV.example.com:8080/", "jonny"),
            Known(2, "Mom", "xtream", "http://tv.example.com:8080", "mom"),
            Known(3, "Link", "m3u", "http://lists.example.net/get/annie/changed/list.m3u", ""),
            Known(4, "Renamed", "m3u", "https://example.org/free.m3u", ""),
        )
        assertEquals(1L, BackupFile.sameAs(xtream, here)?.id)
        assertNull(BackupFile.sameAs(xtream.copy(login = Login("someone else", "x")), here))
        // Without the logins: by server and name.
        assertEquals(1L, BackupFile.sameAs(xtream.copy(login = null), here)?.id)
        assertNull(BackupFile.sameAs(xtream.copy(login = null, name = "Other"), here))
        assertEquals(2L, BackupFile.sameAs(xtream.copy(login = null, name = "Other"), here.drop(1))?.id)
        assertNull(BackupFile.sameAs(m3u, here))
        assertEquals(3L, BackupFile.sameAs(m3u.copy(login = null), here)?.id)
        assertEquals(4L, BackupFile.sameAs(free, here)?.id)
    }

    @Test
    fun openAddressesHoldNoLogin() {
        assertEquals("lists.example.net", BackupFile.site("http://annie:pw12345@lists.example.net:8080/get/annie?x=1"))
        assertEquals("", BackupFile.site("http://annie/pw 1 @bad"))
        assertEquals("http://tv.example.com:8080", BackupFile.server("http://u:p@tv.example.com:8080"))
    }

    private companion object {
        /** Made by WiseTV for Windows (`backupfile.js`). */
        const val WINDOWS = """{"wisetvBackup":1,"device":"Windows","appVersion":"1.6.0","created":1766100000000,"settings":{"shared":{"epgDays":"4","liveFormat":"ts"},"own":{"volume":"80"}},"playlists":[{"name":"Café TV","type":"xtream","address":"http://tv.example.com:8080","active":true,"epgShiftMinutes":60,"hiddenGroups":{"live":["Sports","Ünïcode"],"movie":["7"],"series":[]},"favorites":[{"id":"3","name":"News One HD","group":"News"},{"id":"1","name":"Movies","group":"Film","nth":1}],"hiddenChannels":[{"id":"9","name":"Shop","group":"Other"}],"titles":[{"kind":"movie","id":"55","name":"A Film","group":"7","addedAt":1766000000000}],"rules":[{"title":"Evening News","epgKey":"news.one","channelName":"News One HD","skipRepeats":true,"keepLast":5,"padBefore":1,"padAfter":5,"enabled":false}]},{"name":"Free","type":"m3u","address":"example.org","publicLink":"https://example.org/free.m3u","hiddenGroups":{},"favorites":[],"hiddenChannels":[],"titles":[],"rules":[]}],"logins":{"lock":"PBKDF2-SHA256/AES-256-GCM","iterations":200000,"salt":"c32942ad17f8acdb8729ef3fb47325cf","iv":"b23480df3de8cf5507a0c456","data":"8612d78d76c099b629715b7b22e5664f756f70a34976ec2d3ade1761d32da166e45270719bbdeb36529b48d3bdce7afb8fdbd047402f2b919fd60eb64e5057e4562cb914b138ff39bd082b7618405e7299f1036d07dd8c58cb49ccf6396ffdcc725457e43d6514146f463c879b8cbeee2945adf689a30142f7977e1c2047bf1a6e6a672f3733b796b8f471c67adbdf4ce206593a78d426d3226caacb92dbf270210fb9724a9bad7015decb8df622fe1af3ff337e54cd7dd2afe92d09c753d718de3592ea2578d0dcab3896571c7e5715891760c58e5788f3"}}"""
    }
}
