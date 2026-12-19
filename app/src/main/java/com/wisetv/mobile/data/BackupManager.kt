package com.wisetv.mobile.data

import androidx.room.withTransaction
import com.wisetv.mobile.AppGraph
import com.wisetv.mobile.BuildConfig
import com.wisetv.mobile.L
import com.wisetv.mobile.data.db.ChannelEntity
import com.wisetv.mobile.data.db.FavoriteEntity
import com.wisetv.mobile.data.db.GroupKind
import com.wisetv.mobile.data.db.PlaylistEntity
import com.wisetv.mobile.data.db.PlaylistType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.reflect.KMutableProperty0

/** Makes a backup of this device ([make]) and puts one back ([restore]). The file itself: [BackupFile]. */
class BackupManager(private val g: AppGraph) {
    private val db = g.db
    private val s = g.settings

    sealed interface State {
        data object Idle : State
        data class Working(val text: String) : State

        /** [watch]: the playlist to open, when this device had none before. */
        data class Done(val ok: Boolean, val summary: String, val notes: List<String>, val watch: Long?) : State
    }

    val state = MutableStateFlow<State>(State.Idle)

    /** A backup made and waiting for a place to be saved, while Android's file picker is open. */
    @Volatile
    var waiting: String? = null

    // ------------------------------------------------------------------------ settings

    private class Pref(val name: String, val get: () -> String, val set: (String) -> Unit)

    private fun number(name: String, p: KMutableProperty0<Int>, allowed: IntRange) =
        Pref(name, { p.get().toString() }, { v -> v.toIntOrNull()?.takeIf { it in allowed }?.let { p.set(it) } })

    private fun onOff(name: String, p: KMutableProperty0<Boolean>) =
        Pref(name, { p.get().toString() }, { v -> v.toBooleanStrictOrNull()?.let { p.set(it) } })

    private fun choice(name: String, p: KMutableProperty0<String>, vararg allowed: String) =
        Pref(name, { p.get() }, { v -> if (v in allowed) p.set(v) })

    /** Restored on any device: the same names in all three apps. */
    private val shared = listOf(
        choice("liveFormat", s::liveFormat, "ts", "m3u8"),
        number("epgDays", s::epgDays, 2..10),
        number("refreshHours", s::refreshHours, 6..48),
        number("plexRemoteKbps", s::plexRemoteKbps, 0..100_000),
    )

    /** Restored on a phone only. */
    private val own = listOf(
        onOff("autoplayLast", s::autoplayLast),
        onOff("backgroundAudio", s::backgroundAudio),
        onOff("swipeChannels", s::swipeChannels),
        choice("liveView", s::liveView, "guide", "list"),
        number("resizeMode", s::resizeMode, 0..4),
        number("timeshiftMinutes", s::timeshiftMinutes, 0..60),
        onOff("audioPassthrough", s::audioPassthrough),
        onOff("autoUpdate", s::autoUpdate),
    )

    // ------------------------------------------------------------------------ making one

    /** The backup file's text. Logins are locked with [password], or left out when it's blank. */
    suspend fun make(password: String?): String = withContext(Dispatchers.IO) {
        val playlists = db.playlists().all().map { describe(it) }
        val backup = BackupFile.Backup(
            device = DEVICE,
            appVersion = BuildConfig.VERSION_NAME,
            created = System.currentTimeMillis(),
            shared = shared.associate { it.name to it.get() },
            own = own.associate { it.name to it.get() },
            playlists = playlists,
        )
        L.i("backup made playlists=${playlists.size} favorites=${backup.favoriteCount} logins=${!password.isNullOrBlank()}")
        BackupFile.write(backup, password)
    }

    private suspend fun describe(pl: PlaylistEntity): BackupFile.Playlist {
        val xtream = pl.type == PlaylistType.XTREAM
        val all = db.channels().allFor(pl.id)
        val id = { c: ChannelEntity -> if (xtream) c.streamKey else null }
        fun items(chosen: List<ChannelEntity>) = BackupFile.items(all, chosen, id, { it.name }, { it.groupName })
        return BackupFile.Playlist(
            name = pl.name,
            type = if (xtream) BackupFile.XTREAM else BackupFile.M3U,
            address = if (xtream) BackupFile.server(pl.url) else BackupFile.site(pl.url),
            publicLink = pl.url.takeIf { !xtream && Presets.all.any { p -> p.url == pl.url } },
            active = pl.id == s.activePlaylistId,
            epgShiftMinutes = pl.epgShiftMinutes,
            hiddenGroups = KINDS.associateWith { kind -> db.groups().allBlocking(pl.id, kind).filter { it.hidden }.map { it.categoryId } },
            favorites = items(all.filter { it.favorite }.sortedWith(compareBy({ it.favOrder }, { it.sortIndex }))),
            hiddenChannels = items(all.filter { it.hidden }),
            titles = titles(pl, xtream),
            login = BackupFile.Login(pl.username, pl.password, if (xtream) "" else pl.url, pl.epgUrl, pl.userAgent),
        )
    }

    /** Favorite movies and series. Their saved id is "movie:<playlist>:<id>"; an M3U playlist's id is an address, so it's left out. */
    private suspend fun titles(pl: PlaylistEntity, xtream: Boolean): List<BackupFile.Title> =
        db.favorites().allFor(pl.id).mapNotNull { f ->
            val kind = f.key.substringBefore(':')
            val ref = f.key.removePrefix("$kind:${pl.id}:")
            val (name, group) = when (kind) {
                "movie" -> db.vod().byStreamId(pl.id, ref)?.let { it.name to it.categoryId }
                "series" -> db.series().bySeriesId(pl.id, ref)?.let { it.name to it.categoryId }
                else -> null
            } ?: return@mapNotNull null
            BackupFile.Title(kind, if (xtream) ref else null, name, group, f.addedAt)
        }

    // ------------------------------------------------------------------------ putting one back

    /** The playlist on this device that [p] is a backup of, if it's here. */
    suspend fun alreadyHere(p: BackupFile.Playlist): Long? =
        BackupFile.sameAs(p, db.playlists().all().map { BackupFile.Known(it.id, it.name, it.type, it.url, it.username) })?.id

    /** The playlists that can't be added without a login (their number in the file). */
    suspend fun needLogin(b: BackupFile.Backup): List<Int> =
        b.playlists.indices.filter { !b.playlists[it].complete && alreadyHere(b.playlists[it]) == null }

    /**
     * Restores in the background; [state] says how it's going. [typed]: logins entered for playlists that
     * came without, by their number in the file. Nothing on the device is deleted: playlists in the backup
     * get its favorites and hidden groups, others stay as they are. Series rules are left out (no recording).
     */
    fun startRestore(b: BackupFile.Backup, typed: Map<Int, BackupFile.Login> = emptyMap()) {
        if (state.value is State.Working) return
        state.value = State.Working("Restoring\u2026")
        g.appScope.launch {
            state.value = try {
                restore(b, typed)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                L.i("restore failed: $e")
                State.Done(false, "The backup couldn't be restored.", listOfNotNull(e.message), null)
            }
        }
    }

    private suspend fun restore(b: BackupFile.Backup, typed: Map<Int, BackupFile.Login>): State.Done = withContext(Dispatchers.IO) {
        val hadNone = db.playlists().all().isEmpty()
        // First: how channels are loaded depends on some of them.
        shared.forEach { p -> b.shared[p.name]?.let { p.set(it) } }
        RefreshWorker.schedule(g.context, s.refreshHours)
        if (b.device == DEVICE) own.forEach { p -> b.own[p.name]?.let { p.set(it) } }

        val notes = ArrayList<String>()
        val done = ArrayList<Pair<BackupFile.Playlist, Long>>()
        var favorites = 0
        var gone = 0
        for ((i, saved) in b.playlists.withIndex()) {
            val login = typed[i]
            val p = if (login != null) saved.copy(login = login) else saved
            var added: Long? = null
            try {
                var id = alreadyHere(p)
                if (id == null && !p.complete) {
                    notes += "${p.name} was left out: it needs its ${if (p.type == BackupFile.XTREAM) "login" else "link"}."
                    continue
                }
                state.value = State.Working("Loading ${p.name}\u2026")
                if (id == null) {
                    id = add(p)
                    added = id
                }
                if (added != null || db.channels().visibleOnce(id).isEmpty()) {
                    g.sync.syncPlaylist(id, withEpg = false) { state.value = State.Working(it) }
                }
                state.value = State.Working("Restoring ${p.name}\u2026")
                val (found, missing) = applyMarks(p, id)
                favorites += found
                gone += missing
                done += p to id
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // A playlist whose first load failed is removed, so restoring again starts clean.
                added?.let { g.repo.deletePlaylist(it) }
                notes += "${p.name} couldn't be loaded: ${e.message ?: "unknown error"}"
                L.i("restore failed for playlist ${i + 1}: ${e.message}")
            }
        }
        // The guide, for the groups now shown.
        done.forEach { (_, id) -> g.sync.launchEpg(id) }

        val watch = if (hadNone) (done.firstOrNull { it.first.active } ?: done.firstOrNull())?.second else null
        if (gone > 0) notes += "${BackupFile.count(gone, "favorite")} ${if (gone == 1) "isn't" else "aren't"} in the playlist anymore."
        if (b.ruleCount > 0) notes += "Series rules were left out: WiseTV on a phone doesn't record."
        L.i("restore done playlists=${done.size} of ${b.playlists.size} favorites=$favorites gone=$gone from=${b.device}")
        val parts = listOfNotNull(
            BackupFile.count(done.size, "playlist"),
            BackupFile.count(favorites, "favorite").takeIf { favorites > 0 },
        )
        if (done.isEmpty() && b.playlists.isNotEmpty()) State.Done(false, "No playlists could be restored.", notes, null)
        else State.Done(true, "Restored: ${parts.joinToString(", ")}, and your settings.", notes, watch)
    }

    private suspend fun add(p: BackupFile.Playlist): Long {
        val l = p.login ?: BackupFile.Login()
        val public = p.publicLink
        val id = when {
            p.type == BackupFile.XTREAM -> g.repo.addXtream(p.name, p.address, l.username, l.password, l.epgUrl, l.userAgent)
            // One of the free playlists: no connection limit worth enforcing.
            public != null -> db.playlists().insert(PlaylistEntity(name = p.name, type = PlaylistType.M3U, url = public, maxConnections = 10)).also {
                if (s.activePlaylistId <= 0L) s.activePlaylistId = it
            }
            else -> g.repo.addM3u(p.name, l.url, l.epgUrl, l.userAgent)
        }
        if (p.epgShiftMinutes != 0) db.playlists().get(id)?.let { db.playlists().update(it.copy(epgShiftMinutes = p.epgShiftMinutes)) }
        return id
    }

    /** Favorites, hidden channels and hidden groups of one playlist. Returns how many favorites were found, and how many are gone. */
    private suspend fun applyMarks(p: BackupFile.Playlist, pid: Long): Pair<Int, Int> {
        val pl = db.playlists().get(pid) ?: return 0 to 0
        val xtream = pl.type == PlaylistType.XTREAM
        return db.withTransaction {
            for (kind in KINDS) {
                val hidden = p.hiddenGroups[kind]?.toHashSet() ?: continue
                for (grp in db.groups().allBlocking(pid, kind)) {
                    if (grp.hidden != (grp.categoryId in hidden)) db.groups().setHidden(pid, kind, grp.categoryId, !grp.hidden)
                }
            }
            val all = db.channels().allFor(pid)
            val id = { c: ChannelEntity -> if (xtream) c.streamKey else null }
            val favorites = BackupFile.find(p.favorites, all, id, { it.name }, { it.groupName })
            val hidden = BackupFile.find(p.hiddenChannels, all, id, { it.name }, { it.groupName })
            db.channels().clearMarks(pid)
            favorites.filterNotNull().forEachIndexed { i, c -> db.channels().setFavorite(c.id, true, i + 1) }
            hidden.filterNotNull().forEach { db.channels().setHidden(it.id, true) }

            var titles = 0
            db.favorites().deleteForPlaylist(pid)
            for (t in p.titles) {
                val ref = when {
                    xtream && t.id != null -> t.id
                    t.kind != "movie" -> null
                    else -> db.vod().byNames(pid, pl.vodGen, listOf(t.name)).let { same -> same.firstOrNull { it.categoryId == t.group } ?: same.firstOrNull() }?.streamId
                } ?: continue
                db.favorites().add(FavoriteEntity("${t.kind}:$pid:$ref", pid, t.addedAt))
                titles++
            }
            val found = favorites.count { it != null } + titles
            found to (p.favorites.size + p.titles.size - found)
        }
    }

    companion object {
        const val DEVICE = "Phone"
        private val KINDS = listOf(GroupKind.LIVE, GroupKind.MOVIE, GroupKind.SERIES)
    }
}
