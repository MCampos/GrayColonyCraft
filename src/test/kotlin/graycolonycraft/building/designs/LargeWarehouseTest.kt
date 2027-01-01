package graycolonycraft.building.designs

import graycolonycraft.building.BELOW
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.building.Side
import graycolonycraft.building.Site
import graycolonycraft.building.Step
import graycolonycraft.colony.BlockPosition
import org.bukkit.block.BlockFace
import org.bukkit.block.data.type.Chest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock

/** All [DesignRules], and what is special to the Warehouse of 16 by 16 blocks. */
class LargeWarehouseTest : DesignRules(LARGE_WAREHOUSE_LEVELS.groupBy { it.style }.values.toList()) {
    private lateinit var server: ServerMock

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
    }

    @AfterEach
    fun stop() = MockBukkit.unmock()

    @Test
    fun `it has 24 double chests more with each level, on a ground of 16 by 16 blocks`() {
        for (own in buildings) {
            assertEquals(listOf(24, 48, 72, 96, 120), own.map { it.count("chest") / 2 }, own.first().label)
            for (one in own) assertEquals(listOf(16, 16, 1), listOf(one.width, one.depth, one.count("barrel")), one.label)
        }
        assertEquals(WAREHOUSE_LEVELS.first().core!!.cell, levels.first().core!!.cell)
        assertTrue(levels.all { it.hasCoreOf(WAREHOUSE_LEVELS.first()) && it.title == WAREHOUSE_LEVELS.first().title })
    }

    /** So the outline shows how much room it takes, also where the yard is. */
    @Test
    fun `its blocks reach to each side of its ground, and the yard has a fence with one way in`() {
        for (one in levels) {
            val cells = one.parts.keys
            assertEquals(listOf(0, 15, 0, 15), listOf(cells.minOf { it.x }, cells.maxOf { it.x }, cells.minOf { it.z }, cells.maxOf { it.z }), one.label)
            val open = (0 until 16).filter { one.at(Cell(it, 0, 0)) == null }
            assertEquals(listOf(7, 8), open, one.label)
            for (x in listOf(0, 15)) for (z in 0..3) assertTrue(one.at(Cell(x, 0, z))!!.endsWith("_fence"), one.label)
        }
    }

    // ---- The chests. The game decides by these rules, see ChestBlock in its code.

    private fun BlockFace.turned() = Look.valueOf(name).turnedTo(Side.RIGHT).name.let(BlockFace::valueOf)

    /** Where the other half of a chest is, or null for a single one. */
    private fun other(chest: Chest): BlockFace? = when (chest.type) {
        Chest.Type.SINGLE -> null
        Chest.Type.LEFT -> chest.facing.turned()
        Chest.Type.RIGHT -> chest.facing.turned().oppositeFace
    }

    private fun BlockPosition.to(face: BlockFace) = copy(x = x + face.modX, z = z + face.modZ)

    /** Those of [design] in the world, with their states as the game reads them. */
    private fun chestsOf(design: Blueprint, look: Look): Map<BlockPosition, Chest> {
        val site = Site(BlockPosition("w", 0, 64, 0), look)
        return design.parts.filterValues { it.block == "chest" }.entries.associate { (cell, part) -> site.at(cell) to server.createBlockData(site.blockString(part)) as Chest }
    }

    /** What the game makes of [chests] when a block comes to [place] or goes: each neighbour looks at it. */
    private fun tell(chests: MutableMap<BlockPosition, Chest>, place: BlockPosition) {
        val new = chests[place]
        for (face in listOf(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST)) {
            val chest = chests[place.to(face)] ?: continue
            val towards = face.oppositeFace
            if (new != null) {
                if (chest.type == Chest.Type.SINGLE && new.type != Chest.Type.SINGLE && chest.facing == new.facing && other(new) == face) {
                    chest.type = if (new.type == Chest.Type.LEFT) Chest.Type.RIGHT else Chest.Type.LEFT
                }
            } else if (other(chest) == towards) {
                chest.type = Chest.Type.SINGLE
            }
        }
    }

    private fun assertLinked(chests: Map<BlockPosition, Chest>, label: String) {
        for ((place, chest) in chests) {
            val face = assertNotNull(other(chest), "$label: a single one at $place").let { other(chest)!! }
            val half = chests[place.to(face)]
            assertEquals(chest.facing, half?.facing, "$label at $place")
            assertEquals(face.oppositeFace, other(half!!), "$label at $place: its other half belongs to another one")
        }
    }

    @Test
    fun `each chest is half of a double one, whichever way the house looks, and opens to an aisle`() {
        for (one in levels) for (look in Look.entries) assertLinked(chestsOf(one, look), "${one.label} to $look")
        for (one in levels) {
            val reached = one.reached()
            for ((cell, part) in one.parts.filterValues { it.block == "chest" }) {
                val feet = if (one.at(cell + BELOW) == "chest") cell + BELOW else cell
                assertTrue(feet.beside(part.facing!!) in reached, "${one.label}: the chest at $cell looks at a wall")
            }
        }
    }

    /**
     * The builder puts down one half after the other, and may be stopped between them for as long as somebody likes. Whatever the neighbours of the first
     * half do meanwhile, it gets its own other half and never that of the next pair.
     */
    @Test
    fun `chests that go up one by one link as they are drawn, also when the first half has become a single one`() {
        for (own in buildings) for (look in Look.entries) for (isDisturbed in listOf(false, true)) {
            val site = Site(BlockPosition("w", 0, 64, 0), look)
            val standing = mutableMapOf<BlockPosition, Chest>()
            for (one in own) {
                val wanted = chestsOf(one, look)
                for (step: Step in one.steps.filter { it.item == "chest" }) {
                    val place = site.at(step.cell)
                    if (place in standing) continue
                    standing[place] = wanted.getValue(place).clone() as Chest
                    tell(standing, place)
                    if (isDisturbed) standing.keys.toList().flatMap { at -> Side.entries.map { at.to(BlockFace.valueOf(look.turnedTo(it).name)) } }
                        .filter { it !in standing }.forEach { tell(standing, it) }
                    for ((at, chest) in standing) {
                        val now = other(chest) ?: continue
                        assertEquals(other(wanted.getValue(at)), now, "${one.label}: $at after $place")
                    }
                }
                assertLinked(standing, one.label)
                assertEquals(wanted.mapValues { it.value.asString }, standing.mapValues { it.value.asString })
            }
            // One half is lost, and a repair puts it there again.
            for ((place, chest) in standing.toMap()) {
                standing -= place
                tell(standing, place)
                standing[place] = chest
                tell(standing, place)
                assertLinked(standing, own.last().label)
            }
        }
    }

    /** Where the ground is that nobody has built on, under the eaves and in the yard. What grows there or lies there does not shine. */
    @Test
    fun `in the yard and under the eaves no monster appears`() {
        for (one in levels) {
            val light = mutableMapOf<Cell, Int>()
            for ((cell, part) in one.parts) if (part.block == "wall_torch") light[cell] = 14 else if (part.block == "lantern") light[cell] = 15
            val open = ArrayDeque(light.keys)
            while (open.isNotEmpty()) {
                val from = open.removeFirst()
                val next = light.getValue(from) - 1
                for (cell in Side.entries.map { from.beside(it) } + listOf(from + BELOW, from + Cell(0, 1, 0))) {
                    val block = one.at(cell)
                    val lets = block == null || block.endsWith("torch") || block == "lantern" || block == "chest" || block.endsWith("_fence")
                    if (cell.x !in -1..16 || cell.z !in -1..16 || cell.y !in 0..one.height || !lets || next <= (light[cell] ?: 0)) continue
                    light[cell] = next
                    open += cell
                }
            }
            for (x in 0..15) for (z in 0..15) Cell(x, 0, z).let { if (one.at(it) == null) assertTrue((light[it] ?: 0) > 0, "${one.label}: it is dark at $it") }
        }
    }
}
