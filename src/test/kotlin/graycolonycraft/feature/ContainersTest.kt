package graycolonycraft.feature

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.Hands
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Job
import graycolonycraft.building.Look
import graycolonycraft.building.Part
import graycolonycraft.building.Piece
import graycolonycraft.building.Site
import graycolonycraft.building.Store
import graycolonycraft.building.Stores
import graycolonycraft.building.Tool
import graycolonycraft.building.Workplace
import graycolonycraft.building.blockAt
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.npc.Population
import graycolonycraft.warehouse.WAREHOUSE
import graycolonycraft.warehouse.WarehouseFeature
import graycolonycraft.warehouse.WarehouseWith
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Container
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max

private val PIECES = mapOf('B' to Piece(Part("barrel")), 'X' to Piece(Part("chest", mapOf("type" to "single"))))

/** In one row a barrel and, five blocks on each time, a chest: the second one comes with level 2. */
private fun rowOf(type: String) = listOf("B....X.....", "B....X....X").mapIndexed { i, row ->
    Blueprint(type, listOf(listOf(row)), PIECES, title = type.replaceFirstChar(Char::uppercase), core = 'B', level = i + 1)
}

/** Two trades that are in no plan. What their workers do is up to the test. */
private object Trades : Feature {
    val types = listOf("mill", "forge")
    val jobs = HashMap<String, Trader.(World) -> Unit>()
    val hands = HashMap<String, Hands>()
    var tool: Tool? = null

    override val designs = types.flatMap(::rowOf)
    override val workplaces = types.map { Workplace(it, Job("${it}er", "${it}er", "${it}er ", Material.BUCKET)) }

    override fun start(shared: Shared): Running {
        val byHand = ByHand(shared)
        val crews = types.map { type ->
            byHand.with(Crew(shared, type) { place -> Trader(place).also { hands[type] = place.hands; byHand.add(place.building, it) } })
        }
        return object : Running {
            override fun stateOf(building: Building) = crews.firstNotNullOfOrNull { it.stateOf(building) }
            override fun workOf(who: graycolonycraft.colony.Colonist) = crews.firstNotNullOfOrNull { it.workOf(who) }
            override fun requests(colony: Colony) = crews.flatMap { it.requests(colony) }.distinctBy { it.item to it.who }
            override fun about(colonist: graycolonycraft.colony.Colonist) = crews.flatMap { it.about(colonist) }.distinct()
            override fun keeps(building: Building, item: Material) = if (building.type == "forge" && item == Material.STRING) 4 else 0
            override fun close() = crews.forEach { it.close() }
        }
    }

    class Trader(at: Workshop) : Labourer(at) {
        override val doing = "it works"
        override val tool get() = Trades.tool
        override fun work(world: World, owner: Player) = jobs[at.building.type]?.invoke(this, world) ?: throw Waits("there is nothing to do")
        fun bring(world: World) {
            if (hands.isEmpty) throw Waits("it has nothing") else deliver(world, store(world))
        }

        fun get(world: World, item: String, count: Int) {
            if (fetch(world, store(world), item, count)) throw Waits("it has all")
        }
    }
}

/**
 * Workers and the containers of their hut, of the warehouse and of another hut. The bodies are fakes that walk straight to where they go. After each
 * tick [look] sees which containers have changed: somebody has to stand there, and nothing may be there twice or be gone.
 */
internal class ContainersTest {
    private inner class FakeBody(start: Location) : Body {
        var at: Location? = start.clone()
        var target: Location? = null
        override val location get() = at?.clone()
        override val walking get() = target != null
        override fun walkTo(place: Location, slowly: Boolean) {
            if (!slowly) walks++
            target = place.clone()
        }

        override fun putAt(place: Location) {
            target = null
            at = place.clone()
            puts++
        }

        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit
        override fun remove() {
            at = null
        }

        fun tick() {
            val to = target ?: return
            val way = to.toVector().subtract((at ?: return).toVector())
            if (way.length() < 0.01) target = null else at!!.add(way.multiply(minOf(0.25, way.length()) / way.length()))
        }
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var people: Population
    private lateinit var shared: Shared
    private lateinit var colony: Colony
    private var running: List<Running> = emptyList()
    private val storage = MemoryStorage()
    private val bodies = mutableListOf<FakeBody>()
    private var walks = 0
    private var puts = 0

    /** Each container that something came out of or went into, as the workers did it, one after the other. */
    private val visits = mutableListOf<BlockPosition>()
    private var before: Map<BlockPosition, Map<Material, Int>> = emptyMap()
    private var total: Map<Material, Int> = emptyMap()

    @BeforeEach
    fun start() {
        Trades.jobs.clear()
        Trades.hands.clear()
        Trades.tool = null
        Features.use(Features.standard - WarehouseFeature + WarehouseWith(rowOf(WAREHOUSE)) + Trades)
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        // Its own crews know nothing of the buildings here.
        server.scheduler.cancelTasks(plugin)
        world = object : WorldMock(Material.GRASS_BLOCK, 69) {
            // The mock cannot save.
            override fun save() = Unit
        }
        server.addWorld(world)
        for (x in -4..4) for (z in -4..4) world.loadChunk(x, z)
        player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 5.5)
        colony = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", at(0, 8), 1, Instant.EPOCH)
        storage.stored += colony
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

    /** With its containers, those of the last level too. */
    private fun building(type: String, x: Int, z: Int, level: Int = 1, state: BuildingState = BuildingState.FINISHED) =
        Building(UUID.randomUUID(), colony.id, type, level, at(x, z), Look.SOUTH, state, Instant.EPOCH).also { building ->
            storage.buildings += building
            for ((cell, part) in building.blueprint!!.parts) if (part.block in setOf("chest", "barrel")) {
                world.blockAt(building.site.at(cell)).type = Material.matchMaterial(part.block)!!
            }
        }

    private val mill by lazy { building("mill", 0, 0) }
    private val forge by lazy { building("forge", 0, -30) }
    private val warehouse by lazy { building(WAREHOUSE, 0, 30) }

    private fun begin(vararg buildings: Building) {
        assertTrue(storage.buildings.containsAll(buildings.toList()))
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        people = Population(plugin, service, { running.flatMap { it.activities } }) { _, _, place -> FakeBody(place).also { bodies += it } }
        val stores = Stores(service)
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }, stores) { _, _, _ -> InstantBuilder }, stores, people, { running }) { _, _ -> }
        running = listOf(Trades, Features.all.single { it is WarehouseWith }).map { it.start(shared)!! }
        stores.instead = { building, own -> running.fold(own) { store, one -> one.storeFor(building, store) } }
        people.start()
        counted()
    }

    /** The containers of [building], its core first. */
    private fun places(building: Building) = building.blueprint!!.parts.filterValues { it.block in setOf("chest", "barrel") }.keys
        .sortedBy { it != building.blueprint!!.core!!.cell }.map(building.site::at)

    private fun inside(place: BlockPosition): Inventory? = when (val state = world.blockAt(place).getState(false)) {
        is org.bukkit.block.Chest -> state.blockInventory
        is Container -> state.inventory
        else -> null
    }

    private fun boxes(building: Building) = places(building).map { inside(it)!! }
    private fun Inventory.count(type: Material) = contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private fun Inventory.fill() = (0 until size).filter { getItem(it) == null }.forEach { setItem(it, ItemStack.of(Material.STONE, 64)) }
    private fun handsOf(building: Building) = Trades.hands[building.type] ?: Hands()
    private fun counts(building: Building, type: Material) = boxes(building).map { it.count(type) }
    private fun messages() = generateSequence { player.nextComponentMessage() }.map { PlainTextComponentSerializer.plainText().serialize(it) }.toList()

    private fun inBoxes() = storage.buildings.flatMap(::places).associateWith { place ->
        inside(place)?.contents.orEmpty().filterNotNull().groupBy { it.type }.mapValues { (_, stacks) -> stacks.sumOf { it.amount } }
    }

    private fun all(): Map<Material, Int> {
        val inHands = Trades.hands.values.flatMap { hands -> hands.contents.toList() + listOfNotNull(hands.tool?.let { it.type to 1 }) }
        return (inBoxes().values.flatMap { it.toList() } + inHands).groupBy({ it.first }, { it.second }).mapValues { (_, counts) -> counts.sum() }
    }

    /** From here on nothing may come or go: call it again after the test has changed something itself. */
    private fun counted() {
        before = inBoxes()
        total = all()
    }

    private fun look() {
        val now = inBoxes()
        for ((place, inside) in now) {
            if (inside == before[place]) continue
            visits += place
            assertTrue(
                bodies.any { body -> body.at?.let { max(abs(it.x - place.x - 0.5), abs(it.z - place.z - 0.5)) < 2.0 } == true },
                "somebody reached into $place from afar: ${bodies.map { it.at }}",
            )
        }
        before = now
        assertEquals(total, all())
    }

    private fun ticks(count: Int) = repeat(count) {
        server.scheduler.performOneTick()
        bodies.forEach { it.tick() }
        look()
    }

    private fun until(what: String, seconds: Int = 120, done: () -> Boolean) {
        repeat(seconds * 20) { if (done()) return else ticks(1) }
        assertTrue(done(), "$what: ${storage.buildings.map { b -> running.firstNotNullOfOrNull { it.stateOf(b) } }}")
    }

    /** So that it has a way before it: it stands at the warehouse then. */
    private fun sendToWarehouse() {
        boxes(warehouse)[1].addItem(ItemStack.of(Material.COAL))
        counted()
        Trades.jobs["mill"] = { get(it, "coal", 1) }
        until("it is at the warehouse") { handsOf(mill).count(Material.COAL) == 1 }
        visits.clear()
    }

    private fun walkingTo(building: Building) = bodies.any { body ->
        val to = body.target ?: return@any false
        places(building).any { max(abs(to.x - it.x - 0.5), abs(to.z - it.z - 0.5)) < 2 } && to.distance(body.at!!) in 1.0..4.0
    }

    // ---- Which container

    @Test
    fun `it fills the containers of its hut one after the other, then the warehouse, and never what a player has put beside them`() {
        begin(mill, warehouse)
        val (barrel, chest) = boxes(mill)
        barrel.fill()
        barrel.setItem(0, null)
        chest.fill()
        chest.setItem(3, null)
        // Once inside the box of the hut, once beside it.
        val own = listOf(at(-3, 0), at(1, 1)).onEach { world.blockAt(it).type = Material.CHEST }
        counted()
        ticks(4)
        handsOf(mill).add(Material.OAK_LOG, 150)
        counted()
        Trades.jobs["mill"] = { bring(it) }
        until("all is put away") { handsOf(mill).isEmpty }
        assertEquals(listOf(64, 64) to listOf(22, 0), counts(mill, Material.OAK_LOG) to counts(warehouse, Material.OAK_LOG))
        assertEquals(places(mill) + places(warehouse).first(), visits)
        own.forEach { assertTrue(inside(it)!!.isEmpty) }
        assertEquals(0, puts)
    }

    @Test
    fun `it is full only when all are, and that is told once`() {
        begin(mill, warehouse)
        (boxes(mill) + boxes(warehouse)).forEach { it.fill() }
        counted()
        ticks(4)
        handsOf(mill).add(Material.OAK_LOG, 10)
        counted()
        Trades.jobs["mill"] = { bring(it) }
        ticks(400)
        assertEquals(1, messages().count { "the barrel of the Mill, with the warehouse, is full" in it })
        assertEquals(10, handsOf(mill).count(Material.OAK_LOG))
        boxes(mill)[1].setItem(7, null)
        counted()
        until("there is room") { handsOf(mill).isEmpty }
        assertEquals(listOf(0, 10), counts(mill, Material.OAK_LOG))
    }

    @Test
    fun `it takes out of its own hut first, then the warehouse, then what another hut has to spare`() {
        begin(mill, forge, warehouse)
        val string = ItemStack.of(Material.STRING, 3)
        listOf(boxes(mill)[0], boxes(mill)[1], boxes(warehouse)[1], boxes(forge)[0], boxes(forge)[1]).forEach { it.addItem(string.clone()) }
        counted()
        Trades.jobs["mill"] = { get(it, "string", 11) }
        until("it has them") { handsOf(mill).count(Material.STRING) == 11 }
        assertEquals(places(mill) + places(warehouse)[1] + places(forge)[0], visits)
        // The forge keeps four, and has them in its last ones.
        assertEquals(listOf(1, 3), counts(forge, Material.STRING))
        val left = shared.stores.of(world, mill)!!
        assertEquals(0, left.count("string"))
        assertTrue(!left.take("string", 1))
    }

    @Test
    fun `while somebody carries the goods all of it is seen, and nobody brings his own to the warehouse`() {
        begin(mill, forge, warehouse)
        boxes(forge)[0].addItem(ItemStack.of(Material.STRING, 9))
        shared.goods.isCarried = { it.id == colony.id }
        val store = shared.stores.of(world, mill)!!
        assertEquals(5, store.count("string"))
        assertEquals(9, shared.stores.of(world, forge)!!.count("string"))
        assertEquals(places(mill), store.into.map { it.chest })
        assertEquals("the barrel of the Mill, which the courier empties,", store.name)
        // Full of what the hut keeps: nobody can make room there.
        boxes(forge).forEach { it.fill() }
        boxes(forge).forEach { box -> box.contents.indices.filter { box.getItem(it)?.type == Material.STONE }.forEach { box.setItem(it, ItemStack.of(Material.IRON_AXE)) } }
        boxes(forge)[0].setItem(0, ItemStack.of(Material.STRING, 4))
        assertEquals(places(forge) + places(warehouse), shared.stores.of(world, forge)!!.into.map { it.chest })
        shared.goods.isCarried = { false }
        assertEquals(places(mill) + places(warehouse), shared.stores.of(world, mill)!!.into.map { it.chest })
    }

    @Test
    fun `what another hut has to spare is neither a tool nor something of a player's, and nothing is put there`() {
        begin(mill, forge, warehouse)
        boxes(forge)[0].addItem(ItemStack.of(Material.IRON_AXE), ItemStack.of(Material.STRING, 9).apply { addUnsafeEnchantment(Enchantment.SHARPNESS, 1) })
        val store = shared.stores.of(world, mill)!!
        assertNull(store.bestTool(Tool.AXE))
        assertNull(store.takeTool(Tool.AXE))
        assertEquals(0, store.count("string"))
        assertEquals(emptyMap<Material, Int>(), store.contents())
        (boxes(mill) + boxes(warehouse)).forEach { it.fill() }
        assertEquals(5, store.put(Material.COAL, 5))
        assertTrue(!store.hasRoom() && !store.putTool(ItemStack.of(Material.IRON_AXE)))
    }

    @Test
    fun `what a hut keeps for its worker is kept once, out of all its containers together`() {
        begin(mill, forge, warehouse)
        boxes(forge).take(2).forEach { it.addItem(ItemStack.of(Material.STRING, 6)) }
        val store = shared.stores.of(world, mill)!!
        assertEquals(12 - 4, store.count("string"))
        assertFalse(store.take("string", 9))
        assertTrue(store.take("string", 8))
        assertEquals(listOf(0, 4), counts(forge, Material.STRING).take(2))
        assertEquals(0, store.count("string"))
    }

    @Test
    fun `while its hut goes up it uses the containers of the level below, and the new one afterwards`() {
        val rising = building("mill", 0, 0, 2, BuildingState.UNDER_CONSTRUCTION)
        begin(rising, warehouse)
        val (barrel, chest, new) = boxes(rising)
        barrel.fill()
        new.addItem(ItemStack.of(Material.STRING, 5))
        counted()
        ticks(4)
        handsOf(rising).add(Material.OAK_LOG, 5)
        counted()
        Trades.jobs["mill"] = { bring(it) }
        until("it is put away") { handsOf(rising).isEmpty }
        assertEquals(5 to 0, chest.count(Material.OAK_LOG) to new.count(Material.OAK_LOG))
        assertEquals(0, shared.stores.of(world, rising)!!.count("string"))
        service.replace(rising.copy(state = BuildingState.FINISHED)) { }
        repeat(500) { if (shared.stores.of(world, rising)!!.count("string") == 0) Thread.sleep(5).also { ticks(1) } }
        assertEquals(5, shared.stores.of(world, rising)!!.count("string"))
    }

    // ---- What changes on the way

    @ParameterizedTest
    @ValueSource(strings = ["emptied", "gone"])
    fun `when the container is emptied or gone on the way, it takes from the next one`(what: String) {
        begin(mill, warehouse)
        sendToWarehouse()
        boxes(mill)[0].addItem(ItemStack.of(Material.STRING, 5))
        boxes(warehouse)[1].addItem(ItemStack.of(Material.STRING, 5))
        counted()
        Trades.jobs["mill"] = { get(it, "string", 5) }
        until("it is on its way") { walkingTo(mill) }
        if (what == "gone") world.blockAt(places(mill)[0]).type = Material.AIR else boxes(mill)[0].clear()
        counted()
        until("it has them") { handsOf(mill).count(Material.STRING) == 5 }
        assertEquals(listOf(places(warehouse)[1]), visits)
    }

    @ParameterizedTest
    @ValueSource(strings = ["filled", "gone"])
    fun `when the container is filled or gone on the way, it puts into the next one`(what: String) {
        begin(mill, warehouse)
        sendToWarehouse()
        handsOf(mill).add(Material.OAK_LOG, 30)
        counted()
        Trades.jobs["mill"] = { bring(it) }
        until("it is on its way") { walkingTo(mill) }
        if (what == "gone") world.blockAt(places(mill)[0]).type = Material.AIR else boxes(mill)[0].fill()
        counted()
        until("all is put away") { handsOf(mill).isEmpty }
        assertEquals(listOf(places(mill)[1]), visits)
    }

    @Test
    fun `of two who want the last piece one gets it, and the other waits and does not walk to and fro`() {
        begin(mill, forge, warehouse)
        boxes(warehouse)[0].addItem(ItemStack.of(Material.BREAD))
        counted()
        for (type in Trades.types) Trades.jobs[type] = { get(it, "bread", 1) }
        until("one has it") { Trades.hands.values.sumOf { it.count(Material.BREAD) } == 1 }
        ticks(100)
        walks = 0
        ticks(20 * 60)
        val states = listOf(mill, forge).map { running[0].stateOf(it)!! }
        assertEquals(1, states.count { "not enough bread" in it }, "$states")
        assertEquals(1, states.count { "it has all" in it }, "$states")
        // Whoever has nothing to do may stroll, but nobody goes to a container.
        assertEquals(0, walks)
        assertEquals(1, visits.size)
    }

    // ---- Tools

    private fun pickaxe(type: Material, damage: Int = 0, precious: Boolean = false) = ItemStack.of(type).apply {
        editMeta { (it as Damageable).damage = damage }
        if (precious) addUnsafeEnchantment(Enchantment.EFFICIENCY, 1)
    }

    @Test
    fun `a tool that it does not use any more goes into its own hut, not into the warehouse`() {
        Trades.tool = Tool.PICKAXE
        begin(mill, warehouse)
        counted()
        ticks(4)
        handsOf(mill).tool = pickaxe(Material.DIAMOND_PICKAXE, Material.DIAMOND_PICKAXE.maxDurability - 1, precious = true)
        counted()
        until("it is back") { handsOf(mill).tool == null }
        assertEquals(1, counts(mill, Material.DIAMOND_PICKAXE)[0])
        assertEquals(places(mill).take(1), visits)
        assertEquals(1, messages().count { it.startsWith("The miller has put the diamond pickaxe back into the Mill: it is almost broken") })
        ticks(400)
        assertEquals(1, visits.size)
    }

    @Test
    fun `what a crew warns of is still said when it is asked who works by hand`() {
        begin(mill)
        val crew = object : Running {
            override fun warning(world: World, site: Site, blueprint: Blueprint, colony: Colony) = "it is too near"
        }
        assertEquals("it is too near", ByHand(shared).with(crew).warning(world, mill.site, mill.blueprint!!, colony))
    }

    @Test
    fun `an old tool that finds no place after all stays in its hand`() {
        Trades.tool = Tool.PICKAXE
        begin(mill, warehouse)
        val instead = shared.stores.instead
        shared.stores.instead = { building, own ->
            val all = instead(building, own)
            object : Store by all {
                // They have room, and take nothing.
                override val into get() = all.into.map { one -> object : Store by one { override fun putTool(tool: ItemStack) = false } }
            }
        }
        ticks(4)
        val old = pickaxe(Material.DIAMOND_PICKAXE, Material.DIAMOND_PICKAXE.maxDurability - 1, precious = true)
        handsOf(mill).tool = old
        counted()
        ticks(200)
        assertEquals(old, handsOf(mill).tool)
        assertEquals(0, world.entities.count { it is org.bukkit.entity.Item })
        assertTrue(messages().none { "has brought" in it })
    }

    @Test
    fun `without a warehouse it fetches what another hut has to spare`() {
        begin(mill, forge)
        boxes(forge)[0].addItem(ItemStack.of(Material.STRING, 9))
        counted()
        Trades.jobs["mill"] = { get(it, "string", 5) }
        until("it has them") { handsOf(mill).count(Material.STRING) == 5 }
        assertEquals(places(forge).take(1), visits)
        assertEquals(4, boxes(forge)[0].count(Material.STRING))
    }

    @Test
    fun `for a better tool in the warehouse it first puts its own one into its hut`() {
        Trades.tool = Tool.PICKAXE
        begin(mill, warehouse)
        boxes(mill)[0].addItem(pickaxe(Material.STONE_PICKAXE))
        counted()
        until("it has one") { handsOf(mill).tool != null }
        boxes(warehouse)[1].addItem(pickaxe(Material.DIAMOND_PICKAXE))
        counted()
        until("it has the better one") { handsOf(mill).tool?.type == Material.DIAMOND_PICKAXE }
        assertEquals(1, counts(mill, Material.STONE_PICKAXE)[0])
        assertEquals(listOf(places(mill)[0], places(mill)[0], places(warehouse)[1]), visits)
        ticks(400)
        assertEquals(3, visits.size)
    }

    @Test
    fun `with no room at home the old tool goes where the better one was`() {
        Trades.tool = Tool.PICKAXE
        begin(mill, warehouse)
        counted()
        ticks(4)
        handsOf(mill).tool = pickaxe(Material.STONE_PICKAXE)
        boxes(mill).forEach { it.fill() }
        boxes(warehouse)[0].addItem(pickaxe(Material.IRON_PICKAXE))
        boxes(warehouse)[0].fill()
        counted()
        until("it has the better one") { handsOf(mill).tool?.type == Material.IRON_PICKAXE }
        assertEquals(listOf(1, 0), counts(warehouse, Material.STONE_PICKAXE))
        assertEquals(0, world.entities.count { it is org.bukkit.entity.Item })
    }

    @Test
    fun `without a tool it works by hand and says so once, until it has had one`() {
        Trades.tool = Tool.PICKAXE
        begin(mill, warehouse)
        val said = "The miller has no pickaxe and digs by hand, which is slow. Put one into the barrel of the Mill."
        fun asked() = running[0].requests(colony).filter { it.who.startsWith("the Mill") }.map { it.item to it.count }
        fun about() = service.workerOf(mill)!!.let(running[0]::about)
        ticks(20 * 180)
        assertEquals(listOf(said), messages())
        assertEquals(listOf("wooden_pickaxe" to 1), asked())
        assertEquals(listOf("By hand: no pickaxe"), about())
        // A courier brings no tools yet.
        assertEquals(emptyList<String>(), shared.goods.lacking(world, colony).map { it.item })

        boxes(mill)[1].addItem(pickaxe(Material.IRON_PICKAXE))
        counted()
        until("it has one") { handsOf(mill).tool != null }
        assertEquals(emptyList<Any>() to emptyList<String>(), asked() to about())
        ticks(400)
        assertEquals(emptyList<String>(), messages())

        handsOf(mill).tool = null
        counted()
        ticks(20 * 60)
        assertEquals(listOf(said), messages())
    }

    // ---- What others can ask about it

    private fun now(building: Building) = running[0].workOf(service.workerOf(building)!!)!!

    @Test
    fun `who asks what somebody does gets it from the hut where it works, with its tool`() {
        begin(mill, forge)
        Trades.tool = Tool.AXE
        Trades.jobs["mill"] = { }
        boxes(forge)[0].addItem(ItemStack.of(Material.STONE_AXE))
        counted()
        until("it has its axe") { handsOf(forge).tool != null }
        ticks(400)
        assertEquals("it works", now(mill).state)
        assertEquals("the forgeer waits: there is nothing to do", now(forge).state)
        assertEquals(null to Material.STONE_AXE, now(mill).tool to now(forge).tool?.type)
        assertEquals("Miller: no axe" to "Put an axe into the Mill", now(mill).needs!!.let { it.brief to it.todo })
        assertEquals("The miller has no axe and works by hand, which is slow.", now(mill).needs!!.words)
        assertFalse(now(mill).needs!!.stops)
        // It has nothing to do, but the owner cannot help that.
        assertEquals(null, now(forge).needs)
        val others = service.colonistsOf(colony).filter { it.id !in listOf(mill, forge).map { hut -> service.workerOf(hut)!!.id } }
        assertTrue(others.isNotEmpty() && others.all { running[0].workOf(it) == null })
    }

    @Test
    fun `what it needs says what to do, and is over as soon as it is done`() {
        begin(mill)
        Trades.jobs["mill"] = { get(it, "string", 5) }
        boxes(mill)[0].addItem(ItemStack.of(Material.STRING, 2))
        counted()
        ticks(60)
        val needs = now(mill).needs!!
        assertEquals("Miller: no string" to "Put 5 string into the Mill", needs.brief to needs.todo)
        assertTrue(needs.stops)
        assertTrue(needs.words.startsWith("The miller waits: there is not enough string in the barrel of the Mill") && needs.words.endsWith(": 5 needed."), needs.words)
        boxes(mill)[0].addItem(ItemStack.of(Material.STRING, 3))
        counted()
        until("it has them") { handsOf(mill).count(Material.STRING) == 5 }
        ticks(60)
        assertEquals(null, now(mill).needs)
        boxes(mill).forEach { it.fill() }
        counted()
        Trades.jobs["mill"] = { bring(it) }
        ticks(60)
        assertEquals("Miller: no room" to "Make room in the Mill", now(mill).needs!!.let { it.brief to it.todo })
    }

    @Test
    fun `what somebody has worked for counts as brought, and what it fetches from another hut does not`() {
        begin(mill, forge, warehouse)
        val brought = mutableListOf<String>()
        shared.stores.brought = { id, type, count -> brought += "${id == colony.id} $type $count" }
        boxes(forge)[0].addItem(ItemStack.of(Material.STRING, 9))
        counted()
        Trades.jobs["mill"] = { get(it, "string", 5) }
        until("it has them") { handsOf(mill).count(Material.STRING) == 5 }
        Trades.jobs["mill"] = { bring(it) }
        until("all is put away") { handsOf(mill).isEmpty }
        assertEquals(emptyList<String>(), brought)
        handsOf(mill).add(Material.OAK_LOG, 7)
        counted()
        until("this too") { handsOf(mill).isEmpty }
        assertEquals(listOf("true OAK_LOG 7"), brought)
    }

    @Test
    fun `work rests for each building by itself, by the same rule as for its worker`() {
        begin(mill, forge)
        Trades.jobs["mill"] = { }
        Trades.jobs["forge"] = { }
        fun why() = listOf(mill, forge).map { server.whyPaused(service, colony, it) }
        fun rests() = listOf(mill, forge).map { now(it).state.substringAfter(" waits: ", "") }
        ticks(60)
        assertEquals(listOf(null, null), why())
        assertEquals(listOf("", ""), rests())
        val far = forge.site.at(forge.blueprint!!.core!!.cell)
        world.unloadChunk(far.x shr 4, far.z shr 4)
        ticks(60)
        assertEquals(listOf(null, "the hut is not loaded, because nobody is near"), why())
        assertEquals(listOf("", "the hut is not loaded, because nobody is near"), rests())
        world.loadChunk(far.x shr 4, far.z shr 4)
        player.disconnect()
        ticks(60)
        assertEquals(List(2) { "you are not on the server" }, why())
        assertEquals(why(), rests())
    }
}
