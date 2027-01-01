package graycolonycraft.worlddata

import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.event.HandlerList
import org.bukkit.event.world.WorldInitEvent
import org.bukkit.event.world.WorldSaveEvent
import org.bukkit.persistence.PersistentDataContainer
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes

private const val AUTOSAVE = 6000
private val TOOL = NamespacedKey(NAMESPACE, "tool_7a450a0a-013e-4116-81a1-5933a27d28c2")
private val DIARY = NamespacedKey(NAMESPACE, "diary_7a450a0a-013e-4116-81a1-5933a27d28c2")

/** A world whose files are written as the server writes them: in place, and later than it says so. */
private class DiskWorld(server: ServerMock, val folder: Path) : WorldMock(Material.GRASS_BLOCK, 4) {
    private val data: Path = folder.resolve("data/paper/persistent_data_container.dat")
    private val age: Path = folder.resolve("data/paper/level_overrides.dat")
    var ticks = 0L

    init {
        name = folder.name
        server.addWorld(this)
        unpack(data)?.let { bytes ->
            // Our mark first, and then all else.
            val mark = ByteBuffer.wrap(bytes, 0, Long.SIZE_BYTES).getLong()
            if (mark != 0L) persistentDataContainer.set(SAVE_MARK, PersistentDataType.LONG, ByteBuffer.wrap(bytes, bytes.size - Long.SIZE_BYTES, Long.SIZE_BYTES).getLong())
            Entries.putInto(persistentDataContainer, bytes.copyOfRange(Long.SIZE_BYTES, bytes.size))
        }
        unpack(age)?.let { ticks = ByteBuffer.wrap(it).getLong() }
    }

    override fun getGameTime() = ticks
    override fun save() = save(false)

    /** What the server does for a save, once it has told of it. */
    override fun save(flush: Boolean) {
        WorldSaveEvent(this).callEvent()
        write()
    }

    fun write() {
        val mark = persistentDataContainer.get(SAVE_MARK, PersistentDataType.LONG)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).run {
            writeLong(mark ?: 0)
            write(Entries.of(persistentDataContainer))
            if (mark != null) {
                writeByte(4)
                writeUTF(SAVE_MARK.toString())
                writeLong(mark)
            }
        }
        pack(data, bytes.toByteArray())
        pack(age, ByteBuffer.allocate(8).putLong(ticks).array())
    }

    fun breakData() = halve(data)
    fun breakAge() = halve(age)
    fun removeData() = Files.delete(data)

    private fun halve(file: Path) = file.readBytes().let { file.writeBytes(it.copyOf(it.size / 2)) }

    private fun pack(file: Path, bytes: ByteArray) {
        Files.createDirectories(file.parent)
        GZIPOutputStream(Files.newOutputStream(file)).use { it.write(bytes) }
    }

    private fun unpack(file: Path): ByteArray? = try {
        GZIPInputStream(Files.newInputStream(file)).use { it.readAllBytes() }
    } catch (_: java.io.IOException) {
        null
    }
}

class WorldCopiesTest {
    @TempDir
    lateinit var disk: Path
    private lateinit var server: ServerMock
    private lateinit var plugin: Plugin
    private lateinit var copies: WorldCopies
    private val log = mutableListOf<String>()

    @BeforeEach
    fun begin() = startServer()

    @AfterEach
    fun end() = crash()

    private fun startServer() {
        server = MockBukkit.mock()
        plugin = MockBukkit.createMockPlugin()
        log.clear()
        plugin.logger.addHandler(object : Handler() {
            override fun publish(record: LogRecord) {
                log += "${record.level} ${record.message}"
            }

            override fun flush() = Unit
            override fun close() = Unit
        })
        copies = WorldCopies(plugin, { AUTOSAVE }) { (it as DiskWorld).folder }
        server.pluginManager.registerEvents(copies, plugin)
    }

    /** Nothing is written after this. */
    private fun crash() {
        copies.close()
        MockBukkit.unmock()
    }

    private fun load(name: String = "world") = DiskWorld(server, disk.resolve(name)).also { server.pluginManager.callEvent(WorldInitEvent(it)) }

    private fun restart(name: String = "world"): DiskWorld {
        crash()
        startServer()
        return load(name)
    }

    private val DiskWorld.own: Path get() = folder.resolve("data/$NAMESPACE")
    private val DiskWorld.newest: Path get() = own.resolve("world_data.copy")
    private val DiskWorld.mark get() = persistentDataContainer.get(SAVE_MARK, PersistentDataType.LONG)
    private var PersistentDataContainer.diary: String?
        get() = get(DIARY, PersistentDataType.STRING)
        set(value) = set(DIARY, PersistentDataType.STRING, value!!)
    private val DiskWorld.setAside get() = own.listDirectoryEntries("*.unused-*")

    private fun DiskWorld.copyOnDisk(): Copy? = CopyFiles(folder).read().firstOrNull()

    /** Saves it as the server does, and waits until the copy is there. */
    private fun DiskWorld.saveAll(at: Long, diary: String? = null) {
        ticks = at
        diary?.let { persistentDataContainer.diary = it }
        save()
        until { copyOnDisk()?.let { it.mark == mark && it.time == at } == true }
    }

    private fun until(isSo: () -> Boolean) {
        repeat(1000) {
            if (isSo()) return
            Thread.sleep(10)
        }
        error("it never came: $log")
    }

    private fun DiskWorld.assertNothingPutBack() {
        assertNull(persistentDataContainer.diary)
        assertFalse(persistentDataContainer.has(PUT_BACK))
        assertTrue(persistentDataContainer.has(NOT_PUT_BACK))
        assertTrue(log.any { it.startsWith("SEVERE Nothing was put back") }, "$log")
    }

    @Test
    fun `what a broken file had comes back as it was at the save before`() {
        val tool = byteArrayOf(1, 2, 3)
        load().apply {
            persistentDataContainer.set(TOOL, PersistentDataType.BYTE_ARRAY, tool)
            saveAll(1000, "one")
            saveAll(7000, "two")
            // The next save: told of, begun, and broken off.
            persistentDataContainer.diary = "three"
            ticks = 13000
            save()
            breakData()
        }
        val world = restart()
        assertEquals("two", world.persistentDataContainer.diary)
        assertArrayEquals(tool, world.persistentDataContainer.get(TOOL, PersistentDataType.BYTE_ARRAY))
        assertTrue(log.single { it.startsWith("WARNING") }.endsWith("1 diary, 1 tool"), "$log")
    }

    @Test
    fun `the copy follows the server's file and never goes before it`() {
        val world = load()
        world.saveAll(1000, "one")
        world.persistentDataContainer.diary = "two"
        // The server says that it saves, and has not written yet.
        WorldSaveEvent(world).callEvent()
        world.breakData()
        Thread.sleep(400)
        assertNotEquals(world.mark, world.copyOnDisk()!!.mark)
        world.write()
        until { world.copyOnDisk()!!.mark == world.mark }
    }

    @Test
    fun `after it was put back the world is saved at once, and a crash in that save leads to the same again`() {
        load().apply {
            saveAll(1000, "one")
            ticks = 1500
            save()
            breakData()
        }
        repeat(3) {
            val world = restart()
            assertEquals("one", world.persistentDataContainer.diary)
            val before = world.newest.readBytes()
            var saves = 0
            server.pluginManager.registerEvents(object : org.bukkit.event.Listener {
                @org.bukkit.event.EventHandler
                fun on(event: WorldSaveEvent) {
                    saves++
                }
            }, plugin)
            server.scheduler.performOneTick()
            assertEquals(1, saves)
            // Before the writer can have looked, or the save was whole for a moment.
            crash()
            world.newest.writeBytes(before)
            world.breakData()
            startServer()
            val again = load()
            assertEquals("one", again.persistentDataContainer.diary)
        }
    }

    @Test
    fun `it comes back also when the age of the world is broken too, twice in a row`() {
        load().apply {
            saveAll(500, "none")
            saveAll(1000, "one")
            breakData()
            breakAge()
        }
        restart().apply {
            assertEquals(0, ticks)
            // Only one that fits to the new age, or a crash now would leave none.
            assertEquals(listOf(0L), CopyFiles(folder).read().map { it.time })
            assertEquals("one", persistentDataContainer.diary)
            // The save at once writes the new age, and breaks off in the data.
            ticks = 1
            write()
            breakData()
        }
        assertEquals("one", restart().persistentDataContainer.diary)
    }

    @Test
    fun `a file that can be read counts, whatever the copy says`() {
        load().apply {
            saveAll(1000, "one")
            // A stop of the server: the last save comes after the plugin, which does not hear of it.
            copies.close()
            persistentDataContainer.diary = "two"
            ticks = 2000
            write()
        }
        val world = restart()
        assertEquals("two", world.persistentDataContainer.diary)
        assertFalse(world.persistentDataContainer.has(PUT_BACK))
        // And from now on the copy says the same.
        assertEquals(world.mark, world.copyOnDisk()!!.mark)
        assertEquals(2000, world.copyOnDisk()!!.time)
        world.breakData()
        assertEquals("two", restart().persistentDataContainer.diary)
    }

    @Test
    fun `after a reload of the plugins what is not saved yet is in no copy`() {
        val world = load()
        world.saveAll(1000, "one")
        copies.close()
        HandlerList.unregisterAll(plugin)
        world.persistentDataContainer.diary = "two"
        System.setProperty(HAS_RUN, "true")
        copies = WorldCopies(plugin, { AUTOSAVE }) { (it as DiskWorld).folder }.also { it.start() }
        server.pluginManager.registerEvents(copies, plugin)
        assertEquals(listOf(1000L), CopyFiles(world.folder).read().map { it.time })
        world.ticks = 1200
        WorldSaveEvent(world).callEvent()
        world.breakData()
        assertEquals("one", restart().persistentDataContainer.diary)
        // And with the next save that is whole it goes on as before.
        load("other").saveAll(1000, "three")
    }

    @Test
    fun `when the last save of a stop breaks off the copy before it serves`() {
        load().apply {
            saveAll(1000, "one")
            copies.close()
            persistentDataContainer.diary = "two"
            ticks = 2000
            save()
            breakData()
        }
        assertEquals("one", restart().persistentDataContainer.diary)
    }

    @Test
    fun `a new world has no copy, and a world without anything of ours gets none`() {
        val world = load()
        world.ticks = 100
        world.save()
        Thread.sleep(200)
        assertTrue(world.persistentDataContainer.isEmpty)
        assertFalse(world.own.exists())
        assertTrue(log.isEmpty(), "$log")
    }

    @Test
    fun `copies left in the folder of a new world are not used`() {
        load().apply {
            saveAll(1000, "one")
            removeData()
            Files.delete(folder.resolve("data/paper/level_overrides.dat"))
        }
        restart().apply {
            assertNothingPutBack()
            assertEquals(1, setAside.size)
        }
    }

    @Test
    fun `a whole file without anything of ours may be another world, and nothing is put back`() {
        load().saveAll(1000, "one")
        crash()
        startServer()
        // Somebody has started the server without the plugin, or put back a world from before the colony.
        DiskWorld(server, disk.resolve("world")).apply {
            persistentDataContainer.keys.toList().forEach(persistentDataContainer::remove)
            write()
        }
        restart().apply {
            assertNothingPutBack()
            assertEquals(1, setAside.size)
        }
    }

    @Test
    fun `an older world put back over the folder keeps its own data, and the later copies go aside`() {
        val folder = disk.resolve("world/data/paper")
        val backup = disk.resolve("backup")
        load().apply {
            saveAll(1000, "one")
            folder.copyTo(backup)
            saveAll(7000, "two")
            saveAll(13000, "three")
            backup.copyTo(folder)
        }
        val world = restart()
        assertEquals("one", world.persistentDataContainer.diary)
        assertEquals(2, world.setAside.size)
        // The next crash must not lead to what came later.
        world.breakData()
        assertEquals("one", restart().persistentDataContainer.diary)
    }

    @Test
    fun `an older world whose own file is broken does not get a later copy`() {
        val folder = disk.resolve("world/data/paper")
        val backup = disk.resolve("backup")
        load().apply {
            saveAll(1000, "one")
            folder.copyTo(backup)
            saveAll(7000, "two")
            saveAll(13000, "three")
            backup.copyTo(folder)
            breakData()
        }
        restart().apply {
            assertNothingPutBack()
            assertEquals(2, setAside.size)
        }
    }

    @Test
    fun `a copy that is much older than the world is not used`() {
        load().apply {
            saveAll(1000, "one")
            copies.close()
            ticks = 1000L + 3 * AUTOSAVE + 1
            write()
            breakData()
        }
        restart().assertNothingPutBack()
    }

    @Test
    fun `a save without any change keeps the mark, and makes the copy as old as the world`() {
        load().apply {
            saveAll(1000, "one")
            val mark = mark
            saveAll(100_000)
            assertEquals(mark, this.mark)
            breakData()
        }
        assertEquals("one", restart().persistentDataContainer.diary)
    }

    @Test
    fun `when the newest copy is broken the one before serves, and when both are, none`() {
        load().apply {
            saveAll(1000, "one")
            saveAll(2000, "two")
            newest.readBytes().let { it[it.size / 2]++; newest.writeBytes(it) }
            breakData()
        }
        restart().apply {
            assertEquals("one", persistentDataContainer.diary)
            own.listDirectoryEntries().forEach { it.writeBytes(ByteArray(3)) }
        }
        restart().assertNothingPutBack()
    }

    @Test
    fun `a broken file without any copy is told of`() {
        load().apply {
            persistentDataContainer.diary = "one"
            write()
            breakData()
        }
        restart().assertNothingPutBack()
    }

    @Test
    fun `each world has its own copy`() {
        load("world").saveAll(1000, "one")
        load("other").apply {
            saveAll(1000, "two")
            breakData()
        }
        crash()
        startServer()
        assertEquals("one", load("world").persistentDataContainer.diary)
        assertEquals("two", load("other").persistentDataContainer.diary)
    }

    @Test
    fun `every key of ours is in the copy, also one that nobody has named, and no key of others`() {
        val data = load().persistentDataContainer
        data.set(NamespacedKey(NAMESPACE, "new_text"), PersistentDataType.STRING, "a\u00e4\n".repeat(40_000))
        data.set(NamespacedKey(NAMESPACE, "new_byte"), PersistentDataType.BYTE, -1)
        data.set(NamespacedKey(NAMESPACE, "new_yes"), PersistentDataType.BOOLEAN, true)
        data.set(NamespacedKey(NAMESPACE, "new_int"), PersistentDataType.INTEGER, -5)
        data.set(NamespacedKey(NAMESPACE, "new_long"), PersistentDataType.LONG, Long.MIN_VALUE)
        data.set(NamespacedKey(NAMESPACE, "new_ints"), PersistentDataType.INTEGER_ARRAY, intArrayOf(1, -2))
        data.set(NamespacedKey(NAMESPACE, "new_longs"), PersistentDataType.LONG_ARRAY, longArrayOf(1, -2))
        data.set(NamespacedKey(NAMESPACE, "new_bytes"), PersistentDataType.BYTE_ARRAY, byteArrayOf())
        val ours = data.keys.toSet()
        data.set(NamespacedKey("other", "key"), PersistentDataType.STRING, "x")
        val entries = Entries.of(data)
        val back = data.adapterContext.newPersistentDataContainer()
        Entries.putInto(back, entries)
        assertEquals(ours, back.keys)
        assertArrayEquals(entries, Entries.of(back))
        assertEquals("a\u00e4\n".repeat(40_000), back.get(NamespacedKey(NAMESPACE, "new_text"), PersistentDataType.STRING))
    }

    @Test
    fun `a key of a kind that it cannot copy is told of and the last copy stays`() {
        load().apply {
            saveAll(1000, "one")
            val before = mark
            persistentDataContainer.set(NamespacedKey(NAMESPACE, "new_short"), PersistentDataType.SHORT, 1)
            WorldSaveEvent(this).callEvent()
            assertEquals(before, mark)
            assertEquals(1, log.count { it.startsWith("WARNING") })
        }
    }

    @Test
    fun `whoever reads the server's file does not stop it from writing`() {
        val file = disk.resolve("file").also { it.writeBytes(ByteArray(100_000)) }
        Files.newInputStream(file).use { reading ->
            reading.read()
            Files.newOutputStream(file).use { it.write(ByteArray(50_000)) }
            assertEquals(50_000, Files.size(file))
        }
    }

    private fun Path.copyTo(other: Path) {
        Files.createDirectories(other)
        listDirectoryEntries().forEach { other.resolve(it.name).writeBytes(it.readBytes()) }
    }
}
