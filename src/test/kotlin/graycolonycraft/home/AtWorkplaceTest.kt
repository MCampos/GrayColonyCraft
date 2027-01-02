package graycolonycraft.home

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Rooms
import graycolonycraft.building.Stores
import graycolonycraft.building.Tool
import graycolonycraft.building.blockAt
import graycolonycraft.building.designs.MINE_SHAFT
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.feature.Activity
import graycolonycraft.feature.Features
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.WorkNow
import graycolonycraft.npc.Population
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.data.type.Door
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/** Four colonists around 0, 70, 0 on a plain of grass, and where they are when there is nothing to do. They find their way from block to block. */
internal class AtWorkplaceTest {
    private inner class Walker(start: Location) : Body {
        var at: Location? = start.clone()
        private var steps = ArrayDeque<Location>()
        val walks = mutableListOf<Location>()
        val looksAt = mutableListOf<Location>()
        val acts = mutableListOf<Location>()
        var puts = 0
        var holds: ItemStack? = null

        override val location get() = at?.clone()
        override val walking get() = steps.isNotEmpty()

        override fun walkTo(place: Location, slowly: Boolean) {
            walks += place.clone()
            steps = ArrayDeque(pathTo(at ?: return, place))
        }

        override fun putAt(place: Location) {
            if (at?.let { it.distance(place) < 1.5 } != true) puts++
            steps.clear()
            at = place.clone()
        }

        override fun lookAt(block: Location) {
            looksAt += block.clone()
        }

        override fun workAt(block: Location) {
            acts += block.clone()
        }

        override fun hold(item: ItemStack?) {
            holds = item
        }

        override fun rename(name: String) = Unit

        override fun remove() {
            at = null
            steps.clear()
        }

        fun tick() {
            val next = steps.removeFirstOrNull() ?: return
            if (isFree(next)) at = next else steps.clear()
        }
    }

    private lateinit var server: ServerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var service: ColonyService
    private lateinit var people: Population
    private lateinit var shared: Shared
    private lateinit var home: Colony
    private val storage = MemoryStorage()
    private val walkers = mutableListOf<Walker>()
    private val guided = HashMap<Body, Walker>()
    private var running: List<Running> = emptyList()
    private var isCalled = false
    private val axe by lazy { ItemStack.of(Material.STONE_AXE) }

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        // Its own crews know nothing of the buildings here.
        server.scheduler.cancelTasks(plugin)
        world = WorldMock(Material.GRASS_BLOCK, 69)
        server.addWorld(world)
        for (x in -5..5) for (z in -5..5) world.loadChunk(x, z)
        player = server.addPlayer()
        player.location = Location(world, 10.5, 70.0, 0.5)
        home = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", BlockPosition(world.key.toString(), 0, 70, 0), 1, Instant.EPOCH)
        storage.stored += home
    }

    @AfterEach
    fun stop() {
        try {
            if (::service.isInitialized) service.close()
        } finally {
            MockBukkit.unmock()
        }
    }

    private fun building(type: String, x: Int, z: Int, level: Int = 1, state: BuildingState = BuildingState.FINISHED): Building {
        val it = Building(UUID.randomUUID(), home.id, type, level, BlockPosition(world.key.toString(), x, 70, z), Look.SOUTH, state, Instant.EPOCH)
        for ((cell, part) in it.blueprint!!.parts) {
            val block = world.blockAt(it.site.at(cell))
            // The mock does not know the states of every block.
            if (part.block.endsWith("_door")) block.setBlockData(Bukkit.createBlockData(it.site.blockString(part)), false)
            else block.type = Material.matchMaterial(part.block)!!
        }
        storage.buildings += it
        return it
    }

    private fun begin() {
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        people = Population(plugin, service, { running.flatMap { it.activities } }) { _, _, place ->
            Walker(place).let { walker -> walkers += walker; shared.entrances.guided(walker).also { guided[it] = walker } }
        }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }) { _, _, _ -> InstantBuilder }, Stores(service), people, { running }) { _, _ -> }
        val work = object : Running {
            override val activities = listOf(object : Activity {
                override val what = "is away"
                override val priority = Activity.EAT
                override fun wants(who: Colonist, colony: Colony, world: World) = isCalled
                override fun look(who: Colonist, body: Body?, world: World) = true
            })

            override fun workOf(who: Colonist) = WorkNow("the worker waits", axe, kind = Tool.AXE)
        }
        running = listOf(HomeFeature.start(shared), work)
        server.scheduler.runTaskTimer(plugin, Runnable { walkers.forEach { it.tick() } }, 4, 4)
        people.start()
        looks(4)
    }

    private fun looks(count: Int) = server.scheduler.performTicks(count * 20L)
    private fun workerOf(building: Building) = service.workerOf(building)!!
    private fun bodyOf(who: Colonist) = guided[people.personOf(who)!!.body]!!

    private fun isFree(place: Location): Boolean {
        val (x, y, z) = Triple(place.blockX, floor(place.y + 0.01).toInt(), place.blockZ)
        fun isOpen(up: Int) = world.getBlockAt(x, y + up, z).let { !it.type.isSolid || (it.blockData as? Door)?.isOpen == true }
        return isOpen(0) && isOpen(1) && world.getBlockAt(x, y - 1, z).type.isSolid
    }

    private fun pathTo(from: Location, to: Location): List<Location> {
        fun Location.key() = Triple(blockX, floor(y + 0.01).toInt(), blockZ)
        fun place(at: Triple<Int, Int, Int>) = Location(world, at.first + 0.5, at.second.toDouble(), at.third + 0.5)
        val before = HashMap<Triple<Int, Int, Int>, Triple<Int, Int, Int>?>().apply { put(from.key(), null) }
        val next = ArrayDeque(listOf(from.key()))
        while (next.isNotEmpty() && before.size < 6000) {
            val at = next.removeFirst()
            if (at == to.key()) break
            for ((x, z) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) for (y in -1..1) {
                val there = Triple(at.first + x, at.second + y, at.third + z)
                if (there !in before && isFree(place(there))) {
                    before[there] = at
                    next += there
                }
            }
        }
        return generateSequence(before.keys.minBy { place(it).distanceSquared(to) }) { before[it] }.toList().asReversed().drop(1).map(::place)
    }

    /** How far outside of the box of [building], along x and z. */
    private fun awayFrom(building: Building, at: Location): Double {
        val corners = building.blueprint!!.cells.map(building.site::at)
        fun out(value: Double, least: Int, most: Int) = max(0.0, max(least - value, value - most - 1))
        return max(out(at.x, corners.minOf { it.x }, corners.maxOf { it.x }), out(at.z, corners.minOf { it.z }, corners.maxOf { it.z }))
    }

    private fun isIn(building: Building, at: Location) = Rooms.of(building.blueprint!!).behindDoor.any { building.site.at(it).run { x == at.blockX && y == at.blockY && z == at.blockZ } }
    private fun blocks() = (-45..45).flatMap { x -> (-45..45).flatMap { z -> (69..82).map { world.getBlockAt(x, it, z) } } }.associate { it.location to it.blockData.asString }

    /** Every look for so many [looks]. */
    private fun follow(looks: Int, each: () -> Unit) = repeat(looks) {
        looks(1)
        each()
    }

    @Test
    fun `who has nothing to do goes to his own building, walks about there and is seen at work, and nothing changes`() {
        val mill = building("sawmill", 30, 20)
        val mason = building("stonemasons_hut", -30, 20)
        begin()
        val before = blocks()
        looks(90)
        val places = HashMap<Building, MutableSet<Location>>()
        var inside = 0
        follow(900) {
            for (one in listOf(mill, mason)) {
                val at = bodyOf(workerOf(one)).at!!
                assertTrue(awayFrom(one, at) <= 5, "${one.type} $at")
                places.getOrPut(one) { HashSet() } += at.toBlockLocation()
                if (isIn(one, at)) inside++
            }
        }
        assertTrue(places.values.all { it.size > 10 }, "$places")
        assertTrue(inside > 500, "$inside")
        for (one in listOf(mill, mason)) {
            val body = bodyOf(workerOf(one))
            val parts = one.blueprint!!.parts.entries.associate { (cell, part) -> one.site.at(cell).run { Triple(x, y, z) } to part.block }
            val names = body.acts.mapNotNull { parts[Triple(it.blockX, it.blockY, it.blockZ)] }
            assertEquals(body.acts.size, names.size)
            assertTrue(names.toSet().size >= 2, "$names")
            assertEquals(0, body.puts)
            assertEquals(axe, body.holds)
            assertTrue(body.walks.size in 20..90, "${body.walks.size}")
        }
        // Both doors are shut again once nobody goes through.
        isCalled = true
        looks(30)
        assertEquals(before, blocks())
        assertEquals(1, axe.amount)
    }

    @Test
    fun `who has no job strolls near the centre as ever, and a child too`() {
        val mill = building("sawmill", 30, 20)
        begin()
        val child = service.colonistsOf(home).last()
        service.change(child) { it.copy(childSince = Instant.now()) }
        looks(60)
        val others = service.colonistsOf(home) - workerOf(mill)
        follow(300) { others.forEach { assertTrue(bodyOf(it).at!!.run { abs(x) <= 11 && abs(z) <= 11 }) } }
        assertTrue(others.all { bodyOf(it).walks.size > 5 && bodyOf(it).acts.isEmpty() && bodyOf(it).holds == null })
    }

    @Test
    fun `a courier goes about the Warehouse, and about his own hut when there is none`() {
        val hut = building("couriers_hut", 30, 20)
        begin()
        val who = workerOf(hut)
        looks(120)
        assertTrue(awayFrom(hut, bodyOf(who).at!!) <= 5)
        val store = building("warehouse", -28, 20)
        service.add(store) {}
        looks(200)
        follow(200) { assertTrue(awayFrom(store, bodyOf(who).at!!) <= 5, "${bodyOf(who).at}") }
    }

    @Test
    fun `guards are left alone`() {
        building("guard_tower", 30, 20)
        begin()
        looks(60)
        follow(200) { walkers.forEach { assertTrue(it.at!!.run { abs(x) <= 11 && abs(z) <= 11 }) } }
    }

    @Test
    fun `work begins at once and keeps its tool, and for a meal he puts it away`() {
        val mill = building("sawmill", 30, 20)
        begin()
        val who = workerOf(mill)
        val person = people.personOf(who)!!
        looks(150)
        assertEquals(axe, bodyOf(who).holds)
        assertTrue(person.work())
        // The walk that he was on ends as ever.
        looks(20)
        val pick = ItemStack.of(Material.STONE_PICKAXE)
        bodyOf(who).holds = pick
        val walks = bodyOf(who).walks.size
        val acts = bodyOf(who).acts.size
        looks(60)
        assertEquals(walks to acts, bodyOf(who).run { this.walks.size to this.acts.size })
        assertEquals(pick, bodyOf(who).holds)
        bodyOf(who).holds = null
        person.rest()
        looks(60)
        assertEquals(axe, bodyOf(who).holds)
        isCalled = true
        looks(2)
        assertNull(bodyOf(who).holds)
    }

    @Test
    fun `between two pieces of work that come soon after each other he does not set off`() {
        val mill = building("sawmill", 30, 20)
        begin()
        val who = workerOf(mill)
        val person = people.personOf(who)!!
        looks(150)
        assertTrue(person.work())
        looks(20)
        val walks = bodyOf(who).walks.size
        repeat(10) {
            person.rest()
            looks(20)
            assertTrue(person.work())
            looks(5)
        }
        assertEquals(walks, bodyOf(who).walks.size)
    }

    @Test
    fun `he makes room for who works there, and does not choose that place`() {
        val mill = building("sawmill", 30, 20)
        begin()
        val body = bodyOf(workerOf(mill))
        val table = mill.site.at(mill.blueprint!!.parts.entries.first { it.value.block == "crafting_table" }.key)
        val other = shared.entrances.guided(Walker(Location(world, 30.5, 70.0, 10.5)).also { walkers += it })
        looks(60)
        repeat(5) {
            val place = shared.entrances.standFor(world, table, mill, null, other)!!.place
            val cell = shared.entrances.quietPlacesAt(world, mill.blueprint!!.parts.entries.first { it.value.block == "crafting_table" }.key, mill, people.personOf(workerOf(mill))!!.body!!)
            assertFalse(place in cell)
            // At most until the next walk begins.
            looks(4)
            follow(40) { assertFalse(body.at!!.run { blockX == place.x && blockZ == place.z } && !body.walking, "${body.at}") }
            shared.entrances.standFor(world, table, mill, null, other)
        }
    }

    @Test
    fun `where nobody sees him he stays as he is, and goes on when somebody comes`() {
        val mill = building("sawmill", 60, 20)
        begin()
        val who = workerOf(mill)
        looks(200)
        assertTrue(awayFrom(mill, bodyOf(who).at!!) <= 5)
        // Near the centre, and not near him.
        player.location = Location(world, -30.5, 70.0, 0.5)
        looks(20)
        val walks = bodyOf(who).walks.size
        looks(200)
        assertEquals(walks, bodyOf(who).walks.size)
        player.location = Location(world, 10.5, 70.0, 0.5)
        looks(60)
        assertTrue(bodyOf(who).walks.size > walks)
    }

    @Test
    fun `while somebody builds there he stays outside, near it`() {
        val mill = building("sawmill", 30, 20)
        begin()
        val who = workerOf(mill)
        looks(100)
        service.replace(mill.copy(state = BuildingState.UNDER_REPAIR)) {}
        looks(40)
        follow(200) { assertTrue(bodyOf(who).at!!.let { awayFrom(mill, it) <= 5 && !isIn(mill, it) }, "${bodyOf(who).at}") }
        assertEquals(0, bodyOf(who).puts)
    }

    @Test
    fun `behind a door that nobody opens he stays outside, and is not put anywhere`() {
        val mill = building("sawmill", 30, 20)
        val door = mill.blueprint!!.parts.filterValues { it.block.endsWith("_door") }.keys.map { world.blockAt(mill.site.at(it)) }
        door.forEach { it.type = Material.STONE }
        begin()
        looks(100)
        val body = bodyOf(workerOf(mill))
        follow(600) { assertFalse(isIn(mill, body.at!!)) }
        assertEquals(0, body.puts)
        assertTrue(body.walks.size > 15)
    }

    private fun wallIn(pit: Location) {
        for (x in -1..1) for (z in -1..1) for (y in 0..2) if (x != 0 || z != 0) pit.clone().add(x.toDouble(), y.toDouble(), z.toDouble()).block.type = Material.STONE
        for (y in 0..1) pit.clone().add(0.0, y.toDouble(), 0.0).block.type = Material.AIR
    }

    @Test
    fun `who has no job and is walled in gets out too where all other places are near`() {
        begin()
        // Nobody can stand on the water.
        for (x in -12..12) for (z in -12..12) if (abs(x) > 4 || abs(z) > 4) world.getBlockAt(x, 69, z).type = Material.WATER
        val who = service.colonistsOf(home).first()
        val body = bodyOf(who)
        val pit = Location(world, 0.5, 70.0, 0.5)
        wallIn(pit)
        body.putAt(pit)
        val puts = body.puts
        looks(600)
        assertTrue(body.puts > puts)
        assertTrue(body.at!!.distance(pit) > 1.5)
    }

    @Test
    fun `who is walled in at his building gets out`() {
        val mill = building("sawmill", 30, 20)
        begin()
        looks(100)
        val body = bodyOf(workerOf(mill))
        val pit = mill.site.at(mill.blueprint!!.cells.first()).let { Location(world, it.x + 0.5, 70.0, it.z + 4.5) }
        wallIn(pit)
        body.putAt(pit)
        val puts = body.puts
        looks(400)
        assertEquals(puts + 1, body.puts)
        assertTrue(body.at!!.distance(pit) > 1.5)
        assertTrue(awayFrom(mill, body.at!!) <= 5)
    }

    @Test
    fun `40 of them ask for no more walks than 40 who stroll`() {
        fun walksOf(isAtWork: Boolean): Int {
            val mill = building("sawmill", 30, 20)
            repeat(40) { storage.colonists += Colonist(UUID.randomUUID(), home.id, "Somebody $it", Instant.EPOCH) }
            begin()
            // More than ever work in one building. Nobody asks for their jobs here.
            service.colonistsOf(home).forEach { who -> service.change(who) { it.copy(workplace = mill.id.takeIf { isAtWork }) } }
            looks(100)
            val before = walkers.sumOf { it.walks.size }
            looks(600)
            assertEquals(40, walkers.size)
            assertEquals(if (isAtWork) 40 else 0, walkers.count { awayFrom(mill, it.at!!) <= 5 })
            assertEquals(isAtWork, walkers.any { it.acts.isNotEmpty() })
            return walkers.sumOf { it.walks.size } - before
        }
        val atWork = walksOf(true)
        stop()
        storage.buildings.clear(); storage.colonists.clear(); storage.stored.clear(); walkers.clear(); guided.clear()
        start()
        val strolling = walksOf(false)
        assertTrue(atWork <= strolling, "$atWork $strolling")
    }

    @Test
    fun `a building without anything to go to is fine too`() {
        val hall = building("residence", 30, 20)
        begin()
        val who = service.colonistsOf(home)[2]
        // No table says anything about this one.
        service.change(who) { it.copy(job = Features.jobs.keys.first { job -> job != "builder" }, workplace = hall.id) }
        looks(100)
        follow(200) { assertTrue(awayFrom(hall, bodyOf(who).at!!) <= 5, "${bodyOf(who).at}") }
    }

    /** Worked out without the world: what each worker can go to, at every level and in every style. */
    @Test
    fun `in every design there is something to go to, and nobody is in the way or in the shaft there`() {
        val poor = mutableListOf<String>()
        for (design in Features.designs.values.flatten().filter { it.name in Features.workplaces && it.name != "guard_tower" }) {
            val rooms = Rooms.of(design)
            val sights = AtWorkplace.sightsOf(design)
            val places = sights.associateWith { sight -> rooms.placesAt(sight).filterNot(rooms::isWay) }
            val good = places.filterValues { it.isNotEmpty() }
            // Who has a pen or a field looks at it.
            if (rooms.yard != null) assertTrue(good.keys.any { it in rooms.yard.cells || design.parts.getValue(it).block.run { endsWith("_fence") || endsWith("_wall") } }, "${design.name} ${design.level}")
            if (good.isEmpty()) poor += "${design.name} ${design.level} ${design.style}: ${good.keys.map { design.parts[it]?.block }}"
            for (place in places.values.flatten()) {
                assertFalse(place == rooms.door || rooms.ladders.any { it.holds(place) })
                if (design.name == "mine") assertFalse(MINE_SHAFT.any { it.x == place.x && it.z == place.z }, "$place")
            }
        }
        assertEquals(emptyList<String>(), poor)
    }
}
