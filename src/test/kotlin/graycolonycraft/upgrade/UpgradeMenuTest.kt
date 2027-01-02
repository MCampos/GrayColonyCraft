package graycolonycraft.upgrade

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.building.Styles
import graycolonycraft.command.STEP
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.ColonyMenu
import graycolonycraft.placing.HALL_STEPS
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.entity.PlayerMock
import java.time.Instant
import java.util.UUID

/** The page "Upgrades" in the menu of the Town Hall. */
class UpgradeMenuTest : UpgradeTest() {
    /** All three stand. For the levels of the two others the rules read only what is stored. */
    private fun begin(hall: Int = 2, hut: Int = 2) {
        orderHall()
        finishHut()
        supplyHall()
        tick(STEP * (HALL_STEPS + 1))
        assertTrue("Your Town Hall is finished." in drain())
        buildDepot()
        setLevel("town_hall", hall)
        setLevel("builders_hut", hut)
        drain()
    }

    private fun name(item: ItemStack) = PlainTextComponentSerializer.plainText().serialize(item.itemMeta.itemName())
    private fun items(by: PlayerMock = player) = by.openInventory.topInventory.contents.toList()
    private fun slotOf(title: String, by: PlayerMock = player) = items(by).indexOfFirst { it != null && name(it).startsWith(title) }
    private fun words(title: String) = plain(items()[slotOf(title)]!!).joinToString(" ")

    private fun click(title: String, by: PlayerMock = player) {
        by.simulateInventoryClick(by.openInventory, ClickType.LEFT, slotOf(title, by))
        tick(1)
    }

    private fun open() {
        player.inventory.setItemInMainHand(null)
        use(spot)
        assertTrue(player.openInventory.topInventory.holder is ColonyMenu)
        click("Upgrades")
        assertTrue(player.openInventory.topInventory.holder is ClickMenu)
    }

    @Test
    fun `it shows the level, what the next one brings and costs, and what is there of it`() {
        begin()
        put(mapOf(Material.COBBLESTONE to 1, Material.BARREL to 1))
        open()
        val words = words("Depot, level 1")
        assertTrue("Level 2 has more: 1 barrel." in words, words)
        for (cost in listOf("1 barrel, in store: 1", "2 cobblestone, in store: 1", "1 oak plank, in store: 0")) assertTrue(cost in words, words)
        assertTrue(words.endsWith("Click to order level 2."), words)
    }

    @Test
    fun `the first click orders nothing, a double click neither, and the second one does`() {
        begin()
        open()
        click("Depot")
        assertTrue(words("Depot").endsWith("Click again to confirm the order."), words("Depot"))
        click("Depot")
        tick(20)
        assertEquals(1 to BuildingState.FINISHED, depot.run { level to state })
        click("Depot")
        val answer = next(player)
        assertTrue(answer.startsWith("The Depot is being upgraded to level 2: "), answer)
        assertEquals(2 to BuildingState.UNDER_CONSTRUCTION, depot.run { level to state })
        player.closeInventory()
        open()
        assertTrue("Going up to level 2: under construction" in words("Depot, level 1"), words("Depot"))
        put(Depot.more)
        tick(STEP * (Depot.STEPS + 2))
        assertStands(Depot.level2)
        player.closeInventory()
        open()
        assertEquals("There is no higher level.", words("Depot, level 2"))
    }

    @Test
    fun `the small farm ends at level 4, and the large one beside it goes on to 5`() {
        begin(hall = 5, hut = 5)
        val corner = depot.corner
        for ((i, style) in listOf(Styles.SMALL, "standard").withIndex()) {
            val farm = Building(UUID.randomUUID(), depot.colony, "farm", 4, corner.copy(x = corner.x + 40 * (i + 1)), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH, style)
            var stored = false
            colonies.add(farm) { stored = true }
            waitUntil { stored }
            open()
            val words = words("Farm, level 4")
            assertEquals(style == Styles.SMALL, words == "There is no higher level.", words)
            assertEquals(style != Styles.SMALL, "Level 5 has more: 1 barrel." in words, words)
            player.closeInventory()
            colonies.remove(farm) {}
            tick(5)
        }
    }

    @Test
    fun `a page that is opened again has forgotten the first click`() {
        begin()
        open()
        click("Depot")
        tick(20)
        player.closeInventory()
        open()
        assertTrue(words("Depot").endsWith("Click to order level 2."), words("Depot"))
        click("Depot")
        tick(20)
        assertEquals(1 to BuildingState.FINISHED, depot.run { level to state })
    }

    @Test
    fun `no building gets above the Town Hall or the Builder's Hut, also when that changes between the clicks`() {
        begin(hall = 1, hut = 1)
        open()
        assertTrue(words("Depot").endsWith("The Town Hall has to reach level 2 first."), words("Depot"))
        click("Depot")
        assertEquals("The Town Hall has to reach level 2 first.", said())
        setLevel("town_hall", 2)
        click("Depot")
        assertEquals("The Builder's Hut has to reach level 2 first.", said())
        setLevel("builders_hut", 2)
        click("Depot")
        tick(20)
        setLevel("town_hall", 1)
        click("Depot")
        assertEquals("The Town Hall has to reach level 2 first.", said())
        assertEquals(1 to BuildingState.FINISHED, depot.run { level to state })
    }

    @Test
    fun `the Town Hall goes first, then the Builder's Hut, and neither waits for the other for ever`() {
        begin(hall = 1, hut = 1)
        open()
        assertTrue(words("Town Hall").endsWith("Click to order level 2."), words("Town Hall"))
        assertTrue(words("Builder's Hut").endsWith("The Town Hall has to reach level 2 first."), words("Builder's Hut"))
        player.closeInventory()
        setLevel("town_hall", 2)
        open()
        assertTrue(words("Town Hall").endsWith("The Builder's Hut has to reach level 2 first."), words("Town Hall"))
        assertTrue(words("Builder's Hut").endsWith("Click to order level 2."), words("Builder's Hut"))
    }

    @Test
    fun `a block of the player in the way is named in the menu, and the clicks order nothing`() {
        begin()
        at(3, 0, 0).type = Material.BOOKSHELF
        open()
        assertTrue("bookshelf at 109, 70, -30" in words("Depot"), words("Depot"))
        repeat(2) {
            click("Depot")
            assertTrue("bookshelf at 109, 70, -30" in said()!!)
            tick(20)
        }
        assertEquals(1 to BuildingState.FINISHED, depot.run { level to state })
    }

    @Test
    fun `a visitor cannot open the page`() {
        begin()
        val visitor = newPlayer("Visitor")
        visitor.location = Location(world, 100.5, 70.0, -21.5)
        use(spot, by = visitor)
        assertTrue(visitor.openInventory.topInventory.holder is ColonyMenu)
        click("Upgrades", visitor)
        assertTrue(visitor.openInventory.topInventory.holder is ColonyMenu)
    }

    @Test
    fun `the old hut without a chest is not in it`() {
        begin()
        lookFrom(100, 70, -32, 0f)
        sendHut()
        next(player)
        tick(STEP * 80)
        assertEquals(BuildingState.FINISHED, building("hut").state)
        lookFrom(100, 70, -21, 0f)
        open()
        assertEquals(3, items().count { it != null })
    }

    /** With this Town Hall the land of the colony ends at x 271. */
    @Test
    fun `the page says how much land a higher Guard Tower wins`() {
        begin(hall = 5, hut = 5)
        fun added(x: Int, level: Int): String {
            val tower = Building(UUID.randomUUID(), depot.colony, "guard_tower", level, depot.corner.copy(x = x), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
            var stored = false
            colonies.add(tower) { stored = true }
            waitUntil { stored }
            open()
            val words = words("Guard Tower")
            player.closeInventory()
            colonies.remove(tower) {}
            tick(5)
            return words
        }
        val land = Regex("When it is finished, it adds (\\d+) squares of 16 x 16 blocks to the land of your colony\\.")
        // It reaches one chunk at levels 1 and 2, and two at level 3.
        val three = added(268, 2).let { words -> land.find(words)?.groupValues?.get(1)?.toInt() ?: error(words) }
        assertTrue(three in 7..8, "$three")
        assertTrue("It adds no land to your colony here." in added(268, 1))
        assertTrue("It adds no land to your colony here." in added(100, 2))
    }
}
