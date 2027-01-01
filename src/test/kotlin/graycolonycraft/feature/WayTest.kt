package graycolonycraft.feature

import graycolonycraft.building.Body
import org.bukkit.Location
import org.bukkit.Material
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.world.WorldMock

/** A way that nobody finds on foot: to 0, 70, 0 on a plain. */
class WayTest {
    private inner class FakeBody(var at: Location) : Body {
        val puts = mutableListOf<Location>()
        var walks = 0

        override val location get() = at.clone()
        override val walking = false

        override fun walkTo(place: Location, slowly: Boolean) {
            walks++
            if (at.distance(place) < reach) at = place.clone()
        }

        override fun putAt(place: Location) {
            puts += place.clone()
            if (isHeld) return
            at = place.clone()
        }

        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit
        override fun remove() = Unit
    }

    private lateinit var world: WorldMock
    private val goal by lazy { Location(world, 0.5, 70.0, 0.5) }
    private val body by lazy { FakeBody(Location(world, 12.5, 70.0, 0.5)) }

    /** From so far away it gets there on foot. */
    private var reach = 0.0

    /** It cannot be put anywhere either. */
    private var isHeld = false

    @BeforeEach
    fun start() {
        MockBukkit.mock()
        world = WorldMock(Material.GRASS_BLOCK, 69)
        for (x in -1..1) for (z in -1..1) world.loadChunk(x, z)
    }

    @AfterEach
    fun stop() = MockBukkit.unmock()

    private fun ends(way: Way): Arrival {
        repeat(100) {
            val now = way.look(body, 2)
            if (now != Arrival.ON_THE_WAY) return now
        }
        return Arrival.ON_THE_WAY
    }

    @Test
    fun `who does not get there is put there after some walks`() {
        val way = Way(goal)
        assertEquals(Arrival.THERE, ends(way))
        assertEquals(listOf(goal), body.puts)
        assertTrue(body.walks in 3..13, "${body.walks}")
        assertNull(way.whyNot)
    }

    @Test
    fun `beside what hurts nobody is put, but near it, and walks the last bit`() {
        world.getBlockAt(1, 69, 0).type = Material.MAGMA_BLOCK
        reach = 5.0
        assertEquals(Arrival.THERE, ends(Way(goal)))
        assertTrue(body.walks in 4..14, "${body.walks}")
        assertEquals(1, body.puts.size)
        assertEquals(1.0, body.puts.single().distance(goal))
        assertEquals(-0.5, body.puts.single().x)
    }

    @Test
    fun `without the last bit on foot it stays, and says why`() {
        world.getBlockAt(1, 69, 0).type = Material.MAGMA_BLOCK
        val way = Way(goal)
        assertEquals(Arrival.STUCK, ends(way))
        assertTrue(goal !in body.puts)
        assertEquals("there is no way to the workplace on foot, and nobody can appear there, because magma block at 1, 69, 0 is right beside it", way.whyNot)
    }

    @Test
    fun `who can neither walk nor be put is stuck only after a while`() {
        isHeld = true
        val way = Way(goal)
        // Who goes after something for 400 ticks can leave it alone before that.
        repeat(210) { assertEquals(Arrival.ON_THE_WAY, way.look(body, 2), "look $it") }
        assertEquals(Arrival.STUCK, ends(way))
        assertTrue(body.puts.size > 100, "${body.puts.size}")
    }
}
