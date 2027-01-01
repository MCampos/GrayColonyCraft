package graycolonycraft.upgrade

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingItem
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.building.Part
import graycolonycraft.building.Site
import graycolonycraft.building.Stores
import graycolonycraft.building.Styles
import graycolonycraft.command.STEP
import graycolonycraft.feature.Features
import graycolonycraft.hutsign.isHutSign
import graycolonycraft.placing.BUTTON_CONFIRM
import graycolonycraft.placing.BUTTON_STYLES
import graycolonycraft.placing.HallTest
import graycolonycraft.storage.SqliteColonyStorage
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.Chest
import org.bukkit.block.Container
import org.bukkit.block.data.Bisected
import org.bukkit.block.data.type.Bed
import org.bukkit.block.data.type.Door
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.Instant
import java.util.UUID

/** Every building that is registered goes from its first level to its last with its real designs. */
class AllLevelsTest : HallTest() {
    /** The chest that pays. A Builder's Hut pays from its own. */
    private var paying: Block? = null
    private fun payer(): Inventory = ((paying ?: hutSpot).state as Chest).blockInventory

    /** A building that has only blocks which cannot be told from an item is counted by the item. Water is left out: it has none. */
    private fun itemOf(block: Block): Material? {
        val data = block.blockData
        return when {
            // The sign beside the door comes by itself and costs nothing.
            block.type.isAir || block.type == Material.WATER || block.isHutSign() -> null
            (data as? Door)?.half == Bisected.Half.TOP || (data as? Bed)?.part == Bed.Part.HEAD -> null
            block.type == Material.WALL_TORCH -> Material.TORCH
            Tag.WALL_SIGNS.isTagged(block.type) -> Material.valueOf(block.type.name.replace("_WALL_", "_"))
            else -> block.type
        }
    }

    private fun everything(box: List<Block>): Map<Material, Int> {
        // What is given back goes into a finished warehouse, also when that is what goes up.
        val containers: List<Inventory> = box.filter { it.location != (paying ?: hutSpot).location && it.getState(false) is Container }.map { inside(it) }
        // Not "+": an inventory is a collection itself.
        val items: List<ItemStack> = containers.plusElement(payer()).flatMap { it.contents.filterNotNull() } + lying().map { it.itemStack }
        return (items.map { it.type to it.amount } + box.mapNotNull(::itemOf).map { it to 1 })
            .filter { it.first != Material.BUCKET && it.first != Material.WATER_BUCKET }
            .groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }
    }

    private fun assertStands(building: Building, design: Blueprint) = design.cells.forEach {
        val there = world.getBlockAt(building.site.at(it).x, building.site.at(it).y, building.site.at(it).z)
        val block = if (there.isHutSign()) "air" else there.type.key.key
        val part = design.parts[it]
        assertTrue(if (part == null) block == "air" else block == part.block || block in part.alsoFine, "$block at $it of level ${design.level}")
    }

    private fun fillFor(building: Building) {
        lying().forEach { it.remove() }
        payer().clear()
        builds.needs(world, building)!!.forEach { assertTrue(payer().addItem(ItemStack.of(it.picture().type, it.needed)).isEmpty(), "too much for the chest") }
    }

    private fun workOn(type: String, design: Blueprint): Building {
        fun now() = colonies.buildingsOf(colonies.all().single()).single { it.type == type && it.style == design.style }
        fillFor(now())
        val box = levelsOf(type, design.style).last().cells.map { now().site.at(it) }.map { world.getBlockAt(it.x, it.y, it.z) }
        val all = everything(box)
        // Each step takes one block, and those that take something down are fewer than all of them.
        repeat(design.steps.size * 2) {
            if (now().state == BuildingState.FINISHED) return@repeat
            tick(STEP)
            // To count a large one takes long.
            if (box.size < 2500 || it % 50 == 0) assertEquals(all, everything(box))
        }
        assertEquals(all, everything(box))
        val why = "${design.name}, level ${design.level}: ${builds.state(now())}. ${firstMissing(now(), design)}. ${log.mapNotNull { it.thrown }.distinctBy { "$it" }}"
        assertEquals(design.level to BuildingState.FINISHED, now().run { level to state }, why)
        assertStands(now(), design)
        return now()
    }

    /** The first step that does not stand, what is there instead, and whether its item is in the chest that pays. */
    private fun firstMissing(building: Building, design: Blueprint): String {
        fun at(cell: Cell) = building.site.at(cell).let { world.getBlockAt(it.x, it.y, it.z) }
        val step = design.steps.find { step -> step.parts.any { (cell, part) -> at(cell).type.key.key.let { it != part.block && it !in part.alsoFine } } }
            ?: return "Every step stands"
        val there = step.parts.keys.joinToString { "${at(it).blockData.asString} at $it" }
        return "Missing: ${step.parts.values.map { it.block }}, there: $there, held by ${at(step.against).blockData.asString} at ${step.against}, " +
            "in the chest: ${payer().contents.filterNotNull().filter { it.type.key.key == step.item }.sumOf { it.amount }} ${step.item}"
    }

    @ParameterizedTest
    @MethodSource("types")
    fun `from the first level to the last nothing is lost or doubled, and what is in its containers stays`(type: String, style: String) {
        found()
        finishHut()
        val levels = levelsOf(type, style)
        // The standard Builder's Hut is the one that pays.
        if (levels.first() !== Blueprints.BUILDERS_HUT) put(levels.first())
        var building = workOn(type, levels.first())
        for (higher in levels.drop(1)) {
            // Not into the chest that pays.
            val containers = building.blueprint!!.parts.filterValues { it.block in setOf("chest", "barrel", "furnace", "smoker", "blast_furnace") }.keys
                .map { building.site.at(it) }.map { world.getBlockAt(it.x, it.y, it.z) }.filter { it.location != (paying ?: hutSpot).location }
            containers.forEachIndexed { i, block -> inside(block).setItem(1, ItemStack.of(Material.DIAMOND, 1 + i)) }
            building = goUp(building, higher)
            containers.forEachIndexed { i, block -> assertEquals(ItemStack.of(Material.DIAMOND, 1 + i), inside(block).getItem(1)) }
        }
        assertTrue(levels.size > 1)
    }

    private fun levelsOf(type: String, style: String) = Features.designs.getValue(type).filter { it.style == style }

    /** Orders it in its style, by the menu when that has it. The others are in the database, half ordered, as an older version has left them. */
    private fun put(design: Blueprint) {
        // Under all of it, also when it is larger than the ground of the other tests.
        for (x in 80..115) for (z in -19..2) world.getBlockAt(x, 69, z).type = Material.STONE
        val index = Styles.of(design.name).indexOfFirst { Blueprints.newest(design.name, it.id) === design }
        if (index >= 0 && design.name != Blueprints.BUILDERS_HUT.name) {
            player.inventory.setItemInMainHand(BuildingItem.of(design))
            use(spot.getRelative(BlockFace.DOWN))
            press(BUTTON_STYLES + index)
            press(BUTTON_CONFIRM)
            answer().let { assertTrue("is being built" in it, it) }
            return
        }
        val corner = Site.around(position(spot), Look.SOUTH, design).corner
        val stored = Building(
            UUID.randomUUID(), colonies.all().single().id, design.name, 1, corner, Look.SOUTH, BuildingState.UNDER_CONSTRUCTION, Instant.EPOCH, design.style,
        )
        restart { SqliteColonyStorage(file).use { it.add(stored) } }
        if (design.name == Blueprints.BUILDERS_HUT.name) paying = spot
        // The hut that pays is stored as finished only a while later, and is looked at again.
        tick(STEP)
    }

    private fun goUp(building: Building, higher: Blueprint): Building {
        assertEquals(null, builds.upgradeRefusal(world, building))
        var started = false
        builds.upgrade(world, building, { error(it) }) { started = true }
        while (!started) next()
        return workOn(building.type, higher)
    }

    /** In the first versions it had two beds more with each level. */
    @ParameterizedTest
    @ValueSource(ints = [1, 2, 3, 4])
    fun `a Residence with the beds of before goes up to the last level, and each of them stays whole`(from: Int) {
        found()
        finishHut()
        val levels = levelsOf("residence", Blueprint.STYLE)
        confirm(levels.first())
        answer()
        var building = workOn("residence", levels.first())
        for (higher in levels.subList(1, from)) building = goUp(building, higher)

        fun at(cell: Cell) = building.site.at(cell).let { world.getBlockAt(it.x, it.y, it.z) }
        val feet = listOf(1 to 1, 5 to 1, 2 to 1, 4 to 1, 1 to 4, 5 to 4).take(2 * from).map { (x, y) -> Cell(x, y, 4) }
        val beds = feet.flatMap { foot -> (0..1).map { foot + Cell(0, 0, it) to levels.first().parts.getValue(Cell(1, 1, 4 + it)) } }
        for ((cell, part) in beds) at(cell).setBlockData(server.createBlockData(building.site.blockString(part)), false)
        fun assertWhole() {
            for ((cell, part) in beds) assertEquals(part.states["part"], (at(cell).blockData as? Bed)?.part?.name?.lowercase(), "$cell at level ${building.level}")
        }
        assertStands(building, levels[from - 1])
        for (higher in levels.drop(from)) {
            building = goUp(building, higher)
            assertWhole()
        }
    }

    /** In the first versions it had one barrel at every level. The others are missing in one that stands, and nobody asks for them. */
    @ParameterizedTest
    @ValueSource(ints = [2, 3, 4])
    fun `a Mine without the barrels that came later is finished all the same, and gets them with its next level`(from: Int) {
        found()
        finishHut()
        val levels = levelsOf("mine", Blueprint.STYLE)
        confirm(levels.first())
        answer()
        var building = workOn("mine", levels.first())
        val own = building.blueprint!!.parts.filterValues { it.block == "barrel" }.keys.single()
        for (higher in levels.subList(1, from)) building = goUp(building, higher)

        fun at(cell: Cell) = building.site.at(cell).let { world.getBlockAt(it.x, it.y, it.z) }
        val later = levels[from - 1].parts.filterValues { it.block == "barrel" }.keys - own
        assertEquals(from - 1, later.size)
        for (cell in later) at(cell).type = Material.AIR
        repeat(100) { tick(1) }
        assertEquals(BuildingState.FINISHED, colonies.buildingsOf(colonies.all().single()).single { it.id == building.id }.state)
        assertEquals(building.site.at(own), Stores(colonies).chestOf(building))
        assertTrue(later.all { at(it).type == Material.AIR })
        // This compares every block with the design in the end.
        for (higher in levels.drop(from)) building = goUp(building, higher)
        if (from < levels.size) assertEquals(levels.size, levels.last().parts.count { (cell, part) -> part.block == "barrel" && at(cell).type == Material.BARREL })
    }

    private var waited = 0

    private fun next() {
        check(++waited < 10000) { "no answer" }
        tick(1)
        Thread.sleep(2)
    }

    private fun inside(block: Block): Inventory =
        if (block.type == Material.CHEST) (block.getState(false) as Chest).blockInventory else (block.getState(false) as Container).inventory

    companion object {
        @JvmStatic
        fun types(): List<Arguments> =
            Features.designs.values.flatten().groupBy { it.name to it.style }.filterValues { it.size > 1 }.keys.map { (type, style) -> Arguments.of(type, style) }
    }
}
