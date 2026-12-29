package com.lifelog.camera.ble

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Properties

/** Durable handoff journal. A marker only exists for a verified complete recording. */
internal class SyncHandoff(private val dir: File, private val canDecodeFrame: ((ByteArray) -> Boolean)? = null) {
    data class Entry(val id: Long, val size: Long, val capturedAt: Long, val estimated: Boolean, val durationMs: Int)

    fun finalFile(id: Long): File = File(dir, "clip_%06d.mjpg".format(java.util.Locale.ROOT, id))
    fun partialFile(id: Long): File = File(dir, finalFile(id).name + ".part")
    private fun marker(id: Long): File = File(dir, finalFile(id).name + ".ready")

    fun pending(): List<Entry> = dir.listFiles().orEmpty().filter { it.name.endsWith(".mjpg.ready") }
        .mapNotNull { read(it) }

    fun readEntry(id: Long): Entry? = read(marker(id))

    private fun read(file: File): Entry? = try {
        val props = Properties().apply { file.inputStream().use { load(it) } }
        val entry = Entry(props.getProperty("id").toLong(), props.getProperty("size").toLong(),
            props.getProperty("capturedAt").toLong(), props.getProperty("estimated").toBooleanStrict(),
            props.getProperty("durationMs").toInt())
        entry.takeIf { marker(it.id).name == file.name && it.id > 0 && it.size > 0 }
    } catch (_: Exception) { null }

    /** Sync data to disk before publishing the recovery marker, then rename only verified data. */
    fun prepare(entry: Entry, source: File): Boolean {
        if (!validMjpeg(source, entry.size, canDecodeFrame)) return false
        // fd.sync precedes journal publication, so recovery never trusts a buffered payload.
        RandomAccessFile(source, "rw").use { it.fd.sync() }
        val target = marker(entry.id)
        val temp = File(dir, target.name + ".tmp")
        val props = Properties().apply {
            setProperty("id", entry.id.toString()); setProperty("size", entry.size.toString())
            setProperty("capturedAt", entry.capturedAt.toString()); setProperty("estimated", entry.estimated.toString())
            setProperty("durationMs", entry.durationMs.toString())
        }
        FileOutputStream(temp).use { props.store(it, null); it.fd.sync() }
        if (!temp.renameTo(target)) return false
        return finalize(entry)
    }

    fun finalize(entry: Entry): Boolean {
        val final = finalFile(entry.id)
        if (validMjpeg(final, entry.size, canDecodeFrame)) return true
        val partial = partialFile(entry.id)
        if (!validMjpeg(partial, entry.size, canDecodeFrame)) return false
        // Do not overwrite an older unverified/orphan recording; preserve it for manual recovery.
        if (final.exists() && !final.renameTo(File(dir, final.name + ".legacy-${System.nanoTime()}"))) return false
        return partial.renameTo(final) && validMjpeg(final, entry.size, canDecodeFrame)
    }

    fun completed(id: Long) { marker(id).delete() }

    companion object {
        /** Firmware format is a sequence of [4-byte LE JPEG length][JPEG], with no trailing bytes. */
        fun validMjpeg(file: File, expectedBytes: Long, canDecodeFrame: ((ByteArray) -> Boolean)? = null): Boolean {
            return try {
            if (expectedBytes < 8 || !file.isFile || file.length() != expectedBytes) false
            else RandomAccessFile(file, "r").use { input ->
                var frames = 0
                while (input.filePointer < expectedBytes) {
                    if (expectedBytes - input.filePointer < 4) return false
                    val size = Integer.reverseBytes(input.readInt()).toLong() and 0xffffffffL
                    val start = input.filePointer
                    if (size < 5 || size > 2_000_000 || size > expectedBytes - start) return false
                    if (input.readUnsignedByte() != 0xff || input.readUnsignedByte() != 0xd8) return false
                    input.seek(start + size - 2)
                    if (input.readUnsignedByte() != 0xff || input.readUnsignedByte() != 0xd9) return false
                    if (canDecodeFrame != null) {
                        val jpeg = ByteArray(size.toInt())
                        input.seek(start); input.readFully(jpeg)
                        if (!canDecodeFrame(jpeg)) return false
                    }
                    frames++
                }
                frames > 0
            }
            } catch (_: Exception) { false }
        }
    }
}

/** Firmware deletes through a numeric prefix, so a later success cannot acknowledge a gap. */
internal class ContiguousAck(start: Long) {
    private val committed = mutableSetOf<Long>()
    var frontier: Long = start
        private set
    fun commit(id: Long): Boolean {
        if (id <= frontier) return false
        committed.add(id)
        val before = frontier
        while (committed.remove(frontier + 1)) frontier++
        return before != frontier
    }
}
