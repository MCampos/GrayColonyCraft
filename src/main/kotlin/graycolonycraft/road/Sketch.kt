package graycolonycraft.road

import graycolonycraft.building.Look
import graycolonycraft.building.Part
import graycolonycraft.building.Site
import graycolonycraft.building.at
import graycolonycraft.colony.BlockPosition
import graycolonycraft.placing.Ghosts
import graycolonycraft.placing.show
import org.bukkit.World
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import org.bukkit.util.Transformation
import org.joml.Vector3f
import java.util.UUID

/**
 * A road that a [player] thinks of: the points that he has clicked, what it is to be like, and a picture of it that only he sees. The picture comes bit by bit, never
 * more than [Ghosts.MOST] blocks of it and those that are near.
 */
internal class Sketch(private val plugin: Plugin, val player: Player, val colony: UUID, val world: World) {
    val points = mutableListOf<Spot>()
    var kind = RoadKind.COBBLESTONE
    var width = Road.USUAL_WIDTH

    /** Where it goes now. Null: there are fewer than two points. */
    var course: Course? = null
        private set

    /** The tick in which something was done with it last. */
    var touched = 0

    /** The order is on its way to the storage. */
    var isOrdered = false

    private class Shown(val data: String, val display: BlockDisplay)
    private val wanted = LinkedHashMap<Spot, String>()
    private val shown = HashMap<Spot, Shown>()

    /** After the points, the width or the kind has changed. */
    fun isNow(course: Course?, plan: RoadPlan?) {
        this.course = course
        wanted.clear()
        points.forEach { wanted[it] = POINT }
        (course as? Course.Not)?.at?.let { at -> wanted[Spot(at.x, points.last().y, at.z)] = WRONG }
        for (stretch in plan?.stretches.orEmpty()) {
            fun put(at: Spot, part: Part) {
                wanted[at] = Site(stretch.site.corner, Look.NORTH).blockString(part)
            }
            stretch.shaped.forEach { put(it, Part(RoadKind.PATH.block)) }
            stretch.blueprint.parts.forEach { (cell, part) -> stretch.site.at(cell).let { put(Spot(it.x, it.y, it.z), part) } }
        }
        shown.entries.removeIf { (at, one) -> (wanted[at] != one.data).also { if (it) one.display.remove() } }
    }

    /** Once in each tick: the next few blocks that are missing in the picture. Every second it follows the player. */
    fun tick(now: Int) {
        if (now % Ghosts.LOOK_TICKS == 0) shown.entries.removeIf { (at, one) -> (!isNear(at, Ghosts.FAR + Ghosts.EDGE) || !one.display.isValid).also { if (it) one.display.remove() } }
        if (shown.size == wanted.size || shown.size >= Ghosts.MOST) return
        var made = 0
        for ((at, data) in wanted) {
            if (made == Ghosts.NEW || shown.size >= Ghosts.MOST) return
            if (at in shown || !isNear(at, Ghosts.FAR) || !world.isChunkLoaded(at.x shr 4, at.z shr 4)) continue
            made++
            val display = world.show(plugin, player, BlockPosition(world.key.toString(), at.x, at.y, at.z), data)
            // Inside of the ground nobody would see it: it looks out a little.
            if (world.getBlockAt(at.x, at.y, at.z).type.isOccluding) display.transformation = display.transformation.run {
                Transformation(Vector3f(translation).add(0f, LOOKS_OUT, 0f), leftRotation, scale, rightRotation)
            }
            shown[at] = Shown(data, display)
        }
    }

    private fun isNear(at: Spot, far: Double): Boolean {
        val (x, z) = player.location.x - at.x to player.location.z - at.z
        return x * x + z * z <= far * far
    }

    fun clear() {
        shown.values.forEach { it.display.remove() }
        shown.clear()
        wanted.clear()
    }

    private companion object {
        const val POINT = "minecraft:lime_wool"
        const val WRONG = "minecraft:red_wool"
        const val LOOKS_OUT = 0.3f
    }
}
