package graycolonycraft.building.designs

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.building.Part
import graycolonycraft.building.Side
import graycolonycraft.building.Site
import graycolonycraft.colony.BlockPosition
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.awt.Color
import java.awt.Graphics2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** Small cubes along each edge of a block. */
private const val FINE = 8

/**
 * No test: with DESIGN_PICTURES set to a folder it draws every design there, and writes the commands that put each one into a world of a real
 * server and look whether it stands. The colours are only like those of the game.
 */
@EnabledIfEnvironmentVariable(named = "DESIGN_PICTURES", matches = ".+")
class DesignPictures {
    private val folder = File(System.getenv("DESIGN_PICTURES"))

    /** The levels of each type in each style. */
    private val all = (Designs.all.values.flatten() + STYLED_LEVELS + LARGE_WAREHOUSE_LEVELS + COURIERS_HUT_LEVELS + FISHERS_HUT_LEVELS + COOKHOUSE_LEVELS + GUARD_TOWER_LEVELS + STATUS_BOARD_LEVELS +
        SAWMILL_LEVELS + STONEMASONS_HUT_LEVELS + SMELTERY_LEVELS + BLACKSMITHS_HUT_LEVELS +
        COWHANDS_HUT_LEVELS + SHEPHERDS_HUT_LEVELS + CHICKEN_HUT_LEVELS + PIG_HUT_LEVELS + CRUSHER_LEVELS + COMPOSTER_LEVELS + SCHOOL_LEVELS)
        .groupBy { it.name to it.style }.values + listOf(FARM_LEVELS)

    /** For files. */
    private val Blueprint.file get() = "$name-$style"

    @Test
    fun draw() {
        folder.mkdirs()
        val list = StringBuilder()
        for (levels in all) {
            for ((i, one) in levels.withIndex()) {
                ImageIO.write(sheet(one), "png", File(folder, "${one.file}-${one.level}.png"))
                // Of a level above the first only what the one below does not have.
                val lower = levels.getOrNull(i - 1)
                val new = one.steps.filter { step -> step !== one.core && step.parts.any { (cell, part) -> lower?.parts?.get(cell)?.block != part.block } }
                val away = lower?.steps.orEmpty().count { step -> step.parts.keys.any { it !in one.parts } }
                val cost = new.groupingBy { it.item }.eachCount().toSortedMap()
                val box = "${one.width} x ${one.depth} x ${one.height}"
                list.append("| ${one.title} | ${one.style} | ${one.level} | $box | ${one.steps.size} blocks, ${new.size} new, $away taken down | ")
                list.append(cost.entries.joinToString(", ") { "${it.value} ${it.key}" }).append(" |\n")
            }
        }
        File(folder, "materials.md").writeText(list.toString())
        writeCommands()
    }

    // Pictures.

    private val colours = mapOf(
        "cobblestone" to 0x8a8a8a, "cobblestone_stairs" to 0x828282, "stone_bricks" to 0xa5a5a0, "bricks" to 0x9c5a48,
        "spruce_planks" to 0x7a5a34, "spruce_stairs" to 0x664725, "spruce_slab" to 0x6f4f2b, "spruce_fence" to 0x5d4222,
        "spruce_fence_gate" to 0x9b7440, "oak_planks" to 0xc0985c, "oak_log" to 0x57452a, "oak_door" to 0x8f6b35, "glass" to 0xa8d8ee,
        "dirt" to 0x7b5638, "water" to 0x3f76e4, "hay_block" to 0xd4b31c, "red_wool" to 0xb02e26, "red_carpet" to 0xb02e26,
        "oak_leaves" to 0x4f8f30, "chest" to 0xd08a1e, "barrel" to 0xa87430, "furnace" to 0x505050, "lectern" to 0xe0b060,
        "white_bed" to 0xf0f0f0, "crafting_table" to 0xb06a38, "bookshelf" to 0xc85a3a, "composter" to 0x9a6b2f,
        "carved_pumpkin" to 0xe38a1d, "wall_torch" to 0xffd84a, "lantern" to 0xffb52e, "ladder" to 0xd8b070, "campfire" to 0xff6a1a,
        "cobblestone_slab" to 0x868686, "andesite" to 0xb8b8b4, "birch_planks" to 0xd8c98a, "spruce_log" to 0x4a3218, "spruce_door" to 0x8a6438, "dark_oak_log" to 0x3a2814,
        "dark_oak_planks" to 0x4c3218, "dark_oak_stairs" to 0x452d15, "dark_oak_slab" to 0x4a3017, "dark_oak_fence" to 0x40290f,
        "dark_oak_fence_gate" to 0x5a3c1e, "dark_oak_door" to 0x5a3c1e, "glass_pane" to 0xa8d8ee, "blue_wool" to 0x35399d, "blue_carpet" to 0x35399d,
        "smoker" to 0x5c5248, "cauldron" to 0x3c3c40, "cartography_table" to 0x8a6a4a, "fletching_table" to 0xd8c088, "loom" to 0xc8b090,
        "stonecutter" to 0xa9a49a, "blast_furnace" to 0x4c4c52, "smithing_table" to 0x3b3f4c, "grindstone" to 0xb0aca4, "anvil" to 0x37373a,
        "oak_shelf" to 0xb88a50, "spruce_wall_sign" to 0x9b7440, "dark_oak_wall_sign" to 0x6a4a2a,
    )

    /** The boxes of a block, each as x, y, z from and to, in sixteenths. Only as good as a picture needs it. */
    private fun shape(part: Part): List<IntArray> {
        fun towards(side: Side?, deep: Int, y: IntRange) = when (side) {
            Side.AWAY -> intArrayOf(0, y.first, 16 - deep, 16, y.last, 16)
            Side.TOWARDS -> intArrayOf(0, y.first, 0, 16, y.last, deep)
            Side.RIGHT -> intArrayOf(16 - deep, y.first, 0, 16, y.last, 16)
            else -> intArrayOf(0, y.first, 0, deep, y.last, 16)
        }
        fun opposite(side: Side) = Side.entries[(side.ordinal + 2) % 4]
        return when {
            part.block.endsWith("_stairs") && part.states["half"] == "top" -> listOf(intArrayOf(0, 8, 0, 16, 16, 16), towards(part.facing, 8, 0..8))
            part.block.endsWith("_stairs") -> listOf(intArrayOf(0, 0, 0, 16, 8, 16), towards(part.facing, 8, 8..16))
            part.block.endsWith("_slab") -> listOf(if (part.states["type"] == "top") intArrayOf(0, 8, 0, 16, 16, 16) else intArrayOf(0, 0, 0, 16, 8, 16))
            part.block == "glass_pane" -> listOf(intArrayOf(6, 0, 6, 10, 16, 10)) + part.sides.map { towards(it, 6, 0..16) }.map {
                // Only a narrow strip of it.
                if (it[0] == 0 && it[3] == 16) intArrayOf(6, 0, it[2], 10, 16, it[5]) else intArrayOf(it[0], 0, 6, it[3], 16, 10)
            }
            part.block.endsWith("_fence") -> listOf(intArrayOf(6, 0, 6, 10, 16, 10)) + part.sides.flatMap { side ->
                listOf(6..8, 12..14).map {
                    when (side) {
                        Side.AWAY -> intArrayOf(6, it.first, 10, 10, it.last, 16)
                        Side.TOWARDS -> intArrayOf(6, it.first, 0, 10, it.last, 6)
                        Side.RIGHT -> intArrayOf(10, it.first, 6, 16, it.last, 10)
                        Side.LEFT -> intArrayOf(0, it.first, 6, 6, it.last, 10)
                    }
                }
            }
            part.block.endsWith("_fence_gate") -> listOf(intArrayOf(0, 4, 6, 16, 14, 10))
            part.block.endsWith("_door") ->listOf(towards(opposite(part.facing!!), 4, 0..16))
            part.block == "ladder" -> listOf(towards(opposite(part.facing!!), 2, 0..16))
            part.block.endsWith("_wall_sign") -> listOf(towards(opposite(part.facing!!), 2, 4..12))
            part.block == "wall_torch" -> listOf(if (part.facing == Side.AWAY) intArrayOf(6, 4, 0, 10, 14, 6) else intArrayOf(6, 4, 10, 10, 14, 16))
            part.block == "lantern" -> listOf(intArrayOf(4, 0, 4, 12, 8, 12)) +
                listOfNotNull(intArrayOf(6, 8, 6, 10, 16, 10).takeIf { part.states["hanging"] == "true" })
            part.block.endsWith("_carpet") -> listOf(intArrayOf(0, 0, 0, 16, 2, 16))
            part.block == "white_bed" -> listOf(intArrayOf(0, 0, 0, 16, 10, 16))
            part.block == "campfire" -> listOf(intArrayOf(0, 0, 0, 16, 8, 16))
            part.block == "stonecutter" -> listOf(intArrayOf(0, 0, 0, 16, 10, 16), intArrayOf(2, 10, 6, 14, 16, 10))
            part.block == "grindstone" -> listOf(intArrayOf(4, 4, 2, 12, 16, 14), intArrayOf(2, 0, 6, 14, 12, 10))
            // Its long side to the front, as it is drawn everywhere.
            part.block == "anvil" -> listOf(intArrayOf(2, 0, 2, 14, 4, 14), intArrayOf(4, 4, 4, 12, 10, 12), intArrayOf(0, 10, 2, 16, 16, 14))
            part.block == "chest" -> {
                // To the other half, if it has one. The left half has it on the right of who looks the way the chest does.
                val other = when (part.states["type"]) {
                    "left" -> Side.entries[(part.facing!!.ordinal + 1) % 4]
                    "right" -> Side.entries[(part.facing!!.ordinal + 3) % 4]
                    else -> null
                }
                listOf(
                    intArrayOf(if (other == Side.LEFT) 0 else 2, 0, if (other == Side.TOWARDS) 0 else 2, if (other == Side.RIGHT) 16 else 14, 14, if (other == Side.AWAY) 16 else 14),
                )
            }
            else -> listOf(intArrayOf(0, 0, 0, 16, 16, 16))
        }
    }

    /** The colour of each small cube below [top]; 0 where there is nothing. */
    private class Cubes(val width: Int, val height: Int, val depth: Int) {
        val colours = IntArray(width * height * depth)
        operator fun get(x: Int, y: Int, z: Int) =
            if (x !in 0 until width || y !in 0 until height || z !in 0 until depth) 0 else colours[(y * depth + z) * width + x]
    }

    private fun cubes(design: Blueprint, layers: IntRange): Cubes {
        val all = Cubes(design.width * FINE, design.height * FINE, design.depth * FINE)
        for ((cell, part) in design.parts.filterKeys { it.y in layers }) {
            val colour = checkNotNull(colours[part.block]) { "no colour for ${part.block}" }
            // Every second block a little darker, so that they can be counted.
            val shown = if ((cell.x + cell.y + cell.z) % 2 == 0) colour else dim(colour, 0.94)
            for (box in shape(part)) for (y in box[1] / 2 until box[4] / 2) for (z in box[2] / 2 until box[5] / 2) for (x in box[0] / 2 until box[3] / 2) {
                val at = ((cell.y * FINE + y) * all.depth + cell.z * FINE + z) * all.width + cell.x * FINE + x
                all.colours[at] = shown or (0xff shl 24)
            }
        }
        return all
    }

    private fun dim(colour: Int, by: Double) = Color(colour).run { Color((red * by).toInt(), (green * by).toInt(), (blue * by).toInt()).rgb }

    private fun flat(width: Int, height: Int, look: (Int, Int) -> Int): BufferedImage {
        val picture = BufferedImage(width * 2, height * 2, BufferedImage.TYPE_INT_ARGB)
        for (x in 0 until width * 2) for (y in 0 until height * 2) picture.setRGB(x, height * 2 - 1 - y, look(x / 2, y / 2))
        return picture
    }

    /** The first cube that [at] finds on its way, darker the further it goes. */
    private fun first(length: Int, at: (Int) -> Int): Int {
        for (i in 0 until length) at(i).let { if (it != 0) return dim(it, 1 - 0.45 * i / length) }
        return 0
    }

    /** From above the left corner of the front, or of the back. */
    private fun corner(cubes: Cubes, fromBack: Boolean): BufferedImage {
        val (w, h, d) = Triple(cubes.width, cubes.height, cubes.depth)
        fun at(x: Int, y: Int, z: Int) = if (fromBack) cubes[w - 1 - x, y, d - 1 - z] else cubes[x, y, z]
        val picture = BufferedImage((w + d) * 2, w + d + h * 2 + 4, BufferedImage.TYPE_INT_ARGB)
        fun fill(x: Int, y: Int, wide: Int, high: Int, colour: Int) {
            for (i in x until x + wide) for (j in y until y + high) if (i in 0 until picture.width && j in 0 until picture.height) picture.setRGB(i, j, colour)
        }
        for (far in w + d - 2 downTo 0) for (x in maxOf(0, far - d + 1)..minOf(w - 1, far)) for (y in 0 until h) {
            val z = far - x
            val colour = at(x, y, z)
            if (colour == 0) continue
            val left = (x - z + d) * 2 - 2
            // Up on the picture is further away, or higher.
            val top = far + (h - 1 - y) * 2 - 2 * far + (w + d)
            if (at(x, y + 1, z) == 0) fill(left, top, 4, 2, colour)
            if (at(x - 1, y, z) == 0) fill(left, top + 2, 2, 2, dim(colour, 0.6))
            if (at(x, y, z - 1) == 0) fill(left + 2, top + 2, 2, 2, dim(colour, 0.8))
        }
        return picture
    }

    private fun sheet(design: Blueprint): BufferedImage {
        val all = cubes(design, 0 until design.height)
        val (w, h, d) = Triple(all.width, all.height, all.depth)
        val floors = design.parts.keys.map { it.y }.distinct().filter { y ->
            // Where people stand: a layer over a floor.
            y > 0 && design.parts.keys.count { it.y == y - 1 } > design.width * (design.depth - 1) * 2 / 3
        }.ifEmpty { listOf(1) }.filter { it < design.height - 1 }
        val pictures = listOf(
            "${design.title} ${design.level}, from the left" to corner(all, false),
            "from behind" to corner(all, true),
            "front" to flat(w, h) { x, y -> first(d) { all[x, y, it] } },
            "left side" to flat(d, h) { z, y -> first(w) { all[it, y, d - 1 - z] } },
            "top" to flat(w, d) { x, z -> first(h) { all[x, h - 1 - it, z] } },
        ) + floors.map { y ->
            val cut = cubes(design, y - 1..y)
            "inside at $y" to flat(w, d) { x, z -> first(h) { cut[x, h - 1 - it, z] } }
        }
        val gap = 24
        val rows = listOf(pictures.take(2), pictures.drop(2))
        val sheet = BufferedImage(
            rows.maxOf { row -> row.sumOf { it.second.width + gap } } + gap, rows.sumOf { row -> row.maxOf { it.second.height } + 2 * gap },
            BufferedImage.TYPE_INT_RGB,
        )
        val graphics: Graphics2D = sheet.createGraphics()
        graphics.color = Color(0xdfe8ee)
        graphics.fillRect(0, 0, sheet.width, sheet.height)
        graphics.color = Color.BLACK
        var top = 0
        for (row in rows) {
            var left = gap
            for ((title, picture) in row) {
                graphics.drawString(title, left, top + 16)
                graphics.drawImage(picture, left, top + gap, null)
                left += picture.width + gap
            }
            top += row.maxOf { it.second.height } + 2 * gap
        }
        graphics.dispose()
        return sheet
    }

    // Commands. Each building goes from level to level on one place, in each direction once, as an upgrade would do it.

    private fun writeCommands() {
        val pack = File(folder, "pack/data/designs/function").apply { mkdirs() }
        File(pack, "load.mcfunction").writeText("")
        for ((row, look) in Look.entries.withIndex()) for ((column, levels) in all.withIndex()) {
            val site = Site(BlockPosition("w", 40 * column, -60, 1000 + 40 * row), look)
            fun place(cell: Cell) = site.at(cell).run { "$x $y $z" }
            for ((i, design) in levels.withIndex()) {
                val name = "${design.file.replace('-', '_')}_${look.name.lowercase()}_${design.level}"
                val old = levels.getOrNull(i - 1)
                val away = old?.parts.orEmpty().filter { (cell, part) -> design.parts[cell]?.block != part.block }.keys.sortedByDescending { it.y }
                val new = design.steps.filterNot { step -> old != null && step.parts.all { (cell, part) -> old.parts[cell]?.block == part.block } }
                val build = away.map { "setblock ${place(it)} air" } +
                    new.flatMap { step -> step.parts.map { (cell, part) -> "setblock ${place(cell)} ${site.blockString(part)}" } }
                File(pack, "build_$name.mcfunction").writeText(build.joinToString("\n"))
                // The states too: the game may have changed them when it heard of the neighbours.
                val looks = design.cells.map { cell ->
                    val part = design.parts[cell]
                    val wanted = if (part == null) "air" else site.blockString(part)
                    "execute unless block ${place(cell)} $wanted run say WRONG $name $cell $wanted"
                }
                File(pack, "check_$name.mcfunction").writeText((looks + "say CHECKED $name ${looks.size}").joinToString("\n"))
            }
        }
    }
}
