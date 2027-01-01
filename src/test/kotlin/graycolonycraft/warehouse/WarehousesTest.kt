package graycolonycraft.warehouse

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.BELOW
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.building.Part
import graycolonycraft.building.Piece
import graycolonycraft.building.Side
import graycolonycraft.building.Store
import graycolonycraft.building.Stores
import graycolonycraft.building.Tool
import graycolonycraft.building.blockAt
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.StoreResult
import graycolonycraft.feature.Features
import net.kyori.adventure.text.Component.text
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Chest
import org.bukkit.block.Container
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.random.Random

private val legend = mapOf(
    'B' to Piece(Part("barrel", mapOf("facing" to "up"))),
    'c' to Piece(Part("cobblestone")),
    'X' to Piece(Part("chest", mapOf("type" to "single"), Side.TOWARDS), heldBy = BELOW),
)

private fun level(number: Int, vararg rows: String) = Blueprint(
    WAREHOUSE, listOf(listOf(".B...", "ccccc", "ccccc", "ccccc"), rows.toList()), legend, title = "Warehouse", core = 'B', level = number,
)

/** Made up: a barrel before a floor with two chests, and a third one at level 2. */
internal val SMALL = listOf(level(1, ".....", "X...X", ".....", "....."), level(2, ".....", "X...X", ".....", "X...."))

private const val PLANKS = "oak_planks"
private const val HUT = "the chest of the Builder's Hut"

/** The containers themselves, without the builder and the workers. Each building stands in chunks of its own. */
internal class WarehousesTest {
    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var service: ColonyService
    private lateinit var stores: Stores
    private lateinit var warehouses: Warehouses

    /** What the other huts have to spare. */
    private var others: (World, Building) -> List<Store> = { _, _ -> emptyList() }
    private val colony by lazy { Colony(UUID.randomUUID(), UUID.randomUUID(), "Alpha", at(0), 1, Instant.EPOCH) }
    private val hut by lazy { building(Blueprints.BUILDERS_HUT.name, 10) }
    private val lodge by lazy { building(Blueprints.LUMBERJACKS_HUT.name, 42) }
    private val warehouse by lazy { building(WAREHOUSE, 74) }

    @BeforeEach
    fun start() {
        Features.use(Features.standard - WarehouseFeature + WarehouseWith(SMALL))
        server = MockBukkit.mock()
        MockBukkit.load(GrayColonyCraftPlugin::class.java)
        world = server.addSimpleWorld("world")
        for (x in -1..5) for (z in -1..1) world.loadChunk(x, z)
    }

    @AfterEach
    fun stop() {
        try {
            if (::service.isInitialized) service.close()
        } finally {
            MockBukkit.unmock()
            Features.use(Features.standard)
        }
    }

    private fun at(x: Int) = BlockPosition(world.key.toString(), x, 70, 4)

    private fun building(type: String, x: Int) =
        Building(UUID.randomUUID(), colony.id, type, 1, at(x), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)

    /** Puts every chest and barrel of these there that is not there yet. */
    private fun begin(vararg buildings: Building = arrayOf(hut, lodge, warehouse)) {
        if (::service.isInitialized) service.close()
        for (building in buildings) placesOf(building).forEach { (place, type) -> world.blockAt(place).let { if (it.type != type) it.type = type } }
        val storage = MemoryStorage(colony).also { it.buildings += buildings }
        service = ColonyService(storage, { it.run() }, server.logger)
        stores = Stores(service)
        warehouses = Warehouses(server, service, stores, others)
        stores.instead = warehouses::storeFor
    }

    private fun placesOf(building: Building) = building.blueprint!!.parts.filterValues { it.block in setOf("chest", "barrel") }
        .map { (cell, part) -> building.site.at(cell) to Material.matchMaterial(part.block)!! }

    private fun inside(place: BlockPosition): Inventory =
        (world.blockAt(place).getState(false) as Container).let { if (it is Chest) it.blockInventory else it.inventory }

    private fun chestOf(building: Building) = inside(stores.chestOf(building)!!)

    /** The barrel first, then the chests. */
    private fun house(building: Building = warehouse) = placesOf(building).sortedBy { it.second != Material.BARREL }.map { inside(it.first) }

    private fun Inventory.has(type: Material) = contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }

    private fun Inventory.fill(type: Material = Material.DIRT) = (0 until size).forEach { setItem(it, ItemStack.of(type, 64)) }

    private fun planks(inventory: Inventory, count: Int) = assertTrue(inventory.addItem(ItemStack.of(Material.OAK_PLANKS, count)).isEmpty())

    private fun store(building: Building = hut): Store = stores.of(world, building)!!

    @Test
    fun `without a warehouse in use each hut puts into its own chest, and takes out of the other huts too`() {
        others = { world, building -> if (building.id == lodge.id) emptyList() else stores.containersOf(world, lodge) }
        for (it in listOf(null, warehouse.copy(state = BuildingState.UNDER_CONSTRUCTION))) {
            begin(*listOfNotNull(hut, lodge, it).toTypedArray())
            planks(chestOf(hut), 3)
            planks(chestOf(lodge), 4)
            assertEquals(listOf(stores.chestOf(hut), stores.chestOf(lodge)), store().from.map { it.chest })
            assertEquals(listOf(stores.chestOf(lodge), stores.chestOf(hut)), store(lodge).from.map { it.chest })
            assertEquals(listOf(stores.chestOf(lodge)), store(lodge).into.map { it.chest })
            assertTrue(store().take(PLANKS, 7))
            assertEquals(0 to 0, chestOf(hut).has(Material.OAK_PLANKS) to chestOf(lodge).has(Material.OAK_PLANKS))
            assertEquals(HUT, store().name)
            assertEquals(0, store(lodge).put(Material.OAK_LOG, 5))
            assertEquals(5, chestOf(lodge).has(Material.OAK_LOG))
            chestOf(lodge).clear()
        }
    }

    @Test
    fun `a hut that goes up for the first time is paid out of its own chest only`() {
        val new = hut.copy(state = BuildingState.UNDER_CONSTRUCTION)
        begin(new, warehouse)
        planks(house()[0], 10)
        assertEquals(0, store(new).count(PLANKS))
        assertFalse(store(new).take(PLANKS))
        begin(hut, warehouse)
        // It goes up a level: as in use as before.
        assertEquals(10, store(new.copy(level = 2)).count(PLANKS))
    }

    @Test
    fun `it takes out of the Builder's Hut first, then out of the warehouse, and all or nothing`() {
        begin()
        planks(chestOf(hut), 5)
        planks(house()[0], 3)
        planks(house()[2], 70)
        assertEquals(78, store().count(PLANKS))
        assertEquals(mapOf(Material.OAK_PLANKS to 78), store().contents())
        assertFalse(store().take(PLANKS, 79))
        fun now() = listOf(chestOf(hut), house()[0], house()[1], house()[2]).map { it.has(Material.OAK_PLANKS) }
        assertEquals(listOf(5, 3, 0, 70), now())
        assertTrue(store().take(PLANKS, 4))
        assertEquals(listOf(1, 3, 0, 70), now())
        assertTrue(store().take(PLANKS, 6))
        assertEquals(listOf(0, 0, 0, 68), now())
        assertTrue(store().take(PLANKS, 68))
        assertFalse(store().take(PLANKS))
    }

    @Test
    fun `another worker takes out of its own chest, then the Builder's Hut, then the warehouse`() {
        begin()
        planks(chestOf(lodge), 2)
        planks(chestOf(hut), 2)
        planks(house()[1], 2)
        assertEquals(6, store(lodge).count(PLANKS))
        assertTrue(store(lodge).take(PLANKS, 3))
        assertEquals(listOf(0, 1, 2), listOf(chestOf(lodge), chestOf(hut), house()[1]).map { it.has(Material.OAK_PLANKS) })
    }

    @Test
    fun `it puts into its own chest, and into the warehouse only when that is full`() {
        begin()
        assertEquals(lodge.id, store(lodge).building.id)
        assertEquals(stores.chestOf(lodge), store(lodge).chest)
        assertEquals(0, store(lodge).put(Material.OAK_LOG, 100))
        assertEquals(100, chestOf(lodge).has(Material.OAK_LOG))

        chestOf(lodge).fill()
        chestOf(lodge).setItem(4, null)
        assertEquals(0, store(lodge).put(Material.OAK_LOG, 100))
        assertEquals(64 to 36, chestOf(lodge).has(Material.OAK_LOG) to house()[0].has(Material.OAK_LOG))

        assertEquals(warehouse.id, store(lodge).building.id)
        assertEquals(stores.chestOf(warehouse), store(lodge).chest)
        assertNull(store(lodge).whyNot)
        house().forEach { it.fill() }
        house()[2].setItem(0, ItemStack.of(Material.OAK_LOG, 60))
        assertTrue(store(lodge).hasRoom(Material.OAK_LOG))
        assertFalse(store(lodge).hasRoom())
        assertEquals(6, store(lodge).put(Material.OAK_LOG, 10))
        assertEquals(64, house()[2].has(Material.OAK_LOG))
        assertFalse(store(lodge).hasRoom(Material.OAK_LOG))
        assertEquals("the chest of the Lumberjack's Hut, with the warehouse,", store(lodge).name)
        assertEquals("0 of 81 slots are empty. For now, workers use the chests in their own huts", warehouses.stateOf(warehouse))
        assertEquals(0, chestOf(hut).has(Material.OAK_LOG))
    }

    @Test
    fun `the best tool counts wherever it is, and exactly that one is taken`() {
        fun axes() = (listOf(chestOf(lodge), chestOf(hut)) + house()).map { chest -> chest.contents.filterNotNull().map { it.type } }
        val stone = ItemStack.of(Material.STONE_AXE)
        val diamond = ItemStack.of(Material.DIAMOND_AXE)
        begin()
        assertNull(store(lodge).bestTool(Tool.AXE))
        assertNull(store(lodge).takeTool(Tool.AXE))
        chestOf(lodge).setItem(0, stone)
        house()[1].setItem(3, diamond)
        assertEquals(diamond, store(lodge).bestTool(Tool.AXE))
        assertEquals(diamond, store(lodge).takeTool(Tool.AXE))
        assertEquals(listOf(listOf(Material.STONE_AXE), emptyList(), emptyList(), emptyList(), emptyList()), axes())
        // It comes back into its own chest, and is the best one there too.
        assertTrue(store(lodge).putTool(diamond))
        assertEquals(listOf(listOf(Material.STONE_AXE, Material.DIAMOND_AXE), emptyList(), emptyList(), emptyList(), emptyList()), axes())
        assertEquals(diamond, store(lodge).takeTool(Tool.AXE))
        assertEquals(stone, store(lodge).takeTool(Tool.AXE))
        assertNull(store(lodge).bestTool(Tool.AXE))
    }

    @Test
    fun `water goes out of several chests with its buckets, or not at all`() {
        begin()
        val all = listOf(chestOf(lodge), chestOf(hut)) + house()
        fun count(type: Material) = all.sumOf { it.has(type) }
        chestOf(lodge).setItem(0, ItemStack.of(Material.WATER_BUCKET))
        chestOf(lodge).setItem(1, ItemStack.of(Material.BUCKET))
        house()[1].setItem(3, ItemStack.of(Material.WATER_BUCKET))
        assertFalse(store(lodge).takeWhole("water_bucket", 3))
        assertEquals(2 to 1, count(Material.WATER_BUCKET) to count(Material.BUCKET))
        assertTrue(store(lodge).takeWhole("water_bucket", 2))
        assertEquals(0 to 1, count(Material.WATER_BUCKET) to count(Material.BUCKET))
    }

    @Test
    fun `the warehouse itself is a store in which nothing counts twice`() {
        begin()
        planks(house()[0], 7)
        planks(chestOf(hut), 1)
        assertEquals("the warehouse", store(warehouse).name)
        assertEquals(8, store(warehouse).count(PLANKS))
        assertTrue(store(warehouse).take(PLANKS, 8))
        assertEquals(0, house()[0].has(Material.OAK_PLANKS) + chestOf(hut).has(Material.OAK_PLANKS))
    }

    @Test
    fun `chests that are gone or no chests any more are left out, also when they go while a store is held`() {
        begin()
        // The hut has no room, so that all goes to the warehouse.
        chestOf(hut).fill()
        chestOf(hut).setItem(0, ItemStack.of(Material.OAK_PLANKS))
        house().forEach { planks(it, 10) }
        val held = store()
        val places = placesOf(warehouse).sortedBy { it.second != Material.BARREL }.map { it.first }
        world.blockAt(places[0]).type = Material.AIR
        world.blockAt(places[1]).type = Material.FURNACE
        assertEquals(11, held.count(PLANKS))
        assertFalse(held.take(PLANKS, 12))
        assertEquals(11, held.count(PLANKS))
        assertEquals(places[2], held.chest)
        assertEquals(0, held.put(Material.COAL, 5))
        assertNull(inside(places[1]).contents.find { it != null })
        assertEquals("25 of 27 slots are empty. Missing chests: 2. Please put them back", warehouses.stateOf(warehouse))

        planks(chestOf(lodge), 2)
        others = { _, _ -> emptyList() }
        world.blockAt(places[2]).type = Material.AIR
        // Without the warehouse the lodge still gets what the Builder's Hut has.
        assertEquals(listOf(stores.chestOf(lodge), stores.chestOf(hut)), store(lodge).from.map { it.chest })
        assertEquals(3, store(lodge).count(PLANKS))
        chestOf(hut).remove(Material.DIRT)
        assertEquals(1, held.count(PLANKS))
        assertEquals(0, held.put(Material.COAL, 5))
        assertEquals(5, chestOf(hut).has(Material.COAL))
        assertEquals("$HUT, without the warehouse, which has no chests left,", store().name)
        assertEquals(1, store().count(PLANKS))
        assertEquals(hut.id, store().building.id)
        world.blockAt(stores.chestOf(hut)!!).type = Material.AIR
        assertNotNull(store().whyNot)
        assertNotNull(held.whyNot)
        assertEquals(3, held.put(Material.COAL, 3))
        assertFalse(held.take(PLANKS))
    }

    @Test
    fun `without the chest of the hut the warehouse goes on alone`() {
        begin()
        planks(house()[1], 4)
        world.blockAt(stores.chestOf(hut)!!).type = Material.AIR
        assertNull(store().whyNot)
        assertTrue(store().take(PLANKS, 4))
    }

    @Test
    fun `what is not loaded is left out and stays so, and counts again when it is back`() {
        begin()
        planks(chestOf(hut), 1)
        planks(house()[0], 10)
        val held = store()
        val far = warehouse.corner.x shr 4
        for (z in -1..1) world.unloadChunk(far, z)
        for (store in listOf(held, store())) {
            assertEquals(1, store.count(PLANKS))
            assertFalse(store.take(PLANKS, 2))
            assertEquals(0, store.put(Material.COAL, 3))
            assertEquals(hut.id, store.building.id)
        }
        assertEquals(6, chestOf(hut).has(Material.COAL))
        assertEquals("$HUT, without the warehouse, which is not loaded,", store().name)
        assertTrue("nobody is near" in warehouses.stateOf(warehouse)!!)
        assertFalse(world.isChunkLoaded(far, 0))
        for (z in -1..1) world.loadChunk(far, z)
        assertEquals(11, held.count(PLANKS))

        val near = hut.corner.x shr 4
        for (z in -1..1) world.unloadChunk(near, z)
        assertEquals(10, store().count(PLANKS))
        assertNull(store().whyNot)
        assertFalse(store().take(PLANKS, 11))
        assertEquals(10, store(lodge).count(PLANKS))
        assertFalse(world.isChunkLoaded(near, 0))
    }

    @Test
    fun `while it goes up its old chests are in use, and the new one only when the level is finished`() {
        val rising = warehouse.copy(level = 2, state = BuildingState.UNDER_CONSTRUCTION)
        begin(hut, rising)
        val new = inside(placesOf(rising).map { it.first }.single { it !in placesOf(warehouse).map { old -> old.first } })
        planks(house()[0], 10)
        planks(new, 5)
        assertEquals(10, store().count(PLANKS))
        house().forEach { it.fill() }
        chestOf(hut).fill()
        assertEquals(3, store().put(Material.COAL, 3))
        assertEquals(0, new.has(Material.COAL))
        begin(hut, rising.copy(state = BuildingState.FINISHED))
        assertEquals(5, store().count(PLANKS))
        assertEquals(0, store().put(Material.COAL, 3))
        assertEquals(3, new.has(Material.COAL))
    }

    @Test
    fun `a store that is held goes with the level of the warehouse, when it is finished and when it is cancelled`() {
        val rising = warehouse.copy(level = 2, state = BuildingState.UNDER_CONSTRUCTION)
        for ((after, count) in listOf(rising.copy(state = BuildingState.FINISHED) to 15, warehouse to 10)) {
            begin(hut, rising)
            val new = inside(placesOf(rising).map { it.first }.single { it !in placesOf(warehouse).map { old -> old.first } })
            house().forEach { it.clear() }
            new.clear()
            planks(house()[0], 10)
            planks(new, 5)
            val held = store()
            assertEquals(10, held.count(PLANKS))
            stored { service.replace(after, it) }
            assertEquals(count, held.count(PLANKS))
            assertFalse(held.take(PLANKS, count + 1))
            assertTrue(held.take(PLANKS, count))
            assertEquals(15 - count, new.has(Material.OAK_PLANKS))
        }
    }

    @Test
    fun `a store that is held has the chests of all Builder's Huts, and leaves that of one that is gone alone`() {
        val second = building(Blueprints.BUILDERS_HUT.name, 26)
        begin(hut, second, lodge, warehouse)
        planks(chestOf(hut), 5)
        planks(chestOf(second), 2)
        val held = store(lodge)
        assertEquals(7, held.count(PLANKS))
        stored { service.remove(hut, it) }
        assertEquals(2, held.count(PLANKS))
        assertFalse(held.take(PLANKS, 3))
        assertTrue(held.take(PLANKS, 2))
        stored { service.remove(second, it) }
        planks(chestOf(second), 2)
        assertEquals(0, held.count(PLANKS))
        assertEquals(5 to 2, chestOf(hut).has(Material.OAK_PLANKS) to chestOf(second).has(Material.OAK_PLANKS))
    }

    @Test
    fun `a store that was asked for before there was a warehouse stays with its own chest, and a new one uses both`() {
        begin(hut, lodge, warehouse.copy(state = BuildingState.UNDER_CONSTRUCTION))
        val held = store(lodge)
        stored { service.replace(warehouse, it) }
        assertEquals(0, held.put(Material.OAK_PLANKS, 5))
        assertEquals(5, chestOf(lodge).has(Material.OAK_PLANKS))
        assertEquals(5, store(lodge).count(PLANKS))
        chestOf(lodge).fill()
        assertEquals(lodge.id, held.building.id)
        assertEquals(warehouse.id, store(lodge).building.id)
    }

    // ---- More than one

    /** 16 blocks from the lodge, and the other one 32. */
    private val nearer by lazy { building(WAREHOUSE, 26) }

    @Test
    fun `two warehouses are one store, the nearer one first, for what goes in and what goes out`() {
        begin(hut, lodge, warehouse, nearer)
        val chests = house(nearer) + house()
        planks(house(nearer)[0], 5)
        planks(house()[2], 70)
        assertEquals(75, store(lodge).count(PLANKS))
        assertEquals(listOf(lodge, hut, nearer, nearer, nearer, warehouse, warehouse, warehouse).map { it.id }, store(lodge).from.map { it.building.id })
        assertEquals(listOf(lodge, nearer, nearer, nearer, warehouse, warehouse, warehouse).map { it.id }, store(lodge).into.map { it.building.id })
        assertEquals("the chest of the Lumberjack's Hut, with the warehouses,", store(lodge).name)
        assertFalse(store(lodge).take(PLANKS, 76))
        assertEquals(75, chests.sumOf { it.has(Material.OAK_PLANKS) })
        assertTrue(store(lodge).take(PLANKS, 10))
        assertEquals(0 to 65, house(nearer)[0].has(Material.OAK_PLANKS) to house()[2].has(Material.OAK_PLANKS))
        // What is in one of them counts once, also for who asks a warehouse itself.
        for (one in listOf(nearer, warehouse)) assertEquals(65, store(one).count(PLANKS))

        chestOf(lodge).fill()
        assertEquals(nearer.id, store(lodge).building.id)
        house(nearer).forEach { it.fill() }
        house(nearer)[1].setItem(3, null)
        assertEquals(0, store(lodge).put(Material.COAL, 100))
        assertEquals(64 to 36, house(nearer)[1].has(Material.COAL) to house()[0].has(Material.COAL))
        assertTrue(store(lodge).hasRoom())
        house().forEach { it.fill() }
        assertFalse(store(lodge).hasRoom())
        assertEquals("the chest of the Lumberjack's Hut, with the warehouses,", store(lodge).name)
    }

    @Test
    fun `a tool that only the second warehouse has is found and taken`() {
        begin(hut, lodge, warehouse, nearer)
        house()[1].setItem(3, ItemStack.of(Material.DIAMOND_AXE))
        house(nearer)[0].setItem(0, ItemStack.of(Material.STONE_AXE))
        assertEquals(Material.DIAMOND_AXE, store(lodge).takeTool(Tool.AXE)?.type)
        assertEquals(Material.STONE_AXE, store(lodge).takeTool(Tool.AXE)?.type)
        assertNull(store(lodge).bestTool(Tool.AXE))
    }

    @Test
    fun `one warehouse that is full, not finished, not loaded or without chests is left out, and the other serves on`() {
        begin(hut, lodge, warehouse, nearer.copy(state = BuildingState.UNDER_CONSTRUCTION))
        planks(house(nearer)[0], 5)
        planks(house()[0], 7)
        assertEquals(7, store(lodge).count(PLANKS))
        assertEquals("the chest of the Lumberjack's Hut, with the warehouse,", store(lodge).name)

        begin(hut, lodge, warehouse, nearer)
        assertEquals(12, store(lodge).count(PLANKS))
        house(nearer).forEach { it.fill() }
        assertEquals("0 of 81 slots are empty. For now, workers use the other Warehouse", warehouses.stateOf(nearer))
        assertEquals("80 of 81 slots are empty", warehouses.stateOf(warehouse))
        house().forEach { it.fill() }
        assertEquals("0 of 81 slots are empty. For now, workers use the chests in their own huts", warehouses.stateOf(nearer))
        house().forEach { it.clear() }
        planks(house()[0], 7)
        house(nearer).forEach { it.clear() }
        planks(house(nearer)[0], 5)

        val held = store(lodge)
        val far = warehouse.corner.x shr 4
        for (z in -1..1) world.unloadChunk(far, z)
        for (store in listOf(held, store(lodge))) assertEquals(5, store.count(PLANKS))
        assertEquals("not in use now, because nobody is near. For now, workers use the other Warehouse", warehouses.stateOf(warehouse))
        assertFalse(world.isChunkLoaded(far, 0))
        placesOf(nearer).forEach { (place, _) -> world.blockAt(place).type = Material.AIR }
        assertEquals("the chest of the Lumberjack's Hut, without the warehouses, none of which can be used now,", store(lodge).name)
        assertEquals(0, store(lodge).put(Material.COAL, 3))
        assertEquals(3, chestOf(lodge).has(Material.COAL))
        for (z in -1..1) world.loadChunk(far, z)
        assertEquals(7, store(lodge).count(PLANKS))
        assertEquals("not in use now, because its chests are gone. For now, workers use the other Warehouse", warehouses.stateOf(nearer))
    }

    /** The service answers from its storage thread here. */
    private fun stored(change: ((StoreResult) -> Unit) -> Unit) {
        val answer = CompletableFuture<StoreResult>()
        change { answer.complete(it) }
        assertEquals(StoreResult.STORED, answer.get(10, TimeUnit.SECONDS))
    }

    @Test
    fun `what has a name is nobody's`() {
        begin()
        house()[1].setItem(3, ItemStack.of(Material.OAK_PLANKS, 9).apply { editMeta { it.customName(text("Mine")) } })
        assertEquals(0, store().count(PLANKS))
        assertEquals(9, store().special(PLANKS))
        assertFalse(store().take(PLANKS))
        assertEquals(9, house()[1].has(Material.OAK_PLANKS))
    }

    @Test
    fun `a player who has a chest open sees what happens in it, and what he takes is gone for the workers`() {
        begin()
        val player = server.addPlayer()
        planks(house()[1], 10)
        player.openInventory(house()[1])
        val seen = player.openInventory.topInventory
        assertTrue(store().take(PLANKS, 4))
        assertEquals(6, seen.has(Material.OAK_PLANKS))
        seen.setItem(0, null)
        assertFalse(store().take(PLANKS))
        assertEquals(0, store().count(PLANKS))
    }

    @Test
    fun `of water the buckets stay, wherever they are`() {
        begin()
        chestOf(hut).setItem(0, ItemStack.of(Material.WATER_BUCKET))
        house()[2].setItem(0, ItemStack.of(Material.WATER_BUCKET))
        val store = store()
        assertTrue(store.take("water_bucket", 2))
        assertEquals(0, store.count("water_bucket"))
        assertTrue(store.take("bucket", 2))
        assertTrue(store.contents().isEmpty())
    }

    @Test
    fun `whatever happens to the chests, every item is in one of them or in the hands`() {
        begin()
        val random = Random(19)
        val places = placesOf(warehouse).map { it.first } + stores.chestOf(hut)!! + stores.chestOf(lodge)!!
        fun inChests() = places.sumOf { place -> (world.blockAt(place).getState(false) as? Container)?.let { inside(place).has(Material.OAK_LOG) } ?: 0 }
        var hands = 3000
        val held = listOf(store(), store(lodge))
        repeat(4000) { round ->
            val store = if (random.nextBoolean()) held.random(random) else store(listOf(hut, lodge, warehouse).random(random))
            val count = random.nextInt(1, 200)
            when (random.nextInt(5)) {
                0, 1 -> if (hands >= count) hands += store.put(Material.OAK_LOG, count) - count
                2, 3 -> {
                    val before = store.count("oak_log")
                    val took = store.take("oak_log", count)
                    assertEquals(before >= count, took)
                    if (took) hands += count
                }
                // Somebody fills a chest, clears dirt out of one, or breaks one and puts it there again.
                else -> places.random(random).let { place ->
                    val inventory = inside(place)
                    when (random.nextInt(3)) {
                        0 -> inventory.contents.forEachIndexed { i, it -> if (it == null) inventory.setItem(i, ItemStack.of(Material.DIRT)) }
                        1 -> inventory.remove(Material.DIRT)
                        else -> {
                            hands += inventory.has(Material.OAK_LOG)
                            val type = world.blockAt(place).type
                            world.blockAt(place).type = Material.AIR
                            val left = store.put(Material.OAK_LOG, minOf(hands, 64))
                            hands += left - minOf(hands, 64)
                            world.blockAt(place).type = type
                        }
                    }
                }
            }
            assertEquals(3000, hands + inChests(), "after round $round")
        }
    }
}
