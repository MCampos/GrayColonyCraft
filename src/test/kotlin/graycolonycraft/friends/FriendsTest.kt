package graycolonycraft.friends

import graycolonycraft.building.BuildingItem
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Rank
import graycolonycraft.colony.Right
import graycolonycraft.colony.RightOfRank
import graycolonycraft.colony.StoreResult
import graycolonycraft.colony.hearersOf
import graycolonycraft.colony.restsWithout
import graycolonycraft.colony.runnerOf
import graycolonycraft.placing.BUTTON_CONFIRM
import graycolonycraft.placing.HallTest
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryType
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.inventory.InventoryMock

/** The page and the command with which the owner gives ranks, and what an officer can do in his place. */
class FriendsTest : HallTest() {
    private lateinit var ada: PlayerMock
    private lateinit var ben: PlayerMock
    private val friends get() = colonies.friends
    private val alpha: Colony get() = colonies.ownedBy(player.uniqueId)!!

    @BeforeEach
    fun meet() {
        ada = newPlayer("Ada")
        ben = newPlayer("Ben")
        for (one in listOf(ada, ben)) one.location = Location(world, 100.5, 70.0, -10.5)
    }

    private fun words(item: ItemStack) = PlainTextComponentSerializer.plainText().serialize(item.itemMeta.itemName())
    private fun names(of: PlayerMock = player) = of.openInventory.topInventory.contents.filterNotNull().map(::words)

    /** MockBukkit has none when nothing is open. */
    private fun kindShown(to: PlayerMock) = (to.openInventory.topInventory as Inventory?)?.type

    private fun click(title: String, by: PlayerMock = player) {
        val at = by.openInventory.topInventory.contents.indexOfFirst { it != null && words(it) == title }
        assertTrue(at >= 0, "$title is not in ${names(by)}")
        by.simulateInventoryClick(by.openInventory, ClickType.LEFT, at)
        tick(1)
    }

    /** A switch of the page of the ranks: a row for each [rank]. */
    private fun clickSwitch(rank: Rank, right: Right, by: PlayerMock = player) {
        by.simulateInventoryClick(by.openInventory, ClickType.LEFT, Rank.GIVEN.indexOf(rank) * 9 + 2 + right.ordinal)
        tick(1)
    }

    private fun say(command: String, by: PlayerMock = player): String {
        quiet()
        assertTrue(by.performCommand("colony $command"))
        return next(by)
    }

    private fun quiet() = listOf(player, ada, ben).forEach { one -> generateSequence { said(one) }.count() }

    /** All that was said has been stored. */
    private fun settle() {
        var isStored = false
        colonies.restyle(alpha, alpha.style) { isStored = true }
        val deadline = System.nanoTime() + 20_000_000_000
        while (!isStored) {
            check(System.nanoTime() < deadline) { "not stored" }
            tick(1)
            Thread.sleep(1)
        }
    }

    private fun openFriends(by: PlayerMock) {
        use(spot, by = by)
        tick(1)
        click("Friends", by)
    }

    @Test
    fun `the owner adds a friend on the page, makes him an officer and takes it away`() {
        orderHall()
        quiet()
        openFriends(player)
        assertTrue("Player0" in names())
        click("Add a player")
        assertTrue(names().containsAll(listOf("Ada", "Ben")) && "Player0" !in names(), "${names()}")
        click("Ada")
        click("Friend")
        assertEquals("Ada is now a friend of \"Colony of Player0\".", next(player))
        assertEquals("You are now a friend of the colony \"Colony of Player0\".", next(ada))
        assertEquals(Rank.FRIEND, friends.rankOf(ada.uniqueId, alpha))
        click("Officer")
        assertEquals("Ada is now an officer of \"Colony of Player0\".", next(player))
        click("Back")
        click("Ada")
        click("Neutral")
        assertEquals("Ada has no rank in \"Colony of Player0\" any more.", next(player))
        assertEquals(Rank.NEUTRAL, friends.rankOf(ada.uniqueId, alpha))
        settle()
        restart()
        assertNull(friends.memberOf(ada.uniqueId, alpha))
    }

    @Test
    fun `an officer gives ranks up to a friend, and never touches an officer or the owner`() {
        found()
        assertTrue("now an officer" in say("friends set Ada officer"))
        assertTrue("now a friend" in say("friends add Ben", ada))
        // The owner hears of it, as of everything that he has not done himself.
        assertEquals("Ben is now a friend of \"Alpha\".", next(player))
        assertEquals("Only the owner can change who is an officer.", say("friends set Ben officer", ada))
        assertEquals("The owner stays the owner.", say("friends set Player0 hostile", ada))
        assertEquals("The owner stays the owner.", say("friends remove Player0"))
        settle()
        assertEquals(listOf(Rank.OWNER, Rank.OFFICER, Rank.FRIEND), listOf(player, ada, ben).map { friends.rankOf(it.uniqueId, alpha) })
        // Nor one officer another one.
        say("friends set Ben officer")
        assertEquals("Only the owner can change who is an officer.", say("friends remove Ada", ben))
        // Who is only a friend does neither.
        say("friends set Ben friend")
        settle()
        ben.performCommand("colony friends add Ada")
        next(ben)
        assertEquals(Rank.OFFICER, friends.rankOf(ada.uniqueId, alpha))
    }

    @Test
    fun `only the owner switches, and at once an open chest shuts`() {
        orderHall()
        say("friends set Ada officer")
        say("friends add Ben")
        settle()
        quiet()
        openFriends(ada)
        click("What each rank may do", ada)
        clickSwitch(Rank.FRIEND, Right.CHESTS, ada)
        assertEquals("Only the owner can change what a rank may do.", next(ada))
        assertTrue(friends.allows(alpha, Rank.FRIEND, Right.CHESTS))
        openFriends(player)
        click("What each rank may do")
        ben.openInventory(object : InventoryMock(null, InventoryType.CHEST) {
            override fun getLocation() = spot.location
        })
        clickSwitch(Rank.FRIEND, Right.CHESTS)
        assertFalse(friends.may(ben.uniqueId, Right.CHESTS, alpha))
        assertTrue(kindShown(ben) != InventoryType.CHEST, "still open")
        // What nobody can switch does nothing.
        clickSwitch(Rank.NEUTRAL, Right.FRIENDS)
        assertFalse(friends.allows(alpha, Rank.NEUTRAL, Right.FRIENDS))
        settle()
        restart()
        assertEquals(listOf(true, false, true), listOf(Right.DOORS, Right.CHESTS, Right.BLOCKS).map { friends.may(ben.uniqueId, it, alpha) })
    }

    @Test
    fun `a page that is still open does nothing any more for who has lost his rank`() {
        orderHall()
        say("friends set Ada officer")
        settle()
        openFriends(ada)
        click("Add a player", ada)
        click("Ben", ada)
        say("friends remove Ada")
        settle()
        quiet()
        click("Friend", ada)
        settle()
        assertEquals(Rank.NEUTRAL, friends.rankOf(ben.uniqueId, alpha))
    }

    @Test
    fun `the right is asked again after the click, before anything is done`() {
        orderHall()
        say("friends set Ada officer")
        settle()
        openFriends(ada)
        click("Add a player", ada)
        click("Ben", ada)
        quiet()
        val at = ada.openInventory.topInventory.contents.indexOfFirst { it != null && words(it) == "Friend" }
        ada.simulateInventoryClick(ada.openInventory, ClickType.LEFT, at)
        friends.give(alpha, ada.uniqueId, "Ada", Rank.NEUTRAL) { }
        tick(1)
        assertEquals("You may no longer do this in \"Colony of Player0\".", next(ada))
        settle()
        assertEquals(Rank.NEUTRAL, friends.rankOf(ben.uniqueId, alpha))
    }

    @Test
    fun `who is away reads it when he comes, once, and a changed name does not matter`() {
        found()
        ada.disconnect()
        assertTrue("now a friend" in say("friends add ada"))
        settle()
        quiet()
        ada.reconnect()
        assertEquals("You are now a friend of the colony \"Alpha\".", next(ada))
        settle()
        ada.disconnect()
        quiet()
        ada.reconnect()
        settle()
        assertNull(said(ada))
        ada.name = "Lovelace"
        ada.disconnect()
        ada.reconnect()
        settle()
        assertEquals("Lovelace", friends.listOf(alpha).single().member.name)
        assertTrue("Lovelace" in say("friends"))
    }

    @Test
    fun `the command completes names and ranks, and says what it cannot do`() {
        found()
        fun offers(line: String, by: PlayerMock = player) = server.getCommandTabComplete(by, line).toSet()
        assertEquals(setOf("add"), offers("colony friends a"))
        assertEquals(setOf("Ada", "Ben"), offers("colony friends add "))
        assertEquals(emptySet<String>(), offers("colony friends remove "))
        assertEquals(setOf("officer", "friend", "neutral", "hostile"), offers("colony friends set Ada "))
        assertEquals("\"Alpha\" has no friends yet. Add one with /colony friends add <player>.", say("friends"))
        assertEquals("Nobody called \"Nobody\" has been on this server.", say("friends add Nobody"))
        assertTrue(say("friends set Ada king").startsWith("Usage: "))
        assertTrue(say("friends add").startsWith("Usage: "))
        say("friends add ADA")
        assertEquals("Ada is a friend already.", say("friends add Ada"))
        assertEquals(setOf("Ada"), offers("colony friends remove "))
        assertEquals(emptySet<String>(), offers("colony friends remove ", ben))
    }

    @Test
    fun `a friend reads the pages of the Town Hall but changes nothing, and who is hostile does not open them`() {
        orderHall()
        say("friends add Ada")
        say("friends set Ben hostile")
        settle()
        use(spot, by = ada)
        tick(1)
        assertTrue("Friends" in names(ada))
        quiet()
        click("Friends", ada)
        assertTrue("Add a player" !in names(ada), "${names(ada)}")
        use(spot, by = ben)
        tick(1)
        assertTrue(kindShown(ben) != InventoryType.CHEST)
    }

    @Test
    fun `an officer keeps the colony running and hears of it, and only while he is there`() {
        found()
        assertEquals(player, colonies.runnerOf(alpha, server))
        assertTrue(colonies.restsWithout(player, alpha))
        say("friends set Ada officer")
        say("friends add Ben")
        settle()
        assertEquals(setOf(player, ada), colonies.hearersOf(alpha, server).toSet())
        assertFalse(colonies.restsWithout(player, alpha))
        assertFalse(colonies.restsWithout(ben, alpha))
        player.disconnect()
        assertEquals(ada, colonies.runnerOf(alpha, server))
        assertTrue(colonies.restsWithout(ada, alpha))
        ada.disconnect()
        assertNull(colonies.runnerOf(alpha, server))
    }

    @Test
    fun `an officer builds in the colony where he stands, and founds his own one elsewhere`() {
        orderHall()
        say("friends set Ada officer")
        settle()
        confirm(hut, hutSpot, ada)
        assertTrue(generateSequence { next(ada) }.first { "Builder's Hut" in it }.startsWith("The Builder's Hut is being built"))
        settle()
        assertEquals(listOf("town_hall", "builders_hut"), colonies.buildingsOf(alpha).map { it.type })
        assertNull(colonies.ownedBy(ada.uniqueId))
        ada.location = Location(world, 3000.5, 70.0, 0.5)
        found(ada, "Beta")
        assertEquals(alpha.id, colonies.at(world.key.toString(), 100, 0)?.id)
        assertEquals("Beta", colonies.ownedBy(ada.uniqueId)?.name)
        // The command means the colony where he stands, and else his own.
        fun meant(x: Double): String {
            ada.location = Location(world, x, 70.0, 0.5)
            return say("info", ada)
        }
        assertTrue("Colony of Player0" in meant(100.5))
        assertTrue("Beta" in meant(3000.5))
        assertTrue("Beta" in meant(9000.5))
    }

    @Test
    fun `a friend cannot place a building, and his block stays his`() {
        orderHall()
        say("friends add Ada")
        settle()
        for (x in 116..130) for (z in -36..-6) world.getBlockAt(x, 69, z).type = Material.STONE
        ada.inventory.setItemInMainHand(BuildingItem.of(hut))
        use(hutSpot.getRelative(org.bukkit.block.BlockFace.DOWN), by = ada)
        tick(5)
        assertEquals(1, carries(hut, ada))
        assertEquals(1, colonies.buildingsOf(alpha).size)
        // And one who loses the right while the page of his outline is open.
        friends.switch(alpha, RightOfRank(Rank.FRIEND, Right.BUILD), true) { assertEquals(StoreResult.STORED, it) }
        settle()
        use(hutSpot.getRelative(org.bukkit.block.BlockFace.DOWN), by = ada)
        assertTrue(menuIsOpen(ada))
        friends.switch(alpha, RightOfRank(Rank.FRIEND, Right.BUILD), false) { }
        ada.simulateInventoryClick(ada.openInventory, ClickType.LEFT, BUTTON_CONFIRM)
        settle()
        assertEquals(1, colonies.buildingsOf(alpha).size)
        assertEquals(1, carries(hut, ada))
    }
}
