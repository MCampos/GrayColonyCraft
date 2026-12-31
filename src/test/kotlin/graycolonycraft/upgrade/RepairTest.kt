package graycolonycraft.upgrade

import graycolonycraft.building.BuildingState
import graycolonycraft.command.STEP
import org.bukkit.Material
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A building that is under repair. Nothing orders one yet, so the state comes out of the database here. */
class RepairTest : UpgradeTest() {
    private val planks get() = Depot.level1.parts.filterValues { it.block == "oak_planks" }.keys.map { at(it.x, it.y, it.z) }

    /** The [type] is under repair, and two planks of the Depot are gone. */
    private fun damage(type: String = "depot") {
        found()
        finishHut()
        buildDepot()
        restart {
            planks.take(2).forEach { it.type = Material.AIR }
            // The world of a test is never saved, so all would be built again.
            sql { it.execute("UPDATE building SET state = CASE type WHEN '$type' THEN 'UNDER_REPAIR' ELSE 'FINISHED' END") }
        }
        drain()
    }

    @Test
    fun `it is in use at its own level, the builder pays for what is missing, and then it is finished`() {
        damage()
        assertEquals(BuildingState.UNDER_REPAIR, depot.state)
        assertTrue(depot.isInUse && !depot.isUpgraded && builds.isUnfinished(depot))
        tick(STEP * 2)
        drain()
        assertTrue("Depot, level 1" in reply("colony info") && "under repair" in builds.state(depot), builds.state(depot))
        assertEquals(mapOf("oak_planks" to 2), builds.needs(world, depot)!!.filter { it.missing > 0 }.associate { it.item to it.missing })
        inside(at(1, 0, 0)).setItem(0, ItemStack.of(Material.DIAMOND, 5))
        put(mapOf(Material.OAK_PLANKS to 3))
        val all = everything()
        tickAndCount(STEP * 6, all)
        assertStands(Depot.level1)
        assertEquals(1 to BuildingState.FINISHED, depot.run { level to state })
        assertEquals(listOf(ItemStack.of(Material.OAK_PLANKS, 1)), hutChest().contents.filterNotNull())
        assertEquals(ItemStack.of(Material.DIAMOND, 5), inside(at(1, 0, 0)).getItem(0))
        assertTrue("Your Depot is repaired." in drain())
    }

    @Test
    fun `it cannot be upgraded until it is done`() {
        damage()
        assertEquals("The Depot is being repaired.", builds.upgradeRefusal(world, depot))
        put(mapOf(Material.OAK_PLANKS to 2))
        tick(STEP * 6)
        assertNull(builds.upgradeRefusal(world, depot))
    }

    @Test
    fun `a stop goes on with it, and a cancel leaves it at its level`() {
        damage()
        restart()
        assertEquals(BuildingState.UNDER_REPAIR, depot.state)
        drain()
        assertTrue(player.performCommand("colony build cancel"))
        val answer = next(player)
        assertTrue(answer.startsWith("Repairing the Depot stopped: you cancelled it.") && "It stays at level 1." in answer, answer)
        assertEquals(1 to BuildingState.FINISHED, depot.run { level to state })
        assertNull(builds.current(colonies.all().single()))
    }

    @Test
    fun `a Builder's Hut under repair pays for the others`() {
        damage("builders_hut")
        val hut = building("builders_hut")
        assertEquals(BuildingState.UNDER_REPAIR, hut.state)
        put(mapOf(Material.OAK_PLANKS to 2))
        // As if the Depot had been ordered meanwhile.
        val needs = builds.needs(world, depot.copy(state = BuildingState.UNDER_CONSTRUCTION))!!
        assertEquals(2, needs.single { it.item == "oak_planks" }.inChest)
        assertFalse(needs.isEmpty())
    }
}
