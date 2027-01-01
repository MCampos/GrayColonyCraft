package graycolonycraft.feature

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Job
import graycolonycraft.building.Look
import graycolonycraft.building.Part
import graycolonycraft.building.Piece
import graycolonycraft.building.Stores
import graycolonycraft.building.Tool
import graycolonycraft.building.Workplace
import graycolonycraft.building.blockAt
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.cook.CookFeature
import graycolonycraft.cook.Dish
import graycolonycraft.farm.Crop
import graycolonycraft.farm.FarmFeature
import graycolonycraft.farm.fieldOf
import graycolonycraft.food.FOODS
import graycolonycraft.lumber.LumberFeature
import graycolonycraft.lumber.TreeKind
import graycolonycraft.mine.MineFeature
import graycolonycraft.npc.Population
import graycolonycraft.warehouse.Warehouses
import org.bukkit.Location
import org.bukkit.Material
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

/** Two huts of makers that are in no plan, each with one barrel. */
private object Makers : Feature {
    val types = listOf("saws", "stones")
    override val designs = types.map { Blueprint(it, listOf(listOf("B.")), mapOf('B' to Piece(Part("barrel"))), title = "The $it".drop(4).replaceFirstChar(Char::uppercase), core = 'B') }
    override val workplaces = types.map { Workplace(it, Job("${it}er", "${it}er", "${it}er ", Material.BUCKET)) }
}

/** What a colony lacks, who makes it, and what a maker may use up for it. Nobody walks here: the test does what the makers would. */
internal class WantedTest {
    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var shared: Shared
    private lateinit var home: Colony
    private val storage = MemoryStorage()
    private var running: List<Running> = emptyList()
    private var asked: List<Request> = emptyList()
    private var keptTool: Material? = null
    private var keptMaterial: Material? = null
    private val asking = object : Running {
        override fun requests(colony: Colony) = asked
        override fun keepsTool(building: Building, tool: ItemStack) = tool.type == keptTool
        override fun keeps(building: Building, item: Material) = if (building.type == "saws" && item == keptMaterial) 8 else 0
    }

    @BeforeEach
    fun start() {
        Features.use(Features.standard + Makers)
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        server.scheduler.cancelTasks(plugin)
        world = object : WorldMock(Material.GRASS_BLOCK, 69) {
            override fun save() = Unit
        }
        server.addWorld(world)
        for (x in -4..4) for (z in -4..4) world.loadChunk(x, z)
        val player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 5.5)
        home = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", at(0, 8), 1, Instant.EPOCH)
        storage.stored += home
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

    private fun at(x: Int, z: Int) = BlockPosition(world.key.toString(), x, 70, z)

    private fun building(type: String, x: Int, z: Int, state: BuildingState = BuildingState.FINISHED) =
        Building(UUID.randomUUID(), home.id, type, 1, at(x, z), Look.SOUTH, state, Instant.EPOCH.plusMillis(storage.buildings.size.toLong())).also {
            storage.buildings += it
            if (state == BuildingState.FINISHED) world.blockAt(it.site.at(it.blueprint!!.core!!.cell)).type = Material.matchMaterial(it.blueprint!!.core!!.item)!!
        }

    private val saws by lazy { building("saws", 20, 0) }
    private val stones by lazy { building("stones", 30, 0) }
    private val hut by lazy { building(Blueprints.BUILDERS_HUT.name, 0, 30) }

    private fun begin(vararg buildings: Building, features: List<Feature> = emptyList()) {
        assertTrue(storage.buildings.containsAll(buildings.toList()))
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        val people = Population(plugin, service, { emptyList() }) { _, _, _ -> null }
        val stores = Stores(service)
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }, stores) { _, _, _ -> InstantBuilder }, stores, people, { running }) { _, _ -> }
        running = features.mapNotNull { it.start(shared) } + asking
        val warehouses = Warehouses(server, service, stores, shared.goods::othersFor, shared.goods::bringsItself)
        stores.instead = warehouses::storeFor
    }

    private fun inventoryOf(building: Building): Inventory = (world.blockAt(building.site.at(building.blueprint!!.core!!.cell)).getState(false) as Container).inventory
    private fun Inventory.count(type: Material) = contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private fun toMake() = shared.wanted.toMake(home).map { it.item to it.count }
    private fun ticks(count: Int) = server.scheduler.performTicks(count.toLong())
    private val twoMinutes = 2 * 60 * 20

    // ---- Who makes it

    @Test
    fun `the building that the builder is at comes first, then what is asked for, then the later orders`() {
        begin(hut, building("residence", 30, 20, BuildingState.UNDER_CONSTRUCTION), building("farm", 0, -30, BuildingState.UNDER_CONSTRUCTION), saws)
        shared.builds.resume()
        asked = listOf(Request("bread", 3, "Anna"))
        val all = shared.wanted.missing(home).requests
        assertEquals(listOf("the Residence", "Anna", "the Farm"), all.map { it.who }.distinct())
        assertTrue(all.filter { it.who != "Anna" }.all { it.to!!.id == hut.id })
        // Nobody could bring it to Anna, so it would be made again and again.
        assertEquals(listOf("the Residence", "the Farm"), shared.wanted.toMake(home).map { it.who }.distinct())
        asked = listOf(Request("bread", 3, "Anna", saws))
        assertEquals(listOf("the Residence", "Anna", "the Farm"), shared.wanted.toMake(home).map { it.who }.distinct())
    }

    @Test
    fun `all go by the time of the order, not by the day on which a house was placed`() {
        fun ordered(type: String, x: Int, z: Int, at: Long): Building {
            val new = building(type, x, z, BuildingState.UNDER_CONSTRUCTION)
            return new.copy(orderedAt = Instant.EPOCH.plusSeconds(at)).also { storage.buildings[storage.buildings.indexOf(new)] = it }
        }
        begin(hut, ordered("residence", 30, 20, at = 30), ordered("farm", 0, -30, at = 10), ordered("mine", -30, 20, at = 20))
        val turn = listOf("the Farm", "the Mine", "the Residence")
        assertEquals(turn, shared.wanted.missing(home).requests.map { it.who }.distinct())
        assertEquals(turn, shared.wanted.toMake(home).map { it.who }.distinct())
        // By this the couriers go.
        assertEquals(turn, shared.goods.orders(world, home).map { it.first().who })
    }

    @Test
    fun `for the builder nothing is made while it has no hut to bring it to`() {
        val first = building(Blueprints.BUILDERS_HUT.name, 0, 30, BuildingState.UNDER_CONSTRUCTION)
        begin(first, building("farm", 0, -30, BuildingState.UNDER_CONSTRUCTION), saws)
        assertTrue(shared.wanted.missing(home).requests.isNotEmpty())
        assertEquals(emptyList<Pair<String, Int>>(), toMake())
    }

    @Test
    fun `two makers never make the same, and what is made is not missing`() {
        begin(saws, stones)
        asked = listOf(Request("oak_fence", 12, "the pen", saws))
        val wanted = shared.wanted
        val first = wanted.promise(saws, asked[0], 8)!!
        assertEquals(listOf("oak_fence" to 4), toMake())
        // It asks with the entry that it has seen before the other one gave his word.
        val second = wanted.promise(stones, asked[0])!!
        assertEquals(8 to 4, first.count to second.count)
        assertNull(wanted.promise(stones, asked[0]))
        assertNull(wanted.promise(saws, asked[0]))
        val missing = wanted.missing(home)
        assertTrue(missing.requests.isEmpty())
        assertEquals(listOf(saws.id to 8, stones.id to 4), missing.made.map { (request, maker) -> maker.id to request.count })
        // What has come lies ready for who has asked, so nobody makes it again.
        inventoryOf(stones).addItem(ItemStack.of(Material.OAK_FENCE, 4))
        wanted.haveCome(second, 4)
        assertFalse(wanted.isOn(second))
        assertEquals(emptyList<Pair<String, Int>>(), toMake())
        wanted.end(first)
        assertEquals(listOf("oak_fence" to 8), toMake())
    }

    @Test
    fun `a word ends two minutes after the last step, and with the worker`() {
        begin(saws, stones)
        asked = listOf(Request("oak_fence", 12, "the pen", stones))
        val wanted = shared.wanted
        val promise = wanted.promise(saws, asked[0])!!
        ticks(twoMinutes - 10)
        assertTrue(wanted.goesOn(promise))
        ticks(twoMinutes)
        assertTrue(wanted.isOn(promise) && toMake().isEmpty())
        ticks(1)
        assertFalse(wanted.goesOn(promise))
        assertEquals(listOf("oak_fence" to 12), toMake())
        val next = wanted.promise(saws, asked[0])!!
        val worker = service.workerOf(saws)!!
        service.lose(worker) {}
        repeat(200) { if (service.colonistsOf(home).any { who -> who.id == worker.id }) { Thread.sleep(5); ticks(1) } }
        assertTrue(service.colonistsOf(home).none { it.id == worker.id })
        assertFalse(wanted.isOn(next), "the one who comes after him has promised nothing")
    }

    @Test
    fun `who has promised learns when it is needed no more`() {
        begin(saws, stones)
        asked = listOf(Request("oak_fence", 12, "the pen", stones))
        val promise = shared.wanted.promise(saws, asked[0])!!
        assertEquals(12, shared.wanted.stillWanted(promise))
        inventoryOf(saws).addItem(ItemStack.of(Material.OAK_FENCE, 5))
        assertEquals(7, shared.wanted.stillWanted(promise))
        asked = emptyList()
        assertEquals(0, shared.wanted.stillWanted(promise))
    }

    @Test
    fun `any tool of the kind will do, and no courier brings one for that`() {
        begin(saws, stones)
        asked = listOf(Request("wooden_axe", 1, "the lumberjack", stones, Tool.AXE), Request("iron_axe", 1, "somebody", stones, Tool.AXE), Request("oak_log", 2, "somebody", stones))
        assertNotNull(shared.wanted.promise(saws, asked[0], 1))
        assertEquals(listOf("iron_axe" to 1, "oak_log" to 2), toMake())
        assertEquals(listOf("oak_log"), shared.goods.asked(world, home).map { it.item })
    }

    @Test
    fun `the owner learns where each part of it is, and nothing is counted twice`() {
        val house = building("warehouse", -30, -30)
        begin(saws, stones, house)
        asked = listOf(Request("oak_fence", 12, "the one", saws), Request("oak_fence", 2, "the other", stones))
        inventoryOf(house).addItem(ItemStack.of(Material.OAK_FENCE, 5))
        shared.goods.onTheWay = { listOf(Goods.Load(saws, mapOf(Material.OAK_FENCE to 1))) }
        shared.wanted.promise(stones, asked[0], 4)!!
        fun words() = shared.wanted.answer(home).all.map { one -> shared.whereaboutsOf(home, one).associate { it.words to it.count } }
        val (one, other) = words()
        assertEquals(12, one.values.sum())
        assertEquals(2, other.values.sum())
        assertEquals(1, one["on the way with a courier"])
        val carried = (one.entries + other.entries).filter { "Warehouse" in it.key }
        assertEquals(5, carried.sumOf { it.value })
        assertEquals(4, (one.entries + other.entries).filter { "is making" in it.key }.sumOf { it.value })
        assertEquals(4, (one[NOBODY_HAS_IT] ?: 0) + (other[NOBODY_HAS_IT] ?: 0))
        assertEquals(4, toMake().sumOf { it.second })
        // Of itself a place knows only what it lacks.
        assertEquals(listOf(12), shared.wanted.lackingIn(home, saws, age = 0).map { it.request.count })
    }

    @Test
    fun `what lies ready is made for nobody again, and is there for one only`() {
        val third = building("fishers_hut", -30, -30)
        begin(saws, stones, third)
        asked = listOf(Request("oak_fence", 6, "the one", saws), Request("oak_fence", 6, "the other", stones), Request("wooden_axe", 1, "the one", saws, Tool.AXE), Request("wooden_axe", 1, "the other", stones, Tool.AXE))
        inventoryOf(third).addItem(ItemStack.of(Material.OAK_FENCE, 8), ItemStack.of(Material.IRON_AXE))
        assertEquals(listOf("oak_fence" to 4, "wooden_axe" to 1), toMake())
        inventoryOf(third).addItem(ItemStack.of(Material.STONE_AXE))
        assertEquals(listOf("oak_fence" to 4), toMake())
    }

    @Test
    fun `what only one of two can have is not taken away from the other`() {
        val house = building("warehouse", -30, -30)
        begin(saws, stones, house)
        keptTool = Material.IRON_AXE
        fun axes() = listOf(Request("wooden_axe", 1, "the one", saws, Tool.AXE), Request("wooden_axe", 1, "the other", stones, Tool.AXE))
        // Each has its own and gives it to nobody.
        asked = axes()
        listOf(saws, stones).forEach { inventoryOf(it).addItem(ItemStack.of(Material.IRON_AXE)) }
        assertEquals(emptyList<Any>(), toMake())
        // Now only the one has its own, and the other nothing: he cannot have that one.
        inventoryOf(stones).clear()
        assertEquals(listOf("wooden_axe" to 1), toMake())
        // One lies where both can have it. The one uses his own.
        inventoryOf(house).addItem(ItemStack.of(Material.STONE_AXE))
        assertEquals(emptyList<Any>(), toMake())
        // The same with material: each can have what lies in the hut of the other, and the first leaves to the second what lies in the Warehouse.
        listOf(saws, stones, house).forEach { inventoryOf(it).clear() }
        asked = listOf(Request("oak_fence", 4, "the one", saws), Request("oak_fence", 4, "the other", stones))
        listOf(stones, house).forEach { inventoryOf(it).addItem(ItemStack.of(Material.OAK_FENCE, 4)) }
        assertEquals(emptyList<Any>(), toMake())
        inventoryOf(house).clear()
        assertEquals(listOf("oak_fence" to 4), toMake())
        inventoryOf(saws).addItem(ItemStack.of(Material.OAK_FENCE, 4))
        assertEquals(emptyList<Any>(), toMake())
    }

    @Test
    fun `one axe in the hut of the builder is there for one of two who fetch theirs themselves, and one is made`() {
        begin(hut, saws, stones)
        asked = listOf(saws, stones).map { Request("wooden_axe", 1, "somebody", it, Tool.AXE) }
        assertEquals(listOf("wooden_axe" to 1, "wooden_axe" to 1), toMake())
        for (isCarried in listOf(false, true)) {
            shared.goods.isCarried = { isCarried }
            inventoryOf(hut).addItem(ItemStack.of(Material.IRON_AXE))
            assertEquals(listOf("wooden_axe" to 1), toMake())
            assertEquals(Material.IRON_AXE, shared.stores.of(world, saws)!!.bestTool(Tool.AXE)!!.type)
            inventoryOf(hut).clear()
        }
        // In the Warehouse he sees it and a courier brings it: still one.
        val house = building("warehouse", -30, -30)
        begin(hut, saws, stones, house)
        shared.goods.isCarried = { true }
        inventoryOf(house).addItem(ItemStack.of(Material.IRON_AXE))
        assertEquals(listOf("wooden_axe" to 1), toMake())
    }

    @Test
    fun `two huts of one trade have each their own, and share what both can have`() {
        val second = building("saws", 40, 0)
        begin(saws, second)
        keptTool = Material.IRON_AXE
        asked = listOf(saws, second).flatMap { listOf(Request("wooden_axe", 1, "somebody", it, Tool.AXE), Request("oak_fence", 4, "somebody", it)) }
        assertEquals(listOf("wooden_axe" to 1, "oak_fence" to 4, "wooden_axe" to 1, "oak_fence" to 4), toMake())
        inventoryOf(second).addItem(ItemStack.of(Material.IRON_AXE), ItemStack.of(Material.OAK_FENCE, 4))
        // The fences there are for the first one: the second asks for as many more.
        assertEquals(listOf("wooden_axe" to 1, "oak_fence" to 4), toMake())
        inventoryOf(saws).addItem(ItemStack.of(Material.IRON_AXE))
        assertEquals(listOf("oak_fence" to 4), toMake())
    }

    @Test
    fun `more is asked for than there is, so the rest is made`() {
        val house = building("warehouse", -30, -30)
        begin(saws, stones, house)
        asked = listOf(Request("oak_fence", 4, "the one", saws), Request("oak_fence", 4, "the other", stones))
        for (there in 0..9) {
            inventoryOf(house).clear()
            if (there > 0) inventoryOf(house).addItem(ItemStack.of(Material.OAK_FENCE, there))
            assertEquals(maxOf(0, 8 - there), toMake().sumOf { it.second })
        }
    }

    @Test
    fun `what is on its way is not made again, for a feature and for the builder, and only for who gets it`() {
        val house = building("warehouse", -30, -30)
        begin(hut, saws, stones, house)
        var ways = emptyList<Goods.Load>()
        shared.goods.onTheWay = { ways }
        fun fences(count: Int) = mapOf(Material.OAK_FENCE to count)
        asked = listOf(Request("oak_fence", 4, "the one", saws), Request("oak_fence", 4, "the other", stones), Request("wooden_axe", 1, "the other", stones, Tool.AXE))
        fun made() = toMake().filter { it.first == "oak_fence" || it.first == "wooden_axe" }
        ways = listOf(Goods.Load(stones, fences(4), ItemStack.of(Material.IRON_AXE)))
        assertEquals(listOf("oak_fence" to 4), made())
        ways = listOf(Goods.Load(house, fences(4), ItemStack.of(Material.IRON_AXE)))
        assertEquals(listOf("oak_fence" to 4), made())
        ways = listOf(Goods.Load(stones, fences(9)), Goods.Load(house, fences(3)))
        assertEquals(listOf("oak_fence" to 1, "wooden_axe" to 1), made())
        // The builder: what comes to his hut is for the orders, and nobody else counts on it.
        val order = building("residence", 30, 20, BuildingState.UNDER_CONSTRUCTION)
        asked = listOf(Request("oak_planks", 4, "the one", saws))
        begin(hut, saws, stones, house, order)
        shared.goods.onTheWay = { ways }
        fun planks() = toMake().filter { it.first == "oak_planks" }.sumOf { it.second }
        ways = emptyList()
        val all = planks()
        assertTrue(all > 8)
        for (count in listOf(1, 4, all - 4, all, all + 9)) for (goal in listOf(hut, house)) {
            ways = listOf(Goods.Load(goal, mapOf(Material.OAK_PLANKS to count)))
            assertEquals(maxOf(0, all - count), planks(), "$count on their way to ${goal.type}")
        }
    }

    @Test
    fun `what a maker has in his hands is promised, and what the builder has counts for his orders only`() {
        val order = building("residence", 30, 20, BuildingState.UNDER_CONSTRUCTION)
        begin(hut, saws, stones, order)
        fun planks() = toMake().filter { it.first == "oak_planks" }.sumOf { it.second }
        val all = planks()
        val hands = shared.builds.handsAt(world, hut.site)!!
        hands.add(Material.OAK_PLANKS, 3)
        assertEquals(all - 3, planks())
        // Nobody knows when he brings back what is over, so who asks does not wait for that.
        hands.add(Material.OAK_PLANKS, all)
        asked = listOf(Request("oak_planks", 2, "the one", saws))
        assertEquals(2, planks())
        val promise = shared.wanted.promise(stones, asked[0])!!
        assertEquals(0, planks())
        shared.wanted.haveCome(promise, 2)
        inventoryOf(stones).addItem(ItemStack.of(Material.OAK_PLANKS, 2))
        assertEquals(0, planks())
    }

    @Test
    fun `what a maker keeps to make something of it is there for nobody else, and what he lacks of it himself is wanted`() {
        begin(saws, stones)
        keptMaterial = Material.OAK_LOG
        inventoryOf(saws).addItem(ItemStack.of(Material.OAK_LOG, 9))
        asked = listOf(Request("oak_log", 4, "the other", stones))
        assertEquals(listOf("oak_log" to 3), toMake())
        inventoryOf(saws).clear()
        inventoryOf(stones).addItem(ItemStack.of(Material.OAK_LOG, 5))
        asked = listOf(Request("oak_log", 8, "the one", saws, usesUp = true))
        assertEquals(listOf("oak_log" to 3), toMake())
    }

    @Test
    fun `what stays in a hut because it has just come is there for nobody else`() {
        begin(saws, stones)
        inventoryOf(saws).addItem(ItemStack.of(Material.OAK_FENCE, 6))
        asked = listOf(Request("oak_fence", 4, "the other", stones))
        assertEquals(emptyList<Any>(), toMake())
        shared.goods.stays = { hut, _ -> if (hut.id == saws.id) 4 else 0 }
        assertEquals(listOf("oak_fence" to 2), toMake())
    }

    // ---- What is spoken for

    @Test
    fun `of the last log only one of two makers gets something`() {
        begin(hut, saws, stones)
        inventoryOf(hut).addItem(ItemStack.of(Material.BIRCH_LOG, 1))
        val goods = shared.goods
        assertEquals(1 to 1, goods.free(world, saws, Material.BIRCH_LOG) to goods.free(world, stones, Material.BIRCH_LOG))
        val (one, other) = goods.toUseUp(world, saws)!! to goods.toUseUp(world, stones)!!
        assertTrue(one.take("birch_log", 1))
        assertFalse(other.take("birch_log", 1))
        assertEquals(0, goods.free(world, stones, Material.BIRCH_LOG))
    }

    @Test
    fun `what an order still needs is not used up, wherever it lies, also when the order comes between the look and the hand`() {
        val order = building("residence", 30, 20, BuildingState.UNDER_CONSTRUCTION)
        begin(hut, saws, stones, order)
        val needed = order.blueprint!!.run { steps.filter { it !== core } }.count { it.item == "oak_planks" }
        assertTrue(needed > 4)
        val goods = shared.goods
        val store = goods.toUseUp(world, saws)!!
        inventoryOf(saws).addItem(ItemStack.of(Material.OAK_PLANKS, needed - 3))
        inventoryOf(hut).addItem(ItemStack.of(Material.OAK_PLANKS, 5))
        assertEquals(2, goods.free(world, saws, Material.OAK_PLANKS))
        assertEquals(2, store.count("oak_planks"))
        assertFalse(store.take("oak_planks", 3))
        assertTrue(store.take("oak_planks", 2))
        assertEquals(0, goods.free(world, saws, Material.OAK_PLANKS))
        assertEquals(needed, inventoryOf(saws).count(Material.OAK_PLANKS) + inventoryOf(hut).count(Material.OAK_PLANKS))
        // The order is gone: all of it is free.
        assertNull(shared.builds.cancel(home))
        repeat(200) { if (shared.builds.current(home) != null) { Thread.sleep(5); ticks(1) } }
        assertEquals(needed, goods.toUseUp(world, saws)!!.count("oak_planks"))
    }

    @Test
    fun `what is taken out of several chests comes whole or not at all, whatever is spoken for`() {
        val third = building("fishers_hut", -30, -30)
        begin(hut, saws, stones, third)
        val chests = listOf(saws, third, hut).map(::inventoryOf)
        val counts = listOf(0, 1, 5)
        for (a in counts) for (b in counts) for (c in counts) for (held in 0..8) for (count in 1..a + b + c + 1) {
            chests.zip(listOf(a, b, c)).forEach { (chest, there) ->
                chest.clear()
                if (there > 0) chest.addItem(ItemStack.of(Material.OAK_LOG, there))
            }
            asked = if (held == 0) emptyList() else listOf(Request("oak_log", held, "the Stones", stones))
            val taken = shared.goods.toUseUp(world, saws)!!.take("oak_log", count)
            val row = "$a, $b and $c there, $held spoken for, $count taken"
            assertEquals(count <= a + b + c - held, taken, row)
            assertEquals(a + b + c - (if (taken) count else 0), chests.sumOf { it.count(Material.OAK_LOG) }, row)
        }
    }

    @Test
    fun `what was asked for before stays for that, but not for longer than two minutes`() {
        begin(hut, saws, stones)
        asked = listOf(Request("oak_log", 6, "the Stones", stones), Request("oak_log", 4, "the Saws", saws, usesUp = true))
        inventoryOf(hut).addItem(ItemStack.of(Material.OAK_LOG, 8))
        val goods = shared.goods
        assertEquals(2, goods.free(world, saws, Material.OAK_LOG))
        // Who comes first waits for nobody.
        assertEquals(8, goods.free(world, stones, Material.OAK_LOG))
        assertEquals(listOf(stones.id to 6, saws.id to 2), goods.asked(world, home).map { it.to!!.id to it.count })
        repeat(13) {
            ticks(200)
            goods.free(world, saws, Material.OAK_LOG)
        }
        assertEquals(8, goods.free(world, saws, Material.OAK_LOG))
    }

    // ---- The hooks

    /** As it stood in Goods before the features were asked. */
    private fun keptBefore(hut: Building, item: Material): Int = when (hut.type) {
        "farm" -> if (Crop.entries.any { it.seed == item }) 2 * fieldOf(hut.design!!).size else 0
        "lumberjacks_hut" -> if (TreeKind.entries.any { it.sapling == item }) 16 else 0
        "mine" -> if (item in setOf(Material.LADDER, Material.TORCH, Material.COBBLESTONE)) 64 else 0
        "cookhouse" -> if (item in FOODS || item in Dish.ingredients || item in Dish.products || item in setOf(Material.COAL, Material.CHARCOAL)) Int.MAX_VALUE else 0
        else -> 0
    }

    /** As it stood in Survey. */
    private fun shortBefore(hut: Building, there: (Material) -> Int): Map<Material, Int> = when (hut.type) {
        "mine" -> mapOf(Material.LADDER to 16, Material.TORCH to 16, Material.COBBLESTONE to 32)
            .filter { (type, count) -> there(type) * 2 < count }.mapValues { (type, count) -> count - there(type) }
        "farm" -> {
            val field = fieldOf(hut.design!!).size
            val seeds = Crop.entries.sumOf { there(it.seed) }
            if (seeds * 2 < field) mapOf(Material.WHEAT_SEEDS to field - seeds) else emptyMap()
        }
        else -> emptyMap()
    }

    @Test
    fun `each hut keeps and runs short of what it did before its feature was asked`() {
        begin(features = listOf(FarmFeature, LumberFeature, MineFeature, CookFeature))
        val huts = Features.workplaces.keys.flatMap { type ->
            (1..4).filter { Blueprints.of(type, it) != null }.map { Building(UUID.randomUUID(), home.id, type, it, at(0, 0), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH) }
        }
        assertTrue(huts.map { it.type }.containsAll(listOf("farm", "lumberjacks_hut", "mine", "cookhouse", "builders_hut")))
        var kept = 0
        for (hut in huts) {
            for (item in Material.entries.filter { !it.isLegacy && it.isItem }) {
                val now = running.maxOf { it.keeps(hut, item) }
                assertEquals(keptBefore(hut, item), now, "${hut.type} ${hut.level} $item")
                if (now > 0) kept++
            }
            for (count in 0..80) {
                val now = running.flatMap { it.runsShortOf(hut) { count }.toList() }.toMap()
                assertEquals(shortBefore(hut) { count }, now, "${hut.type} ${hut.level} $count")
                // Or it is carried back and forth.
                for ((item, lacks) in now) assertTrue(count + lacks <= running.maxOf { it.keeps(hut, item) }, "$item")
            }
        }
        assertTrue(kept > 20)
    }
}
