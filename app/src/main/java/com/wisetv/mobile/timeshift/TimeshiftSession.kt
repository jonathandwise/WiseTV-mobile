package com.wisetv.mobile.timeshift

import com.wisetv.mobile.AppGraph
import com.wisetv.mobile.L
import android.os.SystemClock
import okhttp3.Call
import java.io.File

/**
 * Timeshift for the live channel being watched: reads the stream, cuts it into pieces and keeps the
 * last [Settings.timeshiftMinutes] on the phone. The player plays it from [url] as live HLS, so it
 * can pause, rewind and catch up. (The Fire TV app keeps its buffer in the network folder.)
 *
 * Only MPEG-TS streams (and HLS made of TS pieces) can be timeshifted; for anything else
 * [unsupported] is set and the player plays the channel directly instead.
 */
class TimeshiftSession(private val g: AppGraph, private val source: String, private val ua: String?, val label: String) {
    val id = nextId++
    /** Unique across app starts, so leftovers from an earlier run are never mixed in. */
    private val dirName = "${System.currentTimeMillis()}-$id".also { active += it }
    val buffer = TimeshiftBuffer(
        network = null,
        local = TimeshiftBuffer.LocalStore(File(rootDir(g), dirName), "the phone"),
        networkMinutes = g.settings.timeshiftMinutes.coerceAtLeast(1),
        localMinutes = g.settings.timeshiftMinutes.coerceAtLeast(1),
        log = { L.i(it) },
    )
    private val segmenter = TsSegmenter { buffer.add(it) }
    @Volatile private var stopped = false
    @Volatile private var call: Call? = null
    @Volatile var unsupported = false
        private set
    @Volatile var lastError: String? = null
        private set

    /** Reading the stream failed repeatedly before any video arrived: play the channel directly instead. */
    @Volatile var failedAtStart = false
        private set

    /** When the stream's first data arrived (0: not yet). */
    @Volatile private var firstDataAt = 0L

    /**
     * The stream has been coming in for a while but nothing playable could be cut from it (an unusual
     * layout, say): play the channel directly instead of waiting on a buffer that stays empty.
     */
    val stuck: Boolean
        get() = firstDataAt > 0 && !buffer.hasPieces() && SystemClock.elapsedRealtime() - firstDataAt > STUCK_MS

    private val capture = StreamCapture(
        g.http,
        done = { stopped || unsupported },
        onCall = { c -> call = c; if (stopped) c.cancel() },
        write = { ext, buf, len, _ ->
            if (ext != ".ts") {
                if (!unsupported) L.i("timeshift: this stream isn't MPEG-TS ($ext); playing it directly")
                unsupported = true
            } else {
                if (firstDataAt == 0L) firstDataAt = SystemClock.elapsedRealtime()
                segmenter.feed(buf, 0, len)
            }
        },
        onFinished = {
            // A clip (a "channel offline" notice, say), not a live stream: the player can play that itself.
            if (!unsupported && !stopped) L.i("timeshift: this stream isn't live; playing it directly")
            unsupported = true
        },
    )

    /** The local live HLS address the player reads. */
    val url: String = g.timeshiftServer.add(id, buffer)

    private val thread = Thread({ run() }, "timeshift-$id").apply { isDaemon = true; start() }

    init {
        L.i("timeshift start id=$id channel=$label store=${buffer.current.label} minutes=${g.settings.timeshiftMinutes}")
    }

    private fun run() {
        var failures = 0
        var first = true
        while (!stopped && !unsupported) {
            if (!first) segmenter.discontinuity()
            first = false
            val before = buffer.keptSec
            try {
                capture.captureOnce(source, ua)
            } catch (e: Exception) {
                if (!stopped) lastError = e.message ?: e.javaClass.simpleName
            }
            if (stopped || unsupported) break
            failures = if (buffer.keptSec - before > 4) 0 else failures + 1
            val refused = lastError?.startsWith("the stream returned HTTP") == true
            if (!buffer.hasPieces() && (failures >= 3 || (refused && failures >= 2))) {
                // Providers often refuse a new stream for a moment after a channel change, hence a
                // second try; past that, the player handles it directly (its retries, and the check
                // for another app using the connection, explain a refusal).
                L.i("timeshift: no video after $failures tries ($lastError); playing directly")
                failedAtStart = true
                break
            }
            L.i("timeshift reconnect id=$id failures=$failures error=$lastError")
            capture.pause(if (!buffer.hasPieces()) 800L else minOf(15_000L, 1_000L * (failures + 1)))
        }
    }

    /** Seconds of video kept (how far back it can rewind). */
    val keptSec: Double get() = buffer.keptSec

    fun stop() {
        if (stopped) return
        stopped = true
        call?.cancel()
        g.timeshiftServer.remove(id)
        buffer.close()
        active -= dirName
        L.i("timeshift stop id=$id")
    }

    companion object {
        /** Longer than the segmenter looks for a keyframe, shorter than the player waits for the first piece. */
        private const val STUCK_MS = 9_000L
        private var nextId = 1L
        private val active: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

        fun rootDir(g: AppGraph) = File(g.context.getExternalFilesDir(null) ?: g.context.filesDir, "timeshift")

        /** Removes buffers left behind (the app was closed mid-show). Runs in the background at startup. */
        fun cleanUp(g: AppGraph) {
            Thread({
                rootDir(g).listFiles()?.filter { it.name !in active }?.forEach { it.deleteRecursively() }
            }, "timeshift-cleanup").apply { isDaemon = true; start() }
        }
    }
}
