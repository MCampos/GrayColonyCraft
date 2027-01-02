package graycolonycraft.placing

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingItem
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.command.STEP
import graycolonycraft.storage.SqliteColonyStorage
import graycolonycraft.storage.damageOwnerIndex
import org.bukkit.ExplosionResult
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.Chest
import org.bukkit.entity.Item
import org.bukkit.entity.Sheep
import org.bukkit.event.HandlerList
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockBurnEvent
import org.bukkit.event.block.BlockDropItemEvent
import org.bukkit.event.block.BlockExplodeEvent
import org.bukkit.event.block.BlockPistonExtendEvent
import org.bukkit.event.block.BlockPistonRetractEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityChangeBlockEvent
import org.bukkit.event.entity.EntityExplodeEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.world.WorldLoadEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Instant
import java.util.UUID
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

private const val BACK = " Break its chest to get the Builder's Hut back."
private const val KEPT = " The blocks that are already placed stay there."
private const val OFF = "Nothing is built: the colony database cannot be used. Please tell an administrator."
private const val STAYS = "Its chest stays, and cannot be broken until the server has restarted: only then is it known " +
    "whether a building belongs to it."

/** From the confirm on: the item, the chest in the world, its contents, and the way back. */
class BuildingBlockTest : PlacingTest() {
    private val gold by lazy { ItemStack.of(Material.GOLD_INGOT, 7) }
    private val bread by lazy { ItemStack.of(Material.BREAD, 3) }

    private fun fillChest() {
        chest().setItem(0, gold)
        chest().setItem(26, bread)
    }

    private fun breaks(block: Block) = BlockBreakEvent(block, player).also(server.pluginManager::callEvent)

    /**
     * Breaks [block] as `ServerPlayerGameMode.destroyBlock` does it: the contents and then its own drop, if [ownDrop], are in one
     * list, and one event hears of them all. What drops, or null when it is refused.
     */
    private fun breakOpen(block: Block = spot, ownDrop: Boolean = true): List<ItemStack>? {
        if (breaks(block).isCancelled) return null
        val before = block.state
        val inside = (before as? Chest)?.snapshotInventory?.contents.orEmpty().filterNotNull().map { it.clone() }
        val drops = inside + if (ownDrop) listOf(ItemStack.of(block.type)) else emptyList()
        block.type = Material.AIR
        val items = drops.map { world.dropItem(block.location, it) }
        server.pluginManager.callEvent(BlockDropItemEvent(block, before, player, items.toMutableList()))
        return items.map { it.itemStack.clone() }.also { items.forEach(Item::remove) }
    }

    /** One Builder's Hut and what [fillChest] has put in, and no more. */
    private fun assertAllBack(drops: List<ItemStack>?) {
        assertEquals(1, drops!!.count(::isMarked))
        assertEquals(listOf(gold, bread), drops.filterNot(::isMarked))
        assertEquals(Material.AIR, spot.type)
    }

    private fun assertChestIsFull() {
        assertEquals(hut, BuildingItem.blueprintOf(spot))
        assertEquals(listOf(gold, bread), chest().contents.filterNotNull())
    }

    @ParameterizedTest
    @EnumSource(Look::class)
    fun `use, turn, confirm, and the hut goes up around the chest as it was shown`(look: Look) {
        found()
        take()
        // One turn to the right leads to look.
        lookFrom(100, 70, -21, (look.ordinal + 3) * 90f)
        val spot = world.getBlockAt(100, 70, -21).getRelative(look.dx * 2, 0, look.dz * 2)
        use(spot.getRelative(BlockFace.DOWN))
        press(BUTTON_RIGHT)
        val outline = shown().associate { it.location to it.block }
        val events = mutableListOf<BlockPlaceEvent>()
        onPlace { events += it }

        press(BUTTON_CONFIRM)
        assertEquals(Material.CHEST, spot.type)
        assertEquals(outline[spot.location], spot.blockData)
        assertEquals(listOf(spot), events.map { it.block })
        assertEquals(player, events.single().player)
        assertEquals(0, countShown())
        assertFalse(menuIsOpen())
        assertEquals(0, carried())
        val message = next(player)
        assertTrue(
            message.startsWith("The Builder's Hut is being built behind its chest at ${spot.x}, 70, ${spot.z} in ${world.key}: 75 steps, about 2 min 30 s."),
            message,
        )
        supply(spot)
        tick(STEP * 74)
        assertEquals("Your Builder's Hut is finished.", said())
        val stands = world().filter { it.key.blockY >= 70 && it.value != "minecraft:air" }
        assertEquals(outline.mapValues { it.value.asString }, stands)
        assertEquals(75, events.size)
        assertTrue(reply("colony info").contains("- Builder's Hut, level 1, at"))
        restart { assertEquals(listOf("builders_hut" to look), stored().map { it.type to it.look }) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["no colony", "claim", "room", "ground", "water", "chest", "you", "sheep", "event", "changed"])
    fun `whatever is against it, nothing changes, and the menu stays and says why`(why: String) {
        if (why != "no colony") found()
        var left = Material.AIR
        val ground = if (why == "claim") world.getBlockAt(500, 69, -19) else spot.getRelative(BlockFace.DOWN)
        when (why) {
            "claim" -> {
                for (x in 30..32) for (z in -3..0) world.loadChunk(x, z)
                for (x in 490..510) for (z in -25..-10) world.getBlockAt(x, 69, z).type = Material.STONE
            }
            "room" -> world.getBlockAt(100, 71, -17).type = Material.BEDROCK
            "ground" -> world.getBlockAt(99, 69, -17).type = Material.AIR
            "water" -> world.getBlockAt(102, 70, -17).type = Material.WATER
            "event" -> onPlace { it.isCancelled = true }
            "changed" -> onPlace { it.block.type = Material.STONE }.also { left = Material.STONE }
        }
        take()
        use(ground)
        when (why) {
            "chest" -> {
                spot.type = Material.CHEST
                chest().setItem(0, gold)
                left = Material.CHEST
            }
            "you" -> player.location = Location(world, 100.5, 70.0, -18.5)
            "sheep" -> world.spawn(Location(world, 100.5, 70.0, -18.5), Sheep::class.java)
        }
        press(BUTTON_CONFIRM)
        val reason = when (why) {
            "no colony" -> "You have no colony yet. A colony begins with a Town Hall. Craft one from a lectern with eight planks around it, " +
                "and use it on the ground."
            "claim" -> "The Builder's Hut must stand inside your claim, with at least one block between it and the edge."
            "room" -> "There is no room for the Builder's Hut: bedrock at 100, 71, -17 is in the way. It is not taken down, because it cannot be taken down."
            "ground" -> "The Builder's Hut needs ground within 10 blocks below its floor: there is none at 99, 69, -17."
            "water" -> "The Builder's Hut cannot stand right beside water or lava: water at 102, 70, -17 is too close."
            "chest" -> "There is no room for the Builder's Hut: chest at 100, 70, -19 is in the way."
            "you" -> "You are in the way at 100, 70, -19."
            "sheep" -> "something alive (sheep) is in the way at 100, 70, -19."
            "event" -> "The Builder's Hut cannot be put down: another plugin or a protected area does not allow the block at 100, 70, -19."
            else -> "The Builder's Hut cannot be put down: another plugin has changed the block at 100, 70, -19."
        }
        assertEquals(reason, said())
        assertEquals(reason, confirmSays())
        assertTrue(menuIsOpen())
        assertEquals(76, countShown())
        if (why == "chest") assertEquals(gold, chest().getItem(0))
        assertEquals(1, carried())
        assertEquals(left, spot.type)
        restart { assertEquals(emptyList<Any>(), stored()) }
    }

    @Test
    fun `while a building goes up no other one begins`() {
        order()
        take()
        lookFrom(100, 70, -23, 180f)
        use(world.getBlockAt(100, 69, -25))
        press(BUTTON_CONFIRM)
        assertEquals("Your first Builder's Hut has to be finished before you can build another one.", said())
        assertEquals(1, carried())
        assertEquals(Material.AIR, world.getBlockAt(100, 70, -25).type)
    }

    @Test
    fun `when the order cannot be stored the chest stays and is the item again`() {
        found()
        take(2)
        use()
        whileLocked {
            press(BUTTON_CONFIRM)
            assertEquals(1, carried())
            fillChest()
            assertEquals("The Builder's Hut could not be saved, so nothing is built. Please try again later.$BACK", next(player))
        }
        assertNothingHappens()
        assertEquals(1, carried())
        assertEquals(listOf(1), seeing.saved)
        assertAllBack(breakOpen())
        restart { assertEquals(emptyList<Any>(), stored()) }
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `when nobody knows whether the order is stored the chest stays shut until the next start knows it`(stored: Boolean) {
        found()
        take(2)
        use()
        val good = file.readBytes()
        damageOwnerIndex(file, player.uniqueId)
        press(BUTTON_CONFIRM)
        fillChest()
        assertEquals("$OFF $STAYS", next(player))
        assertNull(breakOpen())
        assertEquals("This is a Builder's Hut. The colony database cannot be used. $STAYS", said())
        // The other one is not taken for nothing.
        use(world.getBlockAt(110, 69, -10))
        press(BUTTON_CONFIRM)
        assertEquals(OFF, said())
        assertEquals(1, carried())
        player.closeInventory()

        restart {
            file.writeBytes(good)
            if (stored) {
                SqliteColonyStorage(file).use {
                    val site = siteAt(position(spot), Look.SOUTH)
                    it.add(
                        Building(
                            UUID.randomUUID(), it.loadAll().single().id, hut.name, 1, site.corner, site.look,
                            BuildingState.UNDER_CONSTRUCTION, Instant.ofEpochMilli(1),
                        ),
                    )
                }
            }
        }
        drain()
        if (stored) {
            supply()
            chest().setItem(0, gold)
            tick(STEP * 74)
            assertEquals("Your Builder's Hut is finished.", said())
            assertChestIsFull()
            assertNull(breakOpen())
        } else {
            assertAllBack(breakOpen())
        }
        assertEquals(1, carried())
    }

    @Test
    fun `without a usable database a marked chest is shut, and an ordinary one is not`() {
        order()
        fillChest()
        restart { file.writeText("this is not a database ".repeat(100)) }
        assertNull(breakOpen())
        assertChestIsFull()
        val ordinary = world.getBlockAt(110, 70, -10).also { it.type = Material.CHEST }
        assertEquals(listOf(ItemStack.of(Material.CHEST)), breakOpen(ordinary))
        assertTrue(BlockBurnEvent(spot, spot).also(server.pluginManager::callEvent).isCancelled)
    }

    @Test
    fun `confirming twice quickly takes one item and builds one hut`() {
        found()
        take(2)
        use()
        val view = player.openInventory
        repeat(2) { player.simulateInventoryClick(view, ClickType.LEFT, BUTTON_CONFIRM) }
        tick(1)
        player.simulateInventoryClick(view, ClickType.LEFT, BUTTON_CONFIRM)
        tick(1)
        assertTrue(next(player).startsWith("The Builder's Hut is being built"))
        supply()
        tick(STEP)
        assertNull(said())
        assertEquals(1, carried())
        restart { assertEquals(1, stored().size) }
    }

    @Test
    fun `the item is taken, then the player is saved, and only then the order goes to the database`() {
        found()
        take()
        use()
        val known = mutableListOf<String>()
        seeing.onSave = {
            assertEquals(hut, BuildingItem.blueprintOf(spot))
            known += reply("colony info").substringAfter("Buildings: ")
        }
        press(BUTTON_CONFIRM)
        assertEquals(listOf("none"), known)
        assertEquals(listOf(0), seeing.saved)
        assertTrue(next(player).startsWith("The Builder's Hut is being built"))
        // Nobody has to be there any more when it is stored.
        assertEquals(listOf(0), seeing.saved)
    }

    @ParameterizedTest
    @ValueSource(strings = ["gone", "gone in the event", "moved", "creative", "only an ordinary chest"])
    fun `the item is taken wherever it is, and without it nothing happens`(what: String) {
        found()
        take()
        use()
        when (what) {
            "gone" -> player.inventory.clear()
            "gone in the event" -> onPlace { player.inventory.clear() }
            "moved" -> {
                player.inventory.clear()
                player.inventory.setItem(30, BuildingItem.of(hut))
            }
            "creative" -> player.gameMode = GameMode.CREATIVE
            else -> player.inventory.setItemInMainHand(ItemStack.of(Material.CHEST))
        }
        press(BUTTON_CONFIRM)
        if (what == "moved" || what == "creative") {
            assertTrue(next(player).startsWith("The Builder's Hut is being built"))
            assertEquals(Material.CHEST, spot.type)
        } else {
            assertEquals("You have no Builder's Hut with you.", said())
            assertEquals(Material.AIR, spot.type)
            assertTrue(reply("colony info").endsWith("Buildings: none"))
        }
        assertEquals(0, carried())
    }

    @Test
    fun `what a listener lays into the chest stays there when it also takes the item away`() {
        found()
        take()
        use()
        onPlace {
            fillChest()
            player.inventory.clear()
        }
        press(BUTTON_CONFIRM)
        assertEquals("You have no Builder's Hut with you.", said())
        assertEquals(Material.CHEST, spot.type)
        assertEquals(listOf(gold, bread), chest().contents.filterNotNull())
        // It is an ordinary chest, and no building.
        assertNull(BuildingItem.blueprintOf(spot))
        assertTrue(reply("colony info").endsWith("Buildings: none"))
    }

    @Test
    fun `cancel leaves the chest as it is, and breaking it gives the item and what was in it, once`() {
        order()
        chest().setItem(5, ItemStack.of(Material.COBBLESTONE_STAIRS))
        chest().setItem(6, ItemStack.of(Material.COBBLESTONE, 2))
        tick(STEP * 3)
        fillChest()
        val stood = built()
        player.performCommand("colony build cancel")
        player.performCommand("colony build cancel")
        assertEquals("Building the Builder's Hut stopped after 4 of 75 steps: it was cancelled.$KEPT$BACK", next(player))
        tick(STEP * 5)
        assertNull(said())
        // Nothing has moved between the world and the player, so a crash now finds both as they were, whichever is saved.
        assertEquals(stood, built())
        assertChestIsFull()
        assertEquals(0, player.inventory.contents.count { it != null })
        assertEquals(emptyList<Item>(), lying())
        assertEquals("Nothing is being built in your colony.", reply("colony build cancel"))
        // As the next start finds it after a crash: the chest from the world, no record.
        restart { assertEquals(emptyList<Any>(), stored()) }
        assertChestIsFull()
        assertAllBack(breakOpen())
        assertNull(said())

        // The same place again: the steps that stand count.
        take()
        use()
        press(BUTTON_CONFIRM)
        assertTrue(next(player).startsWith("The Builder's Hut is being built"))
        supply()
        tick(STEP * 71)
        assertEquals("Your Builder's Hut is finished.", said())
        assertEquals(0, carried())
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `ordinary chests in the chest stay ordinary, also when it drops nothing itself`(ownDrop: Boolean) {
        order()
        reply("colony build cancel")
        chest().setItem(3, ItemStack.of(Material.CHEST))
        chest().setItem(4, BuildingItem.of(hut))
        chest().setItem(5, ItemStack.of(Material.CHEST, 5))
        val drops = breakOpen(ownDrop = ownDrop)!!
        assertEquals(if (ownDrop) 2 else 1, drops.count(::isMarked))
        assertEquals(6, drops.filterNot(::isMarked).sumOf { it.amount })
    }

    @Test
    fun `a plain hut that is cancelled says nothing about a chest`() {
        found()
        orderHut()
        tick(STEP * 2)
        assertEquals("Building the hut stopped after 2 of 74 steps: it was cancelled.$KEPT", reply("colony build cancel"))
    }

    @Test
    fun `cancel works from far away and loads nothing, also without its world`() {
        // This one came after the plugin. A server tells of it.
        server.pluginManager.callEvent(WorldLoadEvent(world))
        order()
        fillChest()
        restart {
            lookFrom(100, 70, -5000, 0f)
            for (x in 5..7) for (z in -3..0) world.unloadChunk(x, z)
        }
        server.removeWorld(world)
        assertEquals("Building the Builder's Hut stopped: it was cancelled.$KEPT$BACK", reply("colony build cancel"))
        server.addWorld(world)
        assertFalse(world.isChunkLoaded(6, -2))
        world.loadChunk(6, -2)
        assertAllBack(breakOpen())
    }

    @ParameterizedTest
    @ValueSource(strings = ["left", "dead"])
    fun `whether the owner is there makes no difference to a cancel`(how: String) {
        order()
        fillChest()
        val other = newPlayer("Other").also { it.isOp = true }
        player.performCommand("colony build cancel")
        if (how == "left") player.disconnect() else player.health = 0.0
        await { stored(0) }
        tick(5)
        assertChestIsFull()
        assertFalse(BlockBreakEvent(spot, other).also(server.pluginManager::callEvent).isCancelled)
    }

    @Test
    fun `cancelled while the order is on its way to the database, the chest is the item again`() {
        found()
        take()
        use()
        press(BUTTON_CONFIRM)
        fillChest()
        player.performCommand("colony build cancel")
        // The removal is on its way too.
        assertNull(breakOpen())
        said()
        assertTrue(BACK in next(player))
        tick(STEP * 3)
        assertAllBack(breakOpen())
        assertEquals(0, carried())
    }

    @Test
    fun `cancelled while storing the order fails, the chest is the item again`() {
        found()
        take()
        use()
        whileLocked {
            press(BUTTON_CONFIRM)
            fillChest()
            player.performCommand("colony build cancel")
            assertEquals("Building the Builder's Hut stopped after 0 of 75 steps: it was cancelled.$BACK", next(player))
        }
        tick(STEP * 3)
        assertNull(said())
        assertAllBack(breakOpen())
        assertEquals(0, carried())
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `when the cancel cannot be stored the chest stays guarded until another cancel, after a restart or not`(restarts: Boolean) {
        order()
        fillChest()
        whileLocked { assertTrue("but that could not be saved" in reply("colony build cancel")) }
        assertNull(breakOpen())
        if (restarts) {
            chest().setItem(5, ItemStack.of(Material.COBBLESTONE_STAIRS))
            restart { assertEquals(1, stored().size) }
            tick(STEP)
            drain()
            assertEquals(2, built())
            assertNull(breakOpen())
        }
        said()
        assertTrue(BACK in reply("colony build cancel"))
        assertAllBack(breakOpen())
    }

    @Test
    fun `the plugin stops right after the confirm, and the hut goes on`() {
        found()
        take()
        use()
        press(BUTTON_CONFIRM)
        restart { assertEquals(1, stored().size) }
        assertEquals(0, carried())
        supply()
        tick(STEP * 74)
        assertTrue("Your Builder's Hut is finished." in drain())
    }

    @Test
    fun `the plugin stops while the order cannot be stored, and the chest is the item again`() {
        found()
        take()
        use()
        whileLocked {
            press(BUTTON_CONFIRM)
            fillChest()
            server.pluginManager.disablePlugin(plugin)
        }
        assertEquals(emptyList<Any>(), stored())
        server.pluginManager.enablePlugin(plugin)
        assertEquals(0, carried())
        assertAllBack(breakOpen())
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `the plugin stops right after the cancel, and the chest is right whether that was stored or not`(stored: Boolean) {
        order()
        fillChest()
        val stop = {
            player.performCommand("colony build cancel")
            server.pluginManager.disablePlugin(plugin)
        }
        if (stored) stop() else whileLocked(stop)
        assertEquals(if (stored) 0 else 1, stored().size)
        assertChestIsFull()
        server.pluginManager.enablePlugin(plugin)
        assertEquals(0, carried())
        if (stored) assertAllBack(breakOpen()) else assertNull(breakOpen())
    }

    @Test
    fun `half a Builder's Hut goes on after a restart, with its chest and what is in it`() {
        order()
        fillChest()
        supply()
        tick(STEP * 30)
        restart { assertEquals(BuildingState.UNDER_CONSTRUCTION, stored().single().state) }
        tick(STEP * 44)
        assertEquals("Your Builder's Hut is finished.", said())
        assertEquals(gold, chest().getItem(0))
        assertEquals(bread, chest().getItem(26))
        assertEquals(76, built())
        restart()
        assertTrue(breaks(spot).isCancelled)
    }

    @Test
    fun `after a crash that lost the chest it comes back, and is still one item`() {
        order()
        restart { spot.type = Material.AIR }
        tick(STEP)
        fillChest()
        drain()
        assertTrue(BACK in reply("colony build cancel"))
        assertAllBack(breakOpen())
        assertEquals(0, carried())
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `nothing burns, blows up or pushes the chest, recorded or not, and other blocks are left alone`(recorded: Boolean) {
        order()
        supply()
        tick(STEP)
        if (!recorded) reply("colony build cancel")
        val step = world.getBlockAt(99, 70, -19)
        assertEquals(Material.COBBLESTONE_STAIRS, step.type)
        val ordinary = world.getBlockAt(110, 70, -10).also { it.type = Material.CHEST }
        val sheep = world.spawn(Location(world, 105.5, 70.0, -25.5), Sheep::class.java)
        // This is about the chest alone. On the land of a colony explosions break no block at all.
        HandlerList.getRegisteredListeners(plugin).map { it.listener }.filter { ".protection." in it.javaClass.name }
            .forEach(HandlerList::unregisterAll)

        assertEquals(recorded, breaks(spot).isCancelled)
        if (recorded) assertEquals("This belongs to the Builder's Hut and cannot be broken.", said())
        for (other in listOf(step, ordinary)) assertFalse(breaks(other).isCancelled)
        assertNull(said())

        val expected = listOf(true, false, false)
        val blocks = listOf(spot, step, ordinary)
        assertEquals(expected, blocks.map { BlockBurnEvent(it, step).also(server.pluginManager::callEvent).isCancelled })
        assertEquals(
            expected,
            blocks.map { EntityChangeBlockEvent(sheep, it, Material.AIR.createBlockData()).also(server.pluginManager::callEvent).isCancelled },
        )
        assertEquals(
            expected,
            blocks.map { BlockPistonExtendEvent(step, listOf(it), BlockFace.EAST).also(server.pluginManager::callEvent).isCancelled },
        )
        assertEquals(
            expected,
            blocks.map { BlockPistonRetractEvent(step, listOf(it), BlockFace.EAST).also(server.pluginManager::callEvent).isCancelled },
        )
        val byBlock = BlockExplodeEvent(step, step.state, blocks.toMutableList(), 1f, ExplosionResult.DESTROY)
        val byEntity = EntityExplodeEvent(sheep, sheep.location, blocks.toMutableList(), 1f, ExplosionResult.DESTROY)
        server.pluginManager.callEvent(byBlock)
        server.pluginManager.callEvent(byEntity)
        assertEquals(listOf(step, ordinary), byBlock.blockList())
        assertEquals(listOf(step, ordinary), byEntity.blockList())
    }

    @ParameterizedTest
    // The chest looks north, so its right hand is east, where the game puts the other half of a "left" one.
    @ValueSource(strings = ["101 right", "99 left", "101 right cancelled"])
    fun `no other chest joins it, but one that stands alone beside it is fine`(what: String) {
        order()
        if ("cancelled" in what) reply("colony build cancel")
        val beside = world.getBlockAt(what.substringBefore(' ').toInt(), 70, -19)
        fun place(type: String): BlockPlaceEvent {
            val before = beside.state
            beside.blockData = server.createBlockData("minecraft:chest[facing=north,type=$type]")
            return BlockPlaceEvent(beside, before, spot, ItemStack.of(Material.CHEST), player, true, EquipmentSlot.HAND)
                .also(server.pluginManager::callEvent)
        }
        val joining = what.split(' ')[1]
        assertTrue(place(joining).isCancelled)
        assertEquals("This chest would join up with the one of the Builder's Hut. Leave a block between them.", said())
        assertFalse(place(if (joining == "left") "right" else "left").isCancelled)
        assertFalse(place("single").isCancelled)
        assertNull(said())
    }

    private fun stored(count: Int) = sql {
        it.createStatement().executeQuery("SELECT count(*) FROM building").getInt(1) == count
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 20_000_000_000
        while (!condition()) {
            check(System.nanoTime() < deadline) { "it does not happen" }
            Thread.sleep(10)
        }
    }
}
