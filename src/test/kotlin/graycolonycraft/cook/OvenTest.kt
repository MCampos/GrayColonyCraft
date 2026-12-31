package graycolonycraft.cook

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.colony.BlockPosition
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.block.Furnace
import org.bukkit.event.inventory.InventoryMoveItemEvent
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.world.WorldMock

/** Two trades with ovens in one colony: neither takes what is the other's, and a player has his from both. */
internal class OvenTest {
    private val smelts = OvenTrade(NamespacedKey("graycolonycraft", "test"), mapOf(Material.RAW_IRON to Material.IRON_INGOT), setOf(Material.FURNACE, Material.BLAST_FURNACE))
    private lateinit var server: ServerMock
    private lateinit var world: WorldMock

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        MockBukkit.load(GrayColonyCraftPlugin::class.java)
        world = CookTest.LiveWorld().also(server::addWorld)
        world.loadChunk(0, 0)
        OvenMarks.trades += smelts
    }

    @AfterEach
    fun stop() {
        OvenMarks.trades -= smelts
        MockBukkit.unmock()
    }

    private fun oven(type: Material, x: Int): BlockPosition {
        world.getBlockAt(x, 5, 0).type = type
        return BlockPosition(world.key.toString(), x, 5, 0)
    }

    private fun inventory(place: BlockPosition) = (world.getBlockAt(place.x, place.y, place.z).getState(false) as Furnace).inventory

    @Test
    fun `each trade has its kinds of ovens, and leaves those alone that the other one uses`() {
        val (furnace, smoker, blast) = listOf(Material.FURNACE, Material.SMOKER, Material.BLAST_FURNACE).mapIndexed { i, type -> oven(type, i) }
        assertEquals(listOf(true, true, false), listOf(furnace, smoker, blast).map { COOKS.ovenAt(world, it) != null })
        assertEquals(listOf(true, false, true), listOf(furnace, smoker, blast).map { smelts.ovenAt(world, it) != null })
        inventory(furnace).smelting = ItemStack.of(Material.RAW_IRON, 4)
        smelts.ovenAt(world, furnace)
        assertNull(smelts.ovenAt(world, furnace), "nobody has said yet whose it is")
        inventory(furnace).clear()
        smelts.ovenAt(world, furnace)!!.holds = "raw_iron"
        inventory(furnace).smelting = ItemStack.of(Material.RAW_IRON, 4)
        assertNotNull(smelts.ovenAt(world, furnace))
        assertNull(COOKS.ovenAt(world, furnace))
        inventory(furnace).smelting = null
        inventory(furnace).result = ItemStack.of(Material.IRON_INGOT, 4)
        assertNotNull(smelts.ovenAt(world, furnace))
        assertNull(COOKS.ovenAt(world, furnace))
    }

    @Test
    fun `what a hopper puts in is no worker's any more, and the food of the cook stays the cook's`() {
        fun moves(place: BlockPosition, item: Material) {
            val from = server.createInventory(null, 9)
            server.pluginManager.callEvent(InventoryMoveItemEvent(from, ItemStack.of(item), inventory(place), true))
        }
        val (one, two) = oven(Material.FURNACE, 0) to oven(Material.FURNACE, 1)
        for ((place, trade, raw) in listOf(Triple(one, smelts, Material.RAW_IRON), Triple(two, COOKS, Material.BEEF))) {
            trade.ovenAt(world, place)!!.holds = raw.key.key
            inventory(place).smelting = ItemStack.of(raw, 4)
        }
        // The other trade's things say nothing about this one.
        moves(two, Material.RAW_IRON)
        assertNotNull(COOKS.ovenAt(world, two))
        moves(one, Material.RAW_IRON)
        moves(two, Material.BEEF)
        assertNull(smelts.ovenAt(world, one))
        assertNull(COOKS.ovenAt(world, two))
    }
}
