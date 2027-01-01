package graycolonycraft.worlddata

import org.bukkit.NamespacedKey
import org.bukkit.persistence.PersistentDataContainer
import org.bukkit.persistence.PersistentDataType
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

internal const val NAMESPACE = "graycolonycraft"

/** Goes up with every save in which something else of ours has changed, and no two such saves ever have the same one. */
internal val SAVE_MARK = NamespacedKey(NAMESPACE, "save_mark")

/**
 * All that the plugin has in the data of a world, apart from the [SAVE_MARK], as bytes: the same entries always give the same bytes. It goes by the
 * namespace, so nobody who adds a key has to tell it here. A key of a new kind makes [of] throw.
 */
internal object Entries {
    private class Kind<T : Any>(val type: PersistentDataType<T, T>, val write: DataOutputStream.(T) -> Unit, val read: DataInputStream.() -> T) {
        fun isOf(data: PersistentDataContainer, key: NamespacedKey) = data.has(key, type)

        fun writeFrom(data: PersistentDataContainer, key: NamespacedKey, out: DataOutputStream) = write(out, data.get(key, type)!!)

        fun readInto(data: PersistentDataContainer, key: NamespacedKey, from: DataInputStream) = data.set(key, type, read(from))
    }

    /** Their places in this list are in the files: add new ones at the end. */
    private val kinds = listOf(
        Kind(PersistentDataType.STRING, { putBytes(it.toByteArray()) }, { String(takeBytes()) }),
        Kind(PersistentDataType.BYTE, { writeByte(it.toInt()) }, { readByte() }),
        Kind(PersistentDataType.INTEGER, { writeInt(it) }, { readInt() }),
        Kind(PersistentDataType.LONG, { writeLong(it) }, { readLong() }),
        Kind(PersistentDataType.BYTE_ARRAY, { putBytes(it) }, { takeBytes() }),
        Kind(PersistentDataType.INTEGER_ARRAY, { all -> writeInt(all.size); all.forEach { writeInt(it) } }, { IntArray(readInt()) { readInt() } }),
        Kind(PersistentDataType.LONG_ARRAY, { all -> writeInt(all.size); all.forEach { writeLong(it) } }, { LongArray(readInt()) { readLong() } }),
    )

    /** Not one entry. */
    val NONE: ByteArray = ByteArray(Int.SIZE_BYTES)

    private fun DataOutputStream.putBytes(bytes: ByteArray) {
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.takeBytes(): ByteArray = ByteArray(readInt()).also(::readFully)

    fun keysIn(data: PersistentDataContainer): List<NamespacedKey> = data.keys.filter { it.namespace == NAMESPACE }

    fun of(data: PersistentDataContainer): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        val keys = keysIn(data).filter { it != SAVE_MARK }.sortedBy { it.key }
        out.writeInt(keys.size)
        for (key in keys) {
            val kind = kinds.indexOfFirst { it.isOf(data, key) }
            check(kind >= 0) { "$key is of a kind that is not known here" }
            out.putBytes(key.key.toByteArray())
            out.writeByte(kind)
            kinds[kind].writeFrom(data, key, out)
        }
        return bytes.toByteArray()
    }

    /** Puts the [entries] into [data] and says which keys they have. */
    fun putInto(data: PersistentDataContainer, entries: ByteArray): List<String> {
        val from = DataInputStream(entries.inputStream())
        return List(from.readInt()) {
            String(from.takeBytes()).also { key -> kinds[from.readByte().toInt()].readInto(data, NamespacedKey(NAMESPACE, key), from) }
        }
    }
}
