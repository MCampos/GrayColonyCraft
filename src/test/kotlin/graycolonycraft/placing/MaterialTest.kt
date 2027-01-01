package graycolonycraft.placing

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Builder
import graycolonycraft.building.BuildingItem
import graycolonycraft.building.Builds
import graycolonycraft.building.Look
import graycolonycraft.colony.BlockPosition
import graycolonycraft.command.STEP
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Sheep
import org.bukkit.event.Event
import org.bukkit.event.block.BlockMultiPlaceEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.player.PlayerInteractEvent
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

private const val FINISHED = "Your Builder's Hut is finished."
private const val MINUTE = 60 * 20L

/** The material in the chest: what a step takes, when it takes nothing, the waiting for it and the list. */
class MaterialTest : PlacingTest() {
    /** The first block after the chest: the stairs beside it. */
    private val first: Block get() = world.getBlockAt(99, 70, -19)

    private fun contents() = chest().contents.filterNotNull().groupBy { it.type }.mapValues { (_, all) -> all.sumOf { it.amount } }

    private fun put(slot: Int, type: Material, count: Int = 1) = chest().setItem(slot, ItemStack.of(type, count))

    private fun lacks(item: String, rest: Int) =
        "The Builder's Hut waits: its chest has no $item, and the rest of the building needs $rest. Work goes on by itself as soon as possible."

    /** What the hut still costs after so many steps. The plan says in which order; the numbers are counted by hand. */
    private fun remaining(steps: Int): Map<Material, Int> {
        val used = hut.steps.drop(1).take(steps).groupingBy { Material.matchMaterial(it.item)!! }.eachCount()
        return MATERIAL.mapValues { (type, count) -> count - (used[type] ?: 0) }.filterValues { it > 0 }
    }

    // What a step takes

    @Test
    fun `with everything in the chest the hut is finished, each step takes its one item, and the rest is left over`() {
        order()
        supply()
        put(20, Material.GOLD_INGOT, 7)
        put(21, Material.COBBLESTONE, 5)
        val more = mapOf(Material.GOLD_INGOT to 7, Material.COBBLESTONE to 5)
        for (steps in 1..74) {
            tick(STEP)
            val expected = (remaining(steps).keys + more.keys).associateWith { (remaining(steps)[it] ?: 0) + (more[it] ?: 0) }
            assertEquals(expected, contents(), "after $steps steps")
        }
        assertEquals(FINISHED, said())
        assertEquals(more, contents())
        assertEquals(76, built())
        tick(MINUTE)
        assertEquals(more, contents())
    }

    @Test
    fun `everything that a building costs fits into a chest at once, and the door is one item`() {
        val counted = hut.steps.drop(1).groupingBy { Material.matchMaterial(it.item) }.eachCount()
        assertEquals(MATERIAL, counted)
        for (blueprint in Blueprints.all.values.filter { it.core != null }) {
            val slots = blueprint.steps.filter { it !== blueprint.core }.groupingBy { it.item }.eachCount()
                .map { (item, count) -> Material.matchMaterial(item)!!.maxStackSize.let { (count + it - 1) / it } }
            assertTrue(slots.sum() <= 27, "${blueprint.name}: $slots")
        }
    }

    @Test
    fun `stacks of one in a full chest are used one by one`() {
        order()
        for (slot in 0..26) put(slot, if (slot == 26) Material.COBBLESTONE_STAIRS else Material.COBBLESTONE)
        tick(STEP * 5)
        assertEquals(mapOf(Material.COBBLESTONE to 22), contents())
        assertEquals(6, built())
        assertNull(chest().getItem(26))
        assertNull(said())
    }

    @Test
    fun `what is named, enchanted or a building block stays, and the hut waits`() {
        order()
        val stairs = ItemStack.of(Material.COBBLESTONE_STAIRS)
        chest().setItem(0, stairs.clone().apply { editMeta { it.customName(text("Mine")) } })
        chest().setItem(1, stairs.clone().apply { editMeta { it.addEnchant(Enchantment.UNBREAKING, 1, true) } })
        chest().setItem(2, stairs.clone().apply { editMeta { it.lore(listOf(text("From the list"))) } })
        chest().setItem(3, BuildingItem.of(hut))
        val before = chest().contents.toList()
        tick(STEP * 3)
        assertEquals(before, chest().contents.toList())
        assertEquals(Material.AIR, first.type)
        assertEquals(lacks("cobblestone stairs", 1), said())
        assertEquals(listOf("Needed: 1", "In the chest: 0", "Not counted, with a name or the like: 3", "Missing: 1"), list()[0].second)

        chest().setItem(4, stairs)
        tick(STEP)
        assertEquals(before, chest().contents.toList())
        assertEquals(Material.COBBLESTONE_STAIRS, first.type)
    }

    @Test
    fun `what stands already costs nothing, and a block that is broken out is paid again`() {
        order()
        supply()
        first.type = Material.COBBLESTONE_STAIRS
        tick(STEP * 5)
        // All five are cobblestone.
        assertEquals(remaining(6) + (Material.COBBLESTONE_STAIRS to 1), contents())
        first.type = Material.AIR
        world.getBlockAt(100, 70, -18).type = Material.AIR
        tick(STEP * 2)
        assertEquals(remaining(6).mapValues { (type, count) -> if (type == Material.COBBLESTONE) count - 1 else count }, contents())
    }

    @Test
    fun `half-way through a stop and a start, and a cancel, nothing of the contents changes and the count goes on`() {
        order()
        supply()
        tick(STEP * 30)
        assertEquals(remaining(30), contents())
        restart()
        assertEquals(remaining(30), contents())
        tick(STEP * 10)
        assertEquals(remaining(40), contents())
        reply("colony build cancel")
        tick(STEP * 5)
        assertEquals(remaining(40), contents())
        assertEquals(42, built())
    }

    @Test
    fun `a chest that is taken away while the hut goes up comes back empty, for nothing, and the hut waits`() {
        order()
        supply()
        tick(STEP * 3)
        spot.type = Material.AIR
        tick(STEP)
        assertEquals(Material.CHEST, spot.type)
        assertEquals(emptyMap<Material, Int>(), contents())
        tick(STEP)
        assertEquals(lacks("cobblestone", 12), said())
        assertEquals(4, built())
    }

    // When nothing is taken

    @ParameterizedTest
    @ValueSource(strings = ["refused", "changed", "in the way", "sheep", "error in the event"])
    fun `a step that fails takes nothing, and goes on later`(why: String) {
        order()
        supply()
        var fails = true
        when (why) {
            "refused" -> onPlace { if (fails) it.isCancelled = true }
            "changed" -> onPlace { if (fails) it.block.setBlockData(server.createBlockData(Material.AIR), false) }
            "in the way" -> first.type = Material.GOLD_BLOCK
            "sheep" -> world.spawn(first.location.add(0.5, 0.0, 0.5), Sheep::class.java)
            "error in the event" -> onPlace { if (fails) error("planted") }
        }
        tick(STEP * 3)
        assertTrue(said()!!.startsWith("The Builder's Hut waits: "))
        assertEquals(MATERIAL, contents())
        assertEquals(if (why == "in the way") Material.GOLD_BLOCK else Material.AIR, first.type)

        fails = false
        if (why == "in the way") first.type = Material.AIR
        world.entities.filterIsInstance<Sheep>().forEach { it.remove() }
        tick(600)
        assertEquals(Material.COBBLESTONE_STAIRS, first.type)
        assertEquals(remaining(built() - 1), contents())
    }

    @ParameterizedTest
    @ValueSource(strings = ["event", "event takes the chest"])
    fun `when a listener empties the chest inside the step the block does not stand and nothing is doubled`(who: String) {
        order()
        supply()
        val taken = mutableListOf<ItemStack>()
        val empty = {
            if (taken.isEmpty()) {
                taken += chest().contents.filterNotNull().map { it.clone() }
                chest().clear()
                if (who == "event takes the chest") spot.type = Material.AIR
            }
        }
        var heard = 0
        (world as SeeingWorld).onNeighbours = { heard++ }
        onPlace { empty() }
        tick(STEP)
        // What the neighbours do is not taken back, so they must not hear of a block that cannot be paid.
        assertEquals(0, heard)
        assertEquals(Material.AIR, first.type)
        assertEquals(74, taken.sumOf { it.amount })
        assertEquals(lacks("cobblestone stairs", 1), said())

        if (who == "event takes the chest") tick(STEP)
        put(3, Material.COBBLESTONE_STAIRS)
        tick(STEP)
        assertEquals(Material.COBBLESTONE_STAIRS, first.type)
        assertEquals(emptyMap<Material, Int>(), contents())
    }

    @ParameterizedTest
    @ValueSource(strings = ["chest emptied", "chest gone", "error"])
    fun `a block that breaks off and drops its item is never free, whatever else goes wrong then`(what: String) {
        order()
        supply()
        var out = 0
        val spare = contents()[Material.COBBLESTONE_STAIRS]!! + 5
        put(26, Material.COBBLESTONE_STAIRS, 5)
        (world as SeeingWorld).onNeighbours = {
            if (it.location == first.location) {
                // Its drop, and what is taken out of the chest.
                it.type = Material.AIR
                out++
                if (what != "error") {
                    out += contents()[Material.COBBLESTONE_STAIRS] ?: 0
                    chest().clear()
                }
                if (what == "chest gone") spot.type = Material.AIR
                if (what == "error") error("planted")
            }
        }
        tick(STEP)
        assertEquals(Material.AIR, first.type)
        tick(600 * 3)
        val inside = if (spot.type == Material.CHEST) contents()[Material.COBBLESTONE_STAIRS] ?: 0 else 0
        assertEquals(spare, out + inside)
        assertEquals(if (what == "error") 4 else spare, out)
    }

    @Test
    fun `an error while the neighbours hear of a paid block leaves it there, a door with both halves`() {
        order()
        supply()
        var errors = 0
        (world as SeeingWorld).onNeighbours = {
            if (it.type == Material.COBBLESTONE_STAIRS && it.location == first.location || it.type == Material.OAK_DOOR && errors < 2) {
                errors++
                error("planted")
            }
        }
        tick(STEP)
        assertEquals(1, errors)
        assertEquals(Material.COBBLESTONE_STAIRS, first.type)
        assertEquals(remaining(1), contents())
        tick(600 + STEP * 80 + 600)
        assertEquals(2, errors)
        assertEquals(76, built())
        assertEquals(emptyMap<Material, Int>(), contents())
    }

    @ParameterizedTest
    @ValueSource(strings = ["cobblestone_stairs", "half=lower", "half=upper"])
    fun `after an error before a paid block is put nothing of the step stands, and it costs one more`(which: String) {
        order()
        supply()
        val type = if (which.startsWith("half")) Material.OAK_DOOR else Material.COBBLESTONE_STAIRS
        var errors = 0
        (world as SeeingWorld).beforePut = { _, data ->
            if (data.material == type && which in data.asString && errors == 0) {
                errors++
                error("planted")
            }
        }
        fun standing() = world().values.count { type.key.toString() in it }
        repeat(60) { if (errors == 0) tick(STEP) }
        assertEquals(1, errors)
        assertEquals(0, standing())
        assertNull(contents()[type])

        put(26, type)
        tick(600)
        assertEquals(if (type == Material.OAK_DOOR) 2 else 1, standing())
        assertNull(contents()[type])
        tick(STEP * 80)
        assertEquals(76, built())
    }

    @Test
    fun `an error while the neighbours hear of a free block takes it back`() {
        found()
        orderHut()
        var fails = true
        (world as SeeingWorld).onNeighbours = { if (fails) error("planted") }
        tick(STEP)
        assertEquals(0, built())
        fails = false
        tick(600)
        assertEquals(1, built())
    }

    @Test
    fun `a block that its neighbours break off again is paid, and the hut waits longer before the next one`() {
        order()
        supply()
        var breaks = true
        (world as SeeingWorld).onNeighbours = { if (breaks && it.location == first.location) it.type = Material.AIR }
        tick(STEP)
        assertEquals(Material.AIR, first.type)
        // In the game it has dropped its item, so the next one costs one more.
        assertEquals(remaining(1), contents())
        val waits = "the block at 99, 70, -19 did not stay"
        assertTrue(waits in said()!!)
        assertTrue("1 of 75 steps, waits: $waits" in reply("colony info"))
        put(26, Material.COBBLESTONE_STAIRS, 5)
        tick(STEP * 5)
        assertEquals(5, contents()[Material.COBBLESTONE_STAIRS])
        tick(600)
        assertEquals(4, contents()[Material.COBBLESTONE_STAIRS])
        assertNull(said())

        breaks = false
        tick(600)
        assertEquals(Material.COBBLESTONE_STAIRS, first.type)
        assertEquals(3, contents()[Material.COBBLESTONE_STAIRS])
    }

    @ParameterizedTest
    @ValueSource(strings = ["cancel", "stop"])
    fun `a step out of whose event the building is cancelled or the plugin stopped stands and is paid`(what: String) {
        order()
        supply()
        onPlace { if (what == "cancel") player.performCommand("colony build cancel") else server.pluginManager.disablePlugin(plugin) }
        tick(STEP)
        assertEquals(Material.COBBLESTONE_STAIRS, first.type)
        assertEquals(remaining(1), contents())
    }

    @Test
    fun `a door that is refused takes nothing, and one that stands takes one`() {
        order()
        supply()
        var refuses = true
        onPlace { if (it is BlockMultiPlaceEvent && refuses) it.isCancelled = true }
        tick(STEP * 30)
        assertTrue("does not allow the block at" in said()!!)
        assertEquals(1, contents()[Material.OAK_DOOR])
        refuses = false
        tick(600)
        assertNull(contents()[Material.OAK_DOOR])
    }

    @Test
    fun `nobody is sent without the item, and one taken out while the builder is on its way stops the step`() {
        found()
        take()
        val asked = mutableListOf<BlockPosition>()
        val answers = mutableListOf<(Boolean) -> Unit>()
        val slow = object : Builder {
            override val ticksOnTheWay = 0
            override val remark = ""
            override fun goTo(place: BlockPosition, answer: (Boolean) -> Unit) {
                asked += place
                answers += answer
            }
            override fun release() = Unit
        }
        val site = siteAt(position(spot), Look.SOUTH)
        Builds(plugin, colonies, { 6000 }) { _, _, _ -> slow }
            .start(player, colonies.ownedBy(player.uniqueId)!!, hut, site, { error(it) }) { player.sendMessage(text("begins")) }
        assertEquals("begins", next(player))
        tick(STEP * 3)
        assertEquals(emptyList<Any>(), asked)
        assertEquals(lacks("cobblestone stairs", 1), said())

        put(0, Material.COBBLESTONE_STAIRS)
        tick(STEP)
        assertEquals(listOf(position(first)), asked)
        var events = 0
        onPlace { events++ }
        chest().clear()
        answers.last()(true)
        assertEquals(0, events)
        assertEquals(Material.AIR, first.type)
        tick(STEP * 2)
        assertEquals(1, asked.size)

        put(0, Material.COBBLESTONE_STAIRS)
        tick(STEP)
        answers.last()(true)
        assertEquals(Material.COBBLESTONE_STAIRS, first.type)
        assertEquals(emptyMap<Material, Int>(), contents())
    }

    // What the owner reads

    @Test
    fun `the owner reads once what is missing and how much of it, and it goes on when it is there`() {
        order()
        tick(STEP)
        assertEquals(lacks("cobblestone stairs", 1), said())
        tick(MINUTE * 180)
        assertNull(said())
        assertTrue(reply("colony info").endsWith("1 of 75 steps, waits: its chest has no cobblestone stairs, and the rest of the building needs 1"))
        assertEquals(1, built())

        put(0, Material.COBBLESTONE_STAIRS)
        tick(STEP)
        assertEquals(2, built())
        assertNull(said())
        // Another thing is told at once.
        tick(STEP)
        assertEquals(lacks("cobblestone", 14), said())
        assertFalse("stairs" in reply("colony info"))
    }

    @Test
    fun `who brings one block after the other does not read of each, but after a minute again`() {
        order()
        tick(STEP)
        assertEquals(lacks("cobblestone stairs", 1), said())
        // Another thing is told at once, within the minute too.
        put(0, Material.COBBLESTONE_STAIRS)
        tick(STEP * 2)
        assertEquals(lacks("cobblestone", 14), said())
        repeat(5) {
            put(0, Material.COBBLESTONE)
            tick(STEP * 2)
        }
        assertNull(said())
        assertEquals(7, built())
        assertTrue("has no cobblestone, and the rest of the building needs 9" in reply("colony info"))
        tick(MINUTE - STEP * 10 - 1)
        assertNull(said())
        tick(STEP)
        assertEquals(lacks("cobblestone", 9), said())
        tick(MINUTE * 10)
        assertNull(said())
    }

    @Test
    fun `the message at the start says to fill the chest and how to see the list`() {
        found()
        take()
        use()
        press(BUTTON_CONFIRM)
        val message = next(player)
        assertTrue("Put the material into the chest. To see what is needed, sneak and use the chest with an empty hand." in message, message)
    }

    // The list

    private fun lines(item: ItemStack) = item.lore()!!.map(PlainTextComponentSerializer.plainText()::serialize)

    private fun pictures(menu: Inventory, from: Int = 0) =
        menu.contents.drop(from).filterNotNull().map { it.type to lines(it) }

    private fun listIsOpen() = (player.openInventory.topInventory as Inventory?)?.holder is MaterialList

    private fun useChest(hand: EquipmentSlot = EquipmentSlot.HAND, block: Block = spot, change: (PlayerInteractEvent) -> Unit = {}) =
        use(block, hand = hand, change = change)

    /** Opens the list with an empty hand and closes it again. */
    private fun list(): List<Pair<Material, List<String>>> {
        player.isSneaking = true
        assertTrue(useChest().isCancelled)
        assertTrue(listIsOpen())
        return pictures(player.openInventory.topInventory).also { player.closeInventory() }
    }

    private fun need(needed: Int, inChest: Int) =
        listOf("Needed: $needed", "In the chest: $inChest", "Missing: ${maxOf(0, needed - inChest)}")

    @Test
    fun `the list is right at the start, half-way and with too much of something`() {
        order()
        assertEquals(MATERIAL.map { (type, count) -> type to need(count, 0) }, list())
        supply()
        put(20, Material.GLASS, 30)
        put(21, Material.GOLD_INGOT, 3)
        chest().setItem(MATERIAL.keys.indexOf(Material.OAK_LOG) + 1, null)
        put(22, Material.OAK_LOG, 5)
        val inChest = MATERIAL + (Material.GLASS to 32) + (Material.OAK_LOG to 5)
        assertEquals(MATERIAL.map { (type, count) -> type to need(count, inChest[type]!!) }, list())
        put(22, Material.OAK_LOG, 8)
        tick(STEP * 30)
        assertEquals(remaining(30), contents().minus(Material.GOLD_INGOT).mapValues { if (it.key == Material.GLASS) it.value - 30 else it.value })
        val more = mapOf(Material.GLASS to 30)
        assertEquals(remaining(30).map { (type, count) -> type to need(count, count + (more[type] ?: 0)) }.toMap(), list().toMap())
    }

    @Test
    fun `no kind of click or drag moves anything in the list`() {
        order()
        supply()
        player.inventory.setItem(9, ItemStack.of(Material.GLASS, 5))
        player.isSneaking = true
        useChest()
        val view = player.openInventory
        fun all() = listOf(view.topInventory, player.inventory, chest()).map { it.contents.toList() }
        val before = all()
        for (click in ClickType.entries - setOf(ClickType.CREATIVE)) {
            for (slot in 0 until 45) assertTrue(player.simulateInventoryClick(view, click, slot).isCancelled, "$click on $slot")
            tick(1)
        }
        for (slot in listOf(3, 20)) {
            val drag = InventoryDragEvent(view, null, ItemStack.of(Material.DIRT), false, mapOf(slot to ItemStack.of(Material.DIRT)))
            server.pluginManager.callEvent(drag)
            assertTrue(drag.isCancelled)
        }
        assertEquals(before, all())
        assertTrue(listIsOpen())
        // What the list shows is not what a building takes, wherever it may go.
        view.topInventory.contents.filterNotNull().forEach { assertFalse(it.isSimilar(ItemStack.of(it.type))) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["standing", "item in hand", "ordinary chest", "refused by another plugin", "cancelled", "finished"])
    fun `otherwise the chest opens as any other`(what: String) {
        order()
        player.isSneaking = what != "standing"
        var block = spot
        when (what) {
            "item in hand" -> player.inventory.setItemInMainHand(ItemStack.of(Material.STONE))
            "ordinary chest" -> block = world.getBlockAt(110, 70, -10).also { it.type = Material.CHEST }
            "cancelled" -> reply("colony build cancel")
            "finished" -> supply().also { tick(STEP * 74) }
        }
        val event = useChest(block = block) {
            if (what == "refused by another plugin") it.setUseInteractedBlock(Event.Result.DENY)
        }
        assertFalse(listIsOpen())
        assertEquals(if (what == "refused by another plugin") Event.Result.DENY else Event.Result.ALLOW, event.useInteractedBlock())
    }

    @Test
    fun `the other hand does nothing while the list opens`() {
        order()
        player.inventory.setItemInOffHand(BuildingItem.of(hut))
        player.isSneaking = true
        useChest()
        val event = useChest(EquipmentSlot.OFF_HAND)
        assertEquals(Event.Result.DENY, event.useItemInHand())
        assertEquals(Event.Result.DENY, event.useInteractedBlock())
        assertTrue(listIsOpen())
        assertEquals(0, countShown())
    }

    @Test
    fun `where the place is not loaded there is no list, no chunk is loaded, and the player reads why`() {
        order()
        world.unloadChunk(6, -1)
        player.isSneaking = true
        assertTrue(useChest().isCancelled)
        assertFalse(listIsOpen())
        assertEquals("The place of the Builder's Hut is not loaded yet. Please try again.", said())
        assertFalse(world.isChunkLoaded(6, -1))
    }

    @Test
    fun `the list closes when the plugin stops`() {
        order()
        player.isSneaking = true
        useChest()
        assertTrue(listIsOpen())
        server.pluginManager.disablePlugin(plugin)
        assertFalse(listIsOpen())
    }

    @Test
    fun `the outline's menu shows what the building will cost, without what stands already`() {
        found()
        take()
        use()
        fun cost() = pictures(player.openInventory.topInventory, MATERIAL_FROM)
        // Two rows of material, because another style needs more than nine kinds.
        assertEquals(36, player.openInventory.topInventory.size)
        assertEquals(MATERIAL.map { (type, count) -> type to listOf("Needed: $count") }, cost())
        first.type = Material.COBBLESTONE_STAIRS
        use(null)
        assertEquals(MATERIAL.minus(Material.COBBLESTONE_STAIRS).map { (type, count) -> type to listOf("Needed: $count") }, cost())
    }

    // The confirm

    @ParameterizedTest
    @ValueSource(strings = ["permission", "game mode"])
    fun `who may not build any more when confirming is refused and keeps the item`(what: String) {
        found()
        take()
        use()
        if (what == "permission") {
            player.addAttachment(plugin, "graycolonycraft.command.build", false)
        } else {
            player.gameMode = GameMode.ADVENTURE
        }
        press(BUTTON_CONFIRM)
        val reason = if (what == "permission") {
            "You do not have permission to build (graycolonycraft.command.build)."
        } else {
            "You cannot build in this game mode."
        }
        assertEquals(reason, said())
        assertEquals(reason, confirmSays())
        assertEquals(1, carried())
        assertEquals(Material.AIR, spot.type)
        restart { assertEquals(emptyList<Any>(), stored()) }
    }
}
