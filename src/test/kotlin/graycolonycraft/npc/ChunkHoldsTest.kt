package graycolonycraft.npc

import org.bukkit.Location
import org.bukkit.plugin.Plugin
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.world.WorldMock

class ChunkHoldsTest {
    /** Like the server: one ticket for each plugin and chunk, however often it is asked for. */
    private class TicketWorld : WorldMock() {
        val tickets = mutableSetOf<Pair<Int, Int>>()
        override fun addPluginChunkTicket(x: Int, z: Int, plugin: Plugin) = tickets.add(x to z)
        override fun removePluginChunkTicket(x: Int, z: Int, plugin: Plugin) = tickets.remove(x to z)
    }

    private val server = MockBukkit.mock()
    private val holds = ChunkHolds(MockBukkit.createMockPlugin())
    private val world = TicketWorld().also { server.addWorld(it) }

    @AfterEach
    fun stop() = MockBukkit.unmock()

    @Test
    fun `a chunk is held until the last of several holds is over, and then given back`() {
        holds.hold(Location(world, -1.0, 70.0, 20.0))
        server.scheduler.performTicks(1)
        holds.hold(Location(world, -16.0, 70.0, 16.0))
        server.scheduler.performTicks(1)
        assertEquals(setOf(-1 to 1), world.tickets)
        server.scheduler.performTicks(1)
        assertEquals(emptySet<Any>(), world.tickets)
        // And once more from the start.
        holds.hold(Location(world, -1.0, 70.0, 20.0))
        assertEquals(setOf(-1 to 1), world.tickets)
        server.scheduler.performTicks(2)
        assertEquals(emptySet<Any>(), world.tickets)
    }

    @Test
    fun `chunks are held apart from each other`() {
        holds.hold(Location(world, 0.0, 70.0, 0.0))
        server.scheduler.performTicks(1)
        holds.hold(Location(world, 16.0, 70.0, 0.0))
        assertEquals(setOf(0 to 0, 1 to 0), world.tickets)
        server.scheduler.performTicks(1)
        assertEquals(setOf(1 to 0), world.tickets)
    }
}
