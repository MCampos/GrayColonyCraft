package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.feature.Features
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID
import java.util.logging.Logger

/** How several buildings of one kind are told apart. */
internal class TitlesTest {
    private val home = Colony(UUID.randomUUID(), UUID.randomUUID(), "Alpha", BlockPosition("minecraft:world", 0, 70, 0), 1, Instant.EPOCH)

    private fun building(type: String, second: Long, colony: Colony = home) =
        Building(UUID.randomUUID(), colony.id, type, 1, BlockPosition("minecraft:world", 0, 70, 0), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH.plusSeconds(second))

    private fun titles(stored: List<Building>, asked: List<Building> = stored): List<String> {
        val service = ColonyService(MemoryStorage(home).also { it.buildings += stored }, { it.run() }, Logger.getLogger("test"))
        return asked.map(service::titleOf).also { service.close() }
    }

    @Test
    fun `one of a kind has its plain title, and several have a number by when they were founded`() {
        val (first, second, third) = listOf(1L, 2, 3).map { building("sawmill", it) }
        val farm = building("farm", 0)
        val elsewhere = building("sawmill", 0, home.copy(id = UUID.randomUUID()))
        assertEquals(listOf("Sawmill", "Farm"), titles(listOf(first, farm, elsewhere), listOf(first, farm)))
        assertEquals(listOf("Sawmill #1", "Sawmill #2", "Sawmill #3"), titles(listOf(third, first, second), listOf(first, second, third)))
        // What is ordered later changes nothing, nor does another order of those in the list.
        val upgraded = first.copy(level = 2, state = BuildingState.UNDER_CONSTRUCTION, orderedAt = Instant.EPOCH.plusSeconds(99))
        assertEquals(listOf("Sawmill #1", "Sawmill #2"), titles(listOf(second, upgraded), listOf(upgraded, second)))
        // One that is not stored yet, or no more.
        assertEquals(listOf("Sawmill #2", "Sawmill #1"), titles(listOf(first), listOf(second, building("sawmill", 0))))
    }

    @Test
    fun `words with a number and without one are the same words`() {
        assertEquals("the barrel of the Farm is full", withoutNumbers("the barrel of the Farm #12 is full"))
        assertEquals("Blacksmith #3", shortened("Blacksmith's Hut #3"))
    }

    @Test
    fun `so many of each kind a colony can have`() {
        val several = mapOf("warehouse" to 4, "couriers_hut" to 8, "cookhouse" to 4, "status_board" to 4) +
            listOf("sawmill", "stonemasons_hut", "smeltery", "blacksmiths_hut", "cowhands_hut", "shepherds_hut", "pig_hut", "chicken_hut").associateWith { 3 }
        assertEquals(several, several.keys.associateWith(Features::most))
        assertTrue(listOf("town_hall", "builders_hut").all { Features.most(it) == 1 })
        assertFalse(several.keys.any { it !in Blueprints.all })
    }
}
