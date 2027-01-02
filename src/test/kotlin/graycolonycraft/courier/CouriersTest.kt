package graycolonycraft.courier

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builder
import graycolonycraft.building.Builds
import graycolonycraft.building.Groundwork
import graycolonycraft.building.Hands
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.NobodyBuilds
import graycolonycraft.building.Job
import graycolonycraft.building.Look
import graycolonycraft.building.Part
import graycolonycraft.building.Piece
import graycolonycraft.building.Stores
import graycolonycraft.building.Tool
import graycolonycraft.building.Workplace
import graycolonycraft.building.blockAt
import graycolonycraft.building.isUsable
import graycolonycraft.building.plain
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.StoreResult
import graycolonycraft.cook.COOKHOUSE
import graycolonycraft.cook.CookFeature
import graycolonycraft.craft.SawmillFeature
import graycolonycraft.feature.Activity
import graycolonycraft.feature.Crew
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Features
import graycolonycraft.feature.Labourer
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Waits
import graycolonycraft.feature.Workshop
import graycolonycraft.fisher.FisherFeature
import graycolonycraft.guard.GuardFeature
import graycolonycraft.guard.Weapons
import graycolonycraft.npc.Population
import graycolonycraft.postbox.POSTBOX
import graycolonycraft.postbox.PostboxFeature
import graycolonycraft.postbox.orderedIn
import graycolonycraft.skill.Act
import graycolonycraft.skill.Learnt
import graycolonycraft.skill.Skill
import graycolonycraft.skill.Skills
import graycolonycraft.skill.isArmour
import graycolonycraft.skill.pointsAt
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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import kotlin.random.Random
import kotlin.math.abs
import kotlin.math.max

private val PIECES = mapOf('B' to Piece(Part("barrel")), 'X' to Piece(Part("chest", mapOf("type" to "single"))))

/** A barrel and a chest in one row. */
private fun rowOf(type: String, level: Int = 1) =
    Blueprint(type, listOf(listOf("B....X.....")), PIECES, title = type.replaceFirstChar(Char::uppercase), core = 'B', level = level)

/** What was in the hands of each worker, by the id of the building. */
private val hands = HashMap<UUID, Hands>()

/** Two trades that are in no plan, and what their workers do. */
private object Sheds : Feature {
    val types = listOf("mill", "forge", "quarry")
    val jobs = HashMap<String, Trader.(World) -> Unit>()
    val tools = HashMap<String, Tool>()

    /** The workers of this type of building are called away, as at night, at an alarm or to eat. */
    var away: String? = null
    var asked = listOf<Request>()

    override val designs = types.map(::rowOf)
    override val workplaces = types.map { Workplace(it, if (it == "quarry") Job.MINER else Job("${it}er", "${it}er", "${it}er ", Material.BUCKET)) }

    override fun start(shared: Shared): Running {
        val crews = types.map { type -> Crew(shared, type) { place -> Trader(place).also { hands[place.building.id] = place.hands } } }
        return object : Running {
            override fun stateOf(building: Building) = crews.firstNotNullOfOrNull { it.stateOf(building) }
            override fun workOf(who: Colonist) = crews.firstNotNullOfOrNull { it.workOf(who) }
            override fun requests(colony: Colony) = asked
            override val activities = listOf(object : Activity {
                override val what = "is away"
                override val priority = Activity.SLEEP
                override fun wants(who: Colonist, colony: Colony, world: World) =
                    away != null && shared.colonies.lifeOf(who).workplace?.let { id -> shared.colonies.buildingsOf(colony).find { it.id == id }?.type } == away

                override fun look(who: Colonist, body: Body?, world: World) = true
            })
            override fun keeps(building: Building, item: Material) =
                if (building.type == "forge" && item == Material.STRING || building.type == Blueprints.BUILDERS_HUT.name && item == Material.DIRT) 4 else 0
            override fun keepsTool(building: Building, tool: ItemStack) = crews.any { it.keepsTool(building, tool) }
            override fun close() = crews.forEach { it.close() }
        }
    }

    class Trader(at: Workshop) : Labourer(at) {
        override val doing = "it works"
        override val tool get() = tools[at.building.type]
        override fun work(world: World, owner: Player) = jobs[at.building.type]?.invoke(this, world) ?: throw Waits("there is nothing to do")
        fun bring(world: World) {
            if (hands.isEmpty) throw Waits("it has nothing") else deliver(world, store(world))
        }

        fun get(world: World, item: String, count: Int) {
            if (fetch(world, store(world), item, count)) throw Waits("it has all")
        }
    }
}

private object SmallHut : Feature by CourierFeature {
    override val designs = (1..5).map { rowOf(CourierFeature.TYPE, it) }
    override fun start(shared: Shared) = CourierFeature.start(shared) { hands[it.building.id] = it.hands }
}

/**
 * Couriers between the containers of small huts. The bodies are fakes that walk straight to where they go. After each tick [look] sees that whoever
 * reached into a container stands there, and that nothing is there twice or is gone.
 */
internal class CouriersTest {
    private inner class FakeBody(val name: String, start: Location) : Body {
        var at: Location? = start.clone()
        var target: Location? = null
        override val location get() = at?.clone()
        override val walking get() = target != null
        override fun walkTo(place: Location, slowly: Boolean) {
            if (!slowly) walks++
            target = place.clone()
        }

        override fun putAt(place: Location) {
            if (isStuck && name == "courier" || this === stuck) return
            target = null
            at = place.clone()
        }

        private var kept: Location? = null
        override fun attend(face: Location) {
            kept = target ?: kept
            target = null
        }

        override fun goOn() {
            target = kept
            kept = null
        }

        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit
        override fun remove() {
            at = null
        }

        fun tick() {
            if (isStuck && name == "courier" || this === stuck) return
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

    /** Couriers do not get on. */
    private var isStuck = false

    /** Who builds, when somebody does. */
    private var builder: Builder = InstantBuilder

    /** Who makes things here. Then the sum of each kind does not stay as it is. */
    private var more: List<Feature> = emptyList()

    /** This one alone does not. */
    private var stuck: FakeBody? = null

    /** Who reached into which container, one after the other. */
    private val visits = mutableListOf<Pair<String, BlockPosition>>()
    private var before: Map<BlockPosition, Map<Material, Int>> = emptyMap()
    private var total: Map<Material, Int> = emptyMap()

    /** What counts as brought into the colony today. */
    private val brought = mutableListOf<String>()

    @BeforeEach
    fun start() {
        hands.clear()
        Sheds.jobs.clear()
        Sheds.tools.clear()
        Sheds.asked = emptyList()
        Sheds.away = null
        Features.use(Features.standard - WarehouseFeature - CourierFeature + WarehouseWith(listOf(rowOf(WAREHOUSE))) + Sheds + SmallHut)
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        // Its own crews know nothing of the buildings here.
        server.scheduler.cancelTasks(plugin)
        world = object : WorldMock(Material.GRASS_BLOCK, 69) {
            // The mock cannot save.
            override fun save() = Unit
        }
        server.addWorld(world)
        for (x in -5..5) for (z in -5..5) world.loadChunk(x, z)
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

    private fun building(type: String, x: Int, z: Int, state: BuildingState = BuildingState.FINISHED, level: Int = 1, style: String = Blueprint.STYLE) =
        Building(UUID.randomUUID(), colony.id, type, level, at(x, z), Look.SOUTH, state, Instant.EPOCH, style).also { building ->
            storage.buildings += building
            if (state == BuildingState.FINISHED) for (place in places(building)) world.blockAt(place).type =
                Material.matchMaterial(building.blueprint!!.parts.getValue(building.blueprint!!.parts.keys.first { building.site.at(it) == place }).block)!!
        }

    private val mill by lazy { building("mill", 0, 0) }
    private val forge by lazy { building("forge", 0, -30) }
    private val quarry by lazy { building("quarry", 0, -30) }
    private val warehouse by lazy { building(WAREHOUSE, 0, 30) }
    private val hut by lazy { building(CourierFeature.TYPE, 30, 0) }
    private val second by lazy { building(CourierFeature.TYPE, 30, 20) }
    private val tower by lazy { building(GuardFeature.TYPE, -30, 30) }
    private val fishers by lazy { building(FisherFeature.TYPE, -30, -30) }
    private val kitchen by lazy {
        building(COOKHOUSE, -40, -40).also { new -> new.blueprint!!.parts.filterValues { it.block == "furnace" }.keys.forEach { world.blockAt(new.site.at(it)).type = Material.FURNACE } }
    }
    private val builders by lazy { building(Blueprints.BUILDERS_HUT.name, -40, 0) }

    private fun begin(vararg buildings: Building) {
        assertTrue(storage.buildings.containsAll(buildings.toList()))
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        startWork()
        counted()
    }

    /** Two couriers, who both look for something to do. A new colony has too few people for that. */
    private fun beginWithTwo(people: Int = 6, isIdle: Boolean = true) {
        storage.colonists += Colonist.NAMES.take(people).mapIndexed { i, name -> Colonist(UUID.randomUUID(), colony.id, name, Instant.EPOCH.plusSeconds(i.toLong())) }
        begin(mill, forge, warehouse, hut, second)
        if (isIdle) until("both look for work") { listOf(hut, second).all { "there is nothing to carry" in stateOf(it) } }
    }

    private fun startWork() {
        people = Population(plugin, service, { running.flatMap { it.activities } }) { who, _, place ->
            val works = service.lifeOf(who).workplace?.let { id -> storage.buildings.find { it.id == id }?.type }
            FakeBody(if (works == CourierFeature.TYPE) "courier" else works ?: "nobody", place).also { bodies += it }
        }
        val stores = Stores(service)
        stores.brought = { _, type, count -> brought += "$type $count" }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }, stores) { _, _, _ -> builder }, stores, people, { running }) { _, _ -> }
        running = listOf(Sheds, SmallHut, GuardFeature, FisherFeature, CookFeature, PostboxFeature, Features.all.single { it is WarehouseWith }).plus(more).map { it.start(shared)!! }
        stores.instead = { building, own -> running.fold(own) { store, one -> one.storeFor(building, store) } }
        people.start()
    }

    /** The containers of [building], its core first. */
    private fun places(building: Building) = building.blueprint!!.parts.filterValues { it.block in setOf("chest", "barrel") }.keys
        .sortedBy { it != building.blueprint!!.core!!.cell }.map(building.site::at)

    private fun inside(place: BlockPosition): Inventory? = when (val state = world.blockAt(place).getState(false)) {
        is org.bukkit.block.Chest -> state.blockInventory
        is Container -> state.inventory
        else -> null
    }

    private fun boxes(building: Building) = places(building).mapNotNull(::inside)
    private fun Inventory.count(type: Material) = contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private fun Inventory.fill(type: Material = Material.STONE) = (0 until size).filter { getItem(it) == null }.forEach { setItem(it, ItemStack.of(type, type.maxStackSize)) }
    private fun handsOf(building: Building) = hands[building.id] ?: Hands()
    private fun counts(building: Building, type: Material) = boxes(building).sumOf { it.count(type) }
    private fun give(building: Building, type: Material, count: Int) {
        assertTrue(boxes(building)[0].addItem(*generateSequence(count) { it - type.maxStackSize }.takeWhile { it > 0 }.map { ItemStack.of(type, minOf(it, type.maxStackSize)) }.toList().toTypedArray()).isEmpty())
    }

    private fun messages() = generateSequence { player.nextComponentMessage() }.map { PlainTextComponentSerializer.plainText().serialize(it) }.toList()
    private fun stateOf(building: Building) = running.firstNotNullOf { it.stateOf(building) }

    /** What a sign says of who works there. */
    private fun workIn(building: Building) = service.workerOf(building)!!.let { who -> running.firstNotNullOf { it.workOf(who) } }

    private fun inBoxes() = storage.buildings.filter { it.isInUse }.flatMap(::places).associateWith { place ->
        inside(place)?.contents.orEmpty().filterNotNull().groupBy { it.type }.mapValues { (_, stacks) -> stacks.sumOf { it.amount } }
    }

    private fun all(): Map<Material, Int> {
        val inHands = hands.values.flatMap { hands -> hands.contents.toList() + listOfNotNull(hands.tool?.let { it.type to 1 }) }
        return (inBoxes().values.flatMap { it.toList() } + inHands).groupBy({ it.first }, { it.second }).mapValues { (_, counts) -> counts.sum() }
    }

    /** From here on nothing may come or go: call it again after the test has changed something itself. */
    private fun counted() {
        before = inBoxes()
        total = all()
    }

    /** Everybody stands beside the building, at most two blocks away from it. To the middle of a large one that is further. */
    private var reach = 2.0

    private fun look() {
        val now = inBoxes()
        for ((place, inside) in now) {
            if (inside == before[place]) continue
            // A guard puts on what he finds elsewhere: then it lies in the chest of his tower at once.
            if (guardsGo && place in places(keep)) continue
            val who = bodies.filter { body -> body.at?.let { max(abs(it.x - place.x - 0.5), abs(it.z - place.z - 0.5)) <= reach } == true }
            assertTrue(who.isNotEmpty(), "somebody reached into $place from afar: ${bodies.map { it.name to it.at }}")
            visits += (who.singleOrNull()?.name ?: "several") to place
        }
        before = now
        if (more.isEmpty()) assertEquals(total, all())
    }

    private fun ticks(count: Int) = repeat(count) {
        server.scheduler.performOneTick()
        bodies.forEach { it.tick() }
        look()
    }

    /** A thread of its own stores the [change], in real time, and the ticks here are much shorter than in the game: so hardly any pass until it is stored. */
    private fun stored(change: ((StoreResult) -> Unit) -> Unit) {
        var result: StoreResult? = null
        change { result = it }
        repeat(10000) {
            if (result == null) {
                Thread.sleep(1)
                server.scheduler.performOneTick()
            }
        }
        assertEquals(StoreResult.STORED, result)
    }

    private fun until(what: String, seconds: Int = 180, done: () -> Boolean): Int {
        repeat(seconds * 20) { if (done()) return it else ticks(1) }
        assertTrue(done(), "$what: ${storage.buildings.map { b -> running.firstNotNullOfOrNull { it.stateOf(b) } }}")
        return seconds * 20
    }

    /** The courier does not get on, and stands at his hut. He appears near the centre, which may be beside a chest: there he would go on without a step. */
    private fun holdTheCourier() {
        until("the courier is there") { shared.goods.isCarried(colony) && bodies.any { it.name == "courier" } }
        bodies.last { it.name == "courier" }.at = Location(world, hut.corner.x + 0.5, 70.0, hut.corner.z + 2.5)
        isStuck = true
    }

    private fun placesOf(who: String) = visits.filter { it.first == who }.map { it.second }.toSet()

    private fun toolOf(type: Material, damage: Int = 0, precious: Boolean = false) = ItemStack.of(type).apply {
        editMeta { (it as Damageable).damage = damage }
        if (precious) addUnsafeEnchantment(Enchantment.EFFICIENCY, 1)
    }

    // ---- What is over goes to the warehouse

    @Test
    fun `it carries what a hut has over to the warehouse, and leaves what stays there`() {
        begin(mill, forge, warehouse, hut)
        give(mill, Material.OAK_LOG, 200)
        give(forge, Material.STRING, 20)
        counted()
        until("it brings something") { stateOf(hut).startsWith("the courier brings ") }
        assertTrue(stateOf(hut) in setOf("the courier brings 200 oak logs to the Warehouse", "the courier brings 16 string to the Warehouse"), stateOf(hut))
        val line = running[1].about(service.workerOf(hut)!!)
        assertTrue(line.any { it == stateOf(hut).removePrefix("the courier ").replaceFirstChar(Char::uppercase) }, "$line")
        until("all is there") { counts(warehouse, Material.OAK_LOG) == 200 && counts(warehouse, Material.STRING) == 16 }
        assertEquals(4, counts(forge, Material.STRING))
        assertEquals(setOf("courier"), visits.map { it.first }.toSet())
        // One way each, and no other afterwards.
        assertEquals(4, visits.size, "$visits")
        ticks(1200)
        assertEquals(4, visits.size, "$visits")
        assertEquals("the courier waits: there is nothing to carry", stateOf(hut))
        assertEquals(emptyList<String>(), messages())
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 5])
    fun `it brings things to the large Warehouse, and fetches what lies in any half of its chests`(level: Int) {
        Features.use(Features.standard - CourierFeature + Sheds + SmallHut)
        val large = building(WAREHOUSE, 0, 30, level = level, style = "large_medieval")
        reach = 10.0
        begin(mill, forge, large, hut)
        give(mill, Material.OAK_LOG, 200)
        counted()
        until("all is there") { counts(large, Material.OAK_LOG) == 200 }
        // The last half of the last chest, in the middle of the house or on its upper floor.
        boxes(large).last().addItem(ItemStack.of(Material.IRON_INGOT, 5))
        counted()
        Sheds.asked = listOf(Request("iron_ingot", 5, "the Forge", forge))
        until("the forge has it") { counts(forge, Material.IRON_INGOT) == 5 }
        assertEquals(0, counts(large, Material.IRON_INGOT))
    }

    @Test
    fun `whoever stops it on its way for a minute changes nothing, and who waits for it goes on waiting`() {
        begin(mill, forge, warehouse, hut)
        give(warehouse, Material.STRING, 30)
        counted()
        Sheds.jobs["forge"] = { get(it, "string", 20) }
        until("it is on its way") { stateOf(hut) == "the courier brings 20 string to the Forge" }
        ticks(10)
        val courier = people.personOf(service.workerOf(hut)!!)!!
        val here = courier.body!!.location
        val state = stateOf(hut)
        val before = visits.size
        // Twice: longer than anybody waits for one who does not get on.
        repeat(2) {
            courier.attend(player.eyeLocation)
            ticks(1200)
            assertEquals(here, courier.body!!.location)
            assertEquals(state to 20, stateOf(hut) to handsOf(hut).count(Material.STRING))
            assertTrue(shared.goods.isCarried(colony))
            courier.goOn()
        }
        assertEquals(before, visits.size)
        until("it is there") { handsOf(forge).count(Material.STRING) == 20 }
        assertEquals(setOf("courier"), visits.filter { it.second in places(warehouse) }.map { it.first }.toSet())
        until("it is done") { stateOf(hut) == "the courier waits: there is nothing to carry" }
        assertEquals(emptyList<String>(), messages())
    }

    @Test
    fun `a worker does not walk to the warehouse with what finds no room at home`() {
        begin(mill, warehouse, hut)
        // Long enough for the way to the warehouse, before the courier has made room.
        holdTheCourier()
        boxes(mill).forEach { it.fill() }
        handsOf(mill).add(Material.OAK_LOG, 30)
        counted()
        Sheds.jobs["mill"] = { bring(it) }
        ticks(400)
        assertEquals(30 to 0, handsOf(mill).count(Material.OAK_LOG) to visits.size, "$visits")
        assertEquals("the miller waits: the barrel of the Mill, which the courier empties, is full" to "the courier makes room", workIn(mill).run { state.substringBefore(". Carrying") to brief })
        assertEquals(null to emptyList<String>(), workIn(mill).needs to messages())
        isStuck = false
        until("it is put away") { handsOf(mill).isEmpty }
        assertTrue(placesOf("mill").all { it in places(mill) }, "$visits")
        until("the stone is there") { counts(warehouse, Material.STONE) > 0 }
    }

    @Test
    fun `a worker brings it himself when his hut is full of what has no room in the warehouse either`() {
        begin(mill, warehouse, hut)
        until("the courier works") { shared.goods.isCarried(colony) }
        boxes(mill).forEach { it.fill() }
        boxes(warehouse)[0].setItem(0, ItemStack.of(Material.OAK_LOG))
        boxes(warehouse).forEach { it.fill(Material.SHIELD) }
        handsOf(mill).add(Material.OAK_LOG, 30)
        counted()
        Sheds.jobs["mill"] = { bring(it) }
        // At once: nobody could make room, so there is nothing to wait for.
        until("it is put away", 40) { handsOf(mill).isEmpty }
        assertEquals(31, counts(warehouse, Material.OAK_LOG))
    }

    @Test
    fun `a worker with a full hut brings it himself when the courier does not get to him`() {
        begin(mill, warehouse, hut)
        holdTheCourier()
        boxes(mill).forEach { it.fill() }
        handsOf(mill).add(Material.OAK_LOG, 30)
        counted()
        Sheds.jobs["mill"] = { bring(it) }
        until("it is in the warehouse") { counts(warehouse, Material.OAK_LOG) == 30 }
        assertTrue(placesOf("mill").all { it in places(warehouse) }, "$visits")
        isStuck = false
        until("the courier works again") { shared.goods.isCarried(colony) && counts(warehouse, Material.STONE) > 0 }
    }

    @Test
    fun `a worker with a full hut brings it himself when the courier always has something more urgent to do`() {
        begin(mill, forge, warehouse, hut)
        boxes(mill).forEach { it.fill() }
        give(warehouse, Material.BREAD, 64)
        counted()
        Sheds.asked = listOf(Request("bread", 64, "the smith", forge))
        Sheds.jobs["mill"] = { bring(it) }
        val full = counts(mill, Material.STONE)
        var rounds = 0
        fun eaten() {
            if (counts(forge, Material.BREAD) < 64) return
            boxes(forge).forEach { it.remove(Material.BREAD) }
            give(warehouse, Material.BREAD, 64)
            counted()
            rounds++
        }
        until("the courier works") { shared.goods.isCarried(colony) }
        handsOf(mill).add(Material.OAK_LOG, 30)
        counted()
        repeat(2000) {
            ticks(1)
            eaten()
        }
        assertEquals(0, counts(warehouse, Material.OAK_LOG), "he leaves it to the courier for two minutes")
        until("it is in the warehouse") {
            eaten()
            assertTrue(shared.goods.isCarried(colony))
            counts(warehouse, Material.OAK_LOG) == 30
        }
        assertEquals(full, counts(mill, Material.STONE), "the courier has not been there")
        assertTrue(rounds > 2, "$rounds")
    }

    @Test
    fun `a courier who is held up between two containers takes no more than is still lacking`() {
        begin(mill, warehouse, hut)
        boxes(warehouse)[0].addItem(ItemStack.of(Material.BREAD, 5))
        boxes(warehouse)[1].addItem(ItemStack.of(Material.BREAD, 20))
        counted()
        Sheds.jobs["mill"] = { get(it, "bread", 10) }
        until("the courier has the first part") { handsOf(hut).count(Material.BREAD) > 0 }
        assertEquals(5, handsOf(hut).count(Material.BREAD))
        isStuck = true
        until("the miller has fetched it himself") { handsOf(mill).count(Material.BREAD) == 10 }
        isStuck = false
        until("the courier brings what he has") { counts(mill, Material.BREAD) > 0 }
        ticks(600)
        assertEquals(5, counts(mill, Material.BREAD))
        assertEquals(10, counts(warehouse, Material.BREAD))
    }

    @Test
    fun `nobody waits for ever for the last piece in the hands of a courier who does not get on`() {
        begin(mill, warehouse, hut)
        give(warehouse, Material.BREAD, 1)
        counted()
        Sheds.jobs["mill"] = { get(it, "bread", 1) }
        until("the courier has it") { handsOf(hut).count(Material.BREAD) == 1 }
        isStuck = true
        ticks(600)
        assertEquals("the miller waits: the courier is bringing bread", stateOf(mill))
        until("the owner reads that there is none") { "not enough bread" in stateOf(mill) }
        isStuck = false
        until("it comes all the same") { handsOf(mill).count(Material.BREAD) == 1 || counts(mill, Material.BREAD) == 1 }
    }

    @Test
    fun `nobody waits for a courier who finds no room for what he carries`() {
        begin(mill, warehouse, hut)
        give(mill, Material.OAK_LOG, 64)
        counted()
        until("it carries") { handsOf(hut).count(Material.OAK_LOG) == 64 }
        (boxes(warehouse) + boxes(hut)).forEach { it.fill(Material.SHIELD) }
        counted()
        until("he does not get on") { "there is no room for the load" in stateOf(hut) }
        assertFalse(shared.goods.isCarried(colony))
        assertEquals("Courier: no room" to "Make room in the Warehouse", workIn(hut).needs!!.let { it.brief to it.todo })
        boxes(warehouse)[1].clear()
        counted()
        until("it is put away") { counts(warehouse, Material.OAK_LOG) == 64 }
        assertTrue(shared.goods.isCarried(colony))
        assertEquals(null, workIn(hut).needs)
    }

    @Test
    fun `a hut that is almost full comes before one that is nearer`() {
        begin(mill, forge, warehouse, hut)
        give(mill, Material.OAK_LOG, 64)
        boxes(forge).forEach { it.fill() }
        counted()
        until("it fetches") { visits.isNotEmpty() }
        assertTrue(visits.first().second in places(forge), "$visits")
    }

    // ---- What somebody lacks

    @Test
    fun `it brings what a worker lacks, who waits for it and does not walk himself`() {
        begin(mill, forge, warehouse, hut)
        until("the courier works") { shared.goods.isCarried(colony) }
        give(warehouse, Material.COAL, 5)
        give(forge, Material.STRING, 9)
        counted()
        Sheds.jobs["mill"] = { if (handsOf(mill).count(Material.COAL) < 5) get(it, "coal", 5) else get(it, "string", 5) }
        until("it waits") { stateOf(mill) == "the miller waits: the courier is bringing coal" }
        assertEquals(null to "waits for the courier", workIn(mill).run { needs to brief })
        until("it has all") { handsOf(mill).count(Material.STRING) == 5 && handsOf(mill).count(Material.COAL) == 5 }
        assertTrue(placesOf("mill").all { it in places(mill) }, "$visits")
        assertEquals(4, counts(forge, Material.STRING))
        assertEquals(emptyList<String>(), messages())
    }

    @Test
    fun `when no courier comes to it within a minute or two, the worker goes himself`() {
        begin(mill, warehouse, hut)
        holdTheCourier()
        give(warehouse, Material.COAL, 5)
        counted()
        Sheds.jobs["mill"] = { get(it, "coal", 5) }
        val ticks = until("it has it", 200) { handsOf(mill).count(Material.COAL) == 5 }
        assertTrue(ticks > 1200, "$ticks")
        assertEquals(setOf("mill"), visits.map { it.first }.toSet())
        // The courier gets on again: it comes in vain, once, and there is no way to and fro.
        isStuck = false
        ticks(2400)
        assertEquals(1, visits.size, "$visits")
    }

    @Test
    fun `who waits for a courier who is on something else all the time goes himself after a minute`() {
        begin(mill, forge, warehouse, hut)
        give(forge, Material.OAK_LOG, 100)
        counted()
        until("the courier sets off for the logs") { "goes to the Forge" in stateOf(hut) }
        isStuck = true
        give(warehouse, Material.COAL, 5)
        counted()
        Sheds.jobs["mill"] = { get(it, "coal", 5) }
        val ticks = until("it has it") {
            assertTrue(shared.goods.isCarried(colony))
            handsOf(mill).count(Material.COAL) == 5
        }
        assertTrue(ticks in 1200..2000, "$ticks")
    }

    @Test
    fun `without a courier who can work all goes on as if there were no hut`() {
        begin(mill, forge, hut)
        give(forge, Material.STRING, 9)
        counted()
        Sheds.jobs["mill"] = { get(it, "string", 5) }
        val ticks = until("it has them", 60) { handsOf(mill).count(Material.STRING) == 5 }
        assertTrue(ticks < 1200)
        assertFalse(shared.goods.isCarried(colony))
        ticks(1200)
        assertEquals(1, messages().count { "the colony has no Warehouse" in it })
        assertEquals("Courier: no Warehouse" to "Build a Warehouse", workIn(hut).needs!!.let { it.brief to it.todo })
    }

    @Test
    fun `what a feature asks for is brought to where it says`() {
        begin(mill, warehouse, hut)
        give(warehouse, Material.WHEAT, 40)
        counted()
        Sheds.asked = listOf(Request("wheat", 12, "the Mill", mill))
        until("it is there") { counts(mill, Material.WHEAT) == 12 }
        Sheds.asked = emptyList()
        // It stays for a day, though nothing says that the hut keeps it.
        ticks(2400)
        assertEquals(12, counts(mill, Material.WHEAT))
        assertEquals(2, visits.size, "$visits")
    }

    @ParameterizedTest
    @ValueSource(strings = ["stuck", "called away"])
    fun `whatever keeps a courier, the worker goes himself, and nobody brings it once more`(what: String) {
        begin(mill, warehouse, hut)
        give(warehouse, Material.BREAD, 10)
        counted()
        Sheds.jobs["mill"] = { get(it, "bread", 1) }
        until("he sets off") { "goes to the Warehouse" in stateOf(hut) }
        if (what == "stuck") isStuck = true else Sheds.away = CourierFeature.TYPE
        val took = until("the worker has it") { handsOf(mill).count(Material.BREAD) == 1 }
        assertTrue(took in 1000..3000, "$took")
        assertTrue(handsOf(hut).isEmpty)
        isStuck = false
        Sheds.away = null
        ticks(3000)
        assertEquals(9 to 0, counts(warehouse, Material.BREAD) to counts(mill, Material.BREAD), "$visits")
        assertEquals("the courier waits: there is nothing to carry", stateOf(hut))
    }

    @Test
    fun `when one courier is stuck another one does it, and it is not brought twice`() {
        beginWithTwo()
        give(warehouse, Material.IRON_INGOT, 10)
        counted()
        Sheds.asked = listOf(Request("iron_ingot", 3, "the Mill", mill))
        until("one sets off") { listOf(hut, second).any { "goes to the Warehouse" in stateOf(it) } }
        stuck = bodies.single { it.name == "courier" && it.target != null }
        until("the other has brought it") { counts(mill, Material.IRON_INGOT) == 3 }
        Sheds.asked = emptyList()
        stuck = null
        ticks(3000)
        assertEquals(3 to 7, counts(mill, Material.IRON_INGOT) to counts(warehouse, Material.IRON_INGOT), "$visits")
    }

    @Test
    fun `when a courier is lost on his way, the next one does it, and only once`() {
        begin(mill, warehouse, hut)
        give(warehouse, Material.IRON_INGOT, 10)
        counted()
        Sheds.asked = listOf(Request("iron_ingot", 3, "the Mill", mill))
        until("he sets off") { "goes to the Warehouse" in stateOf(hut) }
        val first = service.workerOf(hut)!!
        stored { service.lose(first, answer = it) }
        until("the next one has brought it") { counts(mill, Material.IRON_INGOT) == 3 }
        Sheds.asked = emptyList()
        assertTrue(service.workerOf(hut)!!.id != first.id)
        ticks(3000)
        assertEquals(3 to 7, counts(mill, Material.IRON_INGOT) to counts(warehouse, Material.IRON_INGOT), "$visits")
    }

    // ---- More than one Warehouse

    @Test
    fun `it puts each thing to its like in the Warehouse, and the rest where there is most room`() {
        begin(mill, warehouse, hut)
        val (barrel, chest) = boxes(warehouse)
        barrel.addItem(ItemStack.of(Material.COBBLESTONE, 10), ItemStack.of(Material.OAK_PLANKS, 60))
        chest.addItem(ItemStack.of(Material.WHEAT, 30), ItemStack.of(Material.STRING, 1))
        give(mill, Material.WHEAT, 40)
        give(mill, Material.OAK_LOG, 64)
        give(mill, Material.OAK_PLANKS, 5)
        give(mill, Material.BREAD, 3)
        counted()
        until("all is there") { counts(mill, Material.WHEAT) + counts(mill, Material.BREAD) + counts(mill, Material.OAK_LOG) + counts(mill, Material.OAK_PLANKS) == 0 && handsOf(hut).isEmpty }
        assertEquals(listOf(70, 3, 0, 0), listOf(Material.WHEAT, Material.BREAD, Material.OAK_LOG, Material.OAK_PLANKS).map { chest.count(it) })
        assertEquals(listOf(0, 0, 64, 65), listOf(Material.WHEAT, Material.BREAD, Material.OAK_LOG, Material.OAK_PLANKS).map { barrel.count(it) })
        // Nothing that lay there was moved.
        assertEquals(listOf(Material.COBBLESTONE, Material.OAK_PLANKS), barrel.contents.take(2).map { it?.type })
    }

    @Test
    fun `when the Warehouse is sorted while it is on its way, all still comes there`() {
        begin(mill, warehouse, hut)
        give(warehouse, Material.STONE, 200)
        boxes(warehouse)[1].addItem(ItemStack.of(Material.OAK_LOG, 7), ItemStack.of(Material.STONE, 9))
        give(mill, Material.OAK_LOG, 100)
        give(mill, Material.STRING, 30)
        counted()
        until("it has something") { !handsOf(hut).isEmpty }
        ticks(60)
        fun sorts() {
            assertTrue(graycolonycraft.warehouse.Sorting(listOf(shared.stores.containersOf(world, warehouse))).write())
            counted()
        }
        sorts()
        until("a part is there") { counts(warehouse, Material.OAK_LOG) > 7 }
        sorts()
        until("all is there") { counts(warehouse, Material.OAK_LOG) == 107 && counts(warehouse, Material.STRING) == 30 }
        // And out of it, when it was sorted after the courier had set off.
        Sheds.asked = listOf(Request("string", 20, "the Mill", mill))
        until("it sets off") { "goes to the Warehouse" in stateOf(hut) }
        boxes(warehouse)[0].addItem(ItemStack.of(Material.OAK_LOG, 1))
        sorts()
        until("the string has come") { counts(mill, Material.STRING) == 20 }
    }

    /** Nearer to the Mill than the other one. */
    private val nearer by lazy { building(WAREHOUSE, 0, 14) }

    @Test
    fun `it brings things to the nearest Warehouse, and to the next one when that is full`() {
        begin(mill, warehouse, nearer, hut)
        give(mill, Material.OAK_LOG, 200)
        counted()
        until("all is there") { counts(nearer, Material.OAK_LOG) == 200 }
        assertEquals(0, counts(warehouse, Material.OAK_LOG))
        boxes(nearer).forEach { it.clear() }
        boxes(nearer).forEach { it.fill() }
        give(mill, Material.OAK_LOG, 200)
        counted()
        until("all is in the other one") { counts(warehouse, Material.OAK_LOG) == 200 }
        // Nothing goes from one to the other, also when there is room again.
        boxes(nearer).forEach { it.remove(Material.STONE) }
        counted()
        val before = visits.size
        ticks(3000)
        assertEquals(before, visits.size, "$visits")
        assertEquals("the courier waits: there is nothing to carry", stateOf(hut))
    }

    @Test
    fun `it takes things from the nearest Warehouse that has them`() {
        begin(mill, warehouse, nearer, hut)
        give(warehouse, Material.IRON_INGOT, 5)
        Sheds.asked = listOf(Request("iron_ingot", 3, "the Mill", mill))
        counted()
        until("it has come") { counts(mill, Material.IRON_INGOT) == 3 }
        Sheds.asked = emptyList()
        until("it is brought back or stays") { stateOf(hut).endsWith("nothing to carry") }
        give(nearer, Material.GOLD_INGOT, 5)
        give(warehouse, Material.GOLD_INGOT, 5)
        Sheds.asked = listOf(Request("gold_ingot", 3, "the Mill", mill))
        counted()
        until("the gold has come") { counts(mill, Material.GOLD_INGOT) == 3 }
        assertEquals(2 to 5, counts(nearer, Material.GOLD_INGOT) to counts(warehouse, Material.GOLD_INGOT))
    }

    @Test
    fun `a Warehouse that is being built is left out, and one without chests too`() {
        val rising = building(WAREHOUSE, 0, 14, BuildingState.UNDER_CONSTRUCTION)
        begin(mill, warehouse, rising, hut)
        give(mill, Material.OAK_LOG, 64)
        counted()
        until("it is in the finished one") { counts(warehouse, Material.OAK_LOG) == 64 }
        assertFalse("no Warehouse" in stateOf(hut))
    }

    @Test
    fun `when the Warehouse it walks to has gone it brings its load to the other one`() {
        begin(mill, warehouse, nearer, hut)
        give(mill, Material.OAK_LOG, 64)
        counted()
        until("it has the logs") { handsOf(hut).count(Material.OAK_LOG) == 64 }
        places(nearer).forEach { world.blockAt(it).type = Material.AIR }
        until("all is there") { counts(warehouse, Material.OAK_LOG) == 64 }
        assertEquals(emptyList<String>(), messages())
    }

    @Test
    fun `a look at Warehouses with hundreds of full chests`() {
        // All but the last layer is of chests, and the barrel is one of them.
        fun tall(layers: Int) = Blueprint(
            WAREHOUSE, List(layers) { y -> List(4) { z -> if (y == 0 && z == 0) "BXXXXXXXXX" else "XXXXXXXXXX" } }, PIECES, title = "Warehouse", core = 'B', level = layers / 3,
        )
        Features.use(Features.standard - WarehouseFeature - CourierFeature + WarehouseWith((1..4).map { tall(3 * it) }) + Sheds + SmallHut)
        val types = Material.entries.filter { type -> !type.name.startsWith("LEGACY_") && listOf("_WOOL", "_TERRACOTTA", "_CONCRETE").any(type.name::endsWith) }.take(40)
        begin(mill, warehouse, hut)
        for (level in 1..4) {
            val large = warehouse.copy(level = level)
            stored { service.replace(large, it) }
            places(large).forEachIndexed { i, place ->
                if (world.blockAt(place).type.isAir) world.blockAt(place).type = Material.CHEST
                inside(place)!!.fill(types[i % types.size])
            }
            val count = 120 * level
            var at = 0L
            fun took(what: () -> Unit): String {
                repeat(5) { what() }
                at = System.nanoTime()
                repeat(5) { what() }
                return "%.1f".format(java.util.Locale.ROOT, (System.nanoTime() - at) / 5e6)
            }
            fun look() = Survey(shared, world, colony, listOf(large), 0)
            val survey = look()
            val house = survey.all.first { it.building.type == WAREHOUSE }
            assertEquals(count * 27 * 64, house.spare.values.sum())
            assertEquals(0, house.empty)
            val looks = took { look() }
            val room = took { look().all.first { it.building.type == WAREHOUSE }.let { place -> assertEquals(0, types.count(place::hasRoom)) } }
            val fetched = took { assertEquals(count / 40 * 27 * 64, shared.goods.toFetch(world, large).sumOf { it.count(types[3].key.key) }) }
            println("COST $count full chests: survey $looks ms, with the question for 40 kinds $room ms, to fetch one kind $fetched ms")
        }
    }

    @Test
    fun `a look at the large Warehouse with each of its 120 double chests full counts each half once`() {
        Features.use(Features.standard - CourierFeature + Sheds + SmallHut)
        begin(mill, warehouse, hut)
        for (level in listOf(1, 5)) {
            val large = warehouse.copy(level = level, style = "large_standard")
            val design = large.blueprint!!
            for ((cell, part) in design.parts) if (part.block == "chest" || part.block == "barrel") {
                world.blockAt(large.site.at(cell)).type = Material.matchMaterial(part.block)!!
                world.blockAt(large.site.at(cell)).blockData = server.createBlockData(large.site.blockString(part))
            }
            stored { service.replace(large, it) }
            val types = Material.entries.filter { type -> !type.name.startsWith("LEGACY_") && listOf("_WOOL", "_TERRACOTTA").any(type.name::endsWith) }.take(20)
            places(large).forEachIndexed { i, place -> inside(place)!!.fill(types[i % types.size]) }
            val containers = 48 * level + 1
            assertEquals(containers, places(large).toSet().size)
            fun look() = Survey(shared, world, colony, listOf(large), 0).all.first { it.building.type == WAREHOUSE }
            val house = look()
            assertEquals(containers * 27 * 64, house.spare.values.sum())
            assertEquals(0, house.empty)
            repeat(20) { look() }
            val at = System.nanoTime()
            repeat(20) { look() }
            println("COST ${containers - 1} halves of the large Warehouse: survey ${"%.2f".format(java.util.Locale.ROOT, (System.nanoTime() - at) / 20e6)} ms")
        }
    }

    // ---- What needs not be made, see Goods.notReady: only what a courier brings

    @Test
    fun `a tool is made for a hut just when none gets there, by a courier or because its worker fetches it, or he would wait for ever`() {
        begin(mill, forge, warehouse, builders, hut)
        val all = Tool.entries.flatMap { kind ->
            kind.all.values.filter { it.maxDurability > 0 }.take(2).flatMap { type -> listOf(ItemStack.of(type), toolOf(type, precious = true), toolOf(type, type.maxDurability - 1, precious = true)).map { kind to it } }
        }
        assertTrue(all.size > 20)
        val ways = mutableSetOf<Triple<Boolean, Boolean, Boolean>>()
        for (isCarried in listOf(true, false)) for ((kind, tool) in all) for (place in listOf(mill, forge, warehouse, builders)) {
            shared.goods.isCarried = { isCarried }
            boxes(place)[0].addItem(tool)
            Sheds.asked = listOf(Request("something", 1, "the Mill", mill, kind))
            val isBrought = isCarried && Survey(shared, world, colony, listOf(warehouse), 0).toolsFor(mill, kind, 0.0).isNotEmpty()
            val isFetched = shared.stores.of(world, mill)!!.bestTool(kind) != null
            // Without a courier it stays in the other hut, and one that is made now would not get there either.
            val isStuck = !isCarried && place.id == forge.id && tool.isUsable
            assertEquals(isBrought || isFetched || isStuck, shared.wanted.toMake(colony).isEmpty(), "$tool in ${place.type}, carried: $isCarried")
            ways += Triple(isCarried, isBrought, isFetched)
            boxes(place)[0].clear()
        }
        // With a courier each of the four, without one he fetches it or not.
        assertEquals(6, ways.size)
    }

    @Test
    fun `who has no tool fetches the one in the hut of the builder himself, and until then none is made`() {
        Sheds.tools["mill"] = Tool.AXE
        begin(mill, warehouse, builders, hut)
        boxes(builders)[0].addItem(ItemStack.of(Material.IRON_AXE))
        counted()
        Sheds.jobs["mill"] = { throw Waits("it works") }
        fun hasIt() = handsOf(mill).tool?.type == Material.IRON_AXE
        until("he has it") {
            Sheds.asked = if (hasIt()) emptyList() else listOf(Request("wooden_axe", 1, "the Mill", mill, Tool.AXE))
            assertTrue(shared.wanted.toMake(colony).isEmpty())
            hasIt()
        }
    }

    /** Who works in the quarry has this level in its main skill. */
    private fun setLevel(level: Int) = service.skills.set(service.workerOf(quarry)!!, Skills(mapOf(Skill.STRENGTH to pointsAt(level)), Skill.FOCUS, Skill.MANA))

    private fun beginAtQuarry(level: Int, vararg tools: Material) {
        Sheds.tools["quarry"] = Tool.PICKAXE
        Sheds.jobs["quarry"] = { throw Waits("it works") }
        begin(quarry, warehouse, hut)
        setLevel(level)
        tools.forEach { boxes(warehouse)[0].addItem(ItemStack.of(it)) }
        counted()
    }

    @Test
    fun `a courier brings the best tool that its worker may use, the better one when its level is there, and it keeps that when its skill falls`() {
        beginAtQuarry(1, Material.DIAMOND_PICKAXE, Material.STONE_PICKAXE, Material.WOODEN_PICKAXE)
        until("it has the one of stone") { handsOf(quarry).tool?.type == Material.STONE_PICKAXE }
        ticks(3000)
        assertEquals(Material.STONE_PICKAXE to 1, handsOf(quarry).tool?.type to counts(warehouse, Material.DIAMOND_PICKAXE))
        assertEquals("There is a diamond pickaxe, but ${service.workerOf(quarry)!!.name} needs Strength 20 for it and has 1", workIn(quarry)!!.tooGood)
        setLevel(20)
        until("it has the one of diamond") { handsOf(quarry).tool?.type == Material.DIAMOND_PICKAXE }
        setLevel(12)
        ticks(3000)
        assertEquals(Material.DIAMOND_PICKAXE, handsOf(quarry).tool?.type)
        assertEquals(null, workIn(quarry)!!.tooGood)
    }

    @Test
    fun `nobody brings a tool that is too good, and one that will do is made`() {
        beginAtQuarry(8, Material.NETHERITE_PICKAXE, Material.DIAMOND_PICKAXE)
        val who = service.workerOf(quarry)!!.name
        ticks(60)
        until("it says so") { workIn(quarry)?.tooGood != null }
        assertEquals("There is a netherite pickaxe, but $who needs Strength 35 for it and has 8", workIn(quarry)!!.tooGood)
        ticks(3000)
        assertEquals(null, handsOf(quarry).tool)
        assertEquals("Put an iron pickaxe into the Quarry", workIn(quarry)!!.needs!!.todo)
        Sheds.asked = listOf(Request("wooden_pickaxe", 1, "the Quarry", quarry, Tool.PICKAXE, level = 8))
        assertEquals(listOf(8), shared.wanted.toMake(colony).map { it.level })
        Sheds.asked = listOf(Request("wooden_pickaxe", 1, "the Quarry", quarry, Tool.PICKAXE, level = 20))
        assertTrue(shared.wanted.toMake(colony).isEmpty())
    }

    @Test
    fun `of two tools in one place each goes to who may use it, in any order`() {
        beginAtQuarry(1, Material.DIAMOND_PICKAXE, Material.STONE_PICKAXE)
        // Its own worker is not to take one of them.
        isStuck = true
        fun asks(vararg levels: Int) = levels.map { Request("wooden_pickaxe", 1, "the Quarry", quarry, Tool.PICKAXE, level = it) }
        for ((levels, lacking) in listOf(
            listOf(20, 1) to emptyList(), listOf(1, 20) to emptyList(), listOf(1, 1) to listOf(1), listOf(20, 20) to emptyList(),
            listOf(20, 1, 20) to listOf(20), listOf(20, 20, 1) to listOf(1), listOf(35, 1, 8) to listOf(8),
        )) {
            Sheds.asked = asks(*levels.toIntArray())
            assertEquals(lacking, shared.wanted.toMake(colony).map { it.level }, "$levels")
        }
    }

    @Test
    fun `who takes over a tool that is too good works with it until there is one for its own level`() {
        beginAtQuarry(20, Material.DIAMOND_PICKAXE)
        until("it has it") { handsOf(quarry).tool?.type == Material.DIAMOND_PICKAXE }
        val first = service.workerOf(quarry)!!
        val next = service.colonistsOf(colony).first { service.lifeOf(it).workplace == null && service.lifeOf(it).job != Job.BUILDER.id }
        service.skills.set(next, Skills(mapOf(Skill.STRENGTH to pointsAt(3)), Skill.FOCUS, Skill.MANA))
        assertEquals(null, service.send(next, quarry, first) { leaving -> running.forEach { it.handsOver(leaving) } })
        assertEquals(next.id, service.workerOf(quarry)!!.id)
        ticks(2000)
        assertEquals(1, all()[Material.DIAMOND_PICKAXE])
        assertEquals(Material.DIAMOND_PICKAXE, handsOf(quarry).tool?.type)
        boxes(warehouse)[0].addItem(ItemStack.of(Material.STONE_PICKAXE))
        counted()
        until("it has its own") { handsOf(quarry).tool?.type == Material.STONE_PICKAXE }
        ticks(2000)
        assertEquals(Material.STONE_PICKAXE, handsOf(quarry).tool?.type)
    }

    @Test
    fun `who only asks what is to be made changes nothing, and does not start the time after which a worker with a full hut goes himself`() {
        begin(mill, forge, warehouse)
        boxes(forge).forEach { it.fill() }
        // There is no courier, so nobody changes anything in between.
        shared.goods.isCarried = { true }
        Sheds.asked = listOf(Request("oak_fence", 4, "the Forge", forge), Request("wooden_axe", 1, "the Forge", forge, Tool.AXE))
        val chunks = world.loadedChunks.size
        val there = inBoxes()
        assertEquals(2, shared.wanted.toMake(colony).size)
        server.scheduler.performTicks(3 * 60 * 20)
        repeat(3) { assertEquals(2, shared.wanted.toMake(colony).size) }
        assertFalse(shared.goods.bringsItself(world, forge))
        assertEquals(there, inBoxes())
        assertEquals(chunks, world.loadedChunks.size)
        // From here on he has looked himself. That there is room while only somebody else asks does not end it.
        server.scheduler.performTicks(3 * 60 * 20)
        boxes(forge)[0].setItem(0, null)
        shared.wanted.toMake(colony)
        boxes(forge)[0].setItem(0, ItemStack.of(Material.STONE, 64))
        assertTrue(shared.goods.bringsItself(world, forge))
    }

    @Test
    fun `what a courier has in his hands is not made again, on the whole way`() {
        begin(mill, forge, warehouse, hut)
        give(forge, Material.OAK_FENCE, 12)
        counted()
        fun lacking() = 12 - counts(mill, Material.OAK_FENCE)
        Sheds.asked = listOf(Request("oak_fence", 12, "the Mill", mill))
        var carried = 0
        until("it is there") {
            Sheds.asked = if (lacking() > 0) listOf(Request("oak_fence", lacking(), "the Mill", mill)) else emptyList()
            assertEquals(emptyList<String>(), shared.wanted.toMake(colony).map { "${it.count} ${it.item}" })
            if (handsOf(hut).count(Material.OAK_FENCE) > 0) carried++
            lacking() == 0
        }
        assertTrue(carried > 20)
        // What it has got stays there, so for another hut it has to be made.
        Sheds.asked = listOf(Request("oak_fence", 5, "the Forge", forge))
        assertEquals(listOf("5 oak_fence"), shared.wanted.toMake(colony).map { "${it.count} ${it.item}" })
    }

    @Test
    fun `what is in the hands of a courier who does not get on is made after two minutes`() {
        begin(mill, warehouse, hut)
        give(warehouse, Material.OAK_FENCE, 12)
        counted()
        Sheds.asked = listOf(Request("oak_fence", 12, "the Mill", mill))
        until("he has it") { handsOf(hut).count(Material.OAK_FENCE) == 12 }
        isStuck = true
        assertTrue(shared.wanted.toMake(colony).isEmpty())
        until("somebody makes it", 180) { shared.wanted.toMake(colony).isNotEmpty() }
        assertEquals(12, handsOf(hut).count(Material.OAK_FENCE))
    }

    // ---- Two who want the same

    @Test
    fun `two couriers never go for the same things, and both are done some time`() {
        beginWithTwo()
        // Far away, so that both look for something before one of them is there.
        give(forge, Material.OAK_LOG, 100)
        counted()
        until("all is there") {
            // Who comes in vain reaches into nothing, so [visits] does not know it.
            assertTrue(listOf(hut, second).count { "to fetch things" in stateOf(it) || "brings" in stateOf(it) } <= 1, "both go")
            counts(warehouse, Material.OAK_LOG) == 100
        }
        ticks(600)
        // One of them alone, and the other did not even set off.
        assertEquals(2, visits.size, "$visits")
        walks = 0
        ticks(1200)
        assertEquals(0, walks)
    }

    @Test
    fun `of two who want the last piece one gets it, with two couriers, and then nobody walks any more`() {
        beginWithTwo()
        give(warehouse, Material.BREAD, 1)
        counted()
        for (type in Sheds.types) Sheds.jobs[type] = { get(it, "bread", 1) }
        until("one has it") { handsOf(mill).count(Material.BREAD) + handsOf(forge).count(Material.BREAD) == 1 }
        ticks(3000)
        walks = 0
        val done = visits.size
        ticks(2400)
        assertEquals(0 to done, walks to visits.size, "$visits")
        assertTrue(done <= 3, "$visits")
    }

    @Test
    fun `two couriers bring no more than is asked for`() {
        beginWithTwo()
        give(warehouse, Material.IRON_INGOT, 10)
        counted()
        Sheds.asked = listOf(Request("iron_ingot", 3, "the Mill", mill))
        until("the mill has them") { counts(mill, Material.IRON_INGOT) >= 3 }
        Sheds.asked = emptyList()
        // Long enough for a second one who is on his way.
        ticks(600)
        assertEquals(3 to 2, counts(mill, Material.IRON_INGOT) to visits.size, "$visits")
    }

    /** After each tick [look] sees that nothing is there twice or gone. */
    @ParameterizedTest
    @ValueSource(ints = [1, 2, 3, 4])
    fun `two couriers empty many huts, bring each what it asks for, and see what somebody puts in or takes out meanwhile`(seed: Int) {
        val huts = List(10) { building(Sheds.types[it % 2], -60 + 10 * it, -50) }
        val random = Random(seed)
        val kinds = listOf(Material.OAK_LOG, Material.STONE, Material.IRON_INGOT, Material.BREAD, Material.COAL)
        for (one in huts) for (type in kinds) if (random.nextBoolean()) give(one, type, random.nextInt(1, 200))
        give(warehouse, Material.COAL, 90)
        give(warehouse, Material.BREAD, 40)
        beginWithTwo(people = 16, isIdle = false)
        val wanted = listOf(Triple(huts[1], Material.COAL, 90), Triple(huts[4], Material.BREAD, 40))
        // So much is asked for as is not there.
        fun ask() {
            Sheds.asked = wanted.map { (to, type, count) -> Request(type.key.key, count - counts(to, type), "somebody", to) }.filter { it.count > 0 }
        }
        val stays = wanted.map { (to, type) -> to to type }
        fun isOver() = huts.all { one -> kinds.all { type -> one to type in stays || counts(one, type) == 0 } }
        until("the first things are carried", 300) { ask(); visits.size >= 6 }
        // One takes everything out of a hut, and puts something new into another one.
        boxes(huts[9]).forEach { it.clear() }
        give(huts[0], Material.GOLD_INGOT, 5)
        counted()
        // The last of it may still be on its way when the huts are empty.
        until("all is carried", 1800) { ask(); isOver() && counts(warehouse, Material.GOLD_INGOT) == 5 && Sheds.asked.isEmpty() }
    }

    @Test
    fun `what a hut has just got is not fetched there for another one that asks for the same`() {
        begin(mill, forge, warehouse, hut)
        give(warehouse, Material.IRON_INGOT, 3)
        counted()
        Sheds.asked = listOf(Request("iron_ingot", 3, "the Mill", mill))
        until("the mill has them") { counts(mill, Material.IRON_INGOT) == 3 }
        Sheds.asked = listOf(Request("iron_ingot", 3, "the Forge", forge))
        ticks(6000)
        assertEquals(3 to 2, counts(mill, Material.IRON_INGOT) to visits.size, "$visits")
    }

    @Test
    fun `a hut that is almost full lets go of what it has got, but not of what it keeps`() {
        begin(mill, forge, warehouse, hut)
        give(warehouse, Material.STRING, 40)
        counted()
        Sheds.asked = listOf(Request("string", 40, "the Forge", forge))
        until("the forge has them") { counts(forge, Material.STRING) == 40 }
        Sheds.asked = emptyList()
        ticks(600)
        assertEquals(40, counts(forge, Material.STRING))
        // Nothing that can be carried: only what the hut has got can make room.
        boxes(forge).forEach { box -> (0 until box.size).filter { box.getItem(it) == null }.forEach { box.setItem(it, toolOf(Material.SHIELD)) } }
        counted()
        until("there is room") { counts(forge, Material.STRING) == 4 }
        ticks(1200)
        assertEquals(4, counts(forge, Material.STRING))
    }

    // ---- The builder

    private fun site(type: Blueprint, x: Int, z: Int) = building(type.name, x, z, BuildingState.UNDER_CONSTRUCTION)

    @Test
    fun `the builder's hut gets what the building needs before all else, and gives away only what no building needs`() {
        val site = site(Blueprints.LUMBERJACKS_HUT, -40, 30)
        begin(mill, warehouse, hut, builders, site)
        // Nobody uses anything up.
        builder = NobodyBuilds
        shared.builds.resume()
        val needs = site.blueprint!!.let { design -> design.steps.filter { it !== design.core }.groupingBy { plain(it.item).type }.eachCount() }
        val (first, count) = needs.entries.first()
        give(warehouse, first, count + 50)
        give(warehouse, Material.WHEAT, 5)
        give(builders, Material.GOLD_INGOT, 20)
        // Almost full, but it all fits into the warehouse.
        (0 until 21).forEach { slot -> boxes(mill).forEach { it.setItem(slot, ItemStack.of(Material.STONE)) } }
        counted()
        Sheds.asked = listOf(Request("wheat", 5, "the Mill", mill))
        until("the builder has it") { counts(builders, first) == count }
        assertTrue(visits.none { it.second in places(mill) }, "$visits")
        // Who stands there, for whatever reason, may not take it either.
        assertEquals(0, shared.goods.toFetch(world, builders).sumOf { it.count(first.key.key) })
        until("the gold is away") { counts(warehouse, Material.GOLD_INGOT) == 20 }
        ticks(200)
        // Nor does he come for it in vain.
        repeat(2400) {
            ticks(1)
            assertFalse("goes to the Builder's Hut" in stateOf(hut), stateOf(hut))
        }
        assertEquals(count, counts(builders, first))
    }

    /** The ground of [site] still needs so much dirt. */
    private fun fill(site: Building, count: Int) =
        Groundwork(fill = (1..count).mapTo(LinkedHashSet()) { BlockPosition(world.key.toString(), site.corner.x, 69 - it, site.corner.z) }).writeTo(world, site.id)

    /** The ground of the first one takes all that is there, so the second one lacks all of its own. */
    @Test
    fun `the courier brings the dirt for the ground, and leaves it there`() {
        val sites = listOf(site(Blueprints.LUMBERJACKS_HUT, -40, 30), site(Blueprints.LUMBERJACKS_HUT, -10, 50))
        begin(warehouse, hut, builders, *sites.toTypedArray())
        sites.zip(listOf(70, 30)).forEach { (site, count) -> fill(site, count) }
        give(warehouse, Material.DIRT, 200)
        give(builders, Material.DIRT, 10)
        counted()
        val of = { shared.goods.orders(world, colony).map { all -> all.find { it.item == "dirt" }?.count } }
        val order = listOf(shared.builds.current(colony)!!) .map { if (it.id == sites[0].id) listOf(60, 30) else listOf(20, 70) }.single()
        assertEquals(order, of())
        until("all of it is there") { counts(builders, Material.DIRT) == 100 }
        assertEquals(listOf(null, null), of())
        assertEquals(0, shared.goods.toFetch(world, builders).sumOf { it.count("dirt") })
        assertEquals(null, shared.goods.spare(world, builders)[Material.DIRT])
        ticks(2400)
        assertEquals(100, counts(builders, Material.DIRT))
    }

    @Test
    fun `each of two Builder's Huts gets what its own order lacks, and nothing goes from one to the other`() {
        val sites = listOf(site(Blueprints.LUMBERJACKS_HUT, -40, 30), site(Blueprints.LUMBERJACKS_HUT, -10, 50))
        val other = building(Blueprints.BUILDERS_HUT.name, -40, -20)
        storage.colonists += Colonist.NAMES.take(6).mapIndexed { i, name -> Colonist(UUID.randomUUID(), colony.id, name, Instant.EPOCH.plusSeconds(i.toLong())) }
        begin(warehouse, hut, builders, other, *sites.toTypedArray())
        sites.zip(listOf(70, 30)).forEach { (site, count) ->
            val holes = List(count) { BlockPosition(world.key.toString(), site.corner.x + it % 7, 68, site.corner.z + it / 7) }
            holes.forEach { world.blockAt(it).type = Material.AIR }
            Groundwork(fill = LinkedHashSet(holes)).writeTo(world, site.id)
        }
        // Nobody uses anything up.
        builder = NobodyBuilds
        shared.builds.resume()
        give(other, Material.DIRT, 10)
        give(warehouse, Material.DIRT, 200)
        counted()
        ticks(40)
        assertEquals(2, shared.goods.orders(world, colony).count { all -> all.any { it.isFirst } })
        until("all of it is there") { counts(builders, Material.DIRT) + counts(other, Material.DIRT) == 100 }
        assertTrue(counts(builders, Material.DIRT) > 0 && counts(other, Material.DIRT) > 10, "${counts(builders, Material.DIRT)}")
        assertEquals(0, listOf(builders, other).sumOf { hut -> shared.goods.toFetch(world, hut).sumOf { it.count("dirt") } })
        val here = counts(builders, Material.DIRT)
        ticks(2400)
        assertEquals(here to 100 - here, counts(builders, Material.DIRT) to counts(other, Material.DIRT))
    }

    @Test
    fun `while the only builder is at a later order the courier still brings what the first one waits for, and nobody takes it out again`() {
        val (first, second) = listOf(-40 to 30, -10 to 50).mapIndexed { i, (x, z) ->
            val site = site(Blueprints.LUMBERJACKS_HUT, x, z)
            storage.buildings -= site
            site.copy(orderedAt = Instant.EPOCH.plusSeconds(1L + i)).also { storage.buildings += it }
        }
        begin(warehouse, hut, builders, first, second)
        val builds = shared.builds
        val cost = first.blueprint!!.let { design -> design.steps.filter { it !== design.core }.groupingBy { plain(it.item).type }.eachCount() }
        val torch = Material.TORCH
        // The blocks of the builder come out of the chest without him beside it, so nothing is compared here.
        fun run(what: String, most: Int = 20000, done: () -> Boolean) {
            repeat(most) { if (done()) return else { server.scheduler.performOneTick(); bodies.forEach { it.tick() } } }
            assertTrue(done()) { "$what: ${builds.state(first)}; ${builds.state(second)}; ${stateOf(hut)}; ${messages()}" }
        }
        (cost - torch).forEach { (type, count) -> give(builders, type, count) }
        builds.resume()
        run("the first waits") { "has no torch" in builds.state(first) }
        (cost - torch).forEach { (type, count) -> give(builders, type, count) }
        run("he is at the second") { builds.current(colony)!!.id == second.id }
        val lacking = shared.goods.orders(world, colony)
        assertEquals(listOf("the ${builds.title(second)}" to true, "the ${builds.title(first)}" to false), lacking.map { all -> all.single { it.item == "torch" }.let { it.who to it.isFirst } })
        give(warehouse, torch, 2 * cost.getValue(torch))
        var inside = 2 * cost.getValue(torch)
        run("both stand") {
            val now = counts(warehouse, torch)
            assertTrue(now <= inside, "$now")
            inside = now
            assertEquals(0, shared.goods.toFetch(world, builders).sumOf { it.count("torch") })
            builds.progress(colony).isEmpty()
        }
        assertEquals(0, counts(warehouse, torch) + counts(builders, torch))
    }

    /** Nobody carries here and nobody builds, so all stays as it is reckoned. */
    @Test
    fun `what the orders lack is less by what is in the hut and in the builder's hands, and only once for all of them`() {
        val sites = listOf(site(Blueprints.LUMBERJACKS_HUT, -40, 30), site(Blueprints.LUMBERJACKS_HUT, -10, 50))
        // Of this one nobody can see what stands. The next one costs nothing.
        val far = building("residence", 200, 0, BuildingState.UNDER_CONSTRUCTION)
        site(Blueprints.HUT, 20, 40)
        begin(mill, builders, *storage.buildings.filter { !it.isInUse }.toTypedArray())
        listOf(sites[0] to 70, sites[1] to 30, far to 8).forEach { (site, count) -> fill(site, count) }
        give(builders, Material.DIRT, 10)
        shared.builds.handsAt(world, builders.site)!!.add(Material.DIRT, 5)
        val orders = shared.goods.orders(world, colony)
        // The Builder's Hut itself lacks blocks, but it is finished.
        assertEquals(4, orders.size)
        assertEquals(if (shared.builds.current(colony)!!.id == sites[0].id) listOf(55, 30) else listOf(15, 70), orders.mapNotNull { all -> all.find { it.item == "dirt" }?.count })
        assertEquals("dirt", orders.first().first().item)
        assertEquals(2, orders.count { it.isEmpty() })
        assertTrue(orders.flatten().all { it.count > 0 && it.to?.id == builders.id })
        assertFalse(world.isChunkLoaded(200 shr 4, 0))
    }

    @Test
    fun `out of the builder's hut goes what no order needs, also when nobody sees its place, and what he carries counts`() {
        val sites = listOf(site(Blueprints.LUMBERJACKS_HUT, -40, 30), site(Blueprints.LUMBERJACKS_HUT, -10, 50))
        val far = building("residence", 200, 0, BuildingState.UNDER_CONSTRUCTION)
        begin(mill, forge, builders, far, *sites.toTypedArray())
        listOf(sites[0] to 70, sites[1] to 30, far to 8).forEach { (site, count) -> fill(site, count) }
        // Of the three orders only the far one takes these. The plan of the Builder's Hut has them too, but that is finished.
        val (planks, count) = Material.OAK_PLANKS.let { type -> type to far.blueprint!!.steps.count { plain(it.item).type == type } }
        assertEquals(listOf(false, true), listOf(sites[0], builders).map { it.blueprint!!.steps.any { step -> plain(step.item).type == planks } })
        give(builders, Material.DIRT, 120)
        // One of them stands there already, but nobody sees it.
        val step = far.blueprint!!.steps.first { plain(it.item).type == planks }
        world.blockAt(far.site.at(step.cell)).blockData = server.createBlockData(far.site.blockString(step.parts.getValue(step.cell)))
        give(builders, planks, count + 3)
        give(mill, Material.DIRT, 64)
        shared.builds.handsAt(world, builders.site)!!.add(Material.DIRT, 5)
        val spare = mapOf(Material.DIRT to 17, planks to 3)
        assertEquals(spare, shared.goods.spare(world, builders))
        assertEquals(spare, spare.mapValues { (type, _) -> shared.goods.toFetch(world, builders).sumOf { it.count(type.key.key) } })
        assertEquals(mapOf(Material.DIRT to 64), shared.goods.spare(world, mill))
        assertEquals(64, shared.goods.toFetch(world, mill).sumOf { it.count("dirt") })
        give(forge, Material.STRING, 10)
        assertEquals(6, shared.goods.toFetch(world, forge).sumOf { it.count("string") })
        assertFalse(world.isChunkLoaded(200 shr 4, 0))
    }

    @Test
    fun `nothing is asked for while the builder's hut is not in use or its chest is gone`() {
        val first = site(Blueprints.BUILDERS_HUT, -40, 0)
        places(first).forEach { world.blockAt(it).type = Material.CHEST }
        begin(mill, first)
        assertEquals(first.id, shared.builds.current(colony)!!.id)
        assertEquals(emptyList<Any>(), shared.goods.orders(world, colony))
        service.close()
        storage.buildings.remove(first)
        val finished = building(Blueprints.BUILDERS_HUT.name, -40, 0)
        val site = site(Blueprints.LUMBERJACKS_HUT, -40, 30)
        begin(mill, finished, site)
        fill(site, 7)
        assertEquals(7, shared.goods.orders(world, colony).single().find { it.item == "dirt" }?.count)
        places(finished).forEach { world.blockAt(it).type = Material.STONE }
        assertEquals(emptyList<Any>(), shared.goods.orders(world, colony))
    }

    // ---- Tools

    @Test
    fun `it brings a worker the better tool, and one that is of no use there goes to the warehouse`() {
        Sheds.tools["mill"] = Tool.PICKAXE
        begin(mill, forge, warehouse, hut)
        until("the courier works") { shared.goods.isCarried(colony) }
        until("it says that it has none") { workIn(mill).needs?.brief == "Miller: no pickaxe" }
        messages()
        val good = toolOf(Material.IRON_PICKAXE, 7, precious = true)
        boxes(warehouse)[1].addItem(good)
        boxes(mill)[0].addItem(toolOf(Material.STONE_AXE, 3), toolOf(Material.IRON_SWORD))
        boxes(forge)[0].addItem(toolOf(Material.DIAMOND_AXE, 1, precious = true))
        counted()
        until("it waits for it") { workIn(mill).needs == null }
        assertEquals(null, handsOf(mill).tool)
        until("the courier has brought it", 300) {
            (counts(mill, Material.IRON_PICKAXE) == 1).also { assertTrue(it || workIn(mill).needs == null) }
        }
        until("it has it") { handsOf(mill).tool == good }
        assertTrue(placesOf("mill").all { it in places(mill) }, "$visits")
        until("the axe is away") { boxes(warehouse).any { box -> box.contents.any { it == toolOf(Material.STONE_AXE, 3) } } }
        ticks(1200)
        assertEquals(1 to 1, counts(mill, Material.IRON_SWORD) to counts(forge, Material.DIAMOND_AXE))
        assertEquals(emptyList<String>(), messages().filter { "by hand" in it })
    }

    @Test
    fun `it brings shears to who works with them, and takes them away where nobody does`() {
        Sheds.tools["mill"] = Tool.SHEARS
        begin(mill, forge, warehouse, hut)
        until("it says that it has none") { running.firstNotNullOfOrNull { it.workOf(service.workerOf(mill)!!) }?.needs?.brief == "Miller: no shears" }
        assertEquals("Put shears into the Mill", workIn(mill).needs!!.todo)
        assertTrue(messages().any { "The miller has no shears" in it && "Put some into" in it })
        boxes(forge)[0].addItem(toolOf(Material.SHEARS, 5))
        counted()
        until("it has them", 300) { handsOf(mill).tool == toolOf(Material.SHEARS, 5) }
        assertTrue(placesOf("mill").all { it in places(mill) }, "$visits")
        boxes(forge)[0].addItem(toolOf(Material.SHEARS, 9))
        counted()
        until("the others are away", 300) { counts(warehouse, Material.SHEARS) == 1 }
    }

    @Test
    fun `a precious tool that is almost broken goes to the warehouse, and the owner reads it once`() {
        Sheds.tools["mill"] = Tool.PICKAXE
        begin(mill, warehouse, hut)
        val old = toolOf(Material.DIAMOND_PICKAXE, Material.DIAMOND_PICKAXE.maxDurability - 1, precious = true)
        boxes(mill)[0].addItem(old)
        counted()
        until("it is there") { boxes(warehouse).any { box -> box.contents.any { it == old } } }
        ticks(1200)
        assertEquals(1, messages().count { it == "The courier has brought the diamond pickaxe of the Mill to the Warehouse: it is almost broken. Please repair it." })
        assertEquals(1, counts(warehouse, Material.DIAMOND_PICKAXE))
    }

    @Test
    fun `weapons, arrows and armour stay in the tower of the guards, and arrows are brought there`() {
        // Too few people for a guard: what he takes into his hands is not counted here.
        begin(mill, forge, warehouse, hut, tower)
        val things = listOf(
            toolOf(Material.IRON_SWORD), toolOf(Material.STONE_SWORD, 5), toolOf(Material.BOW, 9), toolOf(Material.IRON_HELMET), toolOf(Material.GOLDEN_BOOTS, 3),
            toolOf(Material.DIAMOND_SWORD, Material.DIAMOND_SWORD.maxDurability - 1, precious = true),
            toolOf(Material.DIAMOND_CHESTPLATE, Material.DIAMOND_CHESTPLATE.maxDurability - 1, precious = true),
        )
        boxes(tower)[0].addItem(*things.toTypedArray())
        give(tower, Material.ARROW, 40)
        give(tower, Material.STONE, 20)
        give(warehouse, Material.ARROW, 200)
        counted()
        Weapons.choose(world, tower, Tool.BOW)
        until("the arrows are there") { counts(tower, Material.ARROW) == 128 }
        until("the stone is away") { counts(warehouse, Material.STONE) == 20 }
        // Also when it is almost full.
        boxes(tower).forEach { box -> (0 until box.size - 2).filter { box.getItem(it) == null }.forEach { box.setItem(it, ItemStack.of(Material.SHIELD)) } }
        counted()
        ticks(2400)
        assertEquals(things.toSet(), boxes(tower).flatMap { it.contents.filterNotNull() }.filter { it in things }.toSet())
        assertEquals(128, counts(tower, Material.ARROW))
    }

    /** The guards of a tower of this [level], each with its level in the main skill. */
    private fun beginWithGuards(level: Int, vararg levels: Int, isCarried: Boolean = true) {
        storage.colonists += Colonist.NAMES.take(8).mapIndexed { i, name -> Colonist(UUID.randomUUID(), colony.id, name, Instant.EPOCH.plusSeconds(i.toLong())) }
        keep = building(GuardFeature.TYPE, -30, 30, level = level)
        if (isCarried) begin(warehouse, hut, keep) else begin(warehouse, keep)
        until("the guards are there") { service.workersOf(keep).size == levels.size }
        service.workersOf(keep).zip(levels.toList()).forEach { (who, its) -> service.skills.set(who, Skills(mapOf(Skill.STRENGTH to pointsAt(its)), Skill.FOCUS, Skill.MANA)) }
        ticks(40)
    }

    private lateinit var keep: Building
    private var guardsGo = false
    private val set = listOf(Material.IRON_HELMET, Material.IRON_CHESTPLATE, Material.IRON_LEGGINGS, Material.IRON_BOOTS)

    private fun store(vararg things: Material) {
        boxes(warehouse)[0].addItem(*things.map { ItemStack.of(it) }.toTypedArray())
        counted()
    }

    /** Nobody carries anything for a while: nothing goes to and fro. */
    private fun assertStill() {
        ticks(400)
        val before = visits.size
        ticks(3000)
        assertEquals(before, visits.size, "$visits")
    }

    @Test
    fun `a set out of the warehouse reaches the guard who may wear it, and what is too good stays there`() {
        beginWithGuards(1, 8)
        store(*set.toTypedArray(), Material.DIAMOND_HELMET)
        // Nobody is to make what lies there already.
        until("all is there", 400) {
            assertTrue(shared.wanted.toMake(colony).none { it.kind?.isArmour == true })
            // On his round the guard may come by where the courier stands, but he does not go for any of it himself.
            assertFalse("fetches armor" in stateOf(keep), stateOf(keep))
            set.all { counts(keep, it) == 1 }
        }
        assertEquals(List(4) { places(warehouse) to places(keep) }.flatMap { (from, to) -> listOf(from, to) }, visits.map { (_, place) -> listOf(places(warehouse), places(keep)).single { place in it } })
        assertStill()
        assertEquals(1, counts(warehouse, Material.DIAMOND_HELMET))
    }

    @Test
    fun `a better piece that comes later is brought, and the old one goes to the warehouse and stays there`() {
        beginWithGuards(1, 20)
        boxes(keep)[0].addItem(ItemStack.of(Material.IRON_HELMET))
        counted()
        ticks(600)
        assertEquals(1, counts(keep, Material.IRON_HELMET))
        store(Material.DIAMOND_HELMET)
        until("it is there") { counts(keep, Material.DIAMOND_HELMET) == 1 }
        until("the old one is put away") { counts(warehouse, Material.IRON_HELMET) == 1 }
        assertStill()
        assertEquals(1 to 1, counts(keep, Material.DIAMOND_HELMET) to counts(warehouse, Material.IRON_HELMET))
    }

    @Test
    fun `when another guard takes over, a piece that is too good for him stays in the tower, and he gets his own`() {
        beginWithGuards(1, 20)
        store(Material.DIAMOND_HELMET)
        until("it is there") { counts(keep, Material.DIAMOND_HELMET) == 1 }
        ticks(60)
        val first = service.workerOf(keep)!!
        val next = service.colonistsOf(colony).first { service.lifeOf(it).workplace == null && service.lifeOf(it).job != Job.BUILDER.id }
        service.skills.set(next, Skills(mapOf(Skill.STRENGTH to pointsAt(8)), Skill.FOCUS, Skill.MANA))
        assertEquals(null, service.send(next, keep, first) { leaving -> running.forEach { it.handsOver(leaving) } })
        store(Material.IRON_HELMET)
        until("he has his own") { counts(keep, Material.IRON_HELMET) == 1 }
        assertStill()
        assertEquals(1 to 1, counts(keep, Material.IRON_HELMET) to counts(keep, Material.DIAMOND_HELMET))
    }

    /** The couriers are asked for armour every five seconds: from here it is so many [ticks] since then. */
    private fun sinceAsked(ticks: Int) = repeat(100) { if (server.scheduler.currentTick % 100 != ticks.toLong()) ticks(1) }

    /** The guard stands beside the warehouse, and nevertheless the courier brings him the helmet. */
    private fun assertIsBrought(guard: Colonist) {
        people.personOf(guard)!!.body!!.putAt(Location(world, 0.5, 70.0, 28.5))
        visits.clear()
        store(Material.IRON_HELMET)
        until("the courier has brought it") {
            assertFalse("fetches armor" in stateOf(keep), stateOf(keep))
            counts(keep, Material.IRON_HELMET) == 1
        }
        assertEquals(listOf(places(warehouse), places(keep)), visits.map { (_, place) -> listOf(places(warehouse), places(keep)).single { place in it } })
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 1, 2, 20, 50, 80, 99])
    fun `a guard who has just taken over and stands beside the warehouse leaves his armour to the courier`(ticks: Int) {
        beginWithGuards(1, 20)
        val next = service.colonistsOf(colony).first { service.lifeOf(it).workplace == null && service.lifeOf(it).job != Job.BUILDER.id }
        service.skills.set(next, Skills(mapOf(Skill.STRENGTH to pointsAt(8)), Skill.FOCUS, Skill.MANA))
        sinceAsked(ticks)
        assertEquals(null, service.send(next, keep, service.workerOf(keep)!!) { leaving -> running.forEach { it.handsOver(leaving) } })
        assertIsBrought(next)
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 1, 2, 20, 50, 80, 99])
    fun `a guard beside the warehouse leaves a piece that has just come there to the courier`(ticks: Int) {
        beginWithGuards(1, 8)
        sinceAsked(ticks)
        assertIsBrought(service.workerOf(keep)!!)
    }

    @Test
    fun `of two guards each keeps its own and only what is left over goes, never to and fro`() {
        beginWithGuards(3, 20, 8)
        boxes(keep)[0].addItem(*List(3) { ItemStack.of(Material.IRON_HELMET) }.toTypedArray(), ItemStack.of(Material.LEATHER_BOOTS), ItemStack.of(Material.NETHERITE_BOOTS))
        store(Material.IRON_BOOTS)
        until("the third one is away") { counts(warehouse, Material.IRON_HELMET) == 1 }
        until("the boots are there") { counts(keep, Material.IRON_BOOTS) == 1 }
        assertStill()
        assertEquals(listOf(2, 1, 1, 1), listOf(Material.IRON_HELMET, Material.IRON_BOOTS, Material.LEATHER_BOOTS, Material.NETHERITE_BOOTS).map { counts(keep, it) })
    }

    @Test
    fun `of two guards who lack the same one gets the only set, and the other one's is made`() {
        beginWithGuards(3, 8, 8)
        store(*set.toTypedArray())
        assertEquals(set.map { it.key.key to 1 }, shared.wanted.toMake(colony).filter { it.kind?.isArmour == true }.map { it.item to it.count })
        until("all is there", 400) { set.all { counts(keep, it) == 1 } }
        assertEquals(set.map { it.key.key to 1 }, shared.wanted.toMake(colony).filter { it.kind?.isArmour == true }.map { it.item to it.count })
        assertStill()
    }

    @Test
    fun `without a courier the guard goes to the warehouse himself, and with a full chest the two pieces change places`() {
        beginWithGuards(1, 20, isCarried = false)
        guardsGo = true
        store(Material.IRON_HELMET)
        until("he has it") { counts(keep, Material.IRON_HELMET) == 1 }
        boxes(keep).forEach { it.fill() }
        store(Material.DIAMOND_HELMET, Material.DIAMOND_BOOTS)
        until("they have changed places") { counts(keep, Material.DIAMOND_HELMET) == 1 }
        assertStill()
        // For the boots there is no room, and none of what he wears goes for them.
        assertEquals(listOf(1, 0, 0), listOf(Material.DIAMOND_HELMET, Material.DIAMOND_BOOTS, Material.IRON_HELMET).map { counts(keep, it) })
        assertEquals(1 to 1, counts(warehouse, Material.IRON_HELMET) to counts(warehouse, Material.DIAMOND_BOOTS))
    }

    @Test
    fun `a stop while the courier has a piece in his hands neither loses nor doubles it`() {
        beginWithGuards(1, 8)
        store(Material.IRON_HELMET)
        until("he has it") { handsOf(hut).tool?.type == Material.IRON_HELMET }
        running.forEach { it.close() }
        people.close()
        server.scheduler.cancelTasks(plugin)
        bodies.clear()
        hands.clear()
        startWork()
        while (hut.id !in hands) server.scheduler.performOneTick()
        until("it has come") { counts(keep, Material.IRON_HELMET) == 1 }
        assertStill()
        assertEquals(1, all()[Material.IRON_HELMET])
    }

    @Test
    fun `out of the hut of the fisher goes the catch, but no rod that he can use`() {
        // Too few people for a fisher: what he takes into his hands is not counted here.
        begin(mill, forge, warehouse, hut, fishers)
        val old = toolOf(Material.FISHING_ROD, Material.FISHING_ROD.maxDurability - 1, precious = true)
        val rods = listOf(toolOf(Material.FISHING_ROD, 5), toolOf(Material.FISHING_ROD, 9, precious = true))
        boxes(fishers)[0].addItem(old, *rods.toTypedArray())
        give(fishers, Material.COD, 40)
        boxes(forge)[0].addItem(toolOf(Material.FISHING_ROD, 7))
        counted()
        until("the catch is away") { counts(warehouse, Material.COD) == 40 }
        until("the old rod is away, and the one that nobody uses") { counts(warehouse, Material.FISHING_ROD) == 2 }
        ticks(2400)
        assertEquals(rods.toSet(), boxes(fishers).flatMap { it.contents.filterNotNull() }.toSet())
        assertEquals(setOf(old, toolOf(Material.FISHING_ROD, 7)), boxes(warehouse).flatMap { it.contents.filterNotNull() }.filter { it.type == Material.FISHING_ROD }.toSet())
    }

    @Test
    fun `food and fuel stay in the cookhouse, also what the owner has forbidden`() {
        storage.keptFood[colony.id] = setOf("apple", "cooked_beef")
        // Too few people for a cook: what he takes into his hands is not counted here.
        begin(mill, forge, warehouse, hut, kitchen)
        val stock = mapOf(
            Material.BEEF to 20, Material.COOKED_BEEF to 30, Material.APPLE to 10, Material.BOWL to 5, Material.COAL to 10, Material.BREAD to 5,
            Material.MUSHROOM_STEW to 1,
        )
        stock.forEach { (type, count) -> give(kitchen, type, count) }
        give(kitchen, Material.STONE, 20)
        counted()
        until("the stone is away") { counts(warehouse, Material.STONE) == 20 }
        ticks(1200)
        assertEquals(stock, stock.mapValues { (type, _) -> counts(kitchen, type) })
        // Also when it is almost full.
        boxes(kitchen).forEach { it.fill(Material.MELON_SLICE) }
        counted()
        ticks(1200)
        assertEquals(stock, stock.mapValues { (type, _) -> counts(kitchen, type) })
        assertEquals(0, counts(warehouse, Material.MELON_SLICE))
    }

    @Test
    fun `the cook waits at home for what the courier brings, all of it in one go`() {
        begin(kitchen, warehouse, hut)
        until("the courier works") { shared.goods.isCarried(colony) }
        give(warehouse, Material.BEEF, 16)
        give(warehouse, Material.COAL, 8)
        counted()
        until("both are there") { counts(kitchen, Material.BEEF) > 0 }
        assertTrue(counts(kitchen, Material.COAL) > 0)
        assertTrue(placesOf(COOKHOUSE).isEmpty(), "$visits")
        assertTrue(bodies.none { body -> body.name == COOKHOUSE && places(warehouse).any { abs(it.z - body.at!!.z) < 10 } })
    }

    @Test
    fun `what the owner has forbidden meanwhile is not brought to the cook`() {
        begin(kitchen, warehouse, hut)
        holdTheCourier()
        give(warehouse, Material.BEEF, 16)
        give(warehouse, Material.COAL, 8)
        counted()
        until("he waits for it") { "the courier is bringing" in stateOf(kitchen) }
        stored { service.keepFood(colony, "beef", true, it) }
        until("he does not want it any more") { "there is nothing to cook" in stateOf(kitchen) }
        ticks(300)
        isStuck = false
        ticks(1200)
        assertEquals(0 to 16, counts(kitchen, Material.BEEF) to counts(warehouse, Material.BEEF))
    }

    @ParameterizedTest
    @ValueSource(strings = ["beef", "cooked_beef"])
    fun `what the owner forbids when the courier has it already goes to the warehouse, also when that is what is made of it`(item: String) {
        begin(kitchen, forge, warehouse, hut)
        until("the courier works") { shared.goods.isCarried(colony) }
        give(forge, Material.BEEF, 16)
        give(warehouse, Material.COAL, 8)
        counted()
        until("he has it") { handsOf(hut).count(Material.BEEF) > 0 }
        stored { service.keepFood(colony, item, true, it) }
        until("it is away") { handsOf(hut).isEmpty }
        ticks(1200)
        assertEquals(0 to 0, counts(kitchen, Material.BEEF) to handsOf(hut).count(Material.BEEF))
        assertEquals(16, counts(warehouse, Material.BEEF) + counts(forge, Material.BEEF))
    }

    @Test
    fun `the cook waits on when the last coal is in the hands of the courier`() {
        begin(kitchen, forge, warehouse, hut)
        until("the courier works") { shared.goods.isCarried(colony) }
        give(forge, Material.BEEF, 16)
        give(warehouse, Material.COAL, 1)
        counted()
        until("he waits for it") { "the courier is bringing" in stateOf(kitchen) }
        until("both are there") {
            // The other way round he may have seen them already, in the same moment.
            (counts(kitchen, Material.BEEF) > 0 && counts(kitchen, Material.COAL) > 0)
                .also { assertTrue(it || "the courier is bringing" in stateOf(kitchen), stateOf(kitchen)) }
        }
    }

    @Test
    fun `the cook does not ask the owner for coal that the courier has in his hands`() {
        begin(kitchen, forge, warehouse, hut)
        until("the courier works") { shared.goods.isCarried(colony) }
        give(forge, Material.COAL, 8)
        counted()
        until("he has it") { handsOf(hut).count(Material.COAL) == 8 }
        give(kitchen, Material.BEEF, 16)
        counted()
        messages()
        until("he waits for it") { stateOf(kitchen) == "the cook waits: the courier is bringing coal" }
        assertEquals(null, workIn(kitchen).needs)
        until("it is there") { counts(kitchen, Material.COAL) > 0 }
        assertEquals(emptyList<String>(), messages().filter { "nothing to burn" in it })
    }

    @Test
    fun `who lacks a sword gets one out of the warehouse, but no tool comes out of the hut of the builder`() {
        Sheds.tools["forge"] = Tool.SWORD
        Sheds.tools["mill"] = Tool.PICKAXE
        begin(mill, forge, warehouse, hut, builders)
        boxes(warehouse)[0].addItem(toolOf(Material.STONE_SWORD, 2))
        boxes(builders)[0].addItem(toolOf(Material.DIAMOND_PICKAXE), toolOf(Material.IRON_AXE, 4), toolOf(Material.IRON_SHOVEL))
        counted()
        until("it has the sword") { handsOf(forge).tool == toolOf(Material.STONE_SWORD, 2) }
        assertTrue(placesOf("forge").all { it in places(forge) }, "$visits")
        ticks(2400)
        assertTrue(visits.none { it.first == "courier" && it.second in places(builders) }, "$visits")
        assertEquals(1 to 1, counts(builders, Material.IRON_AXE) to counts(builders, Material.IRON_SHOVEL))
    }

    // ---- What changes on the way

    @ParameterizedTest
    @ValueSource(strings = ["full", "gone", "all full"])
    fun `when the container is full or gone on arrival, what it carries comes to the next one, at last to its own hut`(what: String) {
        begin(mill, warehouse, hut)
        give(mill, Material.OAK_LOG, 64)
        counted()
        until("it carries") { handsOf(hut).count(Material.OAK_LOG) == 64 }
        if (what == "gone") world.blockAt(places(warehouse)[0]).type = Material.AIR else boxes(warehouse)[0].fill(Material.SHIELD)
        if (what == "all full") boxes(warehouse)[1].fill(Material.SHIELD)
        counted()
        until("it is put away") { handsOf(hut).isEmpty }
        val expected = if (what == "all full") places(hut)[0] else places(warehouse)[1]
        assertEquals(64, inside(expected)!!.count(Material.OAK_LOG))
    }

    @ParameterizedTest
    @ValueSource(strings = ["emptied", "gone"])
    fun `when there is nothing any more where it comes to, it looks for something else and does not come again at once`(what: String) {
        begin(mill, forge, warehouse, hut)
        give(mill, Material.OAK_LOG, 64)
        counted()
        until("it is on its way") { "goes to the Mill" in stateOf(hut) }
        if (what == "gone") world.blockAt(places(mill)[0]).type = Material.AIR else boxes(mill)[0].clear()
        give(forge, Material.OAK_LOG, 30)
        counted()
        var hasBeenThere = false
        until("it brings the other") {
            val goesThere = "goes to the Mill" in stateOf(hut)
            assertFalse(hasBeenThere && goesThere)
            if (!goesThere) hasBeenThere = true
            counts(warehouse, Material.OAK_LOG) == 30
        }
        assertEquals(2, visits.size, "$visits")
    }

    @Test
    fun `where it came in vain it does not come again for half a minute, also when there is something again`() {
        begin(mill, warehouse, hut)
        give(mill, Material.OAK_LOG, 64)
        counted()
        until("it is on its way") { "goes to the Mill" in stateOf(hut) }
        boxes(mill)[0].clear()
        counted()
        until("it has been there") { "goes to the Mill" !in stateOf(hut) }
        give(mill, Material.OAK_LOG, 64)
        counted()
        repeat(500) {
            ticks(1)
            assertFalse("goes to the Mill" in stateOf(hut), "after $it ticks")
        }
        until("all is there") { counts(warehouse, Material.OAK_LOG) == 64 }
    }

    @Test
    fun `after a stop on the way what it carries comes to the warehouse`() {
        begin(mill, warehouse, hut)
        give(mill, Material.OAK_LOG, 64)
        counted()
        until("it carries") { handsOf(hut).count(Material.OAK_LOG) == 64 }
        running.forEach { it.close() }
        people.close()
        server.scheduler.cancelTasks(plugin)
        hands.clear()
        bodies.clear()
        startWork()
        while (hut.id !in hands) server.scheduler.performOneTick()
        until("it is there") { counts(warehouse, Material.OAK_LOG) == 64 }
        assertTrue(handsOf(hut).isEmpty)
        assertEquals(emptyList<String>(), brought)
    }

    @Test
    fun `what somebody has worked for counts as brought once, and not again when the courier carries it`() {
        begin(mill, forge, warehouse, hut)
        until("the courier works") { shared.goods.isCarried(colony) }
        give(forge, Material.STRING, 20)
        handsOf(mill).add(Material.OAK_LOG, 64)
        counted()
        Sheds.jobs["mill"] = { bring(it) }
        until("all is there") { counts(warehouse, Material.OAK_LOG) == 64 && counts(warehouse, Material.STRING) == 16 }
        assertEquals(listOf("OAK_LOG 64"), brought)
        // Also when one container has room only for a part of it.
        give(mill, Material.OAK_LOG, 64)
        boxes(warehouse)[0].run { clear(); fill(Material.SHIELD); setItem(0, ItemStack.of(Material.OAK_LOG, 60)) }
        counted()
        until("this too") { counts(mill, Material.OAK_LOG) == 0 && handsOf(hut).isEmpty }
        assertEquals(64, inside(places(warehouse)[0])!!.count(Material.OAK_LOG))
        assertEquals(listOf("OAK_LOG 64"), brought)
    }

    @Test
    fun `at level 1 it carries nine stacks at once`() {
        begin(mill, warehouse, hut)
        boxes(mill).forEach { it.fill() }
        counted()
        until("it carries") { !handsOf(hut).isEmpty && "brings" in stateOf(hut) }
        assertEquals(9 * 64, handsOf(hut).count(Material.STONE))
    }

    /** While the hut goes up to it, still as at level 4. */
    @ParameterizedTest
    @CsvSource("FINISHED, 45", "UNDER_CONSTRUCTION, 36")
    fun `at level 5 it carries 45 stacks at once`(state: BuildingState, stacks: Int) {
        val high = Building(UUID.randomUUID(), colony.id, CourierFeature.TYPE, 5, at(30, 0), Look.SOUTH, state, Instant.EPOCH)
        storage.buildings += high
        for (place in places(high)) world.blockAt(place).type = Material.BARREL
        boxes(mill).forEach { it.fill() }
        begin(mill, warehouse, high)
        until("it carries") { !handsOf(high).isEmpty && "brings" in stateOf(high) }
        assertEquals(stacks * 64, handsOf(high).count(Material.STONE))
    }

    // ---- What it learns

    @Test
    fun `it learns by each stack that it brings`() {
        begin(mill, forge, warehouse, hut)
        val learnt = Learnt(service, service.workerOf(hut)!!)
        give(mill, Material.OAK_LOG, 200)
        counted()
        until("it carries") { handsOf(hut).count(Material.OAK_LOG) == 200 }
        learnt.assertIs(0.0)
        until("all is there") { counts(warehouse, Material.OAK_LOG) == 200 }
        learnt.assertIs(4 * Act.STACK_DELIVERED.points)
    }

    @Test
    fun `it learns nothing by what it only puts away after a stop`() {
        begin(mill, warehouse, hut)
        give(mill, Material.OAK_LOG, 64)
        counted()
        until("it carries") { handsOf(hut).count(Material.OAK_LOG) == 64 }
        val learnt = Learnt(service, service.workerOf(hut)!!)
        running.forEach { it.close() }
        people.close()
        server.scheduler.cancelTasks(plugin)
        hands.clear()
        bodies.clear()
        startWork()
        while (hut.id !in hands) server.scheduler.performOneTick()
        until("it is there") { counts(warehouse, Material.OAK_LOG) == 64 }
        learnt.assertIs(0.0)
    }

    @Test
    fun `what is carried back again teaches nothing for a day, and a stack in two containers counts once`() {
        begin(mill, forge, warehouse, hut)
        val couriers = Couriers(shared)
        val log = Material.OAK_LOG
        val there = Errand(mill, warehouse, mutableMapOf(log to 100))
        assertEquals(listOf(1, 0, 1), listOf(40, 24, 36).map { couriers.hasCome(there, log, it) })
        assertEquals(0, couriers.hasCome(Errand(warehouse, mill, mutableMapOf(log to 64)), log, 64))
        // Another kind, and to somewhere else.
        assertEquals(1, couriers.hasCome(Errand(warehouse, mill, mutableMapOf(Material.BREAD to 64)), Material.BREAD, 64))
        assertEquals(1, couriers.hasCome(Errand(warehouse, forge, mutableMapOf(log to 64)), log, 64))
        server.scheduler.performTicks(24000)
        assertEquals(1, couriers.hasCome(Errand(warehouse, mill, mutableMapOf(log to 64)), log, 64))
    }

    // ---- What is kept in store

    private fun sawmill() = building("sawmill", 0, -40).also { new ->
        new.blueprint!!.parts.filterValues { it.block == "crafting_table" }.keys.forEach { world.blockAt(new.site.at(it)).type = Material.CRAFTING_TABLE }
    }

    @Test
    fun `what the store lacks is made and carried there, round after round, and then everybody rests`() {
        val saws = sawmill()
        val numbers = mapOf(Material.OAK_PLANKS to 40, Material.STICK to 32, Material.OAK_FENCE to 6, Material.OAK_LOG to 20)
        storage.minimumStock[colony.id] = numbers.entries.associate { (type, number) -> type.key.toString() to number }
        storage.taught[saws.id] = setOf("minecraft:oak_planks", "minecraft:stick", "minecraft:oak_fence")
        more = listOf(SawmillFeature)
        begin(warehouse, hut, saws, forge)
        give(warehouse, Material.OAK_LOG, 190)
        counted()
        fun there(type: Material) = counts(warehouse, type)
        fun everywhere(type: Material) = listOf(warehouse, hut, saws, forge).sumOf { counts(it, type) }
        // A fence is two thirds of a plank and two of the sticks: counted in thirds of a stick.
        fun wood() = 24 * everywhere(Material.OAK_LOG) + 6 * everywhere(Material.OAK_PLANKS) + 3 * everywhere(Material.STICK) + 10 * everywhere(Material.OAK_FENCE)
        fun rests() {
            var still = 0
            var last = visits.size
            until("all rest", seconds = 1500) {
                if (visits.size == last) still++ else still = 0
                last = visits.size
                still > 2500
            }
        }
        rests()
        for (round in 1..4) {
            for ((type, number) in numbers) assertTrue(there(type) >= number, "round $round: ${numbers.keys.associateWith(::there)}")
            // No more than one load too many. What the courier has brought to the Sawmill stays there for a day, and is not in store.
            for ((type, number) in numbers - Material.OAK_LOG) assertTrue(there(type) <= number + 8 && everywhere(type) <= number + 24, "round $round: $type ${there(type)} ${everywhere(type)}")
            val before = wood()
            val visited = visits.size
            val had = numbers.keys.associateWith(::everywhere)
            ticks(1500)
            assertEquals(visited, visits.size)
            assertEquals(had, numbers.keys.associateWith(::everywhere))
            // Somebody takes some of it.
            boxes(warehouse)[0].let { box -> box.removeItem(ItemStack.of(Material.STICK, 5 * round), ItemStack.of(Material.OAK_PLANKS, 7), ItemStack.of(Material.OAK_FENCE, 2)) }
            counted()
            val after = wood()
            assertTrue(after <= before)
            rests()
            assertEquals(after, wood(), "round $round")
        }
        // A day later what was left there has come to the Warehouse too, and nothing is made or carried for it again.
        val last = numbers.keys.associateWith(::everywhere)
        ticks(26000)
        rests()
        assertEquals(last, numbers.keys.associateWith(::there))
        val visited = visits.size
        ticks(3000)
        assertEquals(visited, visits.size)
        assertEquals(emptyList<String>(), messages())
    }

    @Test
    fun `what a hut has used up does not hold back what is made there for the store`() {
        val saws = sawmill()
        storage.minimumStock[colony.id] = mapOf("minecraft:oak_planks" to 30)
        more = listOf(SawmillFeature)
        begin(warehouse, hut, saws)
        // Three loads come and are used up, as for what somebody needs.
        for (load in 1..3) {
            give(warehouse, Material.OAK_PLANKS, 40)
            counted()
            until("load $load is there") {
                shared.stores.carrier.brings(saws, "oak_planks", 40)
                counts(saws, Material.OAK_PLANKS) >= 40
            }
            boxes(saws).forEach { it.clear() }
            boxes(warehouse).forEach { it.clear() }
            counted()
            ticks(200)
        }
        give(saws, Material.OAK_PLANKS, 30)
        counted()
        until("they come to the Warehouse") { counts(warehouse, Material.OAK_PLANKS) == 30 }
    }

    @Test
    fun `with two Warehouses nothing is carried from one to the other for the store`() {
        val other = building(WAREHOUSE, 30, -30)
        storage.minimumStock[colony.id] = mapOf("minecraft:oak_log" to 50)
        begin(mill, warehouse, other, hut)
        give(warehouse, Material.OAK_LOG, 20)
        give(other, Material.OAK_LOG, 15)
        counted()
        ticks(2000)
        assertEquals(20 to 15, counts(warehouse, Material.OAK_LOG) to counts(other, Material.OAK_LOG))
        assertEquals(emptyList<Any>(), visits)
        give(mill, Material.OAK_LOG, 15)
        counted()
        until("it is in store") { counts(mill, Material.OAK_LOG) == 0 && handsOf(hut).isEmpty }
        ticks(1000)
        assertEquals(2, visits.size)
        assertEquals(emptyList<String>(), shared.wanted.toMake(colony).map { it.item })
    }

    // ---- What the owner orders into his box

    private val box by lazy { building(POSTBOX, -20, 20) }

    /** It counts at once. */
    private fun order(type: Material, count: Int, into: Building = box) = service.order(into, type.key.toString(), count) { assertEquals(StoreResult.STORED, it) }

    private fun open(of: Building = box) = service.orderedIn(of)

    @Test
    fun `what the owner orders comes into his box in one load, and nobody takes it out again`() {
        begin(mill, warehouse, hut, box)
        give(warehouse, Material.OAK_LOG, 100)
        give(warehouse, Material.STONE, 40)
        // His own things, which the colony never counts.
        give(box, Material.BREAD, 7)
        counted()
        order(Material.OAK_LOG, 70)
        order(Material.STONE, 10)
        order(Material.OAK_LOG, 5)
        until("all is there") { open().isEmpty() }
        assertEquals(listOf(75, 10, 7), listOf(Material.OAK_LOG, Material.STONE, Material.BREAD).map { counts(box, it) })
        // Two containers, once each.
        assertEquals(listOf(places(warehouse)[0], places(box)[0]), visits.map { it.second }.distinct())
        assertTrue(visits.size <= 3, "$visits")
        val before = visits.size
        Sheds.asked = listOf(Request("bread", 7, "the smith", mill))
        ticks(3000)
        assertEquals(before, visits.size)
        assertEquals(listOf("bread"), shared.wanted.toMake(colony).map { it.item })
        assertEquals(emptyList<String>(), messages())
    }

    @Test
    fun `an order goes below the minimum stock, but behind what somebody needs`() {
        storage.minimumStock[colony.id] = mapOf("minecraft:oak_log" to 50)
        begin(mill, forge, warehouse, hut, box)
        give(warehouse, Material.OAK_LOG, 50)
        counted()
        Sheds.asked = listOf(Request("oak_log", 30, "the smith", forge))
        order(Material.OAK_LOG, 40)
        until("the smith has it") { counts(forge, Material.OAK_LOG) == 30 }
        // He uses it up.
        Sheds.asked = emptyList()
        boxes(forge).forEach { it.clear() }
        counted()
        until("the rest is in the box") { counts(box, Material.OAK_LOG) == 20 && handsOf(hut).isEmpty }
        assertEquals(mapOf(Material.OAK_LOG to 20), open())
        // What lacks is to be made for him before the stock is filled again.
        assertEquals(listOf(true to 20, false to 50), shared.wanted.toMake(colony).filter { it.item == "oak_log" }.map { it.isWish to it.count })
        assertEquals(emptyList<Any>(), shared.wanted.lackingIn(colony, box, 0))
    }

    @Test
    fun `an order never takes what the builder still needs`() {
        val site = site(Blueprints.LUMBERJACKS_HUT, -40, 30)
        // His hut has no room, so that it stays in the Warehouse.
        begin(warehouse, hut, builders, box, site)
        fill(site, 30)
        boxes(builders).forEach { it.fill() }
        give(warehouse, Material.DIRT, 40)
        counted()
        order(Material.DIRT, 40)
        until("what is over is there") { counts(box, Material.DIRT) == 10 }
        ticks(3000)
        assertEquals(30 to 10, counts(warehouse, Material.DIRT) + counts(builders, Material.DIRT) to counts(box, Material.DIRT))
    }

    @Test
    fun `a full box waits without a courier on the way, and gets the rest when there is room`() {
        begin(mill, warehouse, hut, box)
        boxes(box)[0].fill(Material.SHIELD)
        boxes(box)[0].setItem(5, ItemStack.of(Material.STONE, 60))
        give(warehouse, Material.STONE, 30)
        give(warehouse, Material.OAK_LOG, 30)
        counted()
        order(Material.STONE, 20)
        order(Material.OAK_LOG, 30)
        until("as much as fits is there") { counts(box, Material.STONE) == 64 }
        ticks(2000)
        assertEquals(mapOf(Material.STONE to 16, Material.OAK_LOG to 30), open())
        assertEquals(2, visits.size, "$visits")
        boxes(box)[0].setItem(6, null)
        boxes(box)[0].setItem(7, null)
        counted()
        until("the rest is there") { open().isEmpty() }
        assertEquals(80 to 30, counts(box, Material.STONE) to counts(box, Material.OAK_LOG))
    }

    @ParameterizedTest
    @ValueSource(strings = ["cancelled", "partly cancelled", "box filled", "box gone", "box broken"])
    fun `what is on its way when something happens goes back to a Warehouse`(what: String) {
        begin(mill, warehouse, hut, box)
        give(warehouse, Material.STONE, 30)
        give(warehouse, Material.OAK_LOG, 30)
        counted()
        order(Material.STONE, 30)
        order(Material.OAK_LOG, 30)
        until("it is on its way") { handsOf(hut).let { it.count(Material.STONE) == 30 && it.count(Material.OAK_LOG) == 30 } }
        ticks(20)
        val (stone, logs) = service.ordersIn(box)
        when (what) {
            "cancelled" -> listOf(stone, logs).forEach { order -> stored { service.cancel(box, order, it) } }
            "partly cancelled" -> stored { service.cancel(box, stone, it) }
            "box filled" -> boxes(box)[0].fill(Material.SHIELD)
            "box gone" -> world.blockAt(places(box)[0]).type = Material.AIR
            else -> {
                world.blockAt(places(box)[0]).type = Material.AIR
                stored { service.remove(box, it) }
            }
        }
        counted()
        val coming = if (what == "partly cancelled") 30 else 0
        until("all is put away") { handsOf(hut).isEmpty }
        assertEquals(30 to 30 - coming, counts(warehouse, Material.STONE) to counts(warehouse, Material.OAK_LOG))
        ticks(1500)
        assertTrue(handsOf(hut).isEmpty)
        assertEquals(60 - coming, counts(warehouse, Material.STONE) + counts(warehouse, Material.OAK_LOG))
        if (what == "box filled") assertEquals(2, open().size) else if (what != "partly cancelled") assertEquals(emptyMap<Material, Int>(), open())
        if (what == "box gone") assertEquals(listOf("Your Postbox is gone. 2 open orders have ended. What was on the way goes back to a Warehouse."), messages())
    }

    @Test
    fun `after a start orders and load are there once, and the rest still comes`() {
        begin(mill, warehouse, hut, box)
        give(warehouse, Material.STONE, 30)
        counted()
        order(Material.STONE, 50)
        until("it is on its way") { handsOf(hut).count(Material.STONE) == 30 }
        ticks(20)
        running.forEach { it.close() }
        people.close()
        service.close()
        server.scheduler.cancelTasks(plugin)
        bodies.clear()
        begin(mill, warehouse, hut, box)
        // It gets its load back when it comes.
        repeat(600) { if (handsOf(hut).count(Material.STONE) != 30) server.scheduler.performOneTick() }
        assertEquals(30, handsOf(hut).count(Material.STONE))
        give(warehouse, Material.STONE, 20)
        counted()
        until("all of it has come") { counts(box, Material.STONE) == 50 }
        assertEquals(emptyMap<Material, Int>(), open())
    }

    @Test
    fun `four boxes with ten orders each get all of it, and what is not ordered into is never looked at`() {
        val others = (0..2).map { building(POSTBOX, -20 + 4 * it, 28) }
        begin(mill, warehouse, hut, box, *others.toTypedArray())
        val types = Material.entries.filter { it.name.endsWith("_WOOL") && !it.name.startsWith("LEGACY_") }.take(10)
        for (type in types) give(warehouse, type, 40)
        counted()
        for (one in others + box) for (type in types) order(type, 10, one)
        until("all is there", 600) { (others + box).all { open(it).isEmpty() } }
        for (one in others + box) for (type in types) assertEquals(10, counts(one, type))
    }
}
