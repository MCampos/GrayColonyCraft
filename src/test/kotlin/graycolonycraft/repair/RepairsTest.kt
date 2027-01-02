package graycolonycraft.repair

import graycolonycraft.building.BuildJob
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.building.PlacedGround
import graycolonycraft.building.blockAt
import graycolonycraft.colony.BlockPosition
import graycolonycraft.command.STEP
import graycolonycraft.feature.Features
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.ColonyMenu
import graycolonycraft.placing.HALL_STEPS
import graycolonycraft.upgrade.Depot
import graycolonycraft.upgrade.UpgradeTest
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.Container
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.logging.Handler
import java.util.logging.LogRecord

/** Damage is seen and told, the owner orders the repair, and the builder does it, through the whole plugin. */
class RepairsTest : UpgradeTest() {
    /** Two looks and what lies between them. */
    private val seen = 2L * AGAIN_TICKS + 60

    /** So long after its last step the plugin counts a building as written to the disk. */
    private val untilWritten = 14000L
    private val planks get() = Depot.level1.steps.filter { it.item == "oak_planks" }.map { at(it.cell.x, it.cell.y, it.cell.z) }
    private val colony get() = colonies.all().single()

    /** Hut and Depot stand, and the world is written since. */
    private fun begin() {
        found()
        finishHut()
        buildDepot()
        tick(untilWritten)
        drain()
    }

    private fun repair(building: Building = depot): BuildJob {
        var job: BuildJob? = null
        builds.repair(world, building, { error(it) }) { job = it }
        waitUntil { job != null }
        return job!!
    }

    private fun told() = drain().filter { "damaged" in it }

    private fun blocksOf(building: Building) = building.blueprint!!.cells.associateWith { world.blockAt(building.site.at(it)).blockData.asString }

    /** The [building] stands as its design says, by hand. */
    private fun stand(building: Building) = building.blueprint!!.steps.forEach { step ->
        step.parts.forEach { (cell, part) -> world.blockAt(building.site.at(cell)).takeIf { it.type.key.key != part.block }?.type = Material.matchMaterial(part.block)!! }
    }

    // ---- Giving up

    @ParameterizedTest
    @ValueSource(ints = [1, 3])
    fun `giving up a repair loses nothing`(level: Int) {
        begin()
        setLevel("builders_hut", level)
        var hut = building("builders_hut")
        stand(hut)
        put(mapOf(Material.DIAMOND to 7))
        val gap = hut.blueprint!!.steps.last { it.item == "spruce_planks" }.let { world.blockAt(hut.site.at(it.cell)) }
        gap.type = Material.AIR
        hut = building("builders_hut")
        val people = colonies.colonistsOf(colony).map { it to colonies.lifeOf(it) }
        val blocks = blocksOf(hut)
        repair(hut)
        assertEquals(BuildingState.UNDER_REPAIR, building("builders_hut").state)
        assertNull(builds.cancel(colony))
        waitUntil { drain().any { it.endsWith("It stays at level $level.") } }
        assertEquals(hut, building("builders_hut").copy(orderedAt = hut.orderedAt))
        // The storage needs its time, and a minute of the colony may end meanwhile: then everybody is a minute older, and hungrier by that and no more.
        val minutes = colonies.lifeOf(people[0].first).lived - people[0].second.lived
        assertEquals(people.map { (who, life) -> who to life.copy(food = life.food - minutes * 0.5, lived = life.lived + minutes) }, colonies.colonistsOf(colony).map { it to colonies.lifeOf(it) })
        assertEquals(blocks, blocksOf(hut))
        assertTrue(hutChest().contains(Material.DIAMOND, 7))
        tick(STEP * 4)
        assertEquals(blocks, blocksOf(hut))
        // Not only in memory: a stop right after it does not go on with the repair.
        restart { assertEquals(level to BuildingState.FINISHED, stored().single { it.type == "builders_hut" }.run { this.level to state }) }
    }

    // ---- It is noticed

    @Test
    fun `damage is told once, and stands in the info until it is mended`() {
        begin()
        tick(seen)
        assertEquals(emptyList<String>(), told())
        planks.take(3).forEach { it.type = Material.AIR }
        tick(seen)
        val words = "The Depot is damaged: 3 blocks are missing. Order the repair at the Town Hall, under Repairs."
        assertEquals(listOf(words), told())
        assertTrue(words in reply("colony info"))
        // More of it is not told again, and not after a start either, but the number is right.
        planks[3].type = Material.AIR
        tick(seen)
        assertEquals(emptyList<String>(), told())
        assertTrue("4 blocks are missing" in reply("colony info"))
        restart()
        tick(seen)
        assertEquals(emptyList<String>(), told())
        assertTrue("4 blocks are missing" in reply("colony info"))
        planks.forEach { it.type = Material.OAK_PLANKS }
        tick(seen)
        assertFalse("damaged" in reply("colony info"))
        planks[0].type = Material.AIR
        tick(seen)
        assertEquals(1, told().size)
    }

    @Test
    fun `while it goes on burning nobody is told`() {
        begin()
        for (plank in planks.take(8)) {
            plank.type = Material.AIR
            // Two looks lie further apart than that, so each finds more than the one before.
            tick(AGAIN_TICKS / 2L)
            assertEquals(emptyList<String>(), told())
        }
        tick(seen)
        assertEquals(1, told().size)
    }

    @Test
    fun `nothing is looked at while the owner is away`() {
        begin()
        planks[0].type = Material.AIR
        player.disconnect()
        tick(seen)
        player.reconnect()
        drain()
        assertFalse("damaged" in reply("colony info"))
        tick(AGAIN_TICKS / 2L)
        assertEquals(emptyList<String>(), told())
        tick(seen)
        assertEquals(1, told().size)
    }

    @Test
    fun `no design as it was built is damaged, nor one with a used anvil, a bed of before, grass or a field`() {
        found()
        val alike = mapOf("dirt" to "farmland", "anvil" to "damaged_anvil")
        for (design in Features.designs.values.flatten()) for (isUsed in listOf(false, true)) {
            val building = Building(UUID.randomUUID(), colony.id, design.name, design.level, depot(100, -20), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH, design.style)
            design.parts.forEach { (cell, part) ->
                val other = alike[part.block] ?: "white_bed".takeIf { it in part.alsoFine }
                world.blockAt(building.site.at(cell)).type = Material.matchMaterial(if (isUsed && other != null) other else part.block)!!
            }
            val damage = world.damageOf(building.site, design.steps)
            assertEquals(0 to 0, damage.blocks to damage.others, "${design.name} ${design.level} ${design.style}")
        }
    }

    private fun depot(x: Int, z: Int) = BlockPosition(world.key.toString(), x, 70, z)

    @Test
    fun `air, water, fire and a wild plant are gaps, and whatever else is there stays`() {
        begin()
        val gaps = listOf(Material.AIR, Material.WATER, Material.FIRE, Material.SHORT_GRASS)
        val others = listOf(Material.LAVA, Material.DANDELION, Material.OAK_SAPLING, Material.BOOKSHELF, Material.SPRUCE_PLANKS, Material.TORCH)
        for (type in gaps + others) {
            planks[4].type = type
            assertEquals(if (type in gaps) 1 to 0 else 0 to 1, world.damageOf(depot.site, Depot.level1.steps).run { blocks to this.others }, "$type")
        }
        // Grass that somebody has planted there.
        planks[4].type = Material.AIR
        val before = planks[4].state
        planks[4].type = Material.SHORT_GRASS
        server.pluginManager.callEvent(BlockPlaceEvent(planks[4], before, planks[3], ItemStack.of(Material.SHORT_GRASS), player, true, EquipmentSlot.HAND))
        assertTrue(planks[4] in PlacedGround)
        assertEquals(0 to 1, world.damageOf(depot.site, Depot.level1.steps).run { blocks to this.others })
        // A player who sets fire to it has put the fire down too.
        planks[4].type = Material.FIRE
        assertEquals(1 to 0, world.damageOf(depot.site, Depot.level1.steps).run { blocks to this.others })
        // Water has washed it away since.
        planks[4].type = Material.WATER
        assertEquals(1 to 0, world.damageOf(depot.site, Depot.level1.steps).run { blocks to this.others })
        planks[4].type = Material.OAK_PLANKS
        // Of a door that is there by half nothing is put there again: the whole one would take the other half away.
        val half = Depot.level1.steps.single { it.item == "oak_door" }.parts.keys.minBy { it.y }
        at(half.x, half.y, half.z).type = Material.AIR
        assertEquals(0 to 1, world.damageOf(depot.site, Depot.level1.steps).run { blocks to this.others })
    }

    // ---- The work

    @Test
    fun `what the owner has put into a gap stays, the rest is paid once, and new damage belongs to it`() {
        begin()
        val door = Depot.level1.steps.single { it.item == "oak_door" }.parts.keys.map { at(it.x, it.y, it.z) }
        val barrel = at(1, 0, 0)
        (planks.take(3) + door + barrel).forEach { it.type = Material.AIR }
        planks[0].type = Material.BOOKSHELF
        planks[1].type = Material.WATER
        inside(at(0, 0, 0)).setItem(3, ItemStack.of(Material.DIAMOND, 2))
        put(mapOf(Material.OAK_PLANKS to 5, Material.OAK_DOOR to 1, Material.BARREL to 2))
        val all = everything() - Material.WATER
        val job = repair()
        assertEquals(depot, builds.current(colony))
        var broken = false
        repeat((STEP * 8).toInt()) {
            tick(1)
            if (!broken && planks[1].type == Material.OAK_PLANKS) {
                broken = true
                // As fire does: nothing is left of it.
                planks[5].type = Material.AIR
            }
            val now = everything() - Material.WATER
            assertEquals(all.mapValues { (type, count) -> if (broken && type == Material.OAK_PLANKS) count - 1 else count }, now)
        }
        assertTrue(broken && job.isOver)
        assertEquals(Material.BOOKSHELF, planks[0].type)
        assertTrue(planks.drop(1).all { it.type == Material.OAK_PLANKS } && door.all { it.type == Material.OAK_DOOR } && barrel.type == Material.BARREL)
        assertTrue(inside(barrel).isEmpty)
        assertTrue(inside(at(0, 0, 0)).contains(Material.DIAMOND, 2))
        assertEquals(1 to BuildingState.FINISHED, depot.run { level to state })
        assertTrue("Your Depot is repaired. 1 spot has a different block and stays as it is." in drain())
    }

    @Test
    fun `a block that does not stay is left out, and the repair ends`() {
        begin()
        planks.take(2).forEach { it.type = Material.AIR }
        put(mapOf(Material.OAK_PLANKS to 9))
        val falls = planks[0].location
        // It breaks off when it is there, again and again.
        server.scheduler.runTaskTimer(plugin, Runnable { if (falls.block.type == Material.OAK_PLANKS) falls.block.type = Material.AIR }, 1, 1)
        repair()
        tick(STEP * 12)
        assertEquals(BuildingState.FINISHED, depot.state)
        assertTrue("Your Depot is repaired. 1 block did not stay where it belongs." in drain())
        assertEquals(9 - 3 - 1, hutChest().contents.filterNotNull().sumOf { it.amount })
    }

    @Test
    fun `a repair comes after the building that the builder is at and before the others, in the order in which they were ordered`() {
        begin()
        val (now, later) = listOf(140, 160).mapIndexed { i, x ->
            val site = depot.corner.copy(x = depot.corner.x + x)
            depot.copy(id = UUID.randomUUID(), corner = site, state = BuildingState.UNDER_CONSTRUCTION, orderedAt = Instant.now().minusSeconds(20L - i))
        }
        val stored = mutableListOf<Any>()
        for (one in listOf(now, later)) colonies.add(one) { stored += it }
        waitUntil { stored.size == 2 }
        planks[0].type = Material.AIR
        val hut = building("builders_hut")
        hut.blueprint!!.steps.last().let { world.blockAt(hut.site.at(it.cell)).type = Material.AIR }
        val depotNow = colonies.buildingsOf(colony).first { it.type == "depot" }
        val done = mutableListOf<String>()
        // Both before the first one is stored.
        builds.repair(world, depotNow, { error(it) }) { done += "depot" }
        builds.repair(world, hut, { error(it) }) { done += "hut" }
        assertEquals("The Depot #1 is not finished.", builds.repairRefusal(world, depotNow))
        waitUntil { done.size == 2 }
        assertEquals(listOf(now.id, depotNow.id, hut.id, later.id), builds.inTurn(colony).map { it.id })
    }

    @Test
    fun `it goes on after a stop in the middle, and pays each block once`() {
        begin()
        planks.take(4).forEach { it.type = Material.AIR }
        put(mapOf(Material.OAK_PLANKS to 4))
        val all = everything()
        repair()
        tick(STEP * 2)
        assertTrue(planks.take(4).count { it.type.isAir } in 1..3)
        restart { assertEquals(BuildingState.UNDER_REPAIR, stored().single { it.type == "depot" }.state) }
        tick(STEP * 6)
        assertStands(Depot.level1)
        assertEquals(all, everything())
    }

    @Test
    fun `the Builder's Hut is paid out of its own chest, and a chest that was lost is there again, empty`() {
        begin()
        setLevel("builders_hut", 3)
        val hut = building("builders_hut")
        stand(hut)
        val roof = hut.blueprint!!.steps.filter { it.cell.y >= 6 }.map { world.blockAt(hut.site.at(it.cell)) }
        val chest = hut.blueprint!!.steps.first { it.item == "chest" || it.item == "barrel" && it !== hut.blueprint!!.core }
        roof.forEach { it.type = Material.AIR }
        assertTrue(roof.size > 10)
        repair(hut)
        for (need in builds.needs(world, building("builders_hut"))!!) put(mapOf(Material.matchMaterial(need.item)!! to need.needed))
        tick(STEP * (roof.size + 2))
        assertEquals(3 to BuildingState.FINISHED, building("builders_hut").run { level to state })
        assertTrue(roof.none { it.type.isAir } && hutChest().isEmpty)
        val lost: Block = world.blockAt(hut.site.at(chest.cell))
        lost.type = Material.AIR
        repair(building("builders_hut"))
        if (chest !== hut.blueprint!!.core) put(mapOf(Material.matchMaterial(chest.item)!! to 1))
        tick(STEP * 3)
        assertTrue((lost.getState(false) as Container).inventory.isEmpty)
    }

    @Test
    fun `an upgrade puts in what is missing too, without a repair before`() {
        begin()
        val kept = Depot.level1.steps.filter { step -> step.item == "oak_planks" && Depot.level2.parts[step.cell]?.block == "oak_planks" }
        kept.take(2).forEach { at(it.cell.x, it.cell.y, it.cell.z).type = Material.AIR }
        put(Depot.more)
        put(mapOf(Material.OAK_PLANKS to 2))
        upgrade()
        tick(STEP * (Depot.STEPS + 6))
        assertStands(Depot.level2)
    }

    @Test
    fun `a stop right after giving up does not go on with the repair`() {
        begin()
        planks.take(3).forEach { it.type = Material.AIR }
        put(mapOf(Material.OAK_PLANKS to 3))
        repair()
        assertNull(builds.cancel(colony))
        waitUntil { drain().any { it.endsWith("It stays at level 1.") } }
        restart { assertEquals(BuildingState.FINISHED, stored().single { it.type == "depot" }.state) }
        tick(STEP * 5)
        assertNull(builds.current(colony))
        assertTrue(planks.take(3).all { it.type.isAir } && hutChest().contains(Material.OAK_PLANKS, 3))
    }

    /** Gives up the repair of the Depot. That cannot be stored, and the server has not heard of it yet. */
    private fun giveUpInVain() {
        begin()
        planks.take(3).forEach { it.type = Material.AIR }
        repair()
        val failed = CountDownLatch(1)
        val log = object : Handler() {
            override fun publish(record: LogRecord) = if ("could not be stored" in record.message) failed.countDown() else Unit
            override fun flush() = Unit
            override fun close() = Unit
        }
        plugin.logger.addHandler(log)
        whileLocked {
            assertNull(builds.cancel(colony))
            assertTrue(failed.await(30, TimeUnit.SECONDS))
        }
        plugin.logger.removeHandler(log)
    }

    @Test
    fun `when giving up cannot be stored, what is ordered before the answer comes is not undone later`() {
        giveUpInVain()
        upgrade()
        tick(untilWritten)
        assertEquals(2 to BuildingState.UNDER_CONSTRUCTION, depot.run { level to state })
        restart { assertEquals(2 to BuildingState.UNDER_CONSTRUCTION, stored().single { it.type == "depot" }.run { level to state }) }
    }

    @Test
    fun `when giving up cannot be stored the owner reads it, and it is stored later`() {
        giveUpInVain()
        waitUntil { drain().any { "Repairing the Depot stopped" in it && "the work goes on; then cancel it again" in it } }
        tick(untilWritten)
        restart { assertEquals(1 to BuildingState.FINISHED, stored().single { it.type == "depot" }.run { level to state }) }
    }

    @Test
    fun `right after it was built nothing is ordered, because a crash could bring back what stood there before`() {
        found()
        finishHut()
        buildDepot()
        planks[0].type = Material.AIR
        assertTrue("has not saved that yet" in builds.repairRefusal(world, depot)!!)
        tick(untilWritten)
        assertNull(builds.repairRefusal(world, depot))
        // What a repair has put there may be mended again at once.
        put(mapOf(Material.OAK_PLANKS to 2))
        repair()
        tick(STEP * 3)
        planks[0].type = Material.AIR
        assertNull(builds.repairRefusal(world, depot))
    }

    @Test
    fun `nobody can take the block that a building began with, so none comes back for nothing`() {
        begin()
        planks[0].type = Material.AIR
        val core = world.blockAt(builds.coreOf(depot)!!)
        fun isRefused() = BlockBreakEvent(core, player).also(server.pluginManager::callEvent).isCancelled
        assertTrue(isRefused())
        repair()
        assertTrue(isRefused())
        assertNull(builds.cancel(colony))
        assertTrue(isRefused())
    }

    // ---- What is refused, and the page

    @Test
    fun `nothing is ordered for one that is whole, is mended already, is free or is not loaded`() {
        begin()
        assertEquals("Nothing is missing at the Depot.", builds.repairRefusal(world, depot))
        planks[0].type = Material.AIR
        assertNull(builds.repairRefusal(world, depot))
        repair()
        val depot = this.depot
        assertEquals("The Depot is already being repaired.", builds.repairRefusal(world, depot))
        val old = depot.copy(id = UUID.randomUUID(), type = "hut", state = BuildingState.FINISHED)
        val far = depot.copy(id = UUID.randomUUID(), state = BuildingState.FINISHED, corner = depot.corner.copy(x = 5000))
        var stored = 0
        for (one in listOf(old, far)) colonies.add(one) { stored++ }
        waitUntil { stored == 2 }
        assertTrue("cannot be repaired" in builds.repairRefusal(world, old)!!)
        assertTrue("is not loaded" in builds.repairRefusal(world, far)!!)
        assertFalse(world.isChunkLoaded(5000 shr 4, depot.corner.z shr 4))
    }

    private fun name(item: ItemStack) = PlainTextComponentSerializer.plainText().serialize(item.itemMeta.itemName())
    private fun items() = player.openInventory.topInventory.contents.toList()
    private fun slotOf(title: String) = items().indexOfFirst { it != null && name(it).startsWith(title) }
    private fun words(title: String) = plain(items()[slotOf(title)]!!).joinToString(" ")

    private fun click(title: String) {
        player.simulateInventoryClick(player.openInventory, ClickType.LEFT, slotOf(title))
        tick(1)
    }

    private fun open() {
        player.closeInventory()
        player.inventory.setItemInMainHand(null)
        use(spot)
        assertTrue(player.openInventory.topInventory.holder is ColonyMenu)
    }

    @Test
    fun `the page says what is missing and what it costs, and the second click orders it`() {
        orderHall()
        finishHut()
        supplyHall()
        tick(STEP * (HALL_STEPS + 1))
        drain()
        buildDepot()
        tick(untilWritten)
        drain()
        open()
        assertEquals(-1, slotOf("Repairs"))
        planks.take(3).forEach { it.type = Material.AIR }
        planks[0].type = Material.BOOKSHELF
        at(1, 0, 0).type = Material.AIR
        put(mapOf(Material.OAK_PLANKS to 1))
        open()
        click("Repairs")
        assertTrue(player.openInventory.topInventory.holder is ClickMenu)
        val words = words("Depot, level 1")
        for (part in listOf("3 blocks are missing.", "1 barrel, in store: 0", "2 oak planks, in store: 1", "1 spot has a different block and stays as it is.", "Blocks that you have taken out yourself")) {
            assertTrue(part in words, words)
        }
        assertTrue(words.endsWith("Click to order the repair."), words)
        assertEquals(1, items().count { it != null })
        click("Depot")
        assertTrue(words("Depot").endsWith("Click again to confirm the order."))
        click("Depot")
        tick(20)
        assertEquals(BuildingState.FINISHED, depot.state)
        click("Depot")
        answerWith("The Depot will be repaired: 3 steps")
        assertEquals(BuildingState.UNDER_REPAIR, depot.state)
        open()
        click("Repairs")
        assertTrue("It is under repair" in words("Depot, level 1"), words("Depot"))
        put(mapOf(Material.OAK_PLANKS to 1, Material.BARREL to 1))
        tick(STEP * 5)
        open()
        assertEquals(-1, slotOf("Repairs"))
        assertEquals(BuildingState.FINISHED, depot.state)
    }

    @Test
    fun `an old Mine without its barrels counts as damaged`() {
        found()
        val design = Features.designs.getValue("mine").first { it.level == 2 && it.style == "standard" }
        val mine = Building(UUID.randomUUID(), colony.id, "mine", 2, depot(100, -20), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
        stand(mine)
        val barrels = design.steps.filter { it.item == "barrel" }
        barrels.forEach { world.blockAt(mine.site.at(it.cell)).type = Material.AIR }
        // The hole of the shaft, whatever is in it.
        assertEquals(barrels, world.damageOf(mine.site, design.steps).lost)
    }
}
