package graycolonycraft.worlddata

import graycolonycraft.placing.PlacingTest
import graycolonycraft.placing.SeeingWorld
import org.bukkit.NamespacedKey
import org.bukkit.event.world.WorldSaveEvent
import org.bukkit.persistence.PersistentDataType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** Broken data of a world, through the whole plugin. */
class OwnersTest : PlacingTest() {
    @TempDir
    lateinit var folder: Path
    private val thing = NamespacedKey(NAMESPACE, "thing")
    private val data get() = world.persistentDataContainer

    private fun aboutData() = drain().filter { it == TOLD_PUT_BACK || it == TOLD_LOST }

    /** The server stops, a crash has broken its files, and it starts again. */
    private fun crash(copy: Copy?) = restart {
        val paper = Files.createDirectories(folder.resolve("data/paper"))
        for (name in listOf("persistent_data_container", "level_overrides")) Files.write(paper.resolve("$name.dat"), ByteArray(3))
        data.keys.toList().forEach(data::remove)
        copy?.let { CopyFiles(folder).write(it) }
        System.clearProperty(HAS_RUN)
        (world as SeeingWorld).folder = folder
    }

    private fun aCopy() = data.adapterContext.newPersistentDataContainer().let {
        it.set(thing, PersistentDataType.STRING, "there")
        Copy(5, world.gameTime, Entries.of(it))
    }

    @Test
    fun `it is there again before anything runs, saved at once, and the owner is told once`() {
        found()
        var saves = 0
        (world as SeeingWorld).onSave = { saves++ }
        crash(aCopy())
        assertEquals("there", data.get(thing, PersistentDataType.STRING))
        assertEquals(listOf(TOLD_PUT_BACK), aboutData())
        saves = 0
        tick(1)
        assertTrue(saves > 0)
        restart()
        player.disconnect()
        player.reconnect()
        assertEquals(emptyList<String>(), aboutData())
    }

    @Test
    fun `an owner who was away hears it when he comes, and who has no colony never`() {
        found()
        player.disconnect()
        crash(aCopy())
        val other = newPlayer("Other")
        assertEquals(0, generateSequence { said(other) }.count { it == TOLD_PUT_BACK })
        player.reconnect()
        assertEquals(listOf(TOLD_PUT_BACK), aboutData())
    }

    @Test
    fun `he is told too when nothing could be put back`() {
        found()
        crash(null)
        assertNull(data.get(thing, PersistentDataType.STRING))
        assertEquals(listOf(TOLD_LOST), aboutData())
    }

    @Test
    fun `who founds a colony later is told nothing`() {
        crash(aCopy())
        Thread.sleep(5)
        found()
        player.disconnect()
        player.reconnect()
        assertEquals(emptyList<String>(), aboutData())
    }

    @Test
    fun `each save of the world gets its mark from the plugin`() {
        found()
        restart { (world as SeeingWorld).folder = folder }
        data.set(thing, PersistentDataType.STRING, "new")
        WorldSaveEvent(world).callEvent()
        val mark = data.get(SAVE_MARK, PersistentDataType.LONG)!!
        WorldSaveEvent(world).callEvent()
        assertEquals(mark, data.get(SAVE_MARK, PersistentDataType.LONG))
        data.set(thing, PersistentDataType.STRING, "newer")
        WorldSaveEvent(world).callEvent()
        assert(data.get(SAVE_MARK, PersistentDataType.LONG)!! > mark)
    }
}
