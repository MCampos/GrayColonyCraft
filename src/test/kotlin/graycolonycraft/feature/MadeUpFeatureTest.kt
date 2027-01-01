package graycolonycraft.feature

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingItem
import graycolonycraft.building.BuildingState
import graycolonycraft.colony.StoreResult
import graycolonycraft.command.STEP
import graycolonycraft.placing.ColonyMenu
import graycolonycraft.placing.HallTest
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.Chest
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.ShapedRecipe
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.entity.PlayerMock

/** The [Pump] through the whole plugin, which knows nothing of it but its place in the list. Its chest comes to 100, 70, -19, the rest to the west of it. */
internal class MadeUpFeatureTest : HallTest() {
    init {
        Pump.clicks = 0
        Features.use(Features.standard + Pump)
    }

    @AfterEach
    fun onlyTheStandardOnes() = Features.use(Features.standard)

    private val pump: Building get() = colonies.buildingsOf(colonies.all().single()).single { it.type == "pump" }
    private fun at(west: Int, up: Int = 0): Block = world.getBlockAt(100 - west, 70 + up, -19)
    private fun put(type: Material, count: Int) = assertTrue(hutChest().addItem(ItemStack.of(type, count)).isEmpty())
    private fun count(type: Material) = hutChest().contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private fun standing() = listOf(at(0), at(1), at(2), at(1, 1), at(2, 1)).map { it.type }

    private fun buildPump() {
        found()
        finishHut()
        confirm(Pump.level1)
        assertTrue(answer().startsWith("The Pump is being built behind its chest"))
        put(Material.OAK_PLANKS, 2)
        put(Material.SPRUCE_PLANKS, 1)
        tick(STEP * 6)
        assertTrue("Your Pump is finished." in drain())
    }

    /** Orders level 2 and waits until it is stored. */
    private fun upgrade() {
        var started = false
        builds.upgrade(world, pump, { error(it) }) { started = true }
        val deadline = System.nanoTime() + 20_000_000_000
        while (!started) {
            check(System.nanoTime() < deadline) { "no answer" }
            tick(1)
            Thread.sleep(2)
        }
    }

    @Test
    fun `its recipe, building, job, worker and lines are there`() {
        val recipe = server.recipeIterator().asSequence().filterIsInstance<ShapedRecipe>().single { BuildingItem.blueprintOf(it.result) === Pump.level1 }
        assertEquals("graycolonycraft:pump", recipe.key.toString())
        buildPump()
        assertEquals(listOf(Material.CHEST, Material.OAK_PLANKS, Material.SPRUCE_PLANKS, Material.OAK_PLANKS, Material.AIR), standing())
        val info = reply("colony info")
        val second = colonies.colonistsOf(colonies.all().single())[1].name
        assertTrue("$second (pumper)" in info, info)
        // In the tests Citizens does not run.
        assertTrue(Regex("- Pump.*finished, the pumper waits: there is no dirt").containsMatchIn(info), info)
        assertTrue("\nWater: enough\nBuildings:\n" in info, info)
    }

    @Test
    fun `only the owner can click on its picture, once for each picture, and it is drawn again`() {
        orderHall()
        fun open(by: PlayerMock): Inventory {
            use(spot, by = by)
            return by.openInventory.topInventory.also { assertTrue(it.holder is ColonyMenu) }
        }
        fun name(menu: Inventory, slot: Int) =
            menu.getItem(slot)?.itemMeta?.itemName()?.let { net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(it) }.orEmpty()
        // Other features have pictures in the same row.
        fun picture(menu: Inventory) = (18..26).single { name(menu, it).startsWith("Clicks: ") }
        fun title(menu: Inventory) = name(menu, picture(menu))
        assertEquals("Clicks: 0", title(open(player)))
        val slot = picture(player.openInventory.topInventory)
        repeat(3) { player.simulateInventoryClick(player.openInventory, ClickType.LEFT, slot) }
        assertEquals(0, Pump.clicks)
        tick(1)
        assertEquals(1, Pump.clicks)
        assertEquals("Clicks: 1", title(player.openInventory.topInventory))
        assertTrue(player.inventory.contents.none { it?.type == Material.BUCKET })

        val visitor = newPlayer("Visitor")
        visitor.location = Location(world, 100.5, 70.0, -21.5)
        open(visitor)
        visitor.simulateInventoryClick(visitor.openInventory, ClickType.LEFT, picture(visitor.openInventory.topInventory))
        tick(1)
        assertEquals(1, Pump.clicks)
    }

    @Test
    fun `a higher level replaces and takes down what is old, gives it back, and keeps what is in the chest`() {
        buildPump()
        (spot.state as Chest).blockInventory.setItem(3, ItemStack.of(Material.DIAMOND, 5))
        val events = mutableListOf<Boolean>()
        server.pluginManager.registerEvents(
            object : Listener {
                @EventHandler
                fun on(event: BlockBreakEvent) {
                    assertEquals(player, event.player)
                    events += event.isDropItems
                }
            },
            plugin,
        )
        upgrade()
        assertEquals(2 to BuildingState.UNDER_CONSTRUCTION, pump.run { level to state })
        assertTrue(pump.isInUse)
        tick(STEP * 3)
        put(Material.COBBLESTONE, 2)
        tick(STEP * 6)
        assertEquals(listOf(Material.CHEST, Material.COBBLESTONE, Material.SPRUCE_PLANKS, Material.AIR, Material.COBBLESTONE), standing())
        assertTrue("Your Pump is finished at level 2." in drain())
        // One is taken down and one is replaced.
        assertEquals(listOf(false, false), events)
        assertEquals(2 to 0, count(Material.OAK_PLANKS) to count(Material.COBBLESTONE))
        assertEquals(5, (spot.state as Chest).blockInventory.getItem(3)!!.amount)
        assertEquals("The Pump already has the highest level.", builds.upgradeRefusal(world, pump))
        // Stored as finished only when the blocks are on the disk: the next start looks at it again and takes nothing.
        restart()
        assertEquals(2 to BuildingState.UNDER_CONSTRUCTION, pump.run { level to state })
        tick(STEP * 4)
        assertEquals(2 to BuildingState.FINISHED, pump.run { level to state })
        assertEquals(2 to 0, count(Material.OAK_PLANKS) to count(Material.COBBLESTONE))
        tick(2 * 6000 + 1300)
        restart()
        assertEquals(2 to BuildingState.FINISHED, pump.run { level to state })
    }

    @Test
    fun `who may build but not take away keeps every old block and pays nothing`() {
        buildPump()
        put(Material.COBBLESTONE, 2)
        var refuses = true
        server.pluginManager.registerEvents(
            object : Listener {
                @EventHandler
                fun on(event: BlockBreakEvent) {
                    if (refuses && event.block == at(1)) event.isCancelled = true
                }
            },
            plugin,
        )
        upgrade()
        tick(STEP * 40)
        assertEquals(Material.OAK_PLANKS, at(1).type)
        assertEquals(1 to 2, count(Material.OAK_PLANKS) to count(Material.COBBLESTONE))
        assertTrue(drain().any { "does not allow the block at 99, 70, -19 to be removed" in it })
        refuses = false
        tick(STEP * 40)
        assertEquals(listOf(Material.CHEST, Material.COBBLESTONE, Material.SPRUCE_PLANKS, Material.AIR, Material.COBBLESTONE), standing())
        assertEquals(2 to 0, count(Material.OAK_PLANKS) to count(Material.COBBLESTONE))
    }

    @Test
    fun `what does not fit into the store drops at the core`() {
        buildPump()
        for (i in 0 until hutChest().size) hutChest().setItem(i, ItemStack.of(Material.DIRT, 64))
        upgrade()
        tick(STEP * 3)
        assertEquals(listOf(Material.OAK_PLANKS to 1), lying().map { it.itemStack.run { type to amount } })
        assertEquals(Material.AIR, at(1, 1).type)
    }

    @Test
    fun `it goes on after a stop, and can be cancelled down to the level below`() {
        buildPump()
        upgrade()
        tick(STEP * 3)
        restart()
        tick(1)
        assertEquals(2 to BuildingState.UNDER_CONSTRUCTION, pump.run { level to state })
        put(Material.COBBLESTONE, 1)
        tick(STEP * 4)
        assertEquals(listOf(Material.CHEST, Material.COBBLESTONE, Material.SPRUCE_PLANKS, Material.AIR, Material.AIR), standing())
        drain()
        assertTrue(player.performCommand("colony build cancel"))
        assertTrue("It stays at level 1." in next(player))
        assertEquals(1 to BuildingState.FINISHED, pump.run { level to state })
        assertEquals(2, count(Material.OAK_PLANKS))
        tick(STEP * 3)
        assertEquals(Material.AIR, at(2, 1).type)
        // The blocks may not be on the disk yet: as before the cancelling. Only later it is stored.
        restart()
        assertEquals(2 to BuildingState.UNDER_CONSTRUCTION, pump.run { level to state })
        // First it looks at the hut again, which is not stored as finished either.
        tick(STEP * 3)
        assertTrue("Your Builder's Hut is finished." in drain())
        assertTrue(player.performCommand("colony build cancel"))
        assertTrue("It stays at level 1." in next(player))
        tick(2 * 6000 + 1300)
        restart()
        assertEquals(1 to BuildingState.FINISHED, pump.run { level to state })
    }

    @Test
    fun `the order is refused while something of a player is in the way or the level is not finished, and nothing changes`() {
        buildPump()
        at(2, 1).type = Material.BOOKSHELF
        val refusal = builds.upgradeRefusal(world, pump)!!
        assertTrue(refusal.startsWith("There is no room for a higher Pump: bookshelf at 98, 71, -19"), refusal)
        at(2, 1).type = Material.AIR
        assertNull(builds.upgradeRefusal(world, pump))
        // Something that is put there later stays too.
        put(Material.COBBLESTONE, 2)
        upgrade()
        assertEquals("The Pump is not finished.", builds.upgradeRefusal(world, pump))
        at(2, 1).type = Material.BOOKSHELF
        tick(STEP * 20)
        assertEquals(Material.BOOKSHELF, at(2, 1).type)
        assertEquals(BuildingState.UNDER_CONSTRUCTION, pump.state)
        at(2, 1).type = Material.AIR
        tick(STEP * 20)
        assertEquals(Material.COBBLESTONE, at(2, 1).type)
        assertEquals(BuildingState.FINISHED, pump.state)
    }

    @Test
    fun `a building that goes frees its worker`() {
        buildPump()
        val home = colonies.all().single()
        val worker = colonies.workerOf(pump)!!
        assertEquals("pumper", colonies.lifeOf(worker).job)
        var result: StoreResult? = null
        colonies.remove(pump) { result = it }
        val deadline = System.nanoTime() + 20_000_000_000
        while (result == null) {
            check(System.nanoTime() < deadline) { "no answer" }
            tick(1)
            Thread.sleep(2)
        }
        assertEquals(StoreResult.STORED, result)
        assertNull(colonies.lifeOf(worker).job)
        assertNull(colonies.lifeOf(worker).workplace)
        assertEquals(1, colonies.colonistsOf(home).count { colonies.lifeOf(it).job != null })
    }
}
