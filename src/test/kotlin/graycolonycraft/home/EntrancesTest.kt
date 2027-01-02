package graycolonycraft.home

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.building.Rooms
import graycolonycraft.building.blockAt
import graycolonycraft.building.placeFor
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.feature.Arrival
import graycolonycraft.feature.Way
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.data.type.Door
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor

/** A Sawmill that stands as it was drawn, and bodies that find their way as the game does it: not through walls, nor through a shut door. */
internal class EntrancesTest {
    private inner class Walker(var at: Location) : Body {
        private var steps = ArrayDeque<Location>()
        var puts = 0
        var failed = 0
        var isGone = false
        override val location get() = at.clone().takeUnless { isGone }
        override val walking get() = steps.isNotEmpty()

        override fun walkTo(place: Location, slowly: Boolean) {
            steps = ArrayDeque(pathTo(at, place))
        }

        override fun putAt(place: Location) {
            puts++
            steps.clear()
            at = place.clone()
        }

        override fun hasFailedToWalk(from: Location, to: Location) {
            failed++
        }

        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit
        override fun remove() = Unit

        /** A block in 4 ticks. Who finds something shut on the way stops there. */
        fun tick() {
            val next = steps.removeFirstOrNull() ?: return
            if (isFree(next)) at = next else steps.clear()
        }
    }

    private lateinit var server: ServerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var world: WorldMock
    private lateinit var service: ColonyService
    private lateinit var entrances: Entrances
    private lateinit var mill: Building
    private val storage = MemoryStorage()
    private val doors = Doors()
    private val walkers = mutableListOf<Walker>()

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        server.scheduler.cancelTasks(plugin)
        world = WorldMock(Material.GRASS_BLOCK, 69)
        server.addWorld(world)
        for (x in -3..3) for (z in -3..3) world.loadChunk(x, z)
        val colony = Colony(UUID.randomUUID(), UUID.randomUUID(), "Alpha", BlockPosition(world.key.toString(), 0, 70, 0), 1, Instant.EPOCH)
        storage.stored += colony
        mill = Building(UUID.randomUUID(), colony.id, "sawmill", 1, BlockPosition(world.key.toString(), 10, 70, 0), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
        stands(mill)
    }

    private fun stands(building: Building) {
        for ((cell, part) in building.blueprint!!.parts) {
            val block = world.blockAt(building.site.at(cell))
            // The mock does not know the states of every block.
            if (part.block.endsWith("_door")) block.setBlockData(Bukkit.createBlockData(building.site.blockString(part)), false)
            else block.type = Material.matchMaterial(part.block)!!
        }
    }

    /** With the [building] as it is now. */
    private fun begin(building: Building = mill, vararg more: Building) {
        storage.buildings.clear()
        storage.buildings += building
        storage.buildings += more
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        entrances = Entrances(plugin, service, doors)
        server.scheduler.runTaskTimer(plugin, Runnable { walkers.forEach { it.tick() } }, 4, 4)
    }

    @AfterEach
    fun stop() {
        try {
            if (::service.isInitialized) service.close()
        } finally {
            MockBukkit.unmock()
        }
    }

    private fun isFree(place: Location): Boolean {
        val (x, z) = place.blockX to place.blockZ
        val y = floor(place.y + 0.01).toInt()
        fun isOpen(up: Int) = world.getBlockAt(x, y + up, z).let { !it.type.isSolid || (it.blockData as? Door)?.isOpen == true }
        return isOpen(0) && isOpen(1) && world.getBlockAt(x, y - 1, z).type.isSolid
    }

    /** From block to block, up and down by one. When there is no way, to where it is nearest. */
    private fun pathTo(from: Location, to: Location): List<Location> {
        fun Location.key() = Triple(blockX, floor(y + 0.01).toInt(), blockZ)
        fun place(at: Triple<Int, Int, Int>) = Location(world, at.first + 0.5, at.second.toDouble(), at.third + 0.5)
        val before = HashMap<Triple<Int, Int, Int>, Triple<Int, Int, Int>?>().apply { put(from.key(), null) }
        val next = ArrayDeque(listOf(from.key()))
        while (next.isNotEmpty() && before.size < 4000) {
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
        val end = before.keys.minBy { place(it).distanceSquared(to) }
        return generateSequence(end) { before[it] }.toList().asReversed().drop(1).map(::place)
    }

    private fun walker(x: Int = 0, z: Int = -10) = Walker(Location(world, x + 0.5, 70.0, z + 0.5)).also { walkers += it }
    private fun blockOf(name: String) = mill.site.at(mill.blueprint!!.parts.entries.first { it.value.block == name }.key)
    private val door get() = mill.blueprint!!.parts.entries.filter { it.value.block.endsWith("_door") }.map { world.blockAt(mill.site.at(it.key)) }
    private fun isOpen() = door.map { (it.blockData as Door).isOpen }.distinct().single()
    private fun house() = House(mill, mill.blueprint!!)
    private fun middle(place: BlockPosition) = Location(world, place.x + 0.5, place.y.toDouble(), place.z + 0.5)
    private fun standAt(block: String, who: Body?) = entrances.standFor(world, blockOf(block), mill, null, who)!!

    private fun ends(body: Body, place: Location, mayBePut: Boolean = false, each: () -> Unit = {}): Arrival {
        val way = Way(place, mayBePut = mayBePut)
        repeat(1000) {
            val now = way.look(body, 2)
            if (now != Arrival.ON_THE_WAY) return now
            server.scheduler.performTicks(2)
            each()
        }
        return Arrival.ON_THE_WAY
    }

    @Test
    fun `somebody goes in to the table through the door and out again, and the door is shut behind him each time`() {
        begin()
        val walker = walker()
        val body = entrances.guided(walker)
        val stand = standAt("crafting_table", body)
        assertTrue(stand.isInside)
        var wasOpen = false
        assertEquals(Arrival.THERE, ends(body, middle(stand.place)) { if (isOpen()) wasOpen = true })
        assertTrue(wasOpen)
        assertTrue(house().isBehindDoor(walker.at))
        server.scheduler.performTicks(20)
        assertFalse(isOpen())
        assertEquals(Arrival.THERE, ends(body, Location(world, 0.5, 70.0, -9.5)))
        server.scheduler.performTicks(20)
        assertFalse(isOpen())
        assertEquals(0, walker.puts)
    }

    @Test
    fun `also who only strolls gets out`() {
        begin()
        val walker = walker()
        val body = entrances.guided(walker)
        ends(body, middle(standAt("crafting_table", body).place))
        repeat(3) {
            body.walkTo(Location(world, 0.5, 70.0, -9.5), slowly = true)
            server.scheduler.performTicks(200)
        }
        assertTrue(house().run { !holds(walker.at) })
        assertFalse(isOpen())
    }

    @Test
    fun `several go in one after the other, each has a place of his own, and the door is shut in the end`() {
        begin()
        val bodies = List(3) { walker(it * 2) }.map { it to entrances.guided(it) }
        val stands = bodies.map { (_, body) -> standAt("crafting_table", body) }
        assertEquals(stands.size, stands.map { it.place }.distinct().size)
        val ways = bodies.zip(stands).map { (who, stand) -> Triple(who.first, who.second, Way(middle(stand.place), mayBePut = false)) }
        repeat(400) {
            ways.forEach { (_, body, way) -> way.look(body, 2) }
            server.scheduler.performTicks(2)
        }
        for ((walker, _, way) in ways) assertTrue(walker.at.distance(way.place) < 0.8)
        assertEquals(0, walkers.sumOf { it.puts })
        assertFalse(isOpen())
    }

    @Test
    fun `where more come than there are places they share one, and nobody waits`() {
        begin()
        val stands = List(12) { standAt("crafting_table", entrances.guided(walker(it))) }
        assertTrue(stands.all { it.isInside })
    }

    @Test
    fun `a door that is built over on the way stops nobody, he does it from outside and nobody is put inside`() {
        begin()
        val walker = walker()
        val body = entrances.guided(walker)
        val stand = standAt("crafting_table", body)
        val front = house().beforeDoor(world)!!
        for (y in 0..2) front.clone().add(0.0, y.toDouble(), 0.0).block.type = Material.STONE
        assertEquals(Arrival.STUCK, ends(body, middle(stand.place)))
        assertEquals(0, walker.puts)
        entrances.hasFailed(mill)
        assertFalse(standAt("crafting_table", body).isInside)
        // Later it is tried again.
        for (y in 0..2) front.clone().add(0.0, y.toDouble(), 0.0).block.type = Material.AIR
        server.scheduler.performTicks(1300)
        assertTrue(standAt("crafting_table", body).isInside)
    }

    @Test
    fun `through an iron door or a wall in its place nobody goes, and through an empty doorway everybody`() {
        begin()
        val body = entrances.guided(walker())
        door.forEach { it.type = Material.STONE }
        assertFalse(standAt("crafting_table", body).isInside)
        door.forEach { it.type = Material.IRON_DOOR }
        assertFalse(standAt("crafting_table", body).isInside)
        door.forEach { it.type = Material.AIR }
        val stand = standAt("crafting_table", body)
        assertTrue(stand.isInside)
        assertEquals(Arrival.THERE, ends(body, middle(stand.place)))
    }

    @Test
    fun `a place that somebody has built up is left out, and with none left it is done from outside`() {
        begin()
        val body = entrances.guided(walker())
        val first = standAt("crafting_table", body).place
        world.blockAt(first).type = Material.STONE
        assertFalse(entrances.isStillGood(world, first, mill))
        assertNotEquals(first, standAt("crafting_table", body).place)
        entrances.placesAt(world, blockOf("crafting_table"), mill).forEach { world.blockAt(it).type = Material.STONE }
        assertFalse(standAt("crafting_table", body).isInside)
    }

    @Test
    fun `while a building goes up, gets better, is mended or moves, everything is done from outside`() {
        val states = listOf(
            mill.copy(state = BuildingState.UNDER_CONSTRUCTION), mill.copy(state = BuildingState.UNDER_CONSTRUCTION, level = 2), mill.copy(state = BuildingState.UNDER_REPAIR),
        )
        for (now in states) {
            begin(now)
            assertFalse(standAt("crafting_table", null).isInside, "$now")
            service.close()
        }
        begin(mill, mill.copy(id = UUID.randomUUID(), corner = mill.corner.copy(x = -20), state = BuildingState.UNDER_CONSTRUCTION, replaces = mill.id))
        assertFalse(standAt("crafting_table", null).isInside)
    }

    @Test
    fun `the chest before the house is used from outside`() {
        val hut = mill.copy(id = UUID.randomUUID(), type = "builders_hut", corner = mill.corner.copy(x = -20)).also(::stands)
        begin(mill, hut)
        val design = hut.blueprint!!
        val chest = hut.site.at(design.parts.entries.first { it.value.block == "chest" }.key)
        val stand = entrances.standFor(world, chest, hut, null, null)!!
        assertFalse(stand.isInside)
        assertEquals(world.placeFor(chest, hut.site, design, null), stand.place)
    }

    @Test
    fun `a door that a player has left open is shut behind him too`() {
        begin()
        house().turnDoor(world, open = true)
        val body = entrances.guided(walker())
        ends(body, middle(standAt("crafting_table", body).place))
        server.scheduler.performTicks(40)
        assertFalse(isOpen())
    }

    @Test
    fun `nothing is remembered of a building that is gone, nor of a body`() {
        begin()
        val walker = walker()
        standAt("crafting_table", entrances.guided(walker))
        assertEquals(1 to 1, entrances.remembered)
        walker.isGone = true
        service.remove(mill) {}
        val end = System.nanoTime() + 10_000_000_000
        while (service.buildingsOf(service.all().single()).isNotEmpty() && System.nanoTime() < end) {
            server.scheduler.performOneTick()
            Thread.sleep(1)
        }
        server.scheduler.performTicks(1300)
        assertEquals(0 to 0, entrances.remembered)
    }

    @Test
    fun `who flees out of a house finds the door open`() {
        begin()
        val walker = walker()
        val body = entrances.guided(walker)
        walker.at = middle(standAt("crafting_table", body).place)
        assertFalse(isOpen())
        body.leaveTo(Location(world, 0.5, 70.0, -9.5))
        assertTrue(isOpen())
        server.scheduler.performTicks(300)
        assertFalse(house().holds(walker.at))
        assertFalse(isOpen())
    }

    // ---- Upstairs

    /** A building that stands beside the Sawmill, of which the lowest container upstairs is used. */
    private fun upstairs(type: String, level: Int, corner: Int = -20, last: Boolean = false): Pair<Building, BlockPosition> {
        val house = mill.copy(id = UUID.randomUUID(), type = type, level = level, corner = mill.corner.copy(x = corner)).also(::stands)
        val boxes = house.blueprint!!.parts.filter { (cell, part) -> part.block in setOf("chest", "barrel") && cell.y > 3 }.keys.sortedBy { it.y }
        return house to house.site.at(if (last) boxes.last() else boxes.first())
    }

    private fun ladderOf(house: Building) = house.blueprint!!.parts.filterValues { it.block == "ladder" }.keys.sortedBy { it.y }.map { world.blockAt(house.site.at(it)) }

    private fun isOnLadder(walker: Walker) = walker.at.block.type == Material.LADDER && walker.at.y > 71.6

    private fun goesUpAndDown(house: Building, box: BlockPosition) {
        val walker = walker(-25)
        val body = entrances.guided(walker)
        val stand = entrances.standFor(world, box, house, null, body)!!
        assertTrue(stand.isInside)
        assertTrue(stand.place.y > 72)
        assertTrue(body.climbsTo(middle(stand.place)))
        val seen = mutableListOf(walker.at)
        fun look() {
            seen += walker.at
        }
        assertEquals(Arrival.THERE, ends(body, middle(stand.place), each = ::look))
        assertEquals(stand.place.y.toDouble(), walker.at.y)
        assertEquals(Arrival.THERE, ends(body, Location(world, -24.5, 70.0, -9.5), each = ::look))
        // No step is longer than one block, and up and down it goes in small ones.
        for ((one, next) in seen.zipWithNext()) assertTrue(one.distance(next) < 1.5 && (abs(next.y - one.y) < 0.5 || isFree(next)), "$one to $next")
        assertEquals(0, walker.failed)
    }

    @Test
    fun `up the ladder to a chest and down again, through the door`() {
        val (house, box) = upstairs("sawmill", 3)
        begin(mill, house)
        goesUpAndDown(house, box)
    }

    @Test
    fun `in an open Warehouse, and over several floors`() {
        val (ware, box) = upstairs("warehouse", 4)
        begin(mill, ware)
        goesUpAndDown(ware, box)
        service.close()
        server.scheduler.cancelTasks(plugin)
        val (tower, top) = upstairs("guard_tower", 5, corner = -40, last = true)
        begin(mill, tower)
        goesUpAndDown(tower, top)
    }

    @Test
    fun `he climbs at the speed of a player`() {
        val (ware, box) = upstairs("warehouse", 4)
        begin(mill, ware)
        val walker = walker(-25)
        val body = entrances.guided(walker)
        val place = middle(entrances.standFor(world, box, ware, null, body)!!.place)
        body.walkTo(place)
        var ticks = 0
        val heights = mutableListOf<Double>()
        while (body.walking && ticks < 1000) {
            server.scheduler.performOneTick()
            ticks++
            if (isOnLadder(walker) && walker.at.y < place.y - 0.1) heights += walker.at.y
        }
        val speed = (heights.last() - heights.first()) / heights.size * 20
        assertTrue(speed in 2.0..2.6, "$speed blocks a second")
    }

    @Test
    fun `two on one ladder pass each other`() {
        val (ware, box) = upstairs("warehouse", 4)
        begin(mill, ware)
        val (one, two) = walker(-25) to walker(-23)
        val (up, down) = entrances.guided(one) to entrances.guided(two)
        val place = middle(entrances.standFor(world, box, ware, null, up)!!.place)
        two.at = place.clone()
        val out = Location(world, -24.5, 70.0, -9.5)
        val ways = listOf(up to Way(place, mayBePut = false), down to Way(out, mayBePut = false))
        repeat(500) {
            ways.forEach { (body, way) -> way.look(body, 2) }
            server.scheduler.performTicks(2)
        }
        assertTrue(one.at.distance(place) < 0.8 && two.at.distance(out) < 0.8, "${one.at} ${two.at}")
        assertEquals(0, one.failed + two.failed)
    }

    @Test
    fun `several in one Warehouse all get up and down, whoever is on the ladder`() {
        val (ware, box) = upstairs("warehouse", 4)
        begin(mill, ware)
        val bodies = List(4) { walker(-27 + it * 2) }.map { it to entrances.guided(it) }
        val places = bodies.map { (_, body) -> middle(entrances.standFor(world, box, ware, null, body)!!.place) }
        val out = Location(world, -24.5, 70.0, -9.5)
        val goals = bodies.indices.map { if (it % 2 == 0) listOf(places[it], out, places[it]) else listOf(places[it], out) }.map { ArrayDeque(it) }
        val ways = arrayOfNulls<Way>(bodies.size)
        repeat(1500) {
            bodies.forEachIndexed { i, (_, body) ->
                val way = ways[i] ?: goals[i].firstOrNull()?.let { goal -> Way(goal, mayBePut = false).also { ways[i] = it } } ?: return@forEachIndexed
                val now = way.look(body, 2)
                assertNotEquals(Arrival.STUCK, now)
                if (now == Arrival.THERE) {
                    goals[i].removeFirst()
                    ways[i] = null
                }
            }
            server.scheduler.performTicks(2)
        }
        assertTrue(goals.all { it.isEmpty() }, "$goals")
        assertEquals(0, walkers.sumOf { it.failed })
    }

    @Test
    fun `who sleeps upstairs climbs to bed, and down in the morning`() {
        val home = mill.copy(id = UUID.randomUUID(), type = "residence", level = 4, corner = mill.corner.copy(x = -20)).also(::stands)
        begin(mill, home)
        val house = House(home, home.blueprint!!)
        val bed = house.beds.first { house.isUpstairs(it) }
        val walker = walker(-25)
        val body = entrances.guided(walker)
        assertTrue(body.climbsTo(house.beside(world, bed)!!))
        val night = Night(body, house, bed, world, Doors())
        val seen = mutableListOf(walker.at)
        repeat(100) {
            if (!night.state.startsWith("Asleep")) {
                assertTrue(night.look())
                repeat(10) {
                    server.scheduler.performTicks(2)
                    seen += walker.at
                }
            }
        }
        assertTrue(night.state.startsWith("Asleep"), night.state)
        assertTrue(walker.at.y > 72)
        night.end()
        assertTrue(walker.at.y > 72)
        assertEquals(Arrival.THERE, ends(body, Location(world, -24.5, 70.0, -9.5)) { seen += walker.at })
        for ((one, next) in seen.zipWithNext()) assertTrue(one.distance(next) < 1.5, "$one to $next")
        assertEquals(0, walker.failed)
    }

    @Test
    fun `who is gone or put somewhere else on the ladder does not climb on`() {
        val (ware, box) = upstairs("warehouse", 4)
        begin(mill, ware)
        val out = Location(world, -24.5, 70.0, -9.5)
        for (isGone in listOf(true, false)) {
            val walker = walker(-25)
            val body = entrances.guided(walker)
            body.walkTo(middle(entrances.standFor(world, box, ware, null, body)!!.place))
            repeat(1000) { if (!isOnLadder(walker)) server.scheduler.performOneTick() }
            assertTrue(isOnLadder(walker))
            body.attend(out)
            if (isGone) walker.isGone = true else body.putAt(out)
            server.scheduler.performTicks(4)
            body.goOn()
            val puts = walker.puts
            server.scheduler.performTicks(100)
            assertFalse(body.walking)
            assertEquals(puts, walker.puts)
        }
    }

    @Test
    fun `with a broken ladder it is done from outside, and who is upstairs comes down`() {
        val (house, box) = upstairs("sawmill", 3)
        begin(mill, house)
        val walker = walker(-25)
        val body = entrances.guided(walker)
        val place = entrances.standFor(world, box, house, null, body)!!.place
        ends(body, middle(place))
        ladderOf(house)[1].type = Material.AIR
        assertFalse(entrances.isStillGood(world, place, house))
        assertFalse(entrances.standFor(world, box, house, null, body)!!.isInside)
        assertEquals(Arrival.THERE, ends(body, Location(world, -24.5, 70.0, -9.5)))
        assertEquals(1, walker.failed)
    }

    @Test
    fun `when the ladder breaks above him he climbs down again, and when it breaks below he is set down`() {
        val (ware, box) = upstairs("warehouse", 4)
        begin(mill, ware)
        val rungs = ladderOf(ware)
        val walker = walker(-25)
        val body = entrances.guided(walker)
        val place = middle(entrances.standFor(world, box, ware, null, body)!!.place)
        fun climbsUntil(isSo: () -> Boolean) {
            body.walkTo(place)
            repeat(1000) { if (!isSo()) server.scheduler.performOneTick() }
            assertTrue(isSo())
        }
        climbsUntil { isOnLadder(walker) }
        rungs.last().type = Material.AIR
        repeat(300) { server.scheduler.performOneTick() }
        assertTrue(walker.at.y < 72.1 && !isOnLadder(walker) && !body.walking, "${walker.at}")
        assertEquals(0, walker.failed)
        rungs.last().setBlockData(rungs.first().blockData, false)
        climbsUntil { isOnLadder(walker) && walker.at.y > place.y - 0.8 }
        body.walkTo(Location(world, -24.5, 70.0, -9.5))
        rungs.first().type = Material.AIR
        repeat(300) { server.scheduler.performOneTick() }
        assertEquals(1, walker.failed)
        assertTrue(walker.at.y < 71.1)
    }

    @Test
    fun `he also gets onto the ladder when he does not stand right before it`() {
        for ((type, level) in listOf("warehouse" to 3, "warehouse" to 4, "warehouse" to 5, "guard_tower" to 4, "sawmill" to 3)) {
            val (house, box) = upstairs(type, level)
            begin(mill, house)
            val rooms = Rooms.of(house.blueprint!!)
            val place = entrances.standFor(world, box, house, null, null)!!.place
            val floor = rooms.floors.indexOfFirst { cells -> cells.any { house.site.at(it) == place } }
            val out = Location(world, -24.5, 70.0, -9.5)
            var tried = 0
            for ((hop, goal) in listOf(rooms.hop(floor, 0)!! to out, rooms.hop(0, floor)!! to middle(place))) for (x in -1..1) for (z in -1..1) {
                val start = middle(house.site.at(hop.from.cell)).add(x * 0.85, 0.0, z * 0.85)
                if (!isFree(start) || start.block.type == Material.LADDER) continue
                tried++
                val walker = walker(-25).also { it.at = start }
                var deepest = 0.0
                var last = walker.at
                assertEquals(Arrival.THERE, ends(entrances.guided(walker), goal) {
                    deepest = maxOf(deepest, abs(walker.at.y - last.y))
                    last = walker.at
                }, "$type $level from $start")
                assertEquals(0, walker.failed, "$type $level from $start")
                assertTrue(deepest <= 1.0, "$type $level from $start: $deepest at once")
                walkers.clear()
            }
            assertTrue(tried >= 4, "$type $level: $tried")
            service.close()
            server.scheduler.cancelTasks(plugin)
            house.blueprint!!.parts.keys.forEach { world.blockAt(house.site.at(it)).type = Material.AIR }
            for (cell in house.blueprint!!.parts.keys) if (cell.y == 0) world.blockAt(house.site.at(cell).copy(y = 69)).type = Material.GRASS_BLOCK
        }
    }

    @Test
    fun `he does not climb into what somebody puts in the way`() {
        val (ware, box) = upstairs("warehouse", 4)
        begin(mill, ware)
        val walker = walker(-25)
        val body = entrances.guided(walker)
        val place = middle(entrances.standFor(world, box, ware, null, body)!!.place)
        val over = ladderOf(ware).last().getRelative(0, 1, 0)
        body.walkTo(place)
        repeat(1000) { if (!isOnLadder(walker)) server.scheduler.performOneTick() }
        over.type = Material.STONE
        var highest = 0.0
        repeat(300) {
            server.scheduler.performOneTick()
            highest = maxOf(highest, walker.at.y)
        }
        assertTrue(highest + 1 < over.y + 0.1, "$highest under ${over.y}")
        assertTrue(!isOnLadder(walker) && !body.walking, "${walker.at}")
        assertEquals(0, walker.failed)
    }

    @Test
    fun `who gets out of what hurts him on the ladder is not led back onto it`() {
        val (ware, box) = upstairs("warehouse", 4)
        begin(mill, ware)
        val walker = walker(-25)
        val body = entrances.guided(walker)
        body.walkTo(middle(entrances.standFor(world, box, ware, null, body)!!.place))
        repeat(1000) { if (!isOnLadder(walker)) server.scheduler.performOneTick() }
        val puts = walker.puts
        body.leaveTo(Location(world, -24.5, 70.0, -9.5))
        server.scheduler.performTicks(40)
        assertEquals(puts, walker.puts)
        body.putAt(Location(world, -24.5, 70.0, -9.5))
        server.scheduler.performTicks(40)
        assertEquals(puts + 1, walker.puts)
        assertFalse(body.walking)
    }

    @Test
    fun `who is spoken to on the ladder stays there, and climbs on afterwards`() {
        val (ware, box) = upstairs("warehouse", 4)
        begin(mill, ware)
        val walker = walker(-25)
        val body = entrances.guided(walker)
        val place = middle(entrances.standFor(world, box, ware, null, body)!!.place)
        body.walkTo(place)
        repeat(1000) { if (!isOnLadder(walker)) server.scheduler.performOneTick() }
        val perch = walker.at
        body.attend(place)
        walker.at = perch.clone().subtract(0.0, 0.1, 0.0)
        body.putAt(perch)
        server.scheduler.performTicks(60)
        assertEquals(perch, walker.at)
        body.goOn()
        server.scheduler.performTicks(300)
        assertTrue(walker.at.distance(place) < 0.8, "${walker.at}")
    }

    @Test
    fun `when an upgrade is ordered while he is upstairs he comes down by the ladder`() {
        val (house, box) = upstairs("sawmill", 3)
        begin(mill, house)
        val walker = walker(-25)
        walker.at = middle(entrances.standFor(world, box, house, null, null)!!.place)
        service.close()
        server.scheduler.cancelTasks(plugin)
        begin(mill, house.copy(level = 4, state = BuildingState.UNDER_CONSTRUCTION))
        assertEquals(Arrival.THERE, ends(entrances.guided(walker), Location(world, -24.5, 70.0, -9.5)))
        assertEquals(0, walker.failed)
    }

    @Test
    fun `who sets off from the foot of a ladder steps off it first`() {
        val (house, _) = upstairs("warehouse", 4)
        begin(mill, house)
        val foot = ladderOf(house).first()
        val walker = walker(-25).also { it.at = foot.location.clone().add(0.5, 0.0, 0.5) }
        val body = entrances.guided(walker)
        body.walkTo(Location(world, -24.5, 70.0, -9.5))
        assertFalse(walker.walking)
        repeat(20) { if (walker.at.block == foot) server.scheduler.performTicks(2) }
        assertNotEquals(foot, walker.at.block)
        assertEquals(Arrival.THERE, ends(body, Location(world, -24.5, 70.0, -9.5)))
        assertEquals(0, walker.failed)
    }

    @ParameterizedTest
    @ValueSource(strings = ["at the chest", "on the ladder"])
    fun `after a restart he comes down by the ladder`(where: String) {
        val (house, box) = upstairs("warehouse", 4)
        begin(mill, house)
        val walker = walker(-25)
        val rung = ladderOf(house).let { it[it.size / 2] }
        walker.at = if (where == "on the ladder") rung.location.clone().add(0.5, 0.0, 0.5) else middle(entrances.standFor(world, box, house, null, null)!!.place)
        service.close()
        server.scheduler.cancelTasks(plugin)
        begin(mill, house)
        val seen = mutableListOf(walker.at)
        assertEquals(Arrival.THERE, ends(entrances.guided(walker), Location(world, -24.5, 70.0, -9.5)) { seen += walker.at })
        for ((one, next) in seen.zipWithNext()) assertTrue(one.distance(next) < 1.5, "$one to $next")
        assertEquals(0, walker.failed)
    }

    @Test
    fun `when the building is to move while he is upstairs he comes down by the ladder, and out of one that is gone he is taken`() {
        val (house, box) = upstairs("sawmill", 3)
        begin(mill, house)
        val upstairs = middle(entrances.standFor(world, box, house, null, null)!!.place)
        val walker = walker(-25).apply { at = upstairs.clone() }
        val moved = house.copy(id = UUID.randomUUID(), corner = house.corner.copy(z = 24), state = BuildingState.UNDER_CONSTRUCTION, replaces = house.id)
        val out = Location(world, -24.5, 70.0, -9.5)
        fun restart(vararg now: Building) {
            service.close()
            server.scheduler.cancelTasks(plugin)
            begin(mill, *now)
        }
        restart(house, moved)
        assertEquals(Arrival.THERE, ends(entrances.guided(walker), out))
        assertEquals(0, walker.failed)
        walker.at = upstairs.clone()
        restart(moved.copy(state = BuildingState.FINISHED, replaces = null))
        assertEquals(Arrival.THERE, ends(entrances.guided(walker), out, mayBePut = true))
        assertEquals(1, walker.failed)
    }

    @Test
    fun `who has opened the door and then goes about inside does not hold it open for ever`() {
        begin()
        val walker = walker()
        walker.at = house().behindDoor(world)!!
        val inside = listOf(walker.at, middle(standAt("crafting_table", null).place))
        doors.open(house(), world, walker)
        repeat(20) {
            walker.walkTo(inside[it % 2])
            server.scheduler.performTicks(50)
        }
        assertFalse(isOpen())
    }

    @Test
    fun `who stops on the way does not hold the door open for ever`() {
        begin()
        val walker = walker()
        val body = entrances.guided(walker)
        val stand = middle(standAt("crafting_table", body).place)
        walker.at = house().beforeDoor(world)!!
        body.walkTo(stand)
        walkers.clear()
        walker.walkTo(walker.at)
        assertTrue(isOpen())
        // Out of the doorway, or the door would hit him.
        walker.at = walker.at.add(0.0, 0.0, -1.0)
        server.scheduler.performTicks(300)
        assertFalse(isOpen())
    }
}
