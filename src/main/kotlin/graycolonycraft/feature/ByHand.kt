package graycolonycraft.feature

import graycolonycraft.building.Building
import graycolonycraft.building.Tool
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.skill.anyOf
import graycolonycraft.skill.hasLimit
import graycolonycraft.skill.tierOf
import graycolonycraft.skill.words

/** Says of the workers of one feature which of them work by hand because they have no tool: under Requests, and beside them in the menu. */
internal class ByHand(private val shared: Shared) {
    private val workers = mutableListOf<Pair<Building, Labourer>>()

    /** [worker] has begun in [building], which may have several. */
    fun add(building: Building, worker: Labourer) {
        val there = shared.colonies.all().flatMap(shared.colonies::buildingsOf).map { it.id }
        workers.removeIf { (its, _) -> its.id !in there }
        workers += building to worker
    }

    /** [crew] with what is said here. */
    fun with(crew: Running): Running = object : Running by crew {
        override fun requests(colony: Colony): List<Request> = crew.requests(colony) + shared.colonies.buildingsOf(colony).flatMap { building ->
            // Those who may use the same tools ask together.
            lackingIn(building).groupBy { it.lackingTool!! to tierOf(it.toolLevel) }.map { (which, all) ->
                val (tool, level) = which
                val why = all.mapNotNull { it.tooGood }.distinct().joinToString("") { ". $it" }
                Request(plainest(tool), all.size, "the ${shared.builds.title(building)}. ${anyOf(tool, level)}$why", building, tool, level = level)
            }
        }

        override fun hasMoved(before: Building, now: Building) {
            crew.hasMoved(before, now)
            workers.removeIf { (its, _) -> its.id == now.id }
        }

        override fun about(colonist: Colonist): List<String> {
            val person = shared.people.personOf(colonist)
            val worker = workers.find { (_, worker) -> worker.isDoneBy(person) }?.second
            val tool = worker?.lackingTool ?: return crew.about(colonist)
            return crew.about(colonist) + listOfNotNull((if (tool == Tool.FISHING_ROD) "Cannot work" else "By hand") + ": no ${tool.words}", worker.tooGood)
        }
    }

    private fun lackingIn(building: Building): List<Labourer> = workers.filter { (its, worker) -> its.id == building.id && worker.lackingTool != null }.map { it.second }

    /** The one that everybody can make. */
    private fun plainest(tool: Tool) = (if (tool.hasLimit) "wooden_" else "") + tool.name.lowercase()
}
