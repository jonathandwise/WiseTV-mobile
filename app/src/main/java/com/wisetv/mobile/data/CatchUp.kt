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
class CatchUp(
    private val http: Http,
    /** The TV guide's programs of a channel between two moments. */
    private val guide: suspend (PlaylistEntity, ChannelEntity, Long, Long) -> List<Program>,
) {
    /** A past (or the current) program that can be watched again. */
    data class Program(val title: String, val description: String, val start: Long, val stop: Long, val serverStart: String? = null)

    private class Cached(val at: Long, val rows: List<XtreamApi.Listing>)
    private val cache = ConcurrentHashMap<String, Cached>()

    private fun api(pl: PlaylistEntity) = XtreamApi(http, pl.url, pl.username, pl.password, pl.userAgent.ifBlank { null })

    /** The provider's own list of a channel's programs (cached for 5 minutes). */
    private fun listings(pl: PlaylistEntity, ch: ChannelEntity, force: Boolean = false): List<XtreamApi.Listing> {
        val key = "${pl.id}:${ch.streamKey}"
        cache[key]?.takeIf { !force && System.currentTimeMillis() - it.at < 5 * 60_000 }?.let { return it.rows }
        return api(pl).listings(ch.streamKey).also { cache[key] = Cached(System.currentTimeMillis(), it) }
    }

    /** Programs of [ch] that can be watched again, newest first, the one on now included (see [offered]). */
    suspend fun programs(pl: PlaylistEntity, ch: ChannelEntity, force: Boolean = false): List<Program> = withContext(Dispatchers.IO) {
        if (ch.archiveDays <= 0 || pl.type != PlaylistType.XTREAM) return@withContext emptyList()
        val now = System.currentTimeMillis()
        val oldest = now - ch.archiveDays * DAY
        val listed = listings(pl, ch, force)
        val rows = offered(listed, guide(pl, ch, oldest, now), oldest, now)
        val marked = listed.filter { it.hasArchive && it.start in oldest..now }.distinctBy { it.start }.size
        L.i("catchup programs channel=${ch.name} marked=$marked offered=${rows.size} from guide=${rows.count { it.serverStart == null }}")
        rows
    }

    /**
     * The catch-up address for [program] on [ch]. The first time for a playlist, small test requests
     * find out which address style its server takes (throwing with a plain-language reason when neither
     * works). After that there's no test: if the provider doesn't have a program, the player says so
     * (see [problem]).
     */
    suspend fun urlFor(pl: PlaylistEntity, ch: ChannelEntity, program: Program, ext: String, offsetMinutes: Int = 0): String = withContext(Dispatchers.IO) {
        val api = api(pl)
        val key = "${pl.id}:${ch.streamKey}:${program.start}"
        var start = program.serverStart?.let { fromServerText(it) } ?: starts[key]
        if (start == null) {
            start = runCatching { listings(pl, ch).firstOrNull { kotlin.math.abs(it.start - program.start) < 90_000 }?.serverStart }
                .onFailure { L.i("catchup listings failed: ${it.message}") }
                .getOrNull()?.let { fromServerText(it) }
                ?.also { starts[key] = it }
        }
        if (start == null) start = inZone(program.start, pl.serverTimezone)
        val total = ((program.stop - program.start + 59_999) / 60_000).toInt().coerceAtLeast(1)
        // A jump within a program: the provider's streams can't be jumped in, so ask for one that starts later.
        val offset = offsetMinutes.coerceIn(0, total - 1)
        if (offset > 0) start = shift(start, offset)
        val minutes = total - offset
        styles[pl.id]?.let { php ->
            // The style is known: a test request could take a one-connection provider's only connection
            // just as the player asks for it.
            L.i("catchup channel=${ch.name} start=$start minutes=$minutes style=${if (php) "php" else "path"}" + if (offset > 0) " jump=${offset}min" else "")
            return@withContext api.catchUpUrl(ch.streamKey, start, minutes, ext, php)
        }
        var answer = 0
        for (php in listOf(false, true)) {
            val url = api.catchUpUrl(ch.streamKey, start, minutes, ext, php)
            try {
                // A tiny request to see whether the server has it in this style.
                val req = http.request(url, pl.userAgent.ifBlank { null }).newBuilder().header("Range", "bytes=0-1").build()
                val code = http.api.newCall(req).execute().use { it.code }
                if (code in 200..399) {
                    styles[pl.id] = php
                    L.i("catchup channel=${ch.name} start=$start minutes=$minutes style=${if (php) "php" else "path"}")
                    return@withContext url
                }
                L.i("catchup style=${if (php) "php" else "path"} answered HTTP $code")
                if (answer !in REFUSALS) answer = code
            } catch (e: IOException) {
                L.i("catchup style=${if (php) "php" else "path"} failed: ${e.message}")
            }
        }
        throw IOException(problem(answer))
    }

    /** Programs' starts in the provider's clock, as found in its listings: a jump needn't fetch them again. */
    private val starts = ConcurrentHashMap<String, String>()

    /** Which address style each playlist's server takes (true: timeshift.php), once a test request found it. */
    private val styles = ConcurrentHashMap<Long, Boolean>()

    companion object {
        const val DAY = 24 * 60 * 60_000L

        const val REFUSED = "The server refused this stream. Your connection limit may be reached."

        /** How providers answer when a connection isn't allowed (as opposed to not having the program). */
        private val REFUSALS = setOf(401, 403, 429)

        const val NOT_SENDING = "Your provider isn't sending this part of the program. Try again in a moment, or jump to another part."

        /**
         * Why a catch-up program didn't play, from the HTTP status the provider answered with (0: none).
         * [jumped]: it did play, and this was a jump to another part.
         */
        fun problem(httpStatus: Int, jumped: Boolean = false): String =
            if (httpStatus in REFUSALS) REFUSED
            else if (jumped) NOT_SENDING
            else "Your provider didn't have this program. It may be older than the channel's catch-up, or not saved."

        /**
         * Which minute of a program (from [start] to [stop]) to ask the provider for, to jump from
         * [fromMs] to [targetMs], both counted from its start: going forward the next whole minute, going
         * back (or staying) the one it's in. Never past the program's last minute or, when it's still on,
         * the last one the provider has finished saving. Null: there's nothing further on to jump to.
         */
        fun jumpMinute(fromMs: Long, targetMs: Long, start: Long, stop: Long, now: Long = System.currentTimeMillis()): Int? {
            val last = minOf((stop - start - 1) / 60_000, (now - start) / 60_000 - 1).coerceAtLeast(0)
            if (targetMs <= fromMs) return (targetMs.coerceAtLeast(0) / 60_000).coerceAtMost(last).toInt()
            return ((targetMs + 59_999) / 60_000).coerceAtMost(last).takeIf { it * 60_000 > fromMs }?.toInt()
        }

        /** "YYYY-MM-DD:HH-MM" moved on by [minutes] (plain clock arithmetic in the server's own time). */
        fun shift(text: String, minutes: Int): String {
            val f = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val t = f.parse(text) ?: return text
            return f.format(java.util.Date(t.time + minutes * 60_000L))
        }

        /**
         * The programs to offer, newest first: what the provider marks as saved and everything that came
         * on since. Providers save a channel without a break, but many update the marks only every few
         * hours, so the newest programs (and the one on now) aren't marked yet. Those come from the
         * provider's own list where it has them, else from the TV guide. Older ones it doesn't mark
         * really aren't there.
         */
        fun offered(listed: List<XtreamApi.Listing>, guide: List<Program>, oldest: Long, now: Long): List<Program> {
            val past = listed.filter { it.start in oldest..now }
            val newestMarked = past.filter { it.hasArchive }.maxOfOrNull { it.start } ?: 0L
            val own = past.filter { it.hasArchive || it.start > newestMarked }
                // Providers often list a program twice (two guide sources): keep one per start time,
                // the one with the fuller description.
                .sortedWith(compareByDescending<XtreamApi.Listing> { it.start }.thenByDescending { it.description.length })
                .distinctBy { it.start }
                .map { Program(it.title, it.description, it.start, it.stop, it.serverStart) }
            val listedUntil = own.maxOfOrNull { it.stop } ?: oldest
            val since = guide.filter { it.start in oldest..now && it.start >= listedUntil - 60_000 }
                .sortedByDescending { it.start }
                .distinctBy { it.start }
            return since + own
        }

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
