package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The plan and the turning, without a server. */
class BuildPlanTest {
    private val stone = Piece(Part("stone"))
    private val wallTorch = Piece(Part("wall_torch", facing = Side.TOWARDS), heldBy = Cell(0, 0, 1), item = "torch")
    private val lantern = Piece(Part("lantern", mapOf("hanging" to "true")), heldBy = Cell(0, 1, 0))

    private fun blueprint(vararg layers: List<String>) =
        Blueprint("test", layers.toList(), mapOf('#' to stone, 't' to wallTorch, 'n' to lantern))

    private fun Blueprint.order() = steps.map { it.cell }

    @Test
    fun `the hut is a box of 5 x 5 x 4 with 74 steps for 75 blocks`() {
        val hut = Blueprints.HUT
        assertEquals(listOf(5, 5, 4), listOf(hut.width, hut.depth, hut.height))
        assertEquals(74, hut.steps.size)
        assertEquals(75, hut.steps.flatMap { it.parts.keys }.toSet().size)
    }

    @Test
    fun `the hut goes up layer by layer and never floats`() {
        val placed = mutableSetOf<Cell>()
        for (step in Blueprints.HUT.steps) {
            assertTrue(step.against.y < 0 || step.against in placed, "${step.cell} has nothing to hold on to")
            val distance = listOf(step.against.x - step.cell.x, step.against.y - step.cell.y, step.against.z - step.cell.z)
            assertEquals(1, distance.sumOf { Math.abs(it) }, "${step.cell} does not touch ${step.against}")
            placed += step.parts.keys
        }
        val layers = Blueprints.HUT.steps.map { it.cell.y }
        assertEquals(layers.sorted(), layers)
    }

    @Test
    fun `both halves of the door are one step, after the block below`() {
        val door = Blueprints.HUT.steps.single { it.item == "oak_door" }
        assertEquals(listOf(Cell(2, 1, 1), Cell(2, 2, 1)), door.parts.keys.toList())
        assertEquals(listOf("lower", "upper"), door.parts.values.map { it.states["half"] })
        assertEquals(Cell(2, 0, 1), door.against)
    }

    @Test
    fun `a wall torch waits for the wall behind it`() {
        assertEquals(listOf(Cell(0, 0, 1), Cell(0, 0, 0)), blueprint(listOf("t", "#")).order())
    }

    @Test
    fun `a hanging lantern waits for the block above it`() {
        val plan = blueprint(listOf("#."), listOf("#n"), listOf("##"))
        assertEquals(listOf(Cell(0, 0, 0), Cell(0, 1, 0), Cell(0, 2, 0), Cell(1, 2, 0), Cell(1, 1, 0)), plan.order())
        assertEquals(Cell(1, 2, 0), plan.steps.last().against)
    }

    @Test
    fun `within a layer it goes from front to back and left to right, but starts where something holds`() {
        assertEquals(
            listOf(Cell(0, 0, 0), Cell(1, 0, 0), Cell(0, 0, 1), Cell(1, 0, 1)),
            blueprint(listOf("##", "##")).order(),
        )
        assertEquals(
            listOf(Cell(1, 0, 0), Cell(1, 1, 0), Cell(0, 1, 0)),
            blueprint(listOf(".#"), listOf("##")).order(),
        )
    }

    @Test
    fun `a design that cannot stand is refused`() {
        val door = mapOf('#' to stone, 'D' to Blueprints.HUT.door())
        val bad = mapOf<String, () -> Blueprint>(
            "a floating block" to { blueprint(listOf("#.#"), listOf("..."), listOf(".#.")) },
            "a torch without a wall" to { blueprint(listOf("t", ".")) },
            "rows of different length" to { blueprint(listOf("##", "#")) },
            "a character without a meaning" to { blueprint(listOf("?")) },
            "a door higher than the box" to { Blueprint("high", listOf(listOf("D")), door) },
            "a block inside a door" to { Blueprint("twice", listOf(listOf("#"), listOf("D"), listOf("#")), door) },
        )
        for ((what, make) in bad) {
            assertTrue(runCatching(make).exceptionOrNull() is IllegalArgumentException, what)
        }
    }

    @Test
    fun `the look follows the yaw`() {
        val expected = mapOf(
            0f to Look.SOUTH, 44f to Look.SOUTH, -44f to Look.SOUTH, 90f to Look.WEST, 180f to Look.NORTH,
            -180f to Look.NORTH, 136f to Look.NORTH, -90f to Look.EAST, 270f to Look.EAST, 359f to Look.SOUTH,
        )
        assertEquals(expected, expected.mapValues { Look.ofYaw(it.key) })
    }

    @Test
    fun `blocks turn with the building`() {
        val part = Part("oak_door", mapOf("half" to "lower"), Side.RIGHT)
        val strings = Look.entries.associateWith { Site(BlockPosition("w", 0, 0, 0), it).blockString(part) }
        assertEquals("minecraft:oak_door[half=lower,facing=west]", strings[Look.SOUTH])
        assertEquals("minecraft:oak_door[half=lower,facing=north]", strings[Look.WEST])
        assertEquals("minecraft:oak_door[half=lower,facing=east]", strings[Look.NORTH])
        assertEquals("minecraft:oak_door[half=lower,facing=south]", strings[Look.EAST])
        assertEquals("minecraft:glass", Site(BlockPosition("w", 0, 0, 0), Look.EAST).blockString(Part("glass")))
    }

    @Test
    fun `a log that lies turns with the building, and one that stands does not`() {
        fun strings(axis: String) = Look.entries.map { Site(BlockPosition("w", 0, 0, 0), it).blockString(Part("oak_log", mapOf("axis" to axis))) }
        fun log(axis: String) = "minecraft:oak_log[axis=$axis]"
        assertEquals(listOf(Look.SOUTH, Look.WEST, Look.NORTH, Look.EAST), Look.entries)
        assertEquals(listOf(log("x"), log("z"), log("x"), log("z")), strings("x"))
        assertEquals(listOf(log("z"), log("x"), log("z"), log("x")), strings("z"))
        assertEquals(List(4) { log("y") }, strings("y"))
    }

    /** The door as the hut has it. */
    private fun Blueprint.door(): Piece {
        val parts = steps.single { it.item == "oak_door" }.parts.values.toList()
        return Piece(mapOf(Cell(0, 0, 0) to parts[0], Cell(0, 1, 0) to parts[1]))
    }

    /** What is in it, or who sleeps in it, would be lost. The designs of today keep all of them, so they do not show that this is asked. */
    @Test
    fun `no level may do without a block of the one before in which something can be`() {
        fun level(number: Int, second: String) =
            Blueprint("shop", listOf(listOf("C?")), mapOf('C' to Piece(Part("chest")), '?' to Piece(Part(second))), core = 'C', level = number)
        for (block in listOf("chest", "barrel", "furnace", "smoker", "blast_furnace", "white_bed")) {
            assertEquals(null, level(2, block).whyNotOn(level(1, block)))
            assertEquals("the $block at ${Cell(1, 0, 0)} is gone", level(2, "cobblestone").whyNotOn(level(1, block)))
        }
        assertEquals(null, level(2, "cobblestone").whyNotOn(level(1, "loom")))
    }
}
