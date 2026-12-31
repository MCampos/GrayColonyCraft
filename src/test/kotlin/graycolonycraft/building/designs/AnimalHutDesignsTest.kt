package graycolonycraft.building.designs

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.building.Side
import graycolonycraft.building.Site
import graycolonycraft.building.Surveyor
import graycolonycraft.building.harmsAnimals
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.placing.SeeingWorld
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import java.time.Instant
import java.util.UUID
import kotlin.math.abs

private val huts = listOf(COWHANDS_HUT_LEVELS, SHEPHERDS_HUT_LEVELS, CHICKEN_HUT_LEVELS, PIG_HUT_LEVELS).flatten()

/** The huts of the four herders: all [DesignRules], and what keeps their animals in and unhurt. */
class AnimalHutDesignsTest : DesignRules(huts.groupBy { it.name to it.style }.values.toList()) {
    @Test
    fun `these four are there with five levels in three styles, and each starts with a barrel`() {
        assertEquals(listOf("cowhands_hut", "shepherds_hut", "chicken_hut", "pig_hut"), huts.map { it.name }.distinct())
        assertEquals(listOf("Cowhand's Hut", "Shepherd's Hut", "Chicken Hut", "Pig Hut"), huts.map { it.title }.distinct())
        assertEquals(setOf("barrel"), huts.map { it.core!!.item }.toSet())
        assertEquals(12, buildings.size)
        assertTrue(buildings.all { it.size == 5 })
    }

    @Test
    fun `they have 1, 2, 2, 3 and 3 containers, and no oven, bed or water`() {
        for (one in huts) {
            assertEquals(listOf(1, 2, 2, 3, 3)[one.level - 1], one.count("chest") + one.count("barrel"), one.label)
            for (block in listOf("furnace", "smoker", "blast_furnace", "white_bed", "water")) assertEquals(0, one.count(block), "${one.label}: $block")
        }
    }

    private fun Blueprint.gate() = parts.filterValues { it.block.endsWith("_fence_gate") }.keys.single()

    /** 7 x 7, behind the gate that is in the middle of the front. */
    private fun Blueprint.pen() = gate().let { gate -> (1..7).flatMap { z -> (-3..3).map { Cell(gate.x + it, 0, z) } } }

    /** What is around it, in turn, so that each one is beside the next. */
    private fun Blueprint.around() = gate().let { gate ->
        (-4..3).map { Cell(gate.x + it, 0, 0) } + (0..7).map { Cell(gate.x + 4, 0, it) } + (4 downTo -3).map { Cell(gate.x + it, 0, 8) } +
            (8 downTo 1).map { Cell(gate.x - 4, 0, it) }
    }

    private fun Cell.up(by: Int) = this + Cell(0, by, 0)

    /** So nothing hurts them, nothing is there to climb on, and no block comes to where one stands in an upgrade. Two torches hang over their heads. */
    @Test
    fun `the pen is empty at every level, under the open sky, and light everywhere`() {
        for (one in huts) {
            val pen = one.pen()
            assertEquals(49, pen.size)
            val torches = pen.filter { one.at(it.up(2)) == "wall_torch" }
            for (cell in pen) {
                for (y in 0 until one.height) if (y != 2 || cell !in torches) assertEquals(null, one.at(cell.up(y)), "${one.label} at ${cell.up(y)}")
                // From 14 on one less for each block of the way, and nothing is in the way.
                assertTrue(torches.any { 14 - 2 - abs(it.x - cell.x) - abs(it.z - cell.z) > 0 }, "${one.label}: it is dark at $cell")
            }
        }
    }

    private fun isWhole(block: String?) =
        block != null && (block in setOf("cobblestone", "stone_bricks", "glass_pane") || block.endsWith("_planks") || block.endsWith("_log"))

    /**
     * An animal jumps 1.25 high, so from a whole block that somebody puts down beside the fence up to 2.25. A fence is half a block higher than it
     * looks: two of them end at 2.5. Over the gate there is a beam, but a player needs room to walk through: from a block right behind the gate a
     * young one can get out between them.
     */
    @Test
    fun `no animal gets out, not even from a block beside the fence, and no chick between two posts`() {
        for (one in huts) {
            val around = one.around()
            assertEquals(32, around.toSet().size)
            for ((i, cell) in around.withIndex()) {
                val column = (0..2).map { one.at(cell.up(it)) }
                val label = "${one.label} at $cell: $column"
                when {
                    cell == one.gate() -> assertTrue(column[1] == null && isWhole(column[2]) && one.parts.getValue(cell).states["open"] == "false", label)
                    column[0].orEmpty().endsWith("_fence") -> assertTrue(column[1].orEmpty().endsWith("_fence"), label)
                    else -> assertTrue(column.all(::isWhole), label)
                }
                val next = around[(i + 1) % around.size]
                val side = Side.entries.single { cell.beside(it) == next }
                for (y in 0..1) for ((from, to) in listOf(cell to side, next to side.back())) {
                    val part = one.parts[from.up(y)] ?: continue
                    if (part.block.endsWith("_fence") && one.at(from.beside(to).up(y)) != null) assertTrue(to in part.sides, "${one.label}: a gap beside ${from.up(y)}")
                }
            }
        }
    }

    /**
     * Land is seldom flat. What is left in the pen would be a step up, and behind the gate a way out for a young one. What a player can build over,
     * as grass and one layer of snow, stays in the empty cells of every building: nothing to climb on. Fire stays there too, so here it is refused.
     */
    @Test
    fun `a whole block that stands in the pen before is taken away when the hut is built`() {
        val server = MockBukkit.mock()
        try {
            val world = SeeingWorld(server, 30).also(server::addWorld)
            for (x in -5..5) for (z in -5..5) world.loadChunk(x, z)
            val key = world.key.toString()
            val claim = Colony(UUID.randomUUID(), UUID.randomUUID(), "Alpha", BlockPosition(key, 0, 31, 0), 1, Instant.EPOCH).claim
            val site = Site(BlockPosition(key, 0, 31, 0), Look.SOUTH)
            for (one in huts.filter { it.level == 1 }) for (type in listOf(Material.DIRT, Material.STONE, Material.OAK_PLANKS, Material.HAY_BLOCK)) {
                val cells = one.pen() + one.pen().map { it.up(1) }
                val blocks = cells.map { site.at(it) }
                fun set(what: Material) = blocks.forEach { world.getBlockAt(it.x, it.y, it.z).type = what }
                set(type)
                val surveyor = Surveyor(world, site, one, emptyList(), claim)
                assertEquals(null, surveyor.refusal(), one.label)
                assertEquals(emptySet<BlockPosition>(), blocks.toSet() - surveyor.work.clear.keys, "${one.label}: $type stays in the pen")
                set(Material.AIR)
            }
            // What hurts them goes too, or the hut is refused: in the pen, as its ground, and over their heads.
            val harm = Material.entries.filter { !it.isLegacy && it.isBlock && world.getBlockAt(9, 60, 9).run { type = it; harmsAnimals() } } - Material.LAVA
            assertTrue(harm.containsAll(listOf(Material.FIRE, Material.SOUL_FIRE, Material.MAGMA_BLOCK, Material.CAMPFIRE, Material.CACTUS)), "$harm")
            for (one in huts.filter { it.level == 1 && it.style == Blueprint.STYLE }) for (type in harm) for (up in -1..1) {
                val place = site.at(one.pen()[24].up(up))
                val block = world.getBlockAt(place.x, place.y, place.z)
                val before = block.type
                block.type = type
                val surveyor = Surveyor(world, site, one, emptyList(), claim)
                val refusal = surveyor.refusal()
                assertTrue(refusal != null || place in surveyor.work.clear, "${one.label}: $type stays, $up from the floor")
                block.type = before
                assertEquals(null, Surveyor(world, site, one, emptyList(), claim).refusal())
            }
        } finally {
            MockBukkit.unmock()
        }
    }

    /** An upgrade happens with the animals in the pen: a wall that turns from planks into stone is open for a moment. */
    @Test
    fun `what is around the pen is the same at every level`() {
        for (levels in buildings) for (one in levels.drop(1)) for (cell in levels.first().around()) for (y in 0..2) {
            val before = levels.first().parts[cell.up(y)] ?: continue
            // A fence joins by itself what comes beside it.
            assertEquals(before.copy(sides = emptySet()), one.parts[cell.up(y)]?.copy(sides = emptySet()), "${one.label} at ${cell.up(y)}")
        }
    }

    @Test
    fun `a person walks into the pen, and only through the gate`() {
        for (one in huts) {
            assertTrue(one.reached().containsAll(one.pen()), one.label)
            val shut = one.reached(shut = one.gate())
            assertTrue(one.pen().none { it in shut }, one.label)
        }
    }

    /** Only the first days: no lamps of iron nuggets, no wool, no hay before the first harvest. */
    @Test
    fun `level 1 needs nothing that a young colony cannot make by hand`() {
        val allowed = Regex("cobblestone.*|.*_(planks|log|stairs|slab|fence|fence_gate|door)|glass|glass_pane|torch|barrel")
        for (one in huts.filter { it.level == 1 }) assertEquals(emptyList<String>(), one.steps.map { it.item }.distinct().filterNot(allowed::matches), one.label)
    }
}
