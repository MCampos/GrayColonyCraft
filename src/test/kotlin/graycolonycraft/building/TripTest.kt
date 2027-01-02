package graycolonycraft.building

import graycolonycraft.colony.Claim
import graycolonycraft.colony.LandChunk
import graycolonycraft.colony.WonLand
import graycolonycraft.feature.Arrival
import graycolonycraft.feature.Way
import org.bukkit.Location
import org.bukkit.Material
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.world.WorldMock

/** Ways over a plain. The feet are at y = 70. */
class TripTest {
    /** Walks a fifth of a block each tick, straight on, but only when [finds] a way. */
    private inner class FakeBody(var at: Location) : Body {
        var target: Location? = null
        val walks = mutableListOf<Location>()
        val puts = mutableListOf<Location>()
        val failed = mutableListOf<Pair<Location, Location>>()

        override val location get() = at.clone()
        override val walking get() = target != null

        override fun walkTo(place: Location, slowly: Boolean) {
            walks += place.clone()
            target = place.clone().takeIf { finds(at, it) }
        }

        override fun putAt(place: Location) {
            puts += place.clone()
            at = place.clone()
            target = null
        }

        override fun hasFailedToWalk(from: Location, to: Location) {
            failed += from to to
        }

        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit
        override fun remove() = Unit

        fun tick() {
            val to = target ?: return
            val way = to.toVector().subtract(at.toVector())
            if (way.length() <= speed) {
                at = to
                target = null
            } else {
                at.add(way.normalize().multiply(speed))
            }
        }
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private var finds: (Location, Location) -> Boolean = { _, _ -> true }
    private var speed = 0.2
    private val body by lazy { FakeBody(place(0, 0)) }

    private fun place(x: Int, z: Int) = Location(world, x + 0.5, 70.0, z + 0.5)

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        world = WorldMock(Material.GRASS_BLOCK, 69)
        for (x in -5..18) for (z in -5..5) world.loadChunk(x, z)
    }

    @AfterEach
    fun stop() = MockBukkit.unmock()

    /** What came of it, and after how many ticks. */
    private fun walk(way: Way, atMost: Int): Pair<Arrival, Int> {
        for (tick in 1..atMost) {
            server.scheduler.performOneTick()
            body.tick()
            if (tick % 2 != 0) continue
            val now = way.look(body, 2)
            if (now != Arrival.ON_THE_WAY) return now to tick
        }
        return Arrival.ON_THE_WAY to atMost
    }

    @Test
    fun `a long way goes in stages, without a stop and without being put anywhere`() {
        finds = { from, to -> from.distance(to) <= 40 }
        val (end, ticks) = walk(Way(place(270, 0)), 5000)
        assertEquals(Arrival.THERE, end)
        assertEquals(0, body.puts.size)
        assertTrue(ticks < 270 * 5 * 1.1, "$ticks")
        assertTrue(body.walks.size in 8..25, "${body.walks.size}")
    }

    @Test
    fun `a long way in one walk takes as long as it takes`() {
        assertEquals(Arrival.THERE, walk(Way(place(200, 0)), 1100).first)
        assertEquals(0, body.puts.size)
    }

    /** Nobody finds a way through the wall at x = 20, from z = -20 to 20. */
    private fun isOpen(from: Location, to: Location): Boolean {
        if ((from.x < 20) == (to.x < 20)) return true
        val z = from.z + (to.z - from.z) * (20 - from.x) / (to.x - from.x)
        return z !in -20.0..20.0
    }

    @Test
    fun `who has to walk away from the goal first gets there`() {
        finds = { from, to -> from.distance(to) <= 64 && isOpen(from, to) }
        assertEquals(Arrival.THERE, walk(Way(place(40, 0)), 1400).first)
        assertEquals(0, body.puts.size)
    }

    @Test
    fun `who finds no way in any direction is put there soon, and that is told once`() {
        finds = { _, _ -> false }
        val (end, ticks) = walk(Way(place(30, 0)), 1000)
        assertEquals(Arrival.THERE, end)
        assertTrue(ticks < 250, "$ticks")
        assertEquals(listOf(place(30, 0)), body.puts)
        assertEquals(listOf(place(0, 0) to place(30, 0)), body.failed)
        // Not only straight on.
        assertEquals(setOf(-1, 0, 1), body.walks.map { if (it.z > 5) 1 else if (it.z < -5) -1 else 0 }.toSet(), "${body.walks}")
    }

    @Test
    fun `who is shut in is put there in the end`() {
        finds = { _, to -> to.x < 12 && to.z in -12.0..12.0 && to.x > -12 }
        val (end, ticks) = walk(Way(place(60, 0)), 3000)
        assertEquals(Arrival.THERE, end)
        assertEquals(1, body.puts.size)
        assertTrue(ticks < 1800, "$ticks")
    }

    /** A wall of stone with its top 5 blocks above the ground. */
    private fun wall(xs: IntRange, zs: IntRange) {
        for (x in xs) for (z in zs) for (y in 70..74) world.getBlockAt(x, y, z).type = Material.STONE
    }

    /** As the pathfinder: no way through the walls, and none to what is farther than 30 blocks. */
    private fun sees(from: Location, to: Location): Boolean {
        val way = to.toVector().subtract(from.toVector())
        return way.length() <= 30 && (0..100).all { !world.getBlockAt(from.clone().add(way.clone().multiply(it / 100.0))).type.isSolid }
    }

    @Test
    fun `around a long wall it goes the way that leads around it, and does not pace up and down before it`() {
        wall(30..30, -80..40)
        // It finds the way around the corner too, when it is near.
        val corner = place(30, 43)
        finds = { from, to -> sees(from, to) || from.distance(corner) + corner.distance(to) <= 40 && sees(from, corner) && sees(corner, to) }
        val (end, ticks) = walk(Way(place(70, -20)), 3000)
        assertEquals(Arrival.THERE, end)
        assertEquals(0, body.puts.size)
        // There and back to the end of the wall it is about 140 blocks.
        assertTrue(ticks < 140 * 5 * 1.3, "$ticks")
    }

    @Test
    fun `who makes no headway is put there soon, however much it walks`() {
        // It is shut in, in a yard that is large enough to walk to and fro in.
        wall(-40..40, -40..-40)
        wall(-40..40, 40..40)
        wall(-40..-40, -40..40)
        wall(40..40, -40..40)
        finds = ::sees
        val (end, ticks) = walk(Way(place(120, 0)), 3000)
        assertEquals(Arrival.THERE, end)
        assertEquals(1, body.puts.size)
        // The way to the wall, the searches, and 400 ticks.
        assertTrue(ticks <= 40 * 5 + 400 + 150, "$ticks")
    }

    @Test
    fun `who cannot get into a shut house does not walk around it for long`() {
        // The goal is inside.
        wall(40..52, -6..-6)
        wall(40..52, 6..6)
        wall(40..40, -6..6)
        wall(52..52, -6..6)
        finds = ::sees
        val (end, ticks) = walk(Way(place(46, 0)), 3000)
        assertEquals(Arrival.THERE, end)
        assertEquals(1, body.puts.size)
        // The way to the house, the searches, a bit along its walls that still leads nearer, and 400 ticks.
        assertTrue(ticks <= 46 * 5 + 400 + 250, "$ticks")
    }

    @Test
    fun `who walks on the spot is put there`() {
        speed = 0.0
        val (end, ticks) = walk(Way(place(30, 0)), 3000)
        assertEquals(Arrival.THERE, end)
        assertEquals(1, body.puts.size)
        assertTrue(ticks <= 410, "$ticks")
    }

    @Test
    fun `a goal that moves is followed, without beginning anew for the time`() {
        finds = { _, _ -> true }
        speed = 0.0001
        val trip = Trip(place(20, 0))
        var ticks = 0
        while (trip.goesOn(body, body.at, 2)) {
            ticks += 2
            if (ticks % 50 == 0) trip.goal = place(20, ticks / 50)
            assertTrue(ticks < 2000)
        }
        assertTrue(ticks in 900..1000, "$ticks")
        assertTrue(body.walks.last().z >= trip.goal.z - 1, "${body.walks.last()}")
    }

    @Test
    fun `in a hurry it is stuck after three walks`() {
        finds = { _, _ -> false }
        val trip = Trip(place(20, 0), hurried = true)
        repeat(3) { assertTrue(trip.goesOn(body, body.at, 2)) }
        assertFalse(trip.goesOn(body, body.at, 2))
        assertEquals(List(3) { place(20, 0) }, body.walks)
    }

    /** The land has two arms to the south with a gap between them, 48 blocks wide. */
    @ParameterizedTest
    @ValueSource(ints = [1, 2])
    fun `it goes around a gap in the land, not through it`(wide: Int) {
        val east = 2 + wide
        val land = Claim(world.key.toString(), 3, -3, 2, WonLand(listOf(1, east).flatMap { x -> (0..1).map { LandChunk(x, it) } }))
        for (x in -5..18) for (z in -7..5) world.loadChunk(x, z)
        val inLand = object : Body by body {
            override fun landTo(place: Location) = land
        }
        val goal = place(16 * east + 8, 24)
        body.at = place(24, 24)
        val way = Way(goal)
        var ticks = 0
        do {
            server.scheduler.performOneTick()
            body.tick()
            assertTrue(land.containsBlock(land.world, body.at.blockX, body.at.blockZ), "${body.at} after $ticks")
            val now = if (++ticks % 2 == 0) way.look(inLand, 2) else Arrival.ON_THE_WAY
        } while (now == Arrival.ON_THE_WAY && ticks < 3000)
        assertTrue(body.at.distance(goal) < 1, "${body.at}")
        assertEquals(emptyList<Location>(), body.puts)
    }
}
