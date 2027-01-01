package graycolonycraft.placing

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingItem
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.building.Site
import graycolonycraft.building.Stores
import graycolonycraft.building.Styles
import graycolonycraft.building.designs.LARGE_WAREHOUSE_LEVELS
import graycolonycraft.building.designs.WAREHOUSE_LEVELS
import graycolonycraft.building.designs.styledLevelsOf
import graycolonycraft.command.STEP
import graycolonycraft.feature.Features
import graycolonycraft.storage.SqliteColonyStorage
import graycolonycraft.warehouse.WarehouseFeature
import graycolonycraft.warehouse.WarehouseWith
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.Chest
import org.bukkit.block.Container
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Instant
import java.util.UUID

private const val WAREHOUSE = "warehouse"

/** The Warehouse of 9 by 7 blocks that stood before, and the large one that is ordered now, through the whole plugin. */
class WarehouseSizesTest : HallTest() {
    private val colony get() = colonies.all().single()
    private val house get() = colonies.buildingsOf(colony).last { it.type == WAREHOUSE }

    @AfterEach
    fun back() = Features.use(Features.standard)

    private fun begin() {
        (world as SeeingWorld).watchers = emptyList()
        // The large one reaches further back than what the other tests need.
        for (x in 80..130) for (z in -36..2) world.getBlockAt(x, 69, z).type = Material.STONE
        found()
        finishHut()
    }

    private fun large(look: String, level: Int = 1) = LARGE_WAREHOUSE_LEVELS.single { it.style == Styles.largeOf(look) && it.level == level }

    private fun blockAt(building: Building, cell: Cell): Block = building.site.at(cell).let { world.getBlockAt(it.x, it.y, it.z) }

    private fun inside(block: Block): Inventory = (block.getState(false) as Container).let { if (it is Chest) it.blockInventory else it.inventory }

    /** All that [design] has of chests and barrels and that stands there. */
    private fun containers(building: Building, design: Blueprint): List<Inventory> =
        design.parts.filterValues { it.block == "chest" || it.block == "barrel" }.keys.map { blockAt(building, it) }.filter { it.getState(false) is Container }.map(::inside)

    private fun sumOf(inventories: List<Inventory>, type: Material) = inventories.sumOf { one -> one.contents.filterNotNull().filter { it.type == type }.sumOf { it.amount } }

    private fun standing(building: Building, design: Blueprint) = design.parts.count { (cell, part) -> blockAt(building, cell).type.key.key == part.block }

    private fun supplyFor(building: Building) {
        hutChest().clear()
        builds.needs(world, building)!!.forEach { assertTrue(hutChest().addItem(ItemStack.of(it.picture().type, it.needed)).isEmpty()) }
    }

    private fun finish(building: Building) {
        supplyFor(building)
        repeat(building.blueprint!!.steps.size * 2) { if (house.state != BuildingState.FINISHED) tick(STEP) }
        assertEquals(BuildingState.FINISHED, house.state, builds.state(house))
    }

    private fun up() {
        assertEquals(null, builds.upgradeRefusal(world, house))
        var isStarted = false
        builds.upgrade(world, house, { error(it) }) { isStarted = true }
        repeat(5000) {
            if (!isStarted) {
                tick(1)
                Thread.sleep(2)
            }
        }
        assertTrue(isStarted)
    }

    /** Takes the block at [cell] away and has the house repaired. */
    private fun mend(cell: Cell) {
        // Until the server has surely saved what the builder did last.
        repeat(20) { if (builds.repairRefusal(world, house) != null) tick(1200) }
        blockAt(house, cell).type = Material.AIR
        var isStarted = false
        builds.repair(world, house, { error(it) }) { isStarted = true }
        repeat(5000) {
            if (!isStarted) {
                tick(1)
                Thread.sleep(2)
            }
        }
        assertTrue(isStarted)
        finish(house)
    }

    /** As it is in a database of before: it knows only the styles without a size. */
    private fun old(level: Int, state: BuildingState, style: String = Blueprint.STYLE): Building {
        val design = Features.designs.getValue(WAREHOUSE).single { it.level == 1 && it.style == style }
        return Building(UUID.randomUUID(), colony.id, WAREHOUSE, level, Site.around(position(spot), Look.SOUTH, design).corner, Look.SOUTH, state, Instant.ofEpochMilli(5), style)
    }

    private fun setDown(building: Building, design: Blueprint) = design.steps.forEach { step ->
        step.parts.forEach { (cell, part) -> blockAt(building, cell).setBlockData(server.createBlockData(building.site.blockString(part)), false) }
    }

    @Test
    fun `who orders a Warehouse gets the large one in the style that is picked, and never reads the id of it`() {
        begin()
        var isStored = false
        colonies.restyle(colony, "nordic") { isStored = true }
        while (!isStored) tick(1).also { Thread.sleep(2) }
        player.inventory.setItemInMainHand(BuildingItem.of(Blueprints.all.getValue(WAREHOUSE)))
        use(spot.getRelative(BlockFace.DOWN))
        fun words() = player.openInventory.topInventory.contents.filterNotNull().flatMap { plain(it) + it.itemMeta.itemName().toString() }
        fun isShown(design: Blueprint) {
            assertEquals(design.parts.size, countShown())
            val at = shown().map { it.location }
            // All 16 by 16 blocks.
            assertEquals(listOf(15, 15), listOf(at.maxOf { it.blockX } - at.minOf { it.blockX }, at.maxOf { it.blockZ } - at.minOf { it.blockZ }))
            val menu = player.openInventory.topInventory
            val needed = (Outline.NEEDS until menu.size).mapNotNull(menu::getItem).associate { it.type to plain(it).single().substringAfter("Needed: ").toInt() }
            assertEquals(design.steps.filter { it !== design.core }.groupingBy { Material.matchMaterial(it.item)!! }.eachCount(), needed)
            assertTrue(words().none { "large" in it.lowercase() }, "${words()}")
            assertEquals(1, words().count { it == "Picked" })
        }
        isShown(large("nordic"))
        press(BUTTON_STYLES + 1)
        isShown(large("medieval"))
        press(BUTTON_STYLES + 2)
        press(BUTTON_CONFIRM)
        answer().let { assertTrue(it.startsWith("The Warehouse is being built"), it) }
        assertEquals("large_nordic" to large("nordic"), house.style to house.blueprint)
        drain()
        assertFalse("large_" in reply("colony info"))
        assertFalse(log.any { "large_" in it.message })
        // The next building has the style of the colony as before, and that of a type without a large design.
        assertEquals("nordic", colonies.styleOf(colony))
        assertEquals("nordic", Blueprints.toOrder("residence", colonies.styleOf(colony))!!.style)
        assertEquals("nordic", Blueprints.toOrder("residence", "nordic")!!.style)
        restart()
        assertEquals(large("nordic"), house.blueprint)
    }

    @Test
    fun `a small one with its next level ordered before goes on as it is, keeps all that lies in it, and gets its later levels too`() {
        begin()
        val ordered = old(2, BuildingState.UNDER_CONSTRUCTION)
        setDown(ordered, WAREHOUSE_LEVELS[0])
        containers(ordered, WAREHOUSE_LEVELS[0]).forEach { chest -> repeat(27) { chest.setItem(it, ItemStack.of(Material.DIAMOND, 64)) } }
        restart { SqliteColonyStorage(file).use { it.add(ordered) } }
        assertEquals(WAREHOUSE_LEVELS[1], house.blueprint)
        finish(house)
        assertEquals(Triple(2, "standard", WAREHOUSE_LEVELS[1].parts.size), Triple(house.level, house.style, standing(house, WAREHOUSE_LEVELS[1])))
        assertEquals(5 * 27 * 64, sumOf(containers(house, WAREHOUSE_LEVELS[1]), Material.DIAMOND))
        restart()
        // It may be that the world was not saved, so the builder looks at all of it once more.
        repeat(1000) { if (house.state != BuildingState.FINISHED) tick(STEP) }
        up()
        finish(house)
        assertEquals(WAREHOUSE_LEVELS[2] to WAREHOUSE_LEVELS[2].parts.size, house.blueprint to standing(house, WAREHOUSE_LEVELS[2]))
        // What is missing of it is mended by its own design.
        mend(WAREHOUSE_LEVELS[2].steps.first { it.item == "oak_planks" }.cell)
        assertEquals(WAREHOUSE_LEVELS[2].parts.size, standing(house, WAREHOUSE_LEVELS[2]))
    }

    @ParameterizedTest
    @ValueSource(strings = ["standard", "medieval", "nordic"])
    fun `a small one that was only just ordered is finished as a small one`(style: String) {
        begin()
        val ordered = old(1, BuildingState.UNDER_CONSTRUCTION, style)
        restart { SqliteColonyStorage(file).use { it.add(ordered) } }
        tick(STEP)
        finish(house)
        val design = Features.designs.getValue(WAREHOUSE).first { it.style == style }
        assertEquals(listOf(9, 7), listOf(design.width, design.depth))
        assertEquals(design to design.parts.size, house.blueprint to standing(house, design))
    }

    /** The builder is stopped with one half standing, again and again, and the chests of the level below are full. */
    @Test
    fun `a stop between the two halves of a chest loses nothing, and a level over full chests neither`() {
        begin()
        player.inventory.setItemInMainHand(BuildingItem.of(Blueprints.all.getValue(WAREHOUSE)))
        use(spot.getRelative(BlockFace.DOWN))
        press(BUTTON_CONFIRM)
        answer().let { assertTrue(it.startsWith("The Warehouse is being built"), it) }
        var stops = 0
        for (level in 1..2) {
            val design = large(Blueprint.STYLE, level)
            fun chests() = design.parts.filterValues { it.block == "chest" }.keys.filter { blockAt(house, it).type == Material.CHEST }
            if (level == 2) {
                containers(house, large(Blueprint.STYLE)).forEach { chest -> repeat(27) { chest.setItem(it, ItemStack.of(Material.DIAMOND, 64)) } }
                up()
            }
            supplyFor(house)
            val all = sumOf(listOf(hutChest()), Material.CHEST) + chests().size
            var before = chests().size
            repeat(design.steps.size * 2) {
                if (house.state == BuildingState.FINISHED) return@repeat
                tick(STEP)
                val now = chests().size
                if (now != before && now % 2 == 1 && stops < 6 * level) {
                    stops++
                    restart()
                    assertEquals(now, chests().size)
                }
                before = now
                assertEquals(all, sumOf(listOf(hutChest()), Material.CHEST) + chests().size)
            }
            assertEquals(BuildingState.FINISHED to 48 * level, house.state to chests().size)
            for (cell in chests()) {
                val is_ = blockAt(house, cell).blockData as org.bukkit.block.data.type.Chest
                assertEquals(design.parts.getValue(cell).states["type"], is_.type.name.lowercase(), "$cell")
            }
        }
        assertEquals(12, stops)
        assertEquals(49 * 27 * 64, sumOf(containers(house, large(Blueprint.STYLE, 2)), Material.DIAMOND))
        // Each half is one container, and none is there twice.
        val own = Stores(colonies).containersOf(world, house)
        assertEquals(97 to 97, own.size to own.map { it.chest }.toSet().size)
        assertEquals(49 * 27 * 64, own.sumOf { it.count("diamond") })
        // One half that is gone, and was empty, comes back as the same half.
        val design = large(Blueprint.STYLE, 2)
        val half = design.parts.keys.first { design.parts[it]?.block == "chest" && it !in large(Blueprint.STYLE).parts }
        val before = blockAt(house, half).blockData.asString
        mend(half)
        assertEquals(before, blockAt(house, half).blockData.asString)
        assertEquals(design.parts.size to 49 * 27 * 64, standing(house, design) to sumOf(containers(house, design), Material.DIAMOND))
    }

    /** As far as the designs go: a version without the large ones reads the same database. */
    @Test
    fun `a version that does not know the large one leaves it as it is`() {
        begin()
        val design = large("nordic", 2)
        val stored = old(2, BuildingState.FINISHED).copy(style = design.style)
        setDown(stored, design)
        containers(stored, design).forEach { it.setItem(0, ItemStack.of(Material.DIAMOND, 3)) }
        fun look() = design.cells.map { blockAt(stored, it).type }
        val before = look()
        restart {
            SqliteColonyStorage(file).use { it.add(stored) }
            Features.use(Features.standard - WarehouseFeature + WarehouseWith(WAREHOUSE_LEVELS + styledLevelsOf(WAREHOUSE)))
        }
        assertEquals(null, house.blueprint)
        tick(STEP * 100)
        drain()
        assertTrue("Warehouse, level 2" in reply("colony info"))
        assertEquals(before, look())
        assertTrue(log.none { it.thrown != null }, "${log.mapNotNull { it.thrown }}")
        assertTrue(Stores(colonies).containersOf(world, house).isEmpty())
        restart { Features.use(Features.standard) }
        assertEquals(stored to design, house to house.blueprint)
        assertEquals(97 * 3, Stores(colonies).containersOf(world, house).sumOf { it.count("diamond") })
    }
}
