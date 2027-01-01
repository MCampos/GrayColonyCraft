package graycolonycraft.farm

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Cell
import graycolonycraft.building.Hands
import graycolonycraft.building.Look
import graycolonycraft.building.Part
import graycolonycraft.building.Person
import graycolonycraft.building.Piece
import graycolonycraft.building.Several
import graycolonycraft.building.Stock
import graycolonycraft.building.Store
import graycolonycraft.building.Stores
import graycolonycraft.building.blockAt
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Features
import graycolonycraft.feature.LOOK_TICKS
import graycolonycraft.feature.Workshop
import graycolonycraft.skill.Act
import graycolonycraft.skill.Learnt
import graycolonycraft.skill.NoLuck
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.Container
import org.bukkit.block.data.Ageable
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockFormEvent
import org.bukkit.event.block.BlockGrowEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.block.BlockMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID

/** Seven places to sow: nine blocks, of which one is water and one has something over it. */
private val SMALL = small(1)

private fun small(level: Int) = Blueprint(
    "farm",
    listOf(listOf("B.ddd", "..ddd", "..d~d"), listOf(".....", "....o", ".....")),
    mapOf(
        'B' to Piece(Part("barrel")),
        'd' to Piece(Part("dirt", alsoFine = setOf("grass_block", "farmland"))),
        '~' to Piece(Part("water"), item = "water_bucket"),
        'o' to Piece(Part("oak_planks")),
    ),
    title = "Farm",
    core = 'B',
    level = level,
)

/** As the new farms: 80 places around one water, which nobody reaches from outside the fence. */
private val NINE = Blueprint(
    "farm",
    listOf(
        List(11) { z ->
            when (z) {
                0 -> "Bfffffffffff"
                5 -> ".fdddd~ddddf"
                10 -> ".fffffffffff"
                else -> ".fdddddddddf"
            }
        },
        List(11) { "............" },
    ),
    mapOf(
        'B' to Piece(Part("barrel")),
        'd' to Piece(Part("dirt", alsoFine = setOf("grass_block", "farmland"))),
        '~' to Piece(Part("water"), item = "water_bucket"),
        'f' to Piece(Part("oak_fence")),
    ),
    title = "Farm",
    core = 'B',
)

/** One farmer on a small farm at 20, 70, 20. Its body is a fake that walks in no time; how the crops grow is up to the test. */
internal class FarmerTest {
    private class FakeBody(override var location: Location?) : Body {
        override val walking = false
        override fun walkTo(place: Location, slowly: Boolean) {
            location = place.clone()
        }
        override fun putAt(place: Location) = walkTo(place, false)
        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit
        override fun remove() {
            location = null
        }
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var service: ColonyService
    private lateinit var farmer: Farmer
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var colony: Colony
    private lateinit var farm: Building
    private lateinit var hut: Building
    private val hands = Hands()
    private val told = mutableListOf<String>()
    private val changed = mutableListOf<Pair<Block, Player>>()
    private var refuses: (Block) -> Boolean = { false }

    /** So rarely that no other test sees it. */
    private var tendings: (Int, Boolean) -> Int = { _, _ -> 1 }
    private val grown = mutableListOf<Block>()
    /** So much wheat others need as it is. */
    private var wanted = 0
    private var instead: (Building, Store) -> Store = { _, own -> own }

    @BeforeEach
    fun start() {
        useFarms(SMALL, small(2), small(3))
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        world = WorldMock(Material.GRASS_BLOCK, 69)
        server.addWorld(world)
        for (x in -3..5) for (z in -3..5) world.loadChunk(x, z)
        player = server.addPlayer()
        colony = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", at(0, 0), 1, Instant.EPOCH)
        farm = building("farm", at(20, 20))
        hut = building(Blueprints.BUILDERS_HUT.name, at(40, 40))
        SMALL.parts.forEach { (cell, part) -> world.blockAt(farm.site.at(cell)).type = Material.matchMaterial(part.block)!! }
        begin(farm, hut)
        server.pluginManager.registerEvents(
            object : Listener {
                @EventHandler
                fun on(event: BlockBreakEvent) {
                    changed += event.block to event.player
                    event.isCancelled = refuses(event.block)
                }

                @EventHandler
                fun on(event: BlockGrowEvent) {
                    grown += event.block
                    event.isCancelled = refuses(event.block)
                }

                @EventHandler
                fun on(event: BlockPlaceEvent) {
                    changed += event.block to event.player
                    event.isCancelled = refuses(event.block)
                }
            },
            plugin,
        )
    }

    private fun useFarms(vararg levels: Blueprint) {
        val made = object : Feature {
            override val designs = levels.toList()
            override val workplaces = FarmFeature.workplaces
        }
        Features.use(Features.standard.filter { it !== FarmFeature } + made)
    }

    @AfterEach
    fun stop() {
        try {
            service.close()
        } finally {
            MockBukkit.unmock()
            Features.use(Features.standard)
        }
    }

    private fun at(x: Int, z: Int) = BlockPosition(world.key.toString(), x, 70, z)

    private fun building(type: String, corner: BlockPosition) =
        Building(UUID.randomUUID(), colony.id, type, 1, corner, Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)

    private fun begin(vararg buildings: Building) {
        if (::service.isInitialized) service.close()
        val storage = MemoryStorage(colony).apply { this.buildings += buildings }
        val who = Colonist(UUID.randomUUID(), colony.id, "Name", Instant.EPOCH)
        storage.colonists += who
        storage.lives[who.id] = Life("farmer", farm.id)
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger).also { it.skills.chance = NoLuck }
        val stores = Stores(service).also { it.instead = instead }
        if (hut in buildings) world.blockAt(stores.chestOf(hut)!!).type = Material.CHEST
        val person = Person { FakeBody(it) }
        farmer = Farmer(Workshop(plugin, service, stores, colony, farm, hands, { person }, { service.workersOf(farm).singleOrNull() }) { told += it }, tendings) { wanted }
    }

    private val field get() = fieldOf(SMALL).map { world.blockAt(farm.site.at(it)) }
    private val barrel get() = inventory(farm.site.at(Cell(0, 0, 0)))
    private val chest get() = inventory(Stores(service).chestOf(hut)!!)
    private fun inventory(place: BlockPosition): Inventory = (world.blockAt(place).getState(false) as Container).inventory
    private fun Inventory.count(type: Material) = contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private fun Inventory.put(type: Material, count: Int) = assertTrue(addItem(ItemStack.of(type, count)).isEmpty())
    private fun Inventory.fill() = (0 until size).filter { getItem(it) == null }.forEach { setItem(it, ItemStack.of(Material.STONE, 64)) }

    private fun work(seconds: Int = 60) = repeat(seconds * 20 / LOOK_TICKS) {
        server.scheduler.performTicks(LOOK_TICKS.toLong())
        farmer.look()
    }

    private fun Block.grow(type: Material, vararg drops: Pair<Material, Int>) {
        this.type = type
        blockData = (blockData as Ageable).apply { age = maximumAge }
        (this as BlockMock).setDrops(drops.map { (item, count) -> ItemStack.of(item, count) })
    }

    private fun ages() = field.map { (it.blockData as Ageable).age }.toSet()

    @Test
    fun `the field of the real farm is its earth at each level`() {
        val fields = FarmFeature.designs.groupBy({ it.style }, { fieldOf(it).size })
        val large = List(5) { 80 }
        assertEquals(mapOf("standard" to large, "medieval" to large, "nordic" to large, "small" to listOf(33, 47, 47, 47)), fields)
        val wrong = FarmFeature.designs.flatMap { design -> fieldOf(design).filter { it in design.parts || it !in design.cells } }
        assertEquals(emptyList<Cell>(), wrong)
    }

    @Test
    fun `it tills and sows its field with wheat first, one seed for each place, and touches nothing else`() {
        barrel.put(Material.CARROT, 3)
        barrel.put(Material.WHEAT_SEEDS, 5)
        field.first().type = Material.SHORT_GRASS
        val before = (18..27).flatMap { x -> (18..25).flatMap { z -> (69..72).map { world.getBlockAt(x, it, z) } } }.associateWith { it.type }
        work()
        assertEquals(mapOf(Material.WHEAT to 5, Material.CARROTS to 2), field.groupingBy { it.type }.eachCount())
        assertTrue(field.all { it.getRelative(0, -1, 0).type == Material.FARMLAND })
        assertEquals(setOf(0), ages())
        assertEquals(0 to 1, barrel.count(Material.WHEAT_SEEDS) to barrel.count(Material.CARROT))
        assertTrue(hands.isEmpty)
        val itsOwn = field.flatMap { listOf(it, it.getRelative(0, -1, 0)) }.toSet()
        assertEquals(7, field.size)
        assertEquals(emptyMap<Block, Material>(), before.filter { (block, type) -> block !in itsOwn && block.type != type })
        assertEquals(itsOwn, changed.map { it.first }.toSet())
        assertEquals(setOf<Player>(player), changed.map { it.second }.toSet())
        assertEquals("the farmer waits: the crops are growing", farmer.state)
        assertEquals("crops are growing", farmer.report.brief)
        assertEquals(emptyList<String>(), told)
    }

    @Test
    fun `its hoe wears when it tills, as a player's, and not at the harvest`() {
        barrel.put(Material.STONE_HOE, 1)
        barrel.put(Material.WHEAT_SEEDS, 7)
        work()
        assertEquals(0, barrel.count(Material.STONE_HOE))
        fun wear() = hands.tool!!.also { assertEquals(Material.STONE_HOE, it.type) }.let { (it.itemMeta as Damageable).damage }
        assertEquals(7, wear())
        field.forEach { it.grow(Material.WHEAT, Material.WHEAT to 1, Material.WHEAT_SEEDS to 1) }
        work()
        assertEquals(setOf(0), ages())
        assertEquals(7, wear())
    }

    @Test
    fun `it leaves as much wheat as others need, once, and makes bread of the rest`() {
        wanted = 7
        val rest = fieldOf(SMALL).size
        fun harvest() {
            field.forEach { it.grow(Material.WHEAT, Material.WHEAT to 2) }
            work(120)
        }
        harvest()
        assertEquals(2 * rest, barrel.count(Material.WHEAT) + 3 * (barrel.count(Material.BREAD) + chest.count(Material.BREAD)) + hands.count(Material.WHEAT))
        assertTrue(barrel.count(Material.WHEAT) in 7..9, "${barrel.count(Material.WHEAT)}")
        harvest()
        // What is there already is not left once more.
        assertTrue(barrel.count(Material.WHEAT) in 7..9, "${barrel.count(Material.WHEAT)}")
        assertEquals(4 * rest, barrel.count(Material.WHEAT) + 3 * (barrel.count(Material.BREAD) + chest.count(Material.BREAD)) + hands.count(Material.WHEAT))
        barrel.remove(Material.WHEAT)
        wanted = 0
        harvest()
        assertTrue(barrel.count(Material.WHEAT) < 3, "${barrel.count(Material.WHEAT)}")
    }

    @Test
    fun `the harvest is sown again and becomes bread, and nothing comes out of nowhere`() {
        field.forEach { it.grow(Material.WHEAT, Material.WHEAT to 1, Material.WHEAT_SEEDS to 3) }
        work()
        assertEquals(setOf(Material.WHEAT), field.map { it.type }.toSet())
        assertEquals(setOf(0), ages())
        // 7 wheat and 21 seeds: 7 seeds are sown again, and 14 kept back.
        assertEquals(2, chest.count(Material.BREAD))
        assertEquals(1 to 14, barrel.count(Material.WHEAT) to barrel.count(Material.WHEAT_SEEDS))
        assertEquals(0, chest.count(Material.WHEAT_SEEDS))
        assertTrue(hands.isEmpty)
        // The one that was left over goes into the next bread, as soon as two more are ripe.
        field.take(2).forEach { it.grow(Material.WHEAT, Material.WHEAT to 1, Material.WHEAT_SEEDS to 1) }
        work()
        assertEquals(3, chest.count(Material.BREAD))
        assertEquals(0 to 0, barrel.count(Material.WHEAT) to hands.count(Material.WHEAT))
        field.take(3).forEach { it.grow(Material.WHEAT, Material.WHEAT to 1, Material.WHEAT_SEEDS to 1) }
        work()
        assertEquals(4, chest.count(Material.BREAD))
        assertEquals(0 to 0, barrel.count(Material.WHEAT) to hands.count(Material.WHEAT))
    }

    @Test
    fun `what was planted by hand comes back as the same crop, and seeds for the next two sowings are kept back`() {
        barrel.put(Material.WHEAT_SEEDS, 20)
        field.forEach { it.grow(Material.POTATOES, Material.POTATO to 4) }
        work()
        assertEquals(setOf(Material.POTATOES), field.map { it.type }.toSet())
        // 28 potatoes, of which 7 are sown and 14 stay for the next times.
        assertEquals(14 to 7, barrel.count(Material.POTATO) to chest.count(Material.POTATO))
        assertEquals(20, barrel.count(Material.WHEAT_SEEDS))
    }

    @Test
    fun `each place of a mixed field gets the crop back that stood there, also with other seeds in the hands`() {
        val (wheat, potatoes, carrots) = field
        wheat.grow(Material.WHEAT, Material.WHEAT to 1, Material.WHEAT_SEEDS to 9)
        potatoes.grow(Material.POTATOES, Material.POTATO to 9)
        carrots.grow(Material.CARROTS, Material.CARROT to 9)
        field.drop(3).forEach { it.type = Material.TORCH }
        work()
        assertEquals(listOf(Material.WHEAT, Material.POTATOES, Material.CARROTS), field.take(3).map { it.type })
        assertEquals(listOf(0, 0, 0), field.take(3).map { (it.blockData as Ageable).age })
    }

    @Test
    fun `it puts a trampled field right, and leaves alone what is not ripe or somebody's`() {
        barrel.put(Material.WHEAT_SEEDS, 20)
        val (torch, stem, young) = field
        val stone = field[3].getRelative(0, -1, 0)
        field.forEach { it.getRelative(0, -1, 0).type = Material.FARMLAND }
        torch.type = Material.TORCH
        stem.type = Material.PUMPKIN_STEM
        young.type = Material.BEETROOTS
        stone.type = Material.STONE
        field[4].getRelative(0, -1, 0).type = Material.DIRT
        work()
        assertEquals(
            listOf(Material.TORCH, Material.PUMPKIN_STEM, Material.BEETROOTS, Material.AIR, Material.WHEAT, Material.WHEAT, Material.WHEAT), field.map { it.type },
        )
        assertEquals(Material.STONE, stone.type)
        assertEquals(17, barrel.count(Material.WHEAT_SEEDS) + hands.count(Material.WHEAT_SEEDS))
    }

    @Test
    fun `where another plugin refuses, nothing is lost and the rest of the field goes on`() {
        val ripe = field[0]
        val earth = field[1].getRelative(0, -1, 0)
        val noSowing = field[2]
        refuses = { it == ripe || it == earth || it == noSowing }
        ripe.grow(Material.WHEAT, Material.WHEAT to 1)
        barrel.put(Material.WHEAT_SEEDS, 10)
        work()
        assertEquals(listOf(Material.WHEAT, Material.AIR, Material.AIR) + List(4) { Material.WHEAT }, field.map { it.type })
        assertEquals(Material.DIRT, earth.type)
        assertEquals(6, barrel.count(Material.WHEAT_SEEDS) + hands.count(Material.WHEAT_SEEDS))
        assertTrue(farmer.state.contains("does not allow work on 3 of the blocks of the field"), farmer.state)
        val asked = changed.size
        work()
        assertEquals(asked, changed.size)
        assertEquals(1, told.size)
    }

    @Test
    fun `without seeds it says so once, and goes on when there are some`() {
        work()
        assertEquals(listOf("more seeds are needed in the barrel of the farm. Wheat seeds, carrots, potatoes or beetroot seeds will do"), told)
        assertEquals(7, farmer.lacking)
        // It does not till what it cannot sow: the earth would only dry out again.
        assertEquals(emptyList<Any>(), changed)
        barrel.put(Material.BEETROOT_SEEDS, 7)
        work()
        assertEquals(setOf(Material.BEETROOTS), field.map { it.type }.toSet())
        assertEquals(0, farmer.lacking)
    }

    @Test
    fun `without a Builder's Hut or room in its chest the food goes into the barrel, and with both full it stays in the hands`() {
        chest.fill()
        field.forEach { it.grow(Material.WHEAT, Material.WHEAT to 3, Material.WHEAT_SEEDS to 1) }
        work()
        assertEquals(7, barrel.count(Material.BREAD))
        begin(farm)
        field.forEach { it.grow(Material.WHEAT, Material.WHEAT to 3, Material.WHEAT_SEEDS to 1) }
        work()
        assertEquals(14, barrel.count(Material.BREAD))
        barrel.remove(Material.BREAD)
        barrel.fill()
        field.forEach { it.grow(Material.WHEAT, Material.WHEAT to 3, Material.WHEAT_SEEDS to 1) }
        work()
        assertEquals(7, hands.count(Material.BREAD))
        assertEquals("the farmer waits: the barrel of the Farm is full. Carrying 7 items", farmer.state)
        assertEquals(setOf(0), ages())
        barrel.setItem(26, null)
        work()
        assertEquals(7 to 0, barrel.count(Material.BREAD) to hands.count(Material.BREAD))
    }

    private fun fillWithSeeds() = repeat(barrel.size) { barrel.setItem(it, ItemStack.of(Material.WHEAT_SEEDS, 64)) }

    @Test
    fun `with a barrel full of seeds and no warehouse it goes on working, and takes no more seeds than for one sowing`() {
        fillWithSeeds()
        repeat(5) {
            field.forEach { it.grow(Material.WHEAT, Material.WHEAT to 3, Material.WHEAT_SEEDS to 3) }
            work()
            assertEquals(setOf(Material.WHEAT) to setOf(0), field.map { it.type }.toSet() to ages())
        }
        assertEquals(35, chest.count(Material.BREAD))
        assertEquals(27 * 64, barrel.count(Material.WHEAT_SEEDS))
        assertTrue(hands.count(Material.WHEAT_SEEDS) in 6..7, "${hands.contents}")
        assertEquals("the farmer waits: the crops are growing. Carrying ${hands.count(Material.WHEAT_SEEDS)} items", farmer.state)
        assertEquals(emptyList<String>(), told)
        // As soon as there is room they go in.
        barrel.setItem(0, null)
        hands.add(Material.WHEAT_SEEDS, 20)
        work()
        assertTrue(hands.isEmpty)
    }

    @Test
    fun `seeds that it has already are never thrown away, however many`() {
        fillWithSeeds()
        hands.add(Material.WHEAT_SEEDS, 300)
        field.forEach { it.grow(Material.WHEAT, Material.WHEAT to 3, Material.WHEAT_SEEDS to 3) }
        work()
        assertEquals(300 - 1, hands.count(Material.WHEAT_SEEDS) + 6)
        assertEquals(7, chest.count(Material.BREAD))
    }

    @Test
    fun `when bread finds no room because of the seeds, that is named, with what helps`() {
        fillWithSeeds()
        chest.fill()
        field.forEach { it.type = Material.WHEAT }
        hands.add(Material.BREAD, 20)
        work()
        assertEquals(listOf("the barrel of the Farm is full, with more wheat seeds than the farm needs. Take some of them out, or build a Warehouse"), told)
        instead = { _, own -> object : Store by own { override val name = "${own.name}, with the warehouse," } }
        told.clear()
        begin(farm, hut)
        // The chest is a new one.
        chest.fill()
        work()
        assertEquals(listOf("the barrel of the Farm, with the warehouse, is full, with more wheat seeds than the farm needs. Take some of them out"), told)
        assertEquals(20, hands.count(Material.BREAD))
    }

    @Test
    fun `with a warehouse the seeds stay in its own barrel too, and go there only when that is full`() {
        // The chest of the Builder's Hut stands for the warehouse.
        val house by lazy { Stock(world, hut, Stores(service).chestOf(hut)!!, "the warehouse") }
        instead = { building, own -> if (building.type == "farm") Several("the farm", own, { own.from + house }) else own }
        begin(farm, hut)
        field.forEach { it.type = Material.WHEAT }
        barrel.put(Material.WHEAT_SEEDS, 600)
        barrel.put(Material.CARROT, 14)
        work(120)
        assertEquals(600 to 0, barrel.count(Material.WHEAT_SEEDS) to chest.count(Material.WHEAT_SEEDS))
        assertEquals(14 to 0, barrel.count(Material.CARROT) to chest.count(Material.CARROT))
        hands.add(Material.WHEAT_SEEDS, 40)
        work()
        assertEquals(640 to 0, barrel.count(Material.WHEAT_SEEDS) to chest.count(Material.WHEAT_SEEDS))
        barrel.fill()
        hands.add(Material.WHEAT_SEEDS, 40)
        work()
        assertEquals(680, barrel.count(Material.WHEAT_SEEDS) + chest.count(Material.WHEAT_SEEDS))
        assertTrue(chest.count(Material.WHEAT_SEEDS) > 0)
        assertTrue(hands.isEmpty)
    }

    @Test
    fun `without seeds in its own barrel it fetches those that the colony has, one for each place`() {
        val house by lazy { Stock(world, hut, Stores(service).chestOf(hut)!!, "the warehouse") }
        instead = { building, own -> if (building.type == "farm") Several("the farm", own, { own.from + house }) else own }
        begin(farm, hut)
        chest.put(Material.WHEAT_SEEDS, 20)
        work()
        assertEquals(setOf(Material.WHEAT), field.map { it.type }.toSet())
        assertEquals(20 - 7, chest.count(Material.WHEAT_SEEDS) + barrel.count(Material.WHEAT_SEEDS) + hands.count(Material.WHEAT_SEEDS))
        assertEquals(emptyList<String>(), told)
    }

    @Test
    fun `its food stays in its own barrel when the colonists come there for it, though the Builder's Hut has room`() {
        val own by lazy { Stock(world, farm, farm.site.at(Cell(0, 0, 0)), "the farm") }
        instead = { building, store -> if (building.id == hut.id) Several("all", store, { store.from + own }, { store.into }) else store }
        begin(farm, hut)
        field.forEach { it.type = Material.WHEAT }
        hands.add(Material.BREAD, 5)
        work()
        assertEquals(5 to 0, barrel.count(Material.BREAD) to chest.count(Material.BREAD))
    }

    @Test
    fun `with two barrels it bakes where the wheat is, and puts its seeds where there is room`() {
        val two = Blueprint(
            "farm",
            listOf(listOf("B.ddd", "C.ddd", "..d~d"), listOf(".....", "....o", ".....")),
            mapOf(
                'B' to Piece(Part("barrel")),
                'C' to Piece(Part("barrel")),
                'd' to Piece(Part("dirt", alsoFine = setOf("grass_block", "farmland"))),
                '~' to Piece(Part("water"), item = "water_bucket"),
                'o' to Piece(Part("oak_planks")),
            ),
            title = "Farm",
            core = 'B',
        )
        useFarms(two)
        val place = farm.site.at(Cell(0, 0, 1))
        world.blockAt(place).type = Material.BARREL
        begin(farm, hut)
        val second = inventory(place)
        field.forEach { it.type = Material.WHEAT }
        second.put(Material.WHEAT, 2)
        barrel.fill()
        hands.add(Material.WHEAT, 1)
        hands.add(Material.WHEAT_SEEDS, 5)
        work()
        assertEquals(1, chest.count(Material.BREAD) + second.count(Material.BREAD))
        assertEquals(0, second.count(Material.WHEAT))
        assertEquals(5, second.count(Material.WHEAT_SEEDS))
        assertTrue(hands.isEmpty, "${hands.contents}")
    }

    private val water get() = world.blockAt(farm.site.at(waterOf(SMALL).single()))

    @Test
    fun `the water of a farm does not freeze, also while it goes up, and other water does`() {
        fun freezes(block: Block) = BlockFormEvent(block, block.state.apply { type = Material.ICE }).also(server.pluginManager::callEvent).isCancelled.not()
        server.pluginManager.registerEvents(FarmWater(service), plugin)
        val pond = world.getBlockAt(30, 70, 30).also { it.type = Material.WATER }
        assertEquals(false to true, freezes(water) to freezes(pond))
        assertFalse(BlockFormEvent(water, water.state.apply { type = Material.STONE }).also(server.pluginManager::callEvent).isCancelled)
        begin(farm.copy(state = BuildingState.UNDER_CONSTRUCTION), hut)
        server.pluginManager.registerEvents(FarmWater(service), plugin)
        assertFalse(freezes(water))
    }

    @Test
    fun `water that has frozen before is broken open, unless that is refused, and other ice stays`() {
        val pond = world.getBlockAt(30, 70, 30).also { it.type = Material.ICE }
        water.type = Material.ICE
        refuses = { it == water }
        work()
        assertEquals(Material.ICE, water.type)
        refuses = { false }
        work(601)
        assertEquals(Material.WATER, water.type)
        assertEquals(Material.ICE, pond.type)
        assertEquals(listOf(water to player, water to player), changed)
        assertTrue(hands.isEmpty)
    }

    @Test
    fun `a field of nine by nine around its water is sown, harvested and kept free of ice as a whole`() {
        useFarms(NINE)
        SMALL.parts.keys.forEach { world.blockAt(farm.site.at(it)).type = Material.AIR }
        NINE.parts.forEach { (cell, part) -> world.blockAt(farm.site.at(cell)).type = Material.matchMaterial(part.block)!! }
        begin(farm, hut)
        val cells = (2..10).flatMap { x -> (1..9).map { z -> Cell(x, 1, z) } } - Cell(6, 1, 5)
        val nine = cells.map { world.blockAt(farm.site.at(it)) }
        val middle = world.blockAt(farm.site.at(Cell(6, 0, 5)))
        middle.type = Material.ICE
        barrel.put(Material.WHEAT_SEEDS, 100)
        work(300)
        assertEquals(Material.WATER, middle.type)
        assertEquals(emptyList<Cell>(), cells.filter { world.blockAt(farm.site.at(it)).type != Material.WHEAT }, farmer.state)
        assertEquals(20, barrel.count(Material.WHEAT_SEEDS))
        nine.forEach { it.grow(Material.WHEAT, Material.WHEAT to 3, Material.WHEAT_SEEDS to 3) }
        work(300)
        assertEquals(setOf(Material.WHEAT to 0), nine.map { it.type to (it.blockData as Ageable).age }.toSet())
        assertEquals(80, chest.count(Material.BREAD))
        // All of it stays, without a warehouse: 20, and three from each less the one that is sown.
        assertEquals(180, barrel.count(Material.WHEAT_SEEDS))
        server.pluginManager.registerEvents(FarmWater(service), plugin)
        assertTrue(BlockFormEvent(middle, middle.state.apply { type = Material.ICE }).also(server.pluginManager::callEvent).isCancelled)
    }

    @Test
    fun `what does not fit into the chest of the Builder's Hut any more goes into the barrel`() {
        chest.fill()
        chest.setItem(0, ItemStack.of(Material.BREAD, 63))
        field.forEach { it.grow(Material.WHEAT, Material.WHEAT to 3, Material.WHEAT_SEEDS to 1) }
        work()
        assertEquals(64 to 6, chest.count(Material.BREAD) to barrel.count(Material.BREAD))
        assertTrue(hands.isEmpty)
    }

    /** Seven young crops of all kinds, and a farmer that tends them. [level] is that of the farm. */
    private fun tends(level: Int = 1) {
        tendings = ::tendingsADay
        farm = farm.copy(level = level)
        begin(farm, hut)
        val kinds = Crop.entries.map { it.block }
        field.forEachIndexed { i, block ->
            block.getRelative(0, -1, 0).type = Material.FARMLAND
            block.type = kinds[i % kinds.size]
        }
    }

    private fun stages() = field.sumOf { (it.blockData as Ageable).age }

    @Test
    fun `it brings each crop on by one stage in turn, and nothing else comes of it`() {
        tends()
        // One in 320 ticks, the first one after that time.
        work(15)
        assertEquals(0, stages())
        work(225)
        assertTrue(stages() in 13..15, "${stages()} stages in a fifth of a day")
        assertEquals(stages(), grown.size)
        assertEquals(field, grown.take(7))
        assertEquals(field.take(6), grown.drop(7).take(6))
        assertTrue(ages().max() - ages().min() <= 1, ages().toString())
        assertTrue(hands.isEmpty)
        assertEquals(0, (barrel.contents + chest.contents).filterNotNull().size)
        assertEquals(emptyList<Any>(), changed)
        assertEquals(emptyList<String>(), told)
    }

    @Test
    fun `it tends more with a hoe and at a higher level, and the hoe does not wear`() {
        assertEquals(listOf(75, 95, 115, 135, 155), (1..5).map { tendingsADay(it, false) })
        assertEquals(listOf(100, 120, 140, 160, 180), (1..5).map { tendingsADay(it, true) })
        tends()
        barrel.put(Material.WOODEN_HOE, 1)
        // The first one is due as by hand.
        work(200)
        assertTrue(stages() in 14..16, "${stages()} stages with a hoe in a sixth of a day")
        assertEquals(0, (hands.tool!!.itemMeta as Damageable).damage)
        grown.clear()
        tends(level = 3)
        work(200)
        // Not by the ages: some are ripe by then, and harvested.
        assertTrue(grown.size in 21..23, "${grown.size} stages with a hoe at level 3 in a sixth of a day")
    }

    @Test
    fun `where a crop may not grow it stays as it is, and the others get their turn`() {
        val (first) = field
        refuses = { it == first }
        tends()
        work(220)
        assertEquals(0, (first.blockData as Ageable).age)
        assertTrue(field.drop(1).all { (it.blockData as Ageable).age > 0 })
        assertTrue(grown.count { it == first } in 1..2)
        assertEquals("the farmer waits: the crops are growing", farmer.state)
        assertEquals(emptyList<String>(), told)
    }

    @Test
    fun `what it has missed it makes up for, but only for half a day`() {
        tends()
        work(1)
        server.scheduler.performTicks(72_000)
        work(60)
        // 37 for the half day, and those of the minute itself.
        assertTrue(grown.size in 37..42, "${grown.size} times")
    }

    @Test
    fun `it makes up for nothing on a field that was empty, also when it was busy with something else`() {
        tends()
        work(30)
        assertEquals(1, grown.size)
        field.forEach { it.type = Material.AIR }
        // It wants to put this away, and there is no room.
        hands.add(Material.BREAD, 20)
        chest.fill()
        barrel.fill()
        repeat(100) {
            server.scheduler.performTicks(240)
            farmer.look()
        }
        assertEquals(20, hands.count(Material.BREAD))
        chest.clear()
        field.forEach { it.type = Material.WHEAT }
        grown.clear()
        work(15)
        assertEquals(20 to 0, chest.count(Material.BREAD) to grown.size)
        work(60)
        assertTrue(grown.size in 2..4, "${grown.size} times")
    }

    @Test
    fun `when its barrel is gone it waits and keeps what it has`() {
        hands.add(Material.WHEAT, 9)
        world.blockAt(farm.site.at(Cell(0, 0, 0))).type = Material.AIR
        work()
        assertEquals(9, hands.count(Material.WHEAT))
        assertTrue(told.single().endsWith("is gone. Put a new barrel there"), told.toString())
    }

    @Test
    fun `it learns by each place that it sows and harvests, and not by sowing again what somebody pulls out`() {
        barrel.put(Material.WHEAT_SEEDS, 40)
        val learnt = Learnt(service, service.workersOf(farm).single())
        work()
        learnt.assertIs(7 * Act.CROP_PLANTED.points)
        field.forEach { it.type = Material.AIR }
        work()
        assertEquals(setOf(Material.WHEAT), field.map { it.type }.toSet())
        learnt.assertIs(7 * Act.CROP_PLANTED.points)
        field.forEach { it.grow(Material.WHEAT, Material.WHEAT to 1) }
        work()
        learnt.assertIs(14 * Act.CROP_PLANTED.points + 7 * Act.CROP_HARVESTED.points)
    }

    @Test
    fun `it learns by each crop that it tends, and by nothing that is refused`() {
        tends()
        val learnt = Learnt(service, service.workersOf(farm).single())
        work(240)
        learnt.assertIs(grown.size * Act.CROP_TENDED.points)
        assertTrue(grown.size > 0)
        refuses = { true }
        val before = learnt.points
        field.first().grow(Material.WHEAT, Material.WHEAT to 1)
        work(240)
        learnt.assertIs(before)
    }
}
