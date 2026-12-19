package com.wisetv.mobile.timeshift

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The rolling timeshift buffer for the live channel being watched: short pieces of the stream
 * (from [TsSegmenter]), kept for the last [networkMinutes] in the network folder, or the last
 * [localMinutes] on this device when the network folder isn't set up or stops answering.
 *
 * The newest pieces are also kept in memory, so live playback never waits on the network; older
 * ones are read back from where they were saved. The player sees it all as a live HLS stream
 * ([playlist]), which it can pause and seek within.
 *
 * When pieces can't be saved (the device is nearly full, say), they're kept in memory, but only up to
 * [maxUnsavedBytes]: past that the oldest part of the buffer goes, so rewinding reaches less far back.
 *
 * Plain JVM code, so it's tested without a device.
 */
class TimeshiftBuffer(
    private val network: Store?,
    private val local: Store,
    private val networkMinutes: Int,
    private val localMinutes: Int,
    private val keepInMemory: Int = 6,
    private val maxBacklog: Int = 12,
    private val maxUnsavedBytes: Long = minOf(64L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 4),
    private val log: (String) -> Unit = {},
) {
    /** Where pieces are saved. */
    interface Store {
        val label: String
        /** False when saving [bytes] more would leave too little free space. */
        fun hasRoom(bytes: Int): Boolean = true
        fun write(name: String, data: ByteArray)
        fun open(name: String): InputStream
        fun delete(name: String)
        fun clear()
    }

    private class Piece(
        val seq: Long,
        val durationSec: Double,
        val discontinuity: Boolean,
        val wallStart: Long,
        @Volatile var bytes: ByteArray?,
        @Volatile var store: Store? = null,
        @Volatile var written: Boolean = false,
        /** No longer in the buffer (it may have been dropped while it was being saved). */
        @Volatile var dropped: Boolean = false,
    )

    private val lock = Object()
    private val pieces = ArrayList<Piece>()
    private var nextSeq = 0L
    private var removedDiscontinuities = 0L
    private val queue = LinkedBlockingQueue<Piece>()
    /** Pieces dropped from the buffer, deleted by the writer thread (never while holding the lock). */
    private val toDelete = ArrayList<Piece>()
    @Volatile private var closed = false
    private var saveProblemLogged = false

    /** Where new pieces go now: the network folder until it fails, then this device. */
    @Volatile var current: Store = network ?: local
        private set

    /** Set when the network folder stopped answering and this device is used instead. */
    @Volatile var fellBack = false
        private set

    private val writer = Thread({ runWriter() }, "timeshift-writer").apply { isDaemon = true; start() }

    private val limitSec: Double get() = 60.0 * (if (current === network) networkMinutes else localMinutes)

    /** Adds a finished piece; it can be played straight away (from memory). */
    fun add(seg: TsSegmenter.Segment) {
        if (closed) return
        val piece: Piece
        synchronized(lock) {
            piece = Piece(nextSeq++, seg.durationSec, seg.discontinuity, System.currentTimeMillis(), seg.data)
            pieces += piece
            trim()
            lock.notifyAll()
        }
        queue.put(piece)
    }

    /** Called with the lock held: drops the oldest pieces beyond the limit, and memory beyond [keepInMemory]. */
    private fun trim() {
        var total = pieces.sumOf { it.durationSec }
        while (pieces.size > 2 && total > limitSec) total -= dropOldest().durationSec
        // Free memory of older pieces once they're safely saved. The ones that aren't (the writer is
        // behind, or saving fails) may only take up so much.
        var unsaved = 0L
        for (i in 0 until pieces.size - keepInMemory) {
            val p = pieces[i]
            if (p.written) p.bytes = null
            unsaved += p.bytes?.size ?: 0
        }
        while (unsaved > maxUnsavedBytes && pieces.size > keepInMemory) unsaved -= dropOldest().freed
    }

    private class Dropped(val durationSec: Double, val freed: Int)

    /** Called with the lock held. */
    private fun dropOldest(): Dropped {
        val old = pieces.removeAt(0)
        val freed = old.bytes?.size ?: 0
        if (old.discontinuity) removedDiscontinuities++
        if (old.written) toDelete += old
        old.dropped = true
        old.bytes = null
        return Dropped(old.durationSec, freed)
    }

    private fun runWriter() {
        while (!closed) {
            val p = queue.poll(500, TimeUnit.MILLISECONDS) ?: continue
            val data = p.bytes ?: continue // already dropped
            val target = current
            try {
                if (target === network) {
                    if (queue.size > maxBacklog) {
                        throw IOException("the network folder isn't keeping up (${queue.size} pieces waiting)")
                    }
                    save(p, data, target)
                } else {
                    saveLocally(p, data)
                }
            } catch (e: Exception) {
                if (target === network) {
                    log("timeshift: network folder failed (${e.message}); using ${local.label} (${localMinutes} min)")
                    current = local
                    fellBack = true
                    // This piece (and the waiting ones) go to this device instead.
                    try {
                        saveLocally(p, data)
                    } catch (e2: Exception) {
                        logSaveProblem(e2)
                    }
                } else {
                    logSaveProblem(e)
                }
            }
            synchronized(lock) {
                // Dropped while it was being saved: its file has to go too.
                if (p.dropped && p.written && p !in toDelete) toDelete += p
                trim()
            }
            deleteDropped()
        }
    }

    private fun save(p: Piece, data: ByteArray, store: Store) {
        store.write(name(p.seq), data)
        p.store = store
        p.written = true
        saveProblemLogged = false
    }

    /** Saves on this device. When it's nearly full, the oldest part of the buffer makes room for the new piece. */
    private fun saveLocally(p: Piece, data: ByteArray) {
        while (!local.hasRoom(data.size)) {
            val madeRoom = synchronized(lock) {
                val older = pieces.subList(0, (pieces.size - keepInMemory).coerceAtLeast(0))
                older.any { it.written && it.store === local }.also { if (it) dropOldest() }
            }
            if (!madeRoom) throw IOException("not enough free space")
            deleteDropped()
        }
        save(p, data, local)
    }

    /** Once per spell of trouble, not for every piece. */
    private fun logSaveProblem(e: Exception) {
        if (!saveProblemLogged) log("timeshift: saving to ${local.label} failed (${e.message}); keeping only the last part, in memory")
        saveProblemLogged = true
    }

    /** Deletes the files of dropped pieces (on the writer thread, without the lock). */
    private fun deleteDropped() {
        val gone = synchronized(lock) { toDelete.toList().also { toDelete.clear() } }
        for (d in gone) runCatching { d.store?.delete(name(d.seq)) }
    }

    /** True once there's something to play. */
    fun hasPieces(min: Int = 1): Boolean = synchronized(lock) { pieces.size >= min }

    /** Waits up to [timeoutMs] for at least [min] pieces. */
    fun awaitPieces(min: Int, timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        synchronized(lock) {
            while (pieces.size < min && !closed) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) return false
                lock.wait(left)
            }
            return pieces.size >= min
        }
    }

    /** Seconds of video kept (what can be rewound into). */
    val keptSec: Double get() = synchronized(lock) { pieces.sumOf { it.durationSec } }

    /** The live HLS playlist of everything kept. */
    fun playlist(): String = synchronized(lock) {
        val target = kotlin.math.ceil(pieces.maxOfOrNull { it.durationSec } ?: 2.0).toInt().coerceAtLeast(1)
        val sb = StringBuilder(64 + pieces.size * 40)
        sb.append("#EXTM3U\n#EXT-X-VERSION:3\n")
        sb.append("#EXT-X-TARGETDURATION:").append(target).append('\n')
        sb.append("#EXT-X-MEDIA-SEQUENCE:").append(pieces.firstOrNull()?.seq ?: nextSeq).append('\n')
        sb.append("#EXT-X-DISCONTINUITY-SEQUENCE:").append(removedDiscontinuities).append('\n')
        for (p in pieces) {
            if (p.discontinuity) sb.append("#EXT-X-DISCONTINUITY\n")
            sb.append("#EXTINF:").append(String.format(java.util.Locale.US, "%.3f", p.durationSec)).append(",\n")
            sb.append(p.seq).append(".ts\n")
        }
        sb.toString()
    }

    /** Opens piece [seq]: from memory if it's recent, else from where it was saved. Null if it's gone. */
    fun open(seq: Long): InputStream? {
        val p = synchronized(lock) { pieces.firstOrNull { it.seq == seq } } ?: return null
        p.bytes?.let { return ByteArrayInputStream(it) }
        val s = p.store ?: return null
        return try {
            s.open(name(seq))
        } catch (e: IOException) {
            log("timeshift: reading piece $seq from ${s.label} failed: ${e.message}")
            null
        }
    }

    /**
     * Stops, and deletes everything kept. Returns at once (it's called on the screen's thread at every
     * channel change): waiting for the piece being saved, and deleting, happen in the background.
     */
    fun close() {
        closed = true
        synchronized(lock) {
            lock.notifyAll()
            // Nothing is played from here any more: give the memory back before the next channel needs it.
            pieces.forEach { it.bytes = null }
        }
        Thread({
            writer.join(CLOSE_WAIT_MS)
            listOfNotNull(network, local).forEach { runCatching { it.clear() } }
        }, "timeshift-cleanup").apply { isDaemon = true; start() }
    }

    companion object {
        fun name(seq: Long) = "$seq.wtseg"

        /** Longer than the network folder takes to give up on a write. */
        private const val CLOSE_WAIT_MS = 90_000L

        /** Free space timeshift leaves on this device: more than recordings do, so it gives way to them. */
        const val MIN_FREE_BYTES = 500L * 1024 * 1024
    }

    /** Pieces in a folder on this device. */
    class LocalStore(private val dir: File, override val label: String, private val minFree: Long = MIN_FREE_BYTES) : Store {
        init { dir.mkdirs() }
        override fun hasRoom(bytes: Int) = dir.usableSpace - bytes >= minFree
        override fun write(name: String, data: ByteArray) = File(dir, name).writeBytes(data)
        override fun open(name: String): InputStream = File(dir, name).inputStream()
        override fun delete(name: String) { File(dir, name).delete() }
        override fun clear() { dir.deleteRecursively() }
    }
}
