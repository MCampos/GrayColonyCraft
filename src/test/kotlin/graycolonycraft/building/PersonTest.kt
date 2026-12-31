package graycolonycraft.building

import org.bukkit.Location
import org.bukkit.Material
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock

internal class PersonTest {
    private class FakeBody(override val location: Location) : Body {
        override val walking = false
        override fun walkTo(place: Location, slowly: Boolean) = Unit
        override fun putAt(place: Location) = Unit
        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit
        override fun remove() = Unit
    }

    private lateinit var server: ServerMock

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
    }

    @AfterEach
    fun stop() {
        MockBukkit.unmock()
    }

    @Test
    fun `a new body comes 2 ticks after the last one went, and not before`() {
        val place = Location(server.addSimpleWorld("world"), 0.5, 70.0, 0.5)
        var made = 0
        val person = Person { made++; FakeBody(it) }
        assertTrue(person.appear(place))
        assertEquals(1, made)
        // It takes the old body away first; each answer is yes, because Citizens has not refused anything.
        val after = (0..2).map {
            if (it > 0) server.scheduler.performTicks(1)
            assertTrue(person.appear(place))
            made
        }
        assertEquals(listOf(1, 1, 2), after)
    }

    @Test
    fun `beside what hurts nobody appears, but near it`() {
        val world = server.addSimpleWorld("world")
        for (x in -1..0) for (z in -1..0) world.loadChunk(x, z)
        for (x in -9..9) for (z in -9..9) world.getBlockAt(x, 69, z).type = Material.STONE
        world.getBlockAt(1, 69, 0).type = Material.MAGMA_BLOCK
        val places = mutableListOf<Location>()
        val place = Location(world, 0.5, 70.0, 0.5)
        assertTrue(Person { places += it; FakeBody(it) }.appear(place))
        assertNull(places.single().harmBeside())
        assertTrue(places.single().distance(place) in 1.0..3.0)
        for (x in -9..9) world.getBlockAt(x, 69, 0).type = Material.MAGMA_BLOCK
        for (x in -9..9) for (z in listOf(-6, -3, 3, 6)) world.getBlockAt(x, 69, z).type = Material.MAGMA_BLOCK
        assertTrue(Person { places += it; FakeBody(it) }.appear(place))
        assertEquals(1, places.size)
    }

    @Test
    fun `each body walks as fast as its person, which is never slower than usual`() {
        val place = Location(server.addSimpleWorld("world"), 0.5, 70.0, 0.5)
        val told = mutableListOf<Double>()
        val person = Person { at ->
            object : Body by FakeBody(at) {
                override fun hurries(times: Double) {
                    told += times
                }
            }
        }
        person.walkingSpeed = 0.5
        person.appear(place)
        assertEquals(emptyList<Double>(), told)
        person.walkingSpeed = 1.2
        person.walkingSpeed = 1.2
        assertEquals(listOf(1.2), told)
        person.walkingSpeed = 9.0
        person.vanish()
        server.scheduler.performTicks(2)
        person.appear(place)
        assertEquals(listOf(1.2, 1.3, 1.3), told)
    }
}
