package graycolonycraft.npc

import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.attribute.Attribute
import org.bukkit.entity.LivingEntity
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Who walks on a road goes faster, and as fast as usual again beside it, without a stop. A road is known by its blocks alone, whoever has laid them and
 * wherever they are.
 *
 * It changes the usual speed of the body and not that of its walk: after a change of that Citizens looks for the way anew. It changes the base value, because
 * Citizens looks at no more than that. Every [TICKS] ticks it costs a look at one block for each one who walks, and nothing while nobody does. Server thread only.
 */
class Roads(private val plugin: Plugin) {
    /** [usual]: its speed beside a road. [pace]: so many times that it goes on this walk anyway. */
    private class Walk(val usual: Double, val pace: Float, val goesOn: () -> Boolean)

    private val walks = HashMap<LivingEntity, Walk>()
    private var timer: BukkitTask? = null

    /** [being] sets off, and is looked after until [goesOn] says no. A new walk in the middle of the last one goes on as fast as that. */
    fun follow(being: LivingEntity, pace: Float, goesOn: () -> Boolean) {
        val usual = walks[being]?.usual ?: being.getAttribute(Attribute.MOVEMENT_SPEED)?.baseValue ?: return
        walks[being] = Walk(usual, pace, goesOn).also { look(being, it) }
        if (timer == null) timer = plugin.server.scheduler.runTaskTimer(plugin, Runnable(::look), TICKS, TICKS)
    }

    /** From now on [being] is as fast as usual, whatever it walks on. */
    fun leave(being: LivingEntity) {
        walks.remove(being)?.let { being.setsSpeed(it.usual) }
    }

    /** For the tests: how many it looks after. */
    internal val walking: Int get() = walks.size

    private fun look() {
        walks.entries.removeIf { (being, walk) ->
            val isOver = !being.isValid || !walk.goesOn()
            if (isOver) being.setsSpeed(walk.usual) else look(being, walk)
            isOver
        }
        if (walks.isNotEmpty()) return
        timer?.cancel()
        timer = null
    }

    private fun look(being: LivingEntity, walk: Walk) {
        // On a step up or down there is air below. It goes on as before.
        val ground = groundOf(being.location).takeUnless(Material::isAir) ?: return
        being.setsSpeed(walk.usual * if (ground in BLOCKS) onRoad(walk.pace) else 1.0)
    }

    private fun LivingEntity.setsSpeed(speed: Double) {
        val now = getAttribute(Attribute.MOVEMENT_SPEED) ?: return
        if (now.baseValue != speed) now.baseValue = speed
    }

    companion object {
        /** In ticks. At the usual pace it is about one block. */
        const val TICKS = 5L

        /** So many times as fast as beside it. */
        const val FASTER = 1.25

        /** Nobody gets faster than this by a road, so many times the usual: about as fast as a player who sprints. */
        const val FASTEST = 1.5

        val BLOCKS: Set<Material> = setOf(
            Material.DIRT_PATH, Material.GRAVEL,
            Material.COBBLESTONE, Material.COBBLESTONE_SLAB, Material.COBBLESTONE_STAIRS,
            Material.MOSSY_COBBLESTONE, Material.MOSSY_COBBLESTONE_SLAB, Material.MOSSY_COBBLESTONE_STAIRS,
            Material.STONE_BRICKS, Material.STONE_BRICK_SLAB, Material.STONE_BRICK_STAIRS,
            Material.BRICKS, Material.BRICK_SLAB, Material.BRICK_STAIRS,
        )

        /** On a path, a slab or a stair the feet are in that block itself. */
        private const val SUNK = 0.1

        private fun groundOf(feet: Location): Material = feet.world.getBlockAt(feet.blockX, floor(feet.y - SUNK).toInt(), feet.blockZ).type

        /** What the speed of the body is multiplied by on a road. The game reckons with that speed twice, so the walk gets faster by the square of it. */
        internal fun onRoad(pace: Float): Double = sqrt(min(FASTER, FASTEST / pace).coerceAtLeast(1.0))
    }
}
