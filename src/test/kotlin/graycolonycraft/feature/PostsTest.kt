package graycolonycraft.feature

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprint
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
import graycolonycraft.building.Stores
import graycolonycraft.building.Tool
import graycolonycraft.building.Workplace
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.npc.Population
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Chest
import org.bukkit.entity.Item
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID

/** A made-up building with one worker, and two from level 3 on. Its chest is at 0, 70, 0. Each worker takes a sword and three coal, and waits then. */
internal class PostsTest {
    private object Lodge : Feature {
        override val designs = (1..3).map { level ->
            val legend = mapOf('C' to Piece(Part("chest", mapOf("type" to "single"))), 'o' to Piece(Part("oak_planks")))
            Blueprint("lodge", List(level) { if (it == 0) listOf("Co") else listOf(".o") }, legend, title = "Lodge", core = 'C', level = level)
        }
        override val workplaces = listOf(Workplace("lodge", Job("keeper", "Keeper", "Keeper ", Material.STICK)) { if (it >= 3) 2 else 1 })
        override val most = mapOf("lodge" to 3)
    }

    private inner class Keeper(at: Workshop) : Labourer(at) {
        init {
            places += at
        }

        override val doing = "the keeper works"
        override val tool = Tool.SWORD

        override fun work(world: World, owner: Player) {
            // Holds the colonist all the time.
            if (isBusy) return isAt(world, at.building.corner) { at.building.corner.copy(z = 3) }.let { }
            if (hands.isEmpty) fetch(world, store(world), "coal", 3) else throw Waits("there is nothing to do")
        }
    }

    private class FakeBody(private var at: Location) : Body {
        override val location get() = at.clone()
        override val walking get() = false
        override fun walkTo(place: Location, slowly: Boolean) = putAt(place)
        override fun putAt(place: Location) {
            at = place.clone()
        }
        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit
        override fun remove() = Unit
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var people: Population
    private lateinit var shared: Shared
    private lateinit var crew: Crew
    private lateinit var home: Colony
    private lateinit var lodge: Building
    private val storage = MemoryStorage()
    private var isBusy = false

    /** Of the workers since the last start. */
    private val places = mutableListOf<Workshop>()

    @BeforeEach
    fun start() {
        Features.use(Features.standard + Pump + Lodge)
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        world = object : WorldMock(Material.GRASS_BLOCK, 69) {
            override fun save() = Unit
        }
        server.addWorld(world)
        for (x in -3..3) for (z in -3..3) world.loadChunk(x, z)
        player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 5.5)
        home = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", at(0, 8), 1, Instant.EPOCH)
        storage.stored += home
        world.getBlockAt(0, 70, 0).type = Material.CHEST
        chest().addItem(ItemStack.of(Material.IRON_SWORD), ItemStack.of(Material.DIAMOND_SWORD), ItemStack.of(Material.COAL, 20))
    }

    /** After a stop, or after a crash when nobody has called [end]: what the data of the world has is all that is left. */
    private fun begin() {
        server.scheduler.cancelTasks(plugin)
        places.clear()
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        people = Population(plugin, service) { _, _, place -> FakeBody(place) }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }) { _, _, _ -> InstantBuilder }, Stores(service), people, { listOf(crew) }) { _, _ -> }
        // It looks first, and must leave alone what waits for the workers of the other one.
        Crew(shared, "pump") { Keeper(it) }
        crew = Crew(shared, "lodge") { Keeper(it) }
        people.start()
    }

    private fun end() {
        crew.close()
        service.close()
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

    private fun building(type: String, level: Int, x: Int = 0, state: BuildingState = BuildingState.FINISHED) =
        Building(UUID.randomUUID(), home.id, type, level, at(x, 0), Look.SOUTH, state, Instant.EPOCH).also { storage.buildings += it }

    private fun chest(): Inventory = (world.getBlockAt(0, 70, 0).state as Chest).blockInventory
    private fun seconds(count: Int) = server.scheduler.performTicks(count * 20L)
    private fun lying() = world.entities.filterIsInstance<Item>().map { it.itemStack }

    /** What each worker of the [lodge] has in its hands. */
    private fun hands(): Map<Colonist, Hands> = service.workersOf(lodge).associateWith { who ->
        places.lastOrNull { it.personOf() != null && it.personOf() === people.personOf(who) }?.hands ?: Hands()
    }

    private fun swords() = hands().mapValues { it.value.tool?.type }

    /** Nothing is lost or there twice: in the chest, the hands and on the ground. Coal that was in the hands may be [gone] after a crash. */
    private fun assertAllThere(gone: Int = 0) {
        val all = chest().contents.filterNotNull() + lying() + hands().values.flatMap { hands -> listOfNotNull(hands.tool) + hands.contents.map { ItemStack.of(it.key, it.value) } }
        val counts = all.groupBy { it.type }.mapValues { (_, items) -> items.sumOf { it.amount } }
        assertEquals(mapOf(Material.IRON_SWORD to 1, Material.DIAMOND_SWORD to 1, Material.COAL to 20 - gone), counts)
    }

    private fun until(what: String, done: () -> Boolean) {
        val deadline = System.nanoTime() + 20_000_000_000
        while (!done()) {
            assertTrue(System.nanoTime() < deadline, "$what: ${crew.stateOf(lodge)}, ${swords()}")
            server.scheduler.performTicks(20)
            Thread.sleep(1)
        }
    }

    private fun bothHaveAll() = hands().values.let { all -> all.size == 2 && all.all { it.tool != null && it.count(Material.COAL) == 3 } }

    /** As [graycolonycraft.life.Mortals] does it. */
    private fun die(who: Colonist) {
        service.lose(who, leaving = { crew.lost(who)?.let { LeftBehind.dropOrLeave(plugin, Location(world, 20.5, 70.0, 20.5), who.id, it) } }) { }
        until("${who.name} is gone") { service.colonistsOf(home).none { it.id == who.id } }
        people.forget(who)
    }

    @Test
    fun `a workplace has as many workers as its level says, all others one, and every workplace gets its first before a second`() {
        lodge = building("lodge", 3)
        val low = building("lodge", 2, 10)
        val farm = building("farm", 4, 20)
        begin()
        // There are four colonists, and one of them builds.
        assertEquals(listOf(1, 1, 1), listOf(lodge, low, farm).map { service.workersOf(it).size })
        repeat(4) { service.settle(home, child = false) { assertNotNull(it) } }
        until("all are there") { service.colonistsOf(home).size == 8 }
        assertEquals(listOf(2, 1, 1), listOf(lodge, low, farm).map { service.workersOf(it).size })
        assertEquals(3, service.colonistsOf(home).count { service.lifeOf(it).job == null })
        // While it goes up those of the level below count.
        service.replace(low.copy(level = 3, state = BuildingState.UNDER_CONSTRUCTION)) { }
        until("it goes up") { service.buildingsOf(home).any { it.id == low.id && it.state == BuildingState.UNDER_CONSTRUCTION } }
        assertEquals(1, service.workersOf(low).size)
        service.finish(low.copy(level = 3))
        assertEquals(2, service.workersOf(low).size)
    }

    @Test
    fun `after a stop each of the two has its own things again, and after a crash its tool`() {
        lodge = building("lodge", 3)
        begin()
        until("both have their things", ::bothHaveAll)
        assertEquals(service.workersOf(lodge).map { "${it.name} waits: there is nothing to do. Carrying 3 items" }.toSet(), crew.stateOf(lodge)!!.split("; ").toSet())
        val before = swords()
        assertEquals(setOf(Material.IRON_SWORD, Material.DIAMOND_SWORD), before.values.toSet())
        // Who asks for one of them hears of that one.
        fun told() = service.workersOf(lodge).associateWith { crew.workOf(it)!!.tool?.type }
        assertEquals(before, told())
        assertAllThere()
        end()
        begin()
        // Before anybody can fetch anything.
        server.scheduler.performTicks(2)
        assertEquals(before, swords())
        assertTrue(bothHaveAll())
        assertAllThere()

        service.close()
        begin()
        server.scheduler.performTicks(2)
        assertEquals(before, swords())
        assertAllThere(gone = 6)
        seconds(60)
        assertEquals(before, swords())
        assertAllThere(gone = 6)
        assertTrue(lying().isEmpty())
    }

    @Test
    fun `when the first dies the second keeps its things, and the newcomer gets the free post, also after a start`() {
        lodge = building("lodge", 3)
        // Nobody is free to follow at once.
        building("farm", 1, 20)
        begin()
        until("both have their things", ::bothHaveAll)
        val (first, second) = service.workersOf(lodge)
        val kept = hands().getValue(second)
        val sword = kept.tool!!.type
        die(first)
        // What the dead one had lies there, and nobody else has it.
        assertEquals(setOf(Material.COAL, first.let { if (sword == Material.IRON_SWORD) Material.DIAMOND_SWORD else Material.IRON_SWORD }), lying().map { it.type }.toSet())
        assertAllThere()
        assertEquals(listOf(second), service.workersOf(lodge))
        assertEquals(sword, crew.workOf(second)!!.tool?.type)
        for (crash in listOf(false, true)) {
            if (crash) service.close() else end()
            begin()
            server.scheduler.performTicks(2)
            assertEquals(mapOf(second to sword), swords())
        }
        var new: Colonist? = null
        service.settle(home, child = false) { new = it }
        until("the newcomer works") { new != null && hands()[new]?.isEmpty == false }
        assertEquals(mapOf(second to sword, new to null), swords())
        repeat(2) {
            end()
            begin()
            server.scheduler.performTicks(2)
            assertEquals(mapOf(second to sword, new to null), swords())
        }
        assertAllThere(gone = 3)
    }

    @Test
    fun `with one post less, and when the building is taken down, what they had drops once`() {
        lodge = building("lodge", 3)
        begin()
        until("both have their things", ::bothHaveAll)
        val (first, second) = service.workersOf(lodge)
        val sword = swords().getValue(second)
        service.replace(lodge.copy(level = 1)) { }
        until("one is left") { service.workersOf(lodge) == listOf(first) }
        assertEquals(null, service.lifeOf(second).job)
        seconds(5)
        assertEquals(setOf(sword to 1, Material.COAL to 3), lying().map { it.type to it.amount }.toSet())
        assertAllThere()
        end()
        begin()
        seconds(5)
        assertEquals(2, lying().size)
        assertAllThere()

        service.replace(lodge) { }
        until("the second is there again") { service.workersOf(lodge).size == 2 && hands().values.all { it.count(Material.COAL) == 3 } }
        assertAllThere()
        val on = service.workersOf(lodge)
        service.remove(lodge) { }
        until("the building is gone") { service.buildingsOf(home).isEmpty() }
        seconds(5)
        assertTrue(on.none { service.lifeOf(it).job != null })
        val coal = lying().filter { it.type == Material.COAL }.sumOf { it.amount }
        assertEquals(listOf(9, 1, 1), listOf(coal) + listOf(Material.IRON_SWORD, Material.DIAMOND_SWORD).map { type -> lying().count { it.type == type } })
        end()
        begin()
        seconds(5)
        assertEquals(20, coal + chest().contents.filterNotNull().filter { it.type == Material.COAL }.sumOf { it.amount })
        assertEquals(9, lying().filter { it.type == Material.COAL }.sumOf { it.amount })
        assertEquals(2, lying().count { it.type != Material.COAL })
    }

    @Test
    fun `who stays when a post goes takes the first one, and nobody works for two`() {
        lodge = building("lodge", 3)
        building("farm", 1, 20)
        begin()
        until("both have their things", ::bothHaveAll)
        val (first, second) = service.workersOf(lodge)
        die(first)
        var new: Colonist? = null
        service.settle(home, child = false) { new = it }
        until("the newcomer works") { new != null && hands()[new]?.isEmpty == false }
        // The newcomer is at the first post, and the older one stays.
        service.replace(lodge.copy(level = 2)) { }
        until("one is left") { service.workersOf(lodge) == listOf(second) }
        seconds(40)
        assertEquals(1, places.count { it.personOf() === people.personOf(second) })
        assertEquals(false, people.personOf(new!!)!!.atWork)
        assertAllThere()
        // Both work again, each at a post of its own.
        service.replace(lodge) { }
        until("both work again") { service.workersOf(lodge).size == 2 && hands().values.none { it.isEmpty } }
        assertAllThere()
    }

    // ---- Sent elsewhere by the owner

    /** The lodge, two huts that keep the others busy, and one more lodge without anybody. */
    private fun beginWithAFreeHut(): Building {
        lodge = building("lodge", 1)
        building("farm", 1, 20)
        building("mine", 1, 30)
        val free = building("lodge", 1, 40)
        begin()
        until("it has its things") { hands().values.single().let { it.tool != null && it.count(Material.COAL) == 3 } }
        assertTrue(service.workersOf(free).isEmpty())
        return free
    }

    private fun send(who: Colonist, to: Building, insteadOf: Colonist? = null) = assertEquals(null, service.send(who, to, insteadOf) { crew.handsOver(it) })

    /** Of the post in the [lodge], whoever has it. */
    private fun left() = places.last { it.building.id == lodge.id }.hands

    private fun assertAllInTheChest() {
        val there = chest().contents.filterNotNull().filter { it.type != Material.DIRT }.groupBy { it.type }.mapValues { (_, all) -> all.sumOf { it.amount } }
        assertEquals(mapOf(Material.IRON_SWORD to 1, Material.DIAMOND_SWORD to 1, Material.COAL to 20), there)
        assertTrue(left().isBare)
        assertTrue(lying().isEmpty())
    }

    @Test
    fun `when nobody follows, what was in the hands is in the chest at once, and after a crash it is there once`() {
        val free = beginWithAFreeHut()
        send(service.workersOf(lodge).single(), free)
        server.scheduler.performTicks(4)
        assertAllInTheChest()
        assertEquals("the keeper waits: $NOBODY", crew.stateOf(lodge))
        service.close()
        begin()
        seconds(5)
        assertAllInTheChest()
    }

    @Test
    fun `into a full chest nothing goes, it stays in the hands over a stop, and goes in when there is room`() {
        val free = beginWithAFreeHut()
        val rest = chest().contents.filterNotNull().map { it.clone() }
        chest().contents = Array(chest().size) { ItemStack.of(Material.DIRT, 64) }
        send(service.workersOf(lodge).single(), free)
        seconds(5)
        repeat(2) {
            assertEquals(3, left().count(Material.COAL))
            assertEquals(Material.DIAMOND_SWORD, left().tool?.type)
            assertTrue(chest().contents.all { it?.type == Material.DIRT })
            assertTrue(lying().isEmpty())
            end()
            begin()
            seconds(5)
        }
        chest().clear()
        rest.forEach { chest().addItem(it) }
        seconds(5)
        assertAllInTheChest()
    }

    @Test
    fun `while the hut is not loaded nothing is put anywhere`() {
        val free = beginWithAFreeHut()
        val hands = left()
        val before = chest().contents.filterNotNull().map { it.type to it.amount }
        for (x in -1..0) for (z in -1..0) world.unloadChunk(x, z)
        send(service.workersOf(lodge).single(), free)
        seconds(5)
        assertEquals(3, hands.count(Material.COAL))
        assertEquals(Material.DIAMOND_SWORD, hands.tool?.type)
        for (x in -1..0) for (z in -1..0) world.loadChunk(x, z)
        assertEquals(before, chest().contents.filterNotNull().map { it.type to it.amount })
        seconds(5)
        assertAllInTheChest()
    }

    @Test
    fun `who dies while it is sent elsewhere leaves nothing twice, and who dies at work leaves nothing in the chest`() {
        val free = beginWithAFreeHut()
        val who = service.workersOf(lodge).single()
        service.lose(who, leaving = { crew.lost(who)?.let { LeftBehind.dropOrLeave(plugin, Location(world, 20.5, 70.0, 20.5), who.id, it) } }) { }
        send(who, free)
        until("it is gone") { service.colonistsOf(home).none { it.id == who.id } }
        people.forget(who)
        seconds(5)
        assertAllInTheChest()
        // The next one gets the same things, and dies at its work: they lie where it died, and nowhere else.
        service.settle(home, child = false) { }
        until("the next one has its things") { service.workersOf(lodge).isNotEmpty() && left().count(Material.COAL) == 3 && left().tool != null }
        die(service.workersOf(lodge).single())
        seconds(5)
        assertEquals(setOf(Material.DIAMOND_SWORD to 1, Material.COAL to 3), lying().map { it.type to it.amount }.toSet())
        assertAllThere()
    }

    @Test
    fun `two who swap are both at the other place at once, and the things stay where they were`() {
        lodge = building("lodge", 1)
        val other = building("lodge", 1, 40)
        begin()
        until("it has its things") { places.isNotEmpty() && left().let { it.tool != null && it.count(Material.COAL) == 3 } }
        isBusy = true
        val (first, second) = listOf(lodge, other).map { service.workersOf(it).single() }
        until("both are held") { listOf(first, second).all { people.personOf(it)!!.atWork } }
        send(first, other, second)
        assertTrue(listOf(first, second).none { people.personOf(it)!!.atWork })
        server.scheduler.performTicks(4)
        assertTrue(listOf(first, second).all { people.personOf(it)!!.atWork })
        assertEquals(listOf("the keeper works", "the keeper works"), listOf(lodge, other).map(crew::stateOf))
        assertTrue(places.last { it.building.id == lodge.id }.personOf() === people.personOf(second))
        assertEquals(3, left().count(Material.COAL))
        assertEquals(Material.DIAMOND_SWORD, left().tool?.type)
    }
}
