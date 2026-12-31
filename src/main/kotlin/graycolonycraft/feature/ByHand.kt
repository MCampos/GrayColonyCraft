package graycolonycraft.feature

import graycolonycraft.building.Building
import graycolonycraft.building.Tool
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony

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
            lackingIn(building).groupingBy { it }.eachCount()
                .map { (tool, count) -> Request(plainest(tool), count, "the ${shared.builds.title(building)}. Any ${nameOf(tool)} will do", building, tool) }
        }

        override fun about(colonist: Colonist): List<String> {
            val person = shared.people.personOf(colonist)
            val tool = workers.find { (_, worker) -> worker.isDoneBy(person) }?.second?.lackingTool
            return crew.about(colonist) + listOfNotNull(tool?.let { (if (it == Tool.FISHING_ROD) "Cannot work" else "By hand") + ": it has no ${nameOf(it)}" })
        }
    }

    private fun lackingIn(building: Building): List<Tool> = workers.filter { (its, _) -> its.id == building.id }.mapNotNull { it.second.lackingTool }

    private fun nameOf(tool: Tool) = tool.name.lowercase().replace('_', ' ')

    /** The one that everybody can make. */
    private fun plainest(tool: Tool) = when (tool) {
        Tool.BOW, Tool.FISHING_ROD, Tool.SHEARS -> tool.name.lowercase()
        else -> "wooden_${tool.name.lowercase()}"
    }
}
