package graycolonycraft.worlddata

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream

/** What a world had of ours when it was saved with this [mark]. [time] is the age of the world in ticks at the last save in which it was still so. */
internal class Copy(val mark: Long, val time: Long, val entries: ByteArray)

/**
 * The copies in the [folder] of one world. They lie in there so that whoever puts back an older world puts back its copies too. Any thread may use
 * them, one at a time.
 */
internal class CopyFiles(folder: Path) {
    private val own = folder.resolve("data/$NAMESPACE")
    private val newest = own.resolve("world_data.copy")
    private val before = own.resolve("world_data.before")
    private val beside = own.resolve("world_data.new")

    /** Where the server keeps what plugins have in the data of the world. It writes its files in place, so a crash can leave half of one. */
    private val original = folder.resolve("data/paper/persistent_data_container.dat")

    /** Where it keeps the age of the world, written in the same save. */
    private val age = folder.resolve("data/paper/level_overrides.dat")

    /** The whole ones, the newest first. */
    fun read(): List<Copy> = listOf(newest, before).mapNotNull(::read)

    private fun read(file: Path): Copy? = try {
        decode(Files.readAllBytes(file))
    } catch (_: IOException) {
        null
    }

    /** Whether there is a file that should be a copy. */
    fun hasAny(): Boolean = Files.exists(newest) || Files.exists(before)

    /** However this breaks off, one whole copy stays. With [alone] the newest is replaced in one step, and then the one before goes: it does not fit any more. */
    fun write(copy: Copy, alone: Boolean = false) {
        Files.createDirectories(own)
        FileChannel.open(beside, CREATE, WRITE, TRUNCATE_EXISTING).use {
            val bytes = ByteBuffer.wrap(encode(copy))
            while (bytes.hasRemaining()) it.write(bytes)
            it.force(true)
        }
        // A broken one must not take the place of a whole one.
        if (!alone && read(newest) != null) Files.move(newest, before, ATOMIC_MOVE, REPLACE_EXISTING)
        Files.move(beside, newest, ATOMIC_MOVE, REPLACE_EXISTING)
        if (alone) Files.deleteIfExists(before)
    }

    /** They are not looked at any more, but somebody can still find them: in the folder that this gives. */
    fun setAside(): Path {
        val now = System.currentTimeMillis()
        for (file in listOf(newest, before)) if (Files.exists(file)) Files.move(file, file.resolveSibling("${file.fileName}.unused-$now"), ATOMIC_MOVE)
        return own
    }

    /** The server's own file is there, and broken. */
    fun isOriginalBroken(): Boolean = isBroken(original)

    fun isAgeBroken(): Boolean = isBroken(age)

    private fun isBroken(file: Path) = Files.exists(file) && unpack(file) == null

    /** The [SAVE_MARK] in the server's own file. Null: it has none, or is not whole, as while it is being written. */
    fun markOnDisk(): Long? {
        val bytes = unpack(original) ?: return null
        val at = (0..bytes.size - MARK_BEGINS.size - Long.SIZE_BYTES).find { start -> MARK_BEGINS.indices.all { bytes[start + it] == MARK_BEGINS[it] } }
        return at?.let { ByteBuffer.wrap(bytes, it + MARK_BEGINS.size, Long.SIZE_BYTES).getLong() }
    }

    /** All of it, checked with the sum at its end. It is open for a moment only, and others can write it meanwhile, on Windows too. */
    private fun unpack(file: Path): ByteArray? = try {
        val packed = Files.readAllBytes(file)
        GZIPInputStream(packed.inputStream()).use { it.readAllBytes() }
    } catch (_: IOException) {
        null
    }

    companion object {
        private const val VERSION = 0x47434301
        private const val HEAD = Int.SIZE_BYTES + 2 * Long.SIZE_BYTES

        /** How the game writes a long with this name: its type, the length of the name, the name. The number follows. */
        private val MARK_BEGINS = ByteArrayOutputStream().also { DataOutputStream(it).run { writeByte(4); writeUTF(SAVE_MARK.toString()) } }.toByteArray()

        private fun sumOf(bytes: ByteArray, size: Int) = CRC32().apply { update(bytes, 0, size) }.value

        fun encode(copy: Copy): ByteArray = ByteBuffer.allocate(HEAD + copy.entries.size + Long.SIZE_BYTES).run {
            putInt(VERSION).putLong(copy.mark).putLong(copy.time).put(copy.entries)
            putLong(sumOf(array(), position())).array()
        }

        /** Null: it is not whole. */
        fun decode(bytes: ByteArray): Copy? {
            val end = bytes.size - Long.SIZE_BYTES
            if (end < HEAD) return null
            val from = ByteBuffer.wrap(bytes)
            if (from.getLong(end) != sumOf(bytes, end) || from.getInt() != VERSION) return null
            return Copy(from.getLong(), from.getLong(), bytes.copyOfRange(HEAD, end))
        }
    }
}
