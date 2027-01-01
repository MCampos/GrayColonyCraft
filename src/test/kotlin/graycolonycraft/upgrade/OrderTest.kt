package graycolonycraft.upgrade

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.colony.Colony
import graycolonycraft.command.STEP
import graycolonycraft.placing.HALL_STEPS
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The builder finishes what is in work before it turns to an upgrade that is ordered meanwhile. */
class OrderTest : UpgradeTest() {
    private val colony: Colony get() = colonies.all().single()
    private val townHall get() = building("town_hall")
    private val hut1 get() = building(Blueprints.BUILDERS_HUT.name)

    /** The list of the orders. Of those the builder takes the first that can go on. */
    private fun turn() = builds.inTurn(colony).map { "${it.type} ${it.level}" }

    private fun orderTownHall() {
        confirm()
        val answer = answer()
        assertTrue(answer.startsWith("The Town Hall is being built"), answer)
    }

    /** The Builder's Hut, the Depot and the Town Hall, from the oldest to the newest, and all are finished. The Town Hall is so only in the database. */
    private fun three() {
        found()
        finishHut()
        buildDepot()
        orderTownHall()
        restart { sql { it.execute("UPDATE building SET state = 'FINISHED'") } }
        assertEquals(listOf("builders_hut", "depot", "town_hall"), colonies.buildingsOf(colony).map { it.type })
        assertEquals(emptyList<String>(), turn())
        drain()
    }

    /** The first of the list. When the builder is at another one the owner has to say its number. */
    private fun cancel() {
        drain()
        val first = builds.inTurn(colony).first()
        val number = builds.progress(colony).indexOfFirst { it.building.id == first.id } + 1
        assertTrue(player.performCommand("colony build cancel"))
        var answer = answer()
        if (answer.startsWith("Type /colony build cancel")) {
            assertTrue(number > 1)
            assertTrue(player.performCommand("colony build cancel $number"))
            answer = answer()
        }
        assertTrue("you cancelled it" in answer, answer)
    }

    /** As a repair is ordered. */
    private fun repair(building: Building) {
        var isStored = false
        colonies.replace(building.copy(state = BuildingState.UNDER_REPAIR, orderedAt = builds.timeOfRepair(colony))) { isStored = true }
        waitUntil { isStored }
    }

    @Test
    fun `an upgrade waits until the house that goes up is finished, that of the Builder's Hut too, and all of it is paid`() {
        found()
        finishHut()
        buildDepot()
        orderTownHall()
        supplyHall()
        tick(STEP * 20)
        val done = builds.progress(colony).first().done!!
        assertTrue(done > 5)
        upgrade(hut1)
        upgrade()
        val all = listOf("town_hall 1", "builders_hut 2", "depot 2")
        assertEquals(all, turn())
        assertEquals(townHall, builds.current(colony))
        assertEquals(townHall, builds.paidFrom(hutSpot))
        tick(STEP * 20)
        assertTrue(builds.progress(colony).first().done!! > done + 5, "it goes on with what it is at")
        assertTrue("waits: the builder is building the Town Hall first" in builds.state(depot), builds.state(depot))
        assertTrue("waits: the builder is building the Town Hall first" in builds.state(hut1), builds.state(hut1))
        restart()
        assertEquals(all, turn())
        tick(STEP * (HALL_STEPS + 1))
        assertTrue("Your Town Hall is finished." in drain())
        assertEquals(all.drop(1), turn())
        assertEquals(hut1, builds.paidFrom(hutSpot))
        assertStands(Depot.level1)
        cancel()
        assertEquals(depot, builds.paidFrom(hutSpot))
        put(Depot.more)
        tick(STEP * (Depot.STEPS + 2))
        assertStands(Depot.level2)
    }

    @Test
    fun `old houses go up in the order in which that was ordered, also after a stop, and who is given up and ordered again comes last`() {
        three()
        upgrade(townHall)
        upgrade(hut1)
        upgrade()
        val all = listOf("town_hall 2", "builders_hut 2", "depot 2")
        assertEquals(all, turn())
        restart()
        assertEquals(all, turn())
        cancel()
        assertEquals(all.drop(1), turn())
        upgrade(townHall)
        val later = listOf("builders_hut 2", "depot 2", "town_hall 2")
        assertEquals(later, turn())
        restart()
        assertEquals(later, turn())
    }

    @Test
    fun `a new house that is given up and placed again comes last`() {
        found()
        finishHut()
        buildDepot()
        orderTownHall()
        upgrade()
        assertEquals(listOf("town_hall 1", "depot 2"), turn())
        cancel()
        assertEquals(listOf("depot 2"), turn())
        spot.type = Material.AIR
        orderTownHall()
        assertEquals(listOf("depot 2", "town_hall 1"), turn())
    }

    @Test
    fun `two orders in one tick have an order, also when the clock was set back`() {
        three()
        restart { sql { it.execute("UPDATE building SET ordered_at = ordered_at + 90000000000 WHERE type = 'depot'") } }
        var started = 0
        for (one in listOf(townHall, depot, hut1)) builds.upgrade(world, one, { error(it) }) { started++ }
        waitUntil { started == 3 }
        val all = listOf("town_hall 2", "depot 2", "builders_hut 2")
        assertEquals(all, turn())
        assertEquals(3, listOf(townHall, depot, hut1).map { it.orderedAt }.zipWithNext { a, b -> a < b }.count { it } + 1)
        // The plugin never gives one time to two. If somebody has changed the file, the older building comes first, before and after a stop.
        restart { sql { it.execute("UPDATE building SET ordered_at = 5") } }
        val equal = listOf("builders_hut 2", "depot 2", "town_hall 2")
        assertEquals(equal, turn())
        restart()
        assertEquals(equal, turn())
    }

    @Test
    fun `a repair comes after what the builder is at and before all other orders`() {
        three()
        var started = 0
        // In one tick, so they are as near to each other as orders can be.
        for (one in listOf(townHall, hut1)) builds.upgrade(world, one, { error(it) }) { started++ }
        waitUntil { started == 2 }
        repair(depot)
        val all = listOf("town_hall 2", "depot 1", "builders_hut 2")
        assertEquals(all, turn())
        restart()
        assertEquals(all, turn())
        // The next one comes after the first repair.
        cancel()
        assertEquals(listOf("depot 1", "builders_hut 2"), turn())
        repair(townHall)
        assertEquals(listOf("depot 1", "town_hall 1", "builders_hut 2"), turn())
    }

    @Test
    fun `repairs come after a new Builder's Hut that is ordered last and goes first, and before what waits for it`() {
        three()
        restart {
            sql {
                it.execute(
                    "INSERT INTO building SELECT 'aaaaaaaa-0000-4000-8000-000000000000', colony_id, 'residence', 1, world, corner_x, corner_y, " +
                        "corner_z + 30, direction, 'FINISHED', created_at + 1, style, ordered_at + 1000, replaces FROM building WHERE type = 'town_hall'",
                )
                it.execute("UPDATE building SET state = 'UNDER_CONSTRUCTION' WHERE type = 'depot'")
                it.execute("UPDATE building SET state = 'UNDER_CONSTRUCTION', ordered_at = ordered_at + 90000000000 WHERE type = 'builders_hut'")
            }
        }
        assertEquals(listOf("builders_hut 1", "depot 1"), turn())
        repair(building("residence"))
        repair(townHall)
        val all = listOf("builders_hut 1", "residence 1", "town_hall 1", "depot 1")
        assertEquals(all, turn())
        restart()
        assertEquals(all, turn())
    }

    @Test
    fun `of two repairs that wait the one that was ordered first comes first, not the older building`() {
        three()
        upgrade(hut1)
        repair(townHall)
        repair(depot)
        val all = listOf("builders_hut 2", "town_hall 1", "depot 1")
        assertEquals(all, turn())
        restart()
        assertEquals(all, turn())
    }
}
