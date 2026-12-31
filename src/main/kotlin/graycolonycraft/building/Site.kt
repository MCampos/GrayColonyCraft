package graycolonycraft.building

import graycolonycraft.colony.BlockPosition

/** Where a player looks, in clockwise order. */
enum class Look(val dx: Int, val dz: Int) {
    SOUTH(0, 1), WEST(-1, 0), NORTH(0, -1), EAST(1, 0);

    /** What [side] means for somebody who looks this way. */
    fun turnedTo(side: Side): Look = entries[(ordinal + side.ordinal) % entries.size]

    companion object {
        /** [yaw] as the game counts it: 0 is south, 90 is west. */
        fun ofYaw(yaw: Float): Look = entries[Math.floorMod(Math.round(yaw / 90), entries.size)]
    }
}

/** A building's place in the world: [corner] is where its cell 0, 0, 0 comes, [look] the way that leads into it. */
class Site(val corner: BlockPosition, val look: Look) {
    val world: String get() = corner.world

    fun at(cell: Cell): BlockPosition {
        val right = look.turnedTo(Side.RIGHT)
        return corner.copy(
            x = corner.x + right.dx * cell.x + look.dx * cell.z,
            y = corner.y + cell.y,
            z = corner.z + right.dz * cell.x + look.dz * cell.z,
        )
    }

    fun middle(blueprint: Blueprint): BlockPosition = at(Cell(blueprint.width / 2, 0, blueprint.depth / 2))

    /** The game's own block string for [part], turned the way this site is. A log that lies along x or z in the design lies along its walls here too. */
    fun blockString(part: Part): String {
        val facing = part.facing?.let { mapOf("facing" to look.turnedTo(it).name.lowercase()) }.orEmpty()
        val lies = part.states["axis"]?.takeIf { it != "y" && look.dx != 0 }?.let { mapOf("axis" to if (it == "x") "z" else "x") }.orEmpty()
        val states = part.states + lies + facing + part.sides.associate { look.turnedTo(it).name.lowercase() to "true" }
        return "minecraft:${part.block}" +
            if (states.isEmpty()) "" else states.entries.joinToString(",", "[", "]") { "${it.key}=${it.value}" }
    }

    companion object {
        /** The core of [blueprint] at [place], and the building behind it as seen by who looks that way. */
        fun around(place: BlockPosition, look: Look, blueprint: Blueprint): Site {
            val core = blueprint.core!!.cell
            return Site(Site(place, look).at(Cell(-core.x, -core.y, -core.z)), look)
        }
    }
}
