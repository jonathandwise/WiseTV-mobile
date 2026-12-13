package com.wisetv.mobile.data

import com.wisetv.mobile.L
import com.wisetv.mobile.data.db.ChannelEntity
import com.wisetv.mobile.data.db.PlaylistEntity
import com.wisetv.mobile.data.db.PlaylistType
import com.wisetv.mobile.data.xtream.XtreamApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * Catch-up (Xtream "tv_archive"): watching past programs on channels whose provider keeps them.
 * The provider wants a program's start in its own clock ("YYYY-MM-DD:HH-MM" in the server's time
 * zone), so starts come from its own listings where possible, else are converted with its time zone.
 */
class CatchUp(private val http: Http) {
    /** A past (or the current) program that can be watched again. */
    data class Program(val title: String, val description: String, val start: Long, val stop: Long, val serverStart: String? = null)

    private class Cached(val at: Long, val rows: List<Program>)
    private val cache = ConcurrentHashMap<String, Cached>()

    private fun api(pl: PlaylistEntity) = XtreamApi(http, pl.url, pl.username, pl.password, pl.userAgent.ifBlank { null })

    /** Past programs of [ch] that can be watched again, newest first (cached for 5 minutes). */
    suspend fun programs(pl: PlaylistEntity, ch: ChannelEntity, force: Boolean = false): List<Program> = withContext(Dispatchers.IO) {
        if (ch.archiveDays <= 0 || pl.type != PlaylistType.XTREAM) return@withContext emptyList()
        val key = "${pl.id}:${ch.streamKey}"
        cache[key]?.takeIf { !force && System.currentTimeMillis() - it.at < 5 * 60_000 }?.let { return@withContext it.rows }
        val now = System.currentTimeMillis()
        val oldest = now - ch.archiveDays * DAY
        val rows = api(pl).listings(ch.streamKey)
            .filter { it.hasArchive && it.start <= now && it.start >= oldest }
            // Providers often list a program twice (two guide sources): keep one per start time,
            // the one with the fuller description.
            .sortedWith(compareByDescending<XtreamApi.Listing> { it.start }.thenByDescending { it.description.length })
            .distinctBy { it.start }
            .map { Program(it.title, it.description, it.start, it.stop, it.serverStart) }
        cache[key] = Cached(System.currentTimeMillis(), rows)
        rows
    }

    /**
     * The catch-up address for [program] on [ch], after checking which address style the server takes.
     * Throws with a plain-language reason when the provider doesn't have it.
     */
    suspend fun urlFor(pl: PlaylistEntity, ch: ChannelEntity, program: Program, ext: String): String = withContext(Dispatchers.IO) {
        val api = api(pl)
        var start = program.serverStart?.let { fromServerText(it) }
        if (start == null) {
            start = runCatching { programs(pl, ch).firstOrNull { kotlin.math.abs(it.start - program.start) < 90_000 }?.serverStart }
                .onFailure { L.i("catchup listings failed: ${it.message}") }
                .getOrNull()?.let { fromServerText(it) }
        }
        if (start == null) start = inZone(program.start, pl.serverTimezone)
        val minutes = ((program.stop - program.start + 59_999) / 60_000).toInt().coerceAtLeast(1)
        for (php in listOf(false, true)) {
            val url = api.catchUpUrl(ch.streamKey, start, minutes, ext, php)
            try {
                // A tiny request to see whether the server has it in this style.
                val req = http.request(url, pl.userAgent.ifBlank { null }).newBuilder().header("Range", "bytes=0-1").build()
                val code = http.api.newCall(req).execute().use { it.code }
                if (code in 200..399) {
                    L.i("catchup channel=${ch.name} start=$start minutes=$minutes style=${if (php) "php" else "path"}")
                    return@withContext url
                }
                L.i("catchup style=${if (php) "php" else "path"} answered HTTP $code")
            } catch (e: IOException) {
                L.i("catchup style=${if (php) "php" else "path"} failed: ${e.message}")
            }
        }
        throw IOException("Your provider didn't have this program. It may be older than the channel's catch-up, or not saved.")
    }

    companion object {
        const val DAY = 24 * 60 * 60_000L

        /** Can [program] (start/stop) be watched from the start through catch-up on [ch]? */
        fun canWatch(ch: ChannelEntity?, start: Long?, now: Long = System.currentTimeMillis()): Boolean =
            ch != null && ch.archiveDays > 0 && start != null && start <= now && start >= now - ch.archiveDays * DAY

        /** "2026-12-10 20:00:00" (server time) -> "2026-12-10:20-00". */
        fun fromServerText(text: String): String? =
            Regex("""^(\d{4}-\d{2}-\d{2})[ T](\d{2}):(\d{2})""").find(text)?.let { "${it.groupValues[1]}:${it.groupValues[2]}-${it.groupValues[3]}" }

        /** A moment as "YYYY-MM-DD:HH-MM" in time zone [tz] (the server's; UTC if unknown). */
        fun inZone(ms: Long, tz: String?): String =
            SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply {
                timeZone = tz?.takeIf { it.isNotBlank() }?.let { TimeZone.getTimeZone(it) } ?: TimeZone.getTimeZone("UTC")
            }.format(java.util.Date(ms))
    }
}
