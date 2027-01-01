package graycolonycraft.upgrade

import graycolonycraft.building.Builder
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.command.STEP
import graycolonycraft.skill.Act
import net.kyori.adventure.text.Component.text
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.event.Cancellable
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** Ticks after which the blocks count as saved: twice the 6000 between two savings, and a minute. And a little more. */
private const val UNTIL_WRITTEN = 2L * 6000 + 1200 + 5

/** What an upgrade may never do: lose, double or destroy items, containers and blocks of a player. */
class UpgradePathTest : UpgradeTest() {
    private fun begin() {
        found()
        finishHut()
        buildDepot()
    }

    private fun assertFinished() {
        assertStands(Depot.level2)
        assertEquals(2 to BuildingState.FINISHED, depot.run { level to state })
        assertTrue("Your Depot is finished at level 2." in drain())
    }

    /** Things in the chest, the barrel and the furnace of the first level, a named one too. The answer reads them again. */
    private fun fill(): () -> List<List<ItemStack?>> {
        val blocks = listOf(at(0, 0, 0), at(1, 0, 0), at(2, 0, 0))
        blocks.forEachIndexed { i, block ->
            inside(block).setItem(0, ItemStack.of(Material.DIAMOND, 5 + i))
            val named = ItemStack.of(Material.IRON_SWORD).apply { editMeta { it.displayName(text("Sword $i")) } }
            inside(block).setItem(2, named)
        }
        return { blocks.map { inside(it).contents.map { item -> item?.clone() } } }
    }

    @Test
    fun `what is in the chest, the barrel and the furnace stays, and nothing is lost or doubled in any tick`() {
        begin()
        val contents = fill()
        val before = contents()
        put(Depot.more)
        val all = everything()
        upgrade()
        repeat(Depot.STEPS + 1) {
            tickAndCount(STEP, all)
            assertEquals(before, contents())
        }
        assertFinished()
        // The door and the planks that were in the way are in the store, less the plank that was needed.
        val left = hutChest().contents.filterNotNull().groupBy { it.type }.mapValues { it.value.sumOf { stack -> stack.amount } }
        assertEquals(mapOf(Material.OAK_DOOR to 1, Material.OAK_PLANKS to 3), left)
        assertTrue(lying().isEmpty())
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 1, 2, 3, 4, 5])
    fun `a stop after any step loses nothing, and it goes on`(steps: Int) {
        begin()
        val contents = fill()
        val before = contents()
        put(Depot.more)
        val all = everything()
        upgrade()
        tick(STEP * steps)
        restart()
        assertEquals(all, everything())
        assertEquals(2 to BuildingState.UNDER_CONSTRUCTION, depot.run { level to state })
        assertTrue(depot.isInUse)
        tickAndCount(STEP * (Depot.STEPS + 2), all)
        assertFinished()
        assertEquals(before, contents())
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 1, 2, 3, 4, 5])
    fun `a cancel after any step loses nothing, leaves the lower level in use, and it can be ordered again`(steps: Int) {
        begin()
        val contents = fill()
        val before = contents()
        put(Depot.more)
        val all = everything()
        upgrade()
        tick(STEP * steps)
        drain()
        assertTrue(player.performCommand("colony build cancel"))
        assertTrue("It stays at level 1." in next(player))
        assertEquals(1 to BuildingState.FINISHED, depot.run { level to state })
        tickAndCount(STEP * 3, all)
        assertEquals(before, contents())
        assertNull(builds.upgradeRefusal(world, depot))
        upgrade()
        tickAndCount(STEP * (Depot.STEPS + 2), all)
        assertFinished()
        assertEquals(before, contents())
    }

    @Test
    fun `with a full chest what is taken down lies at the core and is there once`() {
        begin()
        put(Depot.more)
        for (i in 0 until hutChest().size) if (hutChest().getItem(i) == null) hutChest().setItem(i, ItemStack.of(Material.DIRT, 64))
        val all = everything()
        upgrade()
        tickAndCount(STEP * (Depot.STEPS + 2), all)
        assertFinished()
        assertTrue(lying().any { it.itemStack.type == Material.OAK_DOOR })
    }

    // Where a new block comes, one is replaced, one is taken down, and where neither level has anything.
    private fun addition(where: String): Block =
        mapOf("new" to at(3, 0, 0), "replaced" to at(1, 0, 1), "gone" to at(1, 2, 1), "empty" to at(4, 0, 0)).getValue(where)

    /** A chest with something in it. */
    private fun putMine(block: Block) {
        block.type = Material.TRAPPED_CHEST
        inside(block).setItem(4, ItemStack.of(Material.EMERALD, 3))
    }

    private fun assertMine(block: Block) {
        assertEquals(Material.TRAPPED_CHEST, block.type)
        assertEquals(3, inside(block).getItem(4)!!.amount)
    }

    @ParameterizedTest
    @ValueSource(strings = ["new", "replaced", "gone", "empty"])
    fun `a chest of the player inside the box stays with what is in it`(where: String) {
        begin()
        put(Depot.more)
        val block = addition(where)
        putMine(block)
        val refusal = builds.upgradeRefusal(world, depot)
        if (where == "new" || where == "replaced") {
            assertTrue("trapped chest at ${block.x}, ${block.y}, ${block.z}" in refusal!!, refusal)
            var said: String? = null
            builds.upgrade(world, depot, { said = it }) { error("started") }
            assertEquals(refusal, said)
            tick(STEP * 5)
            assertEquals(1 to BuildingState.FINISHED, depot.run { level to state })
        } else {
            assertNull(refusal)
            upgrade()
            tick(STEP * (Depot.STEPS + 2))
            assertEquals(2 to BuildingState.FINISHED, depot.run { level to state })
        }
        assertMine(block)
    }

    @ParameterizedTest
    @ValueSource(strings = ["new", "replaced", "gone"])
    fun `what the player puts there after the order stays too, and the builder says what it waits for`(where: String) {
        begin()
        put(Depot.more)
        upgrade()
        val block = addition(where)
        putMine(block)
        tick(STEP * (Depot.STEPS + 2))
        assertMine(block)
        if (where == "gone") return assertEquals(BuildingState.FINISHED, depot.state)
        assertEquals(BuildingState.UNDER_CONSTRUCTION, depot.state)
        val reason = "trapped chest at ${block.x}, ${block.y}, ${block.z} is in the way"
        assertTrue(reason in builds.state(depot), builds.state(depot))
        assertEquals(1, drain().count { reason in it })
        block.type = Material.AIR
        tick(STEP * (Depot.STEPS + 2))
        assertFinished()
    }

    @ParameterizedTest
    @ValueSource(strings = ["break", "place"])
    fun `what another plugin refuses stays, nothing is lost, and it goes on later`(what: String) {
        begin()
        put(Depot.more)
        val all = everything()
        var refuses = true
        fun refuse(event: Cancellable) {
            if (refuses) event.isCancelled = true
        }
        server.pluginManager.registerEvents(
            object : Listener {
                @EventHandler
                fun on(event: BlockBreakEvent) {
                    if (what == "break") refuse(event)
                }

                @EventHandler
                fun on(event: BlockPlaceEvent) {
                    if (what == "place") refuse(event)
                }
            },
            plugin,
        )
        upgrade()
        tickAndCount(STEP * 40, all)
        assertEquals(BuildingState.UNDER_CONSTRUCTION, depot.state)
        assertTrue("another plugin or a protected area does not allow" in builds.state(depot), builds.state(depot))
        if (what == "break") assertStands(Depot.level1)
        refuses = false
        tickAndCount(600 + STEP * (Depot.STEPS + 2), all)
        assertFinished()
    }

    @Test
    fun `a block that may not be taken away is not replaced, and nothing is paid for it`() {
        begin()
        put(Depot.more)
        val all = everything()
        val old = at(1, 0, 1)
        var refuses = true
        server.pluginManager.registerEvents(
            object : Listener {
                @EventHandler
                fun on(event: BlockBreakEvent) {
                    if (refuses && event.block.location == old.location) event.isCancelled = true
                }
            },
            plugin,
        )
        upgrade()
        tickAndCount(STEP * 40, all)
        assertEquals(Material.OAK_PLANKS, old.type)
        val reason = "another plugin or a protected area does not allow the block at ${old.x}, ${old.y}, ${old.z} to be removed"
        assertTrue(reason in builds.state(depot), builds.state(depot))
        refuses = false
        tickAndCount(600 + STEP * (Depot.STEPS + 2), all)
        assertFinished()
    }

    private fun storedDepot() = stored().single { it.type == "depot" }.run { level to state }

    @Test
    fun `a cancel counts for good only when the blocks are on the disk, before that a stop lets the upgrade go on`() {
        begin()
        put(Depot.more)
        val all = everything()
        upgrade()
        tick(STEP * 3)
        drain()
        assertTrue(player.performCommand("colony build cancel"))
        assertTrue("It stays at level 1." in next(player))
        restart { assertEquals(2 to BuildingState.UNDER_CONSTRUCTION, storedDepot()) }
        tickAndCount(STEP * 2, all)
        drain()
        assertTrue(player.performCommand("colony build cancel"))
        assertTrue("It stays at level 1." in next(player))
        tick(UNTIL_WRITTEN)
        restart { assertEquals(1 to BuildingState.FINISHED, storedDepot()) }
        tickAndCount(STEP * 5, all)
        assertEquals(1 to BuildingState.FINISHED, depot.run { level to state })
    }

    @Test
    fun `without material it says what is missing, and the lower level stays in use`() {
        begin()
        upgrade()
        tick(STEP * (Depot.STEPS + 2))
        assertTrue("the chest of the Builder's Hut has no " in builds.state(depot), builds.state(depot))
        assertTrue(depot.isInUse)
        put(Depot.more)
        tick(STEP * (Depot.STEPS + 2))
        assertFinished()
    }

    @Test
    fun `the builder learns by each block that he takes down and by each that he places`() {
        begin()
        put(Depot.more)
        val learnt = mutableListOf<Act>()
        val own = Builds(plugin, colonies, { 6000 }) { _, _, _ ->
            object : Builder by InstantBuilder {
                override fun learns(act: Act) {
                    learnt += act
                }
            }
        }
        var started = false
        own.upgrade(world, depot, { error(it) }) { started = true }
        waitUntil { started }
        tick(STEP * (Depot.STEPS + 2))
        assertStands(Depot.level2)
        assertEquals(mapOf(Act.BLOCK_PLACED to 4, Act.BLOCK_TAKEN_DOWN to 2), learnt.groupingBy { it }.eachCount())
    }
}
