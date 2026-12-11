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
 * Plain JVM code, so it's tested without a device.
 */
class TimeshiftBuffer(
    private val network: Store?,
    private val local: Store,
    private val networkMinutes: Int,
    private val localMinutes: Int,
    private val keepInMemory: Int = 6,
    private val maxBacklog: Int = 12,
    private val log: (String) -> Unit = {},
) {
    /** Where pieces are saved. */
    interface Store {
        val label: String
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
    )

    private val lock = Object()
    private val pieces = ArrayList<Piece>()
    private var nextSeq = 0L
    private var removedDiscontinuities = 0L
    private val queue = LinkedBlockingQueue<Piece>()
    /** Pieces dropped from the buffer, deleted by the writer thread (never while holding the lock). */
    private val toDelete = ArrayList<Piece>()
    @Volatile private var closed = false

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
        while (pieces.size > 2 && total > limitSec) {
            val old = pieces.removeAt(0)
            total -= old.durationSec
            if (old.discontinuity) removedDiscontinuities++
            if (old.written) toDelete += old
            old.bytes = null
        }
        // Free memory of older pieces once they're safely saved.
        val keepFrom = pieces.size - keepInMemory
        for (i in 0 until keepFrom.coerceAtLeast(0)) {
            val p = pieces[i]
            if (p.written) p.bytes = null
        }
    }

    private fun runWriter() {
        while (!closed) {
            val p = queue.poll(500, TimeUnit.MILLISECONDS) ?: continue
            val data = p.bytes ?: continue // already dropped
            val target = current
            try {
                if (target === network && queue.size > maxBacklog) {
                    throw IOException("the network folder isn't keeping up (${queue.size} pieces waiting)")
                }
                target.write(name(p.seq), data)
                p.store = target
                p.written = true
            } catch (e: Exception) {
                if (target === network) {
                    log("timeshift: network folder failed (${e.message}); using ${local.label} (${localMinutes} min)")
                    current = local
                    fellBack = true
                    // This piece (and the waiting ones) go to this device instead.
                    try {
                        local.write(name(p.seq), data)
                        p.store = local
                        p.written = true
                    } catch (e2: Exception) {
                        log("timeshift: ${local.label} failed too: ${e2.message}")
                    }
                } else {
                    log("timeshift: saving to ${target.label} failed: ${e.message}")
                }
            }
            val dropped = synchronized(lock) {
                trim()
                toDelete.toList().also { toDelete.clear() }
            }
            for (d in dropped) runCatching { d.store?.delete(name(d.seq)) }
        }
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

    fun close() {
        closed = true
        synchronized(lock) { lock.notifyAll() }
        writer.join(2_000)
        val stores = listOfNotNull(network, local)
        Thread({ stores.forEach { runCatching { it.clear() } } }, "timeshift-cleanup").apply { isDaemon = true; start() }
    }

    companion object {
        fun name(seq: Long) = "$seq.wtseg"
    }

    /** Pieces in a folder on this device. */
    class LocalStore(private val dir: File, override val label: String) : Store {
        init { dir.mkdirs() }
        override fun write(name: String, data: ByteArray) = File(dir, name).writeBytes(data)
        override fun open(name: String): InputStream = File(dir, name).inputStream()
        override fun delete(name: String) { File(dir, name).delete() }
        override fun clear() { dir.deleteRecursively() }
    }
}
