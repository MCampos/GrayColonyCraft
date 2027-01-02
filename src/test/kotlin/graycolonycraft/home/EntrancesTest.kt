package graycolonycraft.home

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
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
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import kotlin.math.floor

/** A Sawmill that stands as it was drawn, and bodies that find their way as the game does it: not through walls, nor through a shut door. */
internal class EntrancesTest {
    private inner class Walker(var at: Location) : Body {
        private var steps = ArrayDeque<Location>()
        var puts = 0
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
        entrances = Entrances(plugin, service, Doors())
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
    fun `a door that a player has left open stays as it is`() {
        begin()
        house().turnDoor(world, open = true)
        val body = entrances.guided(walker())
        ends(body, middle(standAt("crafting_table", body).place))
        server.scheduler.performTicks(40)
        assertTrue(isOpen())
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
