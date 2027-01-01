package graycolonycraft.placing

import graycolonycraft.building.BuildingItem
import graycolonycraft.building.BuildingState
import graycolonycraft.command.STEP
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.bukkit.event.Event
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockDropItemEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.entity.PlayerMock
import java.util.UUID
import kotlin.io.path.writeText

private const val FINISHED = "Your Town Hall is finished."

/** The Town Hall beside the Builder's Hut: the order, who pays, the cancel, the guard and the menu. */
class TownHallTest : HallTest() {
    private fun contents() = hutChest().contents.filterNotNull().groupBy { it.type }.mapValues { (_, all) -> all.sumOf { it.amount } }

    // The order and who pays

    @Test
    fun `from the first item to both buildings, the hut first, each paid from the chest of the hut and to the last item`() {
        orderHall()
        tick(STEP * 5)
        assertEquals(waits(NO_HUT), said())
        assertNull(said())
        orderHut2()
        supply(hutSpot)
        // One block for each building at most.
        val placed = mutableListOf<Material>()
        onPlace { placed += it.block.type }
        tick(STEP * 74)
        assertEquals(1, hallBlocks())
        assertEquals(74, placed.size)
        assertTrue("Your Builder's Hut is finished." in drain())
        tick(STEP)
        assertEquals("the chest of the Builder's Hut has no ${firstItem()}, and the rest of the building needs ${firstNeed()}", hallWaits())
        assertEquals(emptyMap<Material, Int>(), contents())

        supplyHall(more = 1)
        hutChest().setItem(26, ItemStack.of(Material.GOLD_INGOT, 7))
        placed.clear()
        tick(STEP * HALL_STEPS)
        assertEquals(FINISHED, said())
        assertEquals(HALL_STEPS.toInt(), placed.size)
        assertEquals(224, hallBlocks())
        assertEquals(HALL_MATERIAL.mapValues { 1 } + (Material.GOLD_INGOT to 7), contents())
        assertTrue("- Builder's Hut, level 1, at 123, 70, -17 in ${world.key}: finished" in reply("colony info").lines())
        assertEquals("Nothing is being built in your colony.", reply("colony build cancel"))
    }

    private val firstStep get() = hall.steps.first { it !== hall.core }
    private fun firstItem() = firstStep.item.replace('_', ' ')
    private fun firstNeed() = HALL_MATERIAL[Material.matchMaterial(firstStep.item)]

    @ParameterizedTest
    @ValueSource(strings = ["no hut", "hut half-way", "hut finished", "hall half-way"])
    fun `a stop and a start change nothing in the order or in the material`(state: String) {
        orderHall()
        if (state != "no hut") orderHut2()
        if (state != "no hut") supply(hutSpot)
        if (state == "hut half-way") tick(STEP * 30)
        if (state == "hut finished" || state == "hall half-way") tick(STEP * 75)
        if (state == "hall half-way") {
            supplyHall()
            tick(STEP * 100)
        }
        drain()
        val inChest = if (state == "no hut") null else contents()
        val blocks = hallBlocks()
        restart {
            // The hut is stored as finished only when the server has written its blocks.
            assertEquals(List(if (state == "no hut") 1 else 2) { BuildingState.UNDER_CONSTRUCTION }, stored().map { it.state })
        }
        if (inChest != null) assertEquals(inChest, contents())
        assertEquals(blocks, hallBlocks())
        tick(STEP)
        val said = drain()
        when (state) {
            "no hut" -> {
                assertEquals(listOf(waits(NO_HUT)), said)
                finishHut()
            }
            "hut half-way" -> {
                assertEquals(listOf(waits(HUT_FIRST)), said)
                tick(STEP * 44)
                assertTrue("Your Builder's Hut is finished." in drain())
            }
            // It is looked at first, so the Town Hall never waits for it.
            "hut finished" -> assertEquals(
                listOf("Your Builder's Hut is finished.", waits("the chest of the Builder's Hut has no ${firstItem()}, and the rest of the building needs ${firstNeed()}")), said,
            )
            else -> assertEquals(listOf("Your Builder's Hut is finished."), said)
        }
        assertEquals(if (state == "hall half-way") blocks + 1 else 1, hallBlocks())
        if (state != "hall half-way") supplyHall()
        tick(STEP * (HALL_STEPS + 1))
        assertEquals(FINISHED, drain().last())
        assertEquals(emptyMap<Material, Int>(), contents())
    }

    @Test
    fun `while the chest of the hut is not loaded it waits, and loads nothing`() {
        orderHall()
        finishHut()
        supplyHall()
        world.unloadChunk(7, -2)
        tick(STEP * 5)
        assertEquals("the chest of the Builder's Hut at 124, 70, -19 is not loaded, because nobody is near", hallWaits())
        assertFalse(world.isChunkLoaded(7, -2))
        val blocks = hallBlocks()
        use(spot)
        tick(STEP * 5)
        assertFalse(world.isChunkLoaded(7, -2))
        assertEquals(blocks, hallBlocks())
        world.loadChunk(7, -2)
        tick(STEP * 5)
        assertEquals(blocks + 5, hallBlocks())
    }

    @Test
    fun `when the chest of the hut is gone it says so, and goes on with another one there`() {
        orderHall()
        finishHut()
        hutSpot.type = Material.AIR
        tick(STEP * 5)
        assertEquals(waits("the chest of the Builder's Hut at 124, 70, -19 is gone. Put a new chest there"), drain().last())
        assertEquals(1, hallBlocks())
        hutSpot.type = Material.CHEST
        supplyHall()
        tick(STEP * 5)
        assertEquals(6, hallBlocks())
    }

    @Test
    fun `there is one of each, and no building stands in the place of another one, also where that is still empty`() {
        orderHall()
        tick(STEP)
        drain()
        // Behind the front row, where nothing stands yet.
        lookFrom(97, 70, -18, 0f)
        confirm(hut, world.getBlockAt(97, 70, -16))
        assertEquals("There is no room for the Builder's Hut: the place of the Town Hall is in the way.", said())
        press(BUTTON_CANCEL)
        lookFrom(100, 70, -21, 0f)
        orderHut2()
        confirm(at = world.getBlockAt(112, 70, -30))
        assertEquals("Your colony already has a Town Hall, at 98, 70, -16. There can be only one.", said())
        confirm(hut, world.getBlockAt(112, 70, -30))
        assertEquals("Your colony already has a Builder's Hut, at 123, 70, -17. There can be only one.", said())
        restart { assertEquals(listOf("town_hall", "builders_hut"), stored().map { it.type }) }
    }

    @Test
    fun `two huts from before go up one after the other, and the older one pays for the Town Hall`() {
        orderHall()
        orderHut2()
        restart { addASecondHut() }
        val second = world.getBlockAt(124, 70, -28)
        tick(STEP * 2)
        assertEquals(Material.CHEST, second.type)
        supply(hutSpot)
        supply(second)
        // One tick more for the chest of the second one, which was not there.
        tick(STEP * 74)
        assertTrue(drain().count { it == "Your Builder's Hut #1 is finished." } == 1)
        supplyHall()
        assertEquals(1, hallBlocks())
        assertTrue(reply("colony info").contains("Town Hall, level 1, at 98, 70, -16 in ${world.key}: under construction, 1 of 223 steps, waits: the builder is building the Builder's Hut #2 first"))
        tick(STEP * 74)
        assertTrue("Your Builder's Hut #2 is finished." in drain())
        tick(STEP * (HALL_STEPS + 1))
        assertEquals(FINISHED, drain().last())
        assertEquals(emptyMap<Material, Int>(), contents())
    }

    @Test
    fun `a building of an unknown type holds nobody up`() {
        orderHall()
        orderHut2()
        restart { addASecondHut().also { sql { it.execute("UPDATE building SET type = 'castle', created_at = 1 WHERE id LIKE 'aaaaaaaa%'") } } }
        supply(hutSpot)
        tick(STEP * 75)
        assertTrue("Your Builder's Hut is finished." in drain())
        assertTrue("Building the Town Hall stopped" in reply("colony build cancel"))
        assertTrue("Building the castle stopped" in reply("colony build cancel"))
    }

    // The cancel and the guard

    private fun breakIt(): List<ItemStack>? {
        val event = BlockBreakEvent(spot, player).also(server.pluginManager::callEvent)
        if (event.isCancelled) return null
        val before = spot.state
        spot.type = Material.AIR
        val item = world.dropItem(spot.location, ItemStack.of(Material.LECTERN))
        server.pluginManager.callEvent(BlockDropItemEvent(spot, before, player, mutableListOf(item)))
        return listOf(item.itemStack).also { item.remove() }
    }

    @Test
    fun `cancel ends the hut first and then the Town Hall, the colony stays, and the lectern is the item again`() {
        orderHall()
        orderHut2()
        tick(STEP)
        drain()
        assertNull(breakIt())
        assertEquals("This belongs to the Town Hall and cannot be broken.", said())
        // The second one is too quick: it does not end the other building.
        player.performCommand("colony build cancel")
        player.performCommand("colony build cancel")
        assertTrue(answer().startsWith("Building the Builder's Hut stopped after 1 of 75 steps"))
        tick(STEP * 2)
        assertEquals(NO_HUT, hallWaits())
        assertEquals(
            "Building the Town Hall stopped after 1 of 223 steps: you cancelled it. The blocks that are already placed stay there. Break its " +
                "lectern to get the Town Hall back.",
            reply("colony build cancel"),
        )
        assertEquals("Nothing is being built in your colony.", reply("colony build cancel"))
        assertTrue(reply("colony info").startsWith("Colony \"Colony of Player0\"\n"))
        assertTrue(use(spot).isCancelled)
        assertEquals("Nothing is built here. Break the lectern to get the Town Hall back.", said())
        assertEquals(hall, BuildingItem.blueprintOf(breakIt()!!.single()))
        restart { assertEquals(emptyList<Any>(), stored()) }
    }

    @Test
    fun `when the cancel of the hut cannot be saved the Town Hall says what it waits for`() {
        orderHall()
        orderHut2()
        whileLocked {
            player.performCommand("colony build cancel")
            assertTrue("but that could not be saved" in answer())
        }
        tick(STEP * 3)
        assertEquals("the Builder's Hut is not finished: you cancelled it, but that could not be saved", hallWaits())
        // Again, as the owner is told: the hut, not the Town Hall.
        player.performCommand("colony build cancel")
        assertTrue(answer().startsWith("Building the Builder's Hut stopped"))
    }

    @Test
    fun `while the Town Hall goes up cancel ends it, and what is in the chest stays`() {
        orderHall()
        finishHut()
        supplyHall()
        tick(STEP * 10)
        val inChest = contents()
        val blocks = hallBlocks()
        drain()
        assertTrue(reply("colony build cancel").startsWith("Building the Town Hall stopped after $blocks of 223 steps"))
        tick(STEP * 5)
        assertEquals(blocks, hallBlocks())
        assertEquals(inChest, contents())
    }

    @Test
    fun `a lectern that a command takes away comes back, marked, also while the hut goes up`() {
        orderHall()
        orderHut2()
        spot.type = Material.AIR
        tick(STEP * 2)
        assertEquals(hall, BuildingItem.blueprintOf(spot))
        assertEquals(1, hallBlocks())
    }

    // The menu

    private fun menu(by: PlayerMock = player): Map<Int, Pair<Material, List<String>>> {
        assertTrue(use(spot, by = by).isCancelled)
        assertTrue((by.openInventory.topInventory as Inventory?)?.holder is ColonyMenu)
        return by.openInventory.topInventory.contents.withIndex().filter { it.value != null }.associate { (i, it) -> i to (it!!.type to plain(it)) }
    }

    private fun text(menu: Map<Int, Pair<Material, List<String>>>, slot: Int) = menu[slot]!!.second.joinToString(" ")

    @Test
    fun `the menu shows the colony, its four, the buildings and what the one that goes up needs`() {
        orderHall()
        tick(STEP)
        val alone = menu()
        assertEquals(Material.LECTERN to listOf("Owner: Player0", "Level: 1", "Center: 100, 70, -19 in ${world.key}"), alone[0])
        assertEquals(listOf("Builder", "Colonist", "Colonist", "Colonist"), (2..5).map { alone[it]!!.second.first() })
        val names = colonies.colonistsOf(colonies.all().single()).map { it.name }
        assertEquals(names, (2..5).map { itemName(player.openInventory.topInventory.getItem(it)!!) })
        assertEquals("Level: 1 Under construction, 1 of 223 steps, waits: $NO_HUT", text(alone, 9))
        // The row of the features. Which other pictures are there is their own business.
        assertTrue((18..26).any { slot -> player.openInventory.topInventory.getItem(slot)?.let(::itemName) == "Requests" })
        assertTrue((18..26).none { slot -> alone[slot]?.second.orEmpty().any { it.startsWith("Needed: ") } })
        assertEquals(setOf(0, 2, 3, 4, 5, 9) + (27..35), alone.keys - (18..26))
        assertEquals(HALL_MATERIAL, (27..35).associate { alone[it]!!.first to alone[it]!!.second[2].substringAfter("Missing: ").toInt() })

        orderHut2()
        val both = menu()
        assertEquals(listOf(Material.LECTERN, Material.CHEST), listOf(both[9]!!.first, both[10]!!.first))
        // The hut goes up first, so its needs are shown.
        assertEquals(MATERIAL, (27..35).associate { both[it]!!.first to both[it]!!.second[2].substringAfter("Missing: ").toInt() })
        supply(hutSpot)
        tick(STEP * 75)
        supplyHall()
        tick(STEP * 3)
        val going = menu()
        assertEquals("Level: 1 Finished", text(going, 10))
        assertEquals("Level: 1 Under construction, ${hallBlocks()} of 223 steps", text(going, 9))
        assertEquals("Missing: 0", going[27]!!.second.last())
        tick(STEP * HALL_STEPS)
        assertEquals(setOf(0, 2, 3, 4, 5, 9, 10), menu().keys - (18..26))
    }

    @Test
    fun `the menu names the lumberjack when his hut is finished, and what he waits for`() {
        orderHall()
        val colony = colonies.all().single()
        val hall = colonies.buildingsOf(colony).single()
        val at = hall.corner.copy(x = hall.corner.x, z = hall.corner.z + 9)
        colonies.add(hall.copy(id = UUID.randomUUID(), type = "lumberjacks_hut", corner = at, state = BuildingState.FINISHED)) {}
        tick(STEP)
        val menu = menu()
        assertEquals(listOf("Builder", "Lumberjack", "Colonist", "Colonist"), (2..5).map { menu[it]!!.second.first() })
        assertEquals(Material.OAK_LOG, menu[3]!!.first)
        // The place of its chest in this design is 1 to the left and at the front.
        val reason = "the lumberjack waits: the chest at ${at.x - 1}, ${at.y}, ${at.z} is gone. Put a new chest there"
        assertEquals("Level: 1 Finished, $reason", text(menu, 10))
    }

    @Test
    fun `more buildings than two rows hold are on several pages, and the arrow stays where it is`() {
        orderHall()
        val colony = colonies.all().single()
        val hall = colonies.buildingsOf(colony).single()
        fun build(count: Int) = repeat(count) { i ->
            val corner = hall.corner.copy(z = hall.corner.z + 9 + 9 * colonies.buildingsOf(colony).size)
            colonies.add(hall.copy(id = UUID.randomUUID(), type = "sawmill", corner = corner, state = BuildingState.FINISHED, createdAt = hall.createdAt.plusSeconds(i + 1L))) {}
            tick(1)
        }
        fun top() = player.openInventory.topInventory
        fun shown() = (9..26).mapNotNull { top().getItem(it) }.map(::itemName)
        fun click(slot: Int) {
            player.simulateInventoryClick(player.openInventory, org.bukkit.event.inventory.ClickType.LEFT, slot)
            tick(2)
        }
        build(17)
        tick(STEP)
        menu()
        assertEquals(18, shown().size)
        assertTrue(shown().none { it.startsWith("Page") }, "${shown()}")
        player.closeInventory()
        build(18)
        menu()
        val first = shown()
        assertEquals("Page 1 of 3", first.last())
        assertEquals("Click for the next one", plain(top().getItem(26)!!).joinToString(" "))
        val rows = top().size
        click(26)
        val second = shown()
        assertEquals("Page 2 of 3", second.last())
        click(26)
        val third = shown()
        assertEquals("Page 3 of 3", third.last())
        assertEquals("Click to go back to page 1", plain(top().getItem(26)!!).joinToString(" "))
        assertEquals(rows, top().size)
        assertEquals(36, (first.dropLast(1) + second.dropLast(1) + third.dropLast(1)).toSet().size)
        click(26)
        assertEquals(first, shown())
    }

    private fun itemName(item: ItemStack) =
        net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(item.itemMeta.itemName())

    @Test
    fun `no kind of click or drag moves anything, for the owner or for a visitor, and it closes when the plugin stops`() {
        orderHall()
        val visitor = newPlayer("Visitor")
        visitor.inventory.setItem(9, ItemStack.of(Material.GLASS, 5))
        menu(visitor)
        val view = visitor.openInventory
        fun all() = listOf(view.topInventory, visitor.inventory).map { it.contents.toList() }
        val before = all()
        for (click in ClickType.entries - setOf(ClickType.CREATIVE)) {
            for (slot in 0 until 54) assertTrue(visitor.simulateInventoryClick(view, click, slot).isCancelled, "$click on $slot")
            tick(1)
        }
        val drag = InventoryDragEvent(view, null, ItemStack.of(Material.DIRT), false, mapOf(3 to ItemStack.of(Material.DIRT)))
        server.pluginManager.callEvent(drag)
        assertTrue(drag.isCancelled)
        assertEquals(before, all())
        server.pluginManager.disablePlugin(plugin)
        assertFalse((visitor.openInventory.topInventory as Inventory?)?.holder is ColonyMenu)
    }

    @Test
    fun `a visitor looks at the menu, with anything in the hand, and is refused everything else`() {
        orderHall()
        orderHut2()
        val visitor = newPlayer("Visitor")
        visitor.location = Location(world, 100.5, 70.0, -21.5)
        fun hold(item: ItemStack?) = visitor.inventory.setItemInMainHand(item)
        fun opened() = (visitor.openInventory.topInventory as Inventory?)?.holder
        val blocks = listOf(ItemStack.of(Material.STONE), BuildingItem.of(hut), BuildingItem.of(hall))
        for (item in blocks + ItemStack.of(Material.WRITTEN_BOOK) + null) {
            hold(item)
            val before = visitor.inventory.contents.toList()
            menu(visitor)
            visitor.closeInventory()
            assertEquals(before, visitor.inventory.contents.toList())
        }
        assertNull(visitor.nextActionBar(), "told that the land is not his")

        hold(null)
        val plain = world.getBlockAt(110, 70, -10).also { it.type = Material.LECTERN }
        for (inOtherHand in listOf(null, ItemStack.of(Material.TORCH))) for (sneaks in listOf(false, true)) for (block in listOf(plain, hutSpot)) {
            visitor.inventory.setItemInOffHand(inOtherHand)
            visitor.isSneaking = sneaks
            assertEquals(Event.Result.DENY, use(block, by = visitor).useInteractedBlock(), "${block.type}, sneaks: $sneaks, $inOtherHand")
            assertFalse(opened() is LookOnly)
        }

        visitor.inventory.setItemInOffHand(null)
        visitor.isSneaking = true
        for (item in blocks) {
            hold(item)
            for (face in listOf(BlockFace.UP, BlockFace.WEST)) {
                assertEquals(Event.Result.DENY, use(spot, face, by = visitor).useItemInHand(), "$item")
                assertFalse(opened() is LookOnly)
            }
        }
        assertEquals(0, countShown())

        fun breaks() = BlockBreakEvent(spot, visitor).also(server.pluginManager::callEvent)
        assertTrue(breaks().isCancelled)
        // Now its owner could break it.
        reply("colony build cancel")
        reply("colony build cancel")
        assertTrue(breaks().isCancelled)
        assertEquals(hall, BuildingItem.blueprintOf(spot))
    }

    @Test
    fun `no book gets on the lectern, and who sneaks with a block puts it beside`() {
        orderHall()
        player.inventory.setItemInMainHand(ItemStack.of(Material.WRITTEN_BOOK))
        val main = use(spot)
        val other = use(spot, hand = EquipmentSlot.OFF_HAND)
        for (event in listOf(main, other)) {
            assertEquals(Event.Result.DENY, event.useInteractedBlock())
            assertEquals(Event.Result.DENY, event.useItemInHand())
        }
        assertTrue((player.openInventory.topInventory as Inventory?)?.holder is ColonyMenu)
        player.closeInventory()

        player.isSneaking = true
        player.inventory.setItemInMainHand(ItemStack.of(Material.STONE))
        assertFalse(use(spot).isCancelled)
        player.inventory.setItemInMainHand(null)
        player.inventory.setItemInOffHand(ItemStack.of(Material.TORCH))
        assertTrue(use(spot, hand = EquipmentSlot.OFF_HAND).isCancelled)
        assertFalse((player.openInventory.topInventory as Inventory?)?.holder is ColonyMenu)
        assertTrue(use(spot).isCancelled)
        assertTrue((player.openInventory.topInventory as Inventory?)?.holder is ColonyMenu)
    }

    @ParameterizedTest
    @ValueSource(strings = ["ordinary", "refused by another plugin", "database off"])
    fun `otherwise there is no menu`(what: String) {
        orderHall()
        var block = spot
        if (what == "ordinary") block = world.getBlockAt(110, 70, -10).also { it.type = Material.LECTERN }
        if (what == "database off") restart { file.writeText("this is not a database ".repeat(100)) }
        val event = use(block) { if (what.startsWith("refused")) it.setUseInteractedBlock(Event.Result.DENY) }
        assertFalse((player.openInventory.topInventory as Inventory?)?.holder is ColonyMenu)
        if (what == "ordinary") assertEquals(Event.Result.ALLOW, event.useInteractedBlock())
        if (what == "database off") {
            assertTrue(event.isCancelled)
            assertEquals("Colonies are switched off: the colony database cannot be used. Please tell an administrator.", said())
            assertNull(breakIt())
            assertTrue(said()!!.startsWith("This is a Town Hall. The colony database cannot be used. Its lectern stays, and cannot be broken"))
        }
    }

    @Test
    fun `sneaking on the chest of the hut shows what the building needs that it pays for`() {
        orderHall()
        orderHut2()
        fun list(): Map<Material, Int>? {
            player.inventory.setItemInMainHand(null)
            player.isSneaking = true
            use(hutSpot)
            player.isSneaking = false
            val menu = (player.openInventory.topInventory as Inventory?)?.takeIf { it.holder is MaterialList } ?: return null
            return menu.contents.filterNotNull().associate { it.type to plain(it)[0].substringAfter("Needed: ").toInt() }.also { player.closeInventory() }
        }
        assertEquals(MATERIAL, list())
        supply(hutSpot)
        tick(STEP * 75)
        assertEquals(HALL_MATERIAL, list())
        supplyHall()
        tick(STEP * (HALL_STEPS + 1))
        assertNull(list())
    }

    @Test
    fun `no chest joins the one that pays`() {
        orderHall()
        finishHut()
        val beside = hutSpot.getRelative(BlockFace.EAST)
        val before = beside.state
        beside.blockData = server.createBlockData("minecraft:chest[facing=north,type=left]")
        // Its other half is to the west, where the chest of the hut is.
        val event = BlockPlaceEvent(beside, before, hutSpot, ItemStack.of(Material.CHEST), player, true, EquipmentSlot.HAND)
        beside.blockData = server.createBlockData("minecraft:chest[facing=north,type=right]")
        server.pluginManager.callEvent(event)
        assertTrue(event.isCancelled)
    }
}
