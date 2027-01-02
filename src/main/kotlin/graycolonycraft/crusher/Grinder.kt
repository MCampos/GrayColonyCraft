package graycolonycraft.crusher

import graycolonycraft.craft.Crafter
import graycolonycraft.craft.Desk
import graycolonycraft.craft.Task
import graycolonycraft.feature.Purpose
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Workshop
import org.bukkit.World

/**
 * Who works in a Crusher. It makes what is wanted as every [Crafter] does. When there is nothing of that to make, and the owner has switched it on, it crushes what
 * is over in the colony, see [CrushUp], one load at a time. A new wish ends that load. Server thread only.
 */
internal class Grinder(at: Workshop, private val shared: Shared, private val desk: Desk, private val useUp: CrushUp) : Crafter(at, shared, desk) {
    /** Until then it does not count again what is over. */
    private var restsUntil = 0

    /** What was wanted when it began with what is over, and could not be made. */
    private var wantedBefore: Set<String> = emptySet()

    override fun goOn(world: World, task: Task) {
        if (task.purpose == Purpose.SURPLUS && (!isStillSet(task) || desk.canMakeWanted || !wantedBefore.containsAll(desk.wanted))) {
            task.isOver = true
            return
        }
        super.goOn(world, task)
    }

    /** The owner has not switched it off meanwhile, nor chosen that more is to stay or that something else is to be made. */
    private fun isStillSet(task: Task) = useUp.isOn(at.building) && useUp.above(at.building) <= task.above && task.recipe in useUp.steps(at.building)

    override fun usesUp(world: World): Boolean {
        val now = at.plugin.server.currentTick
        if (!useUp.isOn(at.building) || now < restsUntil) return false
        // To count what is over costs as much as a look at the list.
        if (!desk.isItsTurn()) {
            staysInLine()
            return true
        }
        val above = useUp.above(at.building)
        val tally = shared.goods.Tally(world, at.colony)
        for (recipe in useUp.steps(at.building)) {
            val takes = recipe.needs.associate { recipe.raw to it.count }
            val times = tally.free(at.building, recipe.raw, Purpose.SURPLUS, above = above) / takes.getValue(recipe.raw)
            if (times == 0) continue
            wantedBefore = desk.wanted
            desk.useUp(recipe, takes, times, above)
            return true
        }
        restsUntil = now + RESTS
        return false
    }

    private companion object {
        /** In ticks. */
        const val RESTS = 200
    }
}
