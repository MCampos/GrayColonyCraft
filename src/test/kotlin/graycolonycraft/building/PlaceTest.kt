package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import graycolonycraft.placing.SeeingWorld
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.Campfire
import org.bukkit.block.Chest
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.inventory.BlockInventoryHolder
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock

/** What [place] leaves behind when a listener refuses the step or fails, and has put something else there before. */
internal class PlaceTest {
    private lateinit var server: ServerMock
    private lateinit var world: SeeingWorld
    private lateinit var player: PlayerMock
    private var onPlace: (BlockPlaceEvent) -> Unit = {}
    private val paid = mutableListOf<String>()
    private val payer = object : Payer {
        override fun take(item: String, count: Int): Boolean = paid.add(item)
    }

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        // Its blocks hold things as soon as their data say so, as on the server.
        world = SeeingWorld(server)
        server.addWorld(world)
        player = server.addPlayer()
        lower.type = Material.SHORT_GRASS
        server.pluginManager.registerEvents(
            object : Listener {
                @EventHandler
                fun on(event: BlockPlaceEvent) = onPlace(event)
            },
            MockBukkit.createMockPlugin(),
        )
    }

    @AfterEach
    fun stop() = MockBukkit.unmock()

    private val lower: Block get() = world.getBlockAt(3, 70, 3)
    private val upper: Block get() = world.getBlockAt(3, 71, 3)
    private val site get() = Site(BlockPosition(world.key.toString(), 3, 70, 3), Look.SOUTH)
    private val stone = Step(mapOf(Cell(0, 0, 0) to Part("stone")), "stone", BELOW)
    private val door = Step(
        mapOf(
            Cell(0, 0, 0) to Part("oak_door", mapOf("half" to "lower", "hinge" to "left"), Side.AWAY),
            Cell(0, 1, 0) to Part("oak_door", mapOf("half" to "upper", "hinge" to "left"), Side.AWAY),
        ),
        "oak_door", BELOW,
    )

    private fun chestAt(block: Block) {
        block.type = Material.CHEST
        inventoryOf(block).addItem(ItemStack.of(Material.DIAMOND, 5))
    }

    private fun inventoryOf(block: Block) = (block.getState(false) as Chest).blockInventory

    private fun assertChest(block: Block) {
        assertEquals(Material.CHEST, block.type)
        assertTrue(inventoryOf(block).contains(ItemStack.of(Material.DIAMOND, 5)))
    }

    @Test
    fun `a chest that a listener has put there stays with its things, also when it refuses the step`() {
        onPlace = {
            chestAt(it.block)
            it.isCancelled = true
        }
        assertTrue("does not allow" in world.place(site, stone, player, payer)!!)
        assertChest(lower)
        assertEquals(emptyList<String>(), paid)
    }

    @Test
    fun `and when the listener fails after it`() {
        onPlace = {
            chestAt(it.block)
            error("planted")
        }
        assertThrows(Throwable::class.java) { world.place(site, stone, player, payer) }
        assertChest(lower)
        assertEquals(emptyList<String>(), paid)
    }

    @Test
    fun `what is refused without another change leaves everything as it was`() {
        for (step in listOf(stone, door)) {
            onPlace = { it.isCancelled = true }
            assertTrue("does not allow" in world.place(site, step, player, payer)!!)
            assertEquals(listOf(Material.SHORT_GRASS, Material.AIR), listOf(lower.type, upper.type))
            onPlace = { error("planted") }
            assertThrows(Throwable::class.java) { world.place(site, step, player, payer) }
            assertEquals(listOf(Material.SHORT_GRASS, Material.AIR), listOf(lower.type, upper.type))
        }
        assertEquals(emptyList<String>(), paid)
    }

    @Test
    fun `of a door only the half goes back that nobody has replaced`() {
        onPlace = {
            chestAt(upper)
            it.isCancelled = true
        }
        assertTrue("does not allow" in world.place(site, door, player, payer)!!)
        assertEquals(Material.SHORT_GRASS, lower.type)
        assertChest(upper)
        upper.type = Material.AIR
        onPlace = {
            chestAt(lower)
            error("planted")
        }
        assertThrows(Throwable::class.java) { world.place(site, door, player, payer) }
        assertChest(lower)
        assertEquals(Material.AIR, upper.type)
        assertEquals(emptyList<String>(), paid)
    }

    /** Lays a diamond into the block, as a listener could. */
    private fun layInto(block: Block) = when (val state = block.getState(false)) {
        is Campfire -> {
            state.setItem(0, ItemStack.of(Material.DIAMOND))
            // MockBukkit gives a copy, and with the data of the block that was there before.
            state.blockData = block.blockData
            state.update(true, false)
            check(block.type == Material.CAMPFIRE)
        }
        else -> (state as BlockInventoryHolder).inventory.setItem(0, ItemStack.of(Material.DIAMOND))
    }

    private fun diamondIn(block: Block): Boolean = when (val state = block.getState(false)) {
        is Campfire -> state.getItem(0)?.type == Material.DIAMOND
        is BlockInventoryHolder -> state.inventory.getItem(0)?.type == Material.DIAMOND
        else -> false
    }

    // The chiseled bookshelf is missing: in MockBukkit it forgets what is laid into it.
    @TestFactory
    fun `what a listener lays into a block of the step itself stays, whatever the listener does then`(): List<DynamicTest> =
        listOf("chest", "barrel", "furnace", "lectern", "decorated_pot", "campfire").flatMap { type ->
            listOf(1, 2).flatMap { cells ->
                listOf("refuses", "fails", "goes on").map { then ->
                    DynamicTest.dynamicTest("$type, cells $cells, $then") { filled(type, cells, then) }
                }
            }
        }

    private fun filled(type: String, cells: Int, then: String) {
        upper.type = Material.AIR
        lower.type = Material.SHORT_GRASS
        val step = Step((0 until cells).associate { Cell(0, it, 0) to Part(type) }, type, BELOW)
        onPlace = {
            layInto(lower)
            if (then == "fails") error("planted")
            it.isCancelled = then == "refuses"
        }
        if (then == "fails") {
            assertThrows(Throwable::class.java) { world.place(site, step, player, payer) }
        } else {
            val answer = world.place(site, step, player, payer)
            // When nobody refuses it counts as standing, and is not paid.
            if (then == "refuses") assertTrue("does not allow" in answer!!) else assertEquals(null, answer)
        }
        assertTrue(diamondIn(lower))
        assertEquals(if (then == "goes on" && cells == 2) lower.type else Material.AIR, upper.type)
        assertEquals(emptyList<String>(), paid)
    }

    @Test
    fun `what is laid into the chest while the neighbours hear of it stays too, when that fails`() {
        for (cells in 1..2) {
            lower.type = Material.SHORT_GRASS
            val step = Step((0 until cells).associate { Cell(0, it, 0) to Part("chest") }, "chest", BELOW)
            world.onNeighbours = {
                layInto(lower)
                error("planted")
            }
            // Without a payer the whole step is taken back after such an error.
            assertThrows(Throwable::class.java) { world.place(site, step, player) }
            assertTrue(diamondIn(lower))
            assertEquals(Material.CHEST, lower.type)
            assertEquals(Material.AIR, upper.type)
        }
    }

    @Test
    fun `another block without things in it stays too when the listener that has put it refuses or fails`() {
        for (then in listOf("refuses", "fails")) {
            onPlace = {
                it.block.type = Material.GOLD_BLOCK
                if (then == "fails") error("planted")
                it.isCancelled = true
            }
            assertEquals(then == "fails", runCatching { world.place(site, stone, player, payer) }.isFailure)
            assertEquals(Material.GOLD_BLOCK, lower.type)
            lower.type = Material.SHORT_GRASS
        }
        assertEquals(emptyList<String>(), paid)
    }

    @Test
    fun `an empty chest is taken back when it is refused, and paid when it is not`() {
        val chest = Step(mapOf(Cell(0, 0, 0) to Part("chest")), "chest", BELOW)
        onPlace = { it.isCancelled = true }
        assertTrue("does not allow" in world.place(site, chest, player, payer)!!)
        assertEquals(Material.SHORT_GRASS, lower.type)
        assertEquals(emptyList<String>(), paid)
        onPlace = {}
        assertEquals(null, world.place(site, chest, player, payer))
        assertEquals(Material.CHEST, lower.type)
        assertEquals(listOf("chest"), paid)
    }

    @Test
    fun `a step that nobody minds is there and paid`() {
        assertEquals(null, world.place(site, door, player, payer))
        assertEquals(listOf(Material.OAK_DOOR, Material.OAK_DOOR), listOf(lower.type, upper.type))
        assertEquals(listOf("oak_door"), paid)
    }
}
