package graycolonycraft.border

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.command.HutTest
import graycolonycraft.command.STEP
import graycolonycraft.command.STEPS
import graycolonycraft.storage.SqliteColonyStorage
import org.bukkit.Material
import graycolonycraft.guard.GuardFeature
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/** What the owner sees of land that grows, through the whole plugin. */
class LandNewsTest : HutTest() {
    private val colony: Colony get() = colonies.ownedBy(player.uniqueId)!!

    /** As it is in a database from before. It is far away, where nothing is loaded. */
    private fun addHall(level: Int, id: UUID = UUID.randomUUID()) = restart {
        SqliteColonyStorage(file).use {
            val owners = it.loadAll().first { one -> one.owner == player.uniqueId }
            val corner = BlockPosition(world.key.toString(), 30, 70, -60)
            it.add(Building(id, owners.id, Blueprints.TOWN_HALL.name, level, corner, Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH))
        }
    }

    private fun aboutLand() = drain().filter { "land" in it }
    private fun claim() = reply("colony info").lines().single { it.startsWith("Claim: ") }

    @Test
    fun `the owner of a colony from before is told once, and info shows the size`() {
        found()
        assertEquals("Claim: 176 x 176 blocks. With the Town Hall at level 2: 208 x 208 blocks", claim())
        addHall(3)
        assertEquals(listOf("The land of your colony has grown to 240 x 240 blocks."), aboutLand())
        assertEquals("Claim: 240 x 240 blocks. With the Town Hall at level 4: 272 x 272 blocks", claim())
        assertTrue("\nLevel: 3\n" in reply("colony info"))
        repeat(2) {
            restart()
            assertEquals(emptyList<String>(), aboutLand())
        }
    }

    @Test
    fun `who was away is told when he comes back`() {
        found()
        player.disconnect()
        addHall(5)
        assertEquals(emptyList<String>(), aboutLand())
        player.reconnect()
        assertEquals(listOf("The land of your colony has grown to 336 x 336 blocks."), aboutLand())
        player.disconnect()
        player.reconnect()
        assertEquals(emptyList<String>(), aboutLand())
        assertEquals("Claim: 336 x 336 blocks", claim())
    }

    @Test
    fun `land that a neighbour stops, and the owner is told once`() {
        found()
        val other = newPlayer("Other")
        other.location = player.location
        foundNear(other, "Beta", 100 + 176)
        addHall(2)
        val why = "the land of the colony \"Beta\" is in the way"
        assertEquals(listOf("The land of your colony stays at 176 x 176 blocks. There is no room for more, because $why."), aboutLand())
        assertEquals("Claim: 176 x 176 blocks. It cannot grow: $why", claim())
        assertTrue("\nLevel: 2\n" in reply("colony info"))
        restart()
        assertEquals(emptyList<String>(), aboutLand())
    }

    @Test
    fun `a building on the new land goes on after a restart`() {
        found()
        for (x in 9..15) for (z in -4..1) world.loadChunk(x, z)
        for (x in 180..215) for (z in -36..-6) world.getBlockAt(x, 69, z).type = Material.STONE
        // The land ends at 191 first, and at 207 with level 2.
        lookFrom(198, 70, -21, 0f)
        assertEquals("The hut must stand inside your claim, with at least one block between it and the edge.", orderHut())
        addHall(2)
        drain()
        assertTrue(orderHut().startsWith("A hut goes up in front of you"))
        tick(STEP * 30)
        restart()
        assertEquals(2, colony.level)
        drain()
        tick(STEP * (STEPS + 1))
        assertTrue("Your hut is finished." in drain())
    }

    private fun tower(x: Int, level: Int) = SqliteColonyStorage(file).use {
        val id = it.loadAll().first { one -> one.owner == player.uniqueId }.id
        it.add(Building(UUID.randomUUID(), id, GuardFeature.TYPE, level, BlockPosition(world.key.toString(), x, 70, -20), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH))
    }

    @Test
    fun `what towers have won is told once and info names it`() {
        found()
        restart { tower(180, 1) }
        // The tower stands in the last chunks of the square, two along z.
        val first = colony.won.chunks.size
        assertTrue(first in 3..4)
        assertEquals(listOf("Your Guard Towers have added $first squares of 16 x 16 blocks to the land of your colony."), aboutLand())
        assertEquals("Claim: 176 x 176 blocks and $first squares of 16 x 16 blocks around it. With the Town Hall at level 2: 208 x 208 blocks", claim())
        restart()
        assertEquals(emptyList<String>(), aboutLand())
        // The square grows over all of it: then only that is told.
        addHall(2)
        assertEquals(0, colony.claim.outer.size - colony.won.chunks.size + first)
        val told = aboutLand()
        assertTrue(told.first().startsWith("The land of your colony has grown to 208 x 208 blocks"), "$told")
        restart()
        assertEquals(emptyList<String>(), aboutLand())
    }
}
