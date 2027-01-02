package graycolonycraft.craft

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Building
import graycolonycraft.building.Workplace
import graycolonycraft.colony.Colony
import graycolonycraft.feature.Call
import graycolonycraft.feature.CoreRecipe
import graycolonycraft.feature.Crew
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Hint
import graycolonycraft.feature.Labourer
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Workshop
import graycolonycraft.food.worldOf
import org.bukkit.Material
import org.bukkit.inventory.RecipeChoice
import java.util.UUID

/** The buildings for a [trade], each with one worker, who is taught what to make. Their block is made with eight of [around]. */
internal abstract class TradeFeature(val trade: Trade, final override val designs: List<Blueprint>, private val around: Material) : Feature {
    final override val workplaces = listOf(Workplace(trade.type, trade.job))
    final override val most = mapOf(trade.type to 3)

    override fun recipes() = listOf(CoreRecipe(designs.first(), RecipeChoice.MaterialChoice(around)))

    /** Another one than a [Crafter] goes by its [Desk] too. */
    protected open fun newWorker(place: Workshop, shared: Shared, desk: Desk): Labourer = Crafter(place, shared, desk)

    override fun start(shared: Shared): Running {
        val demand = Demand.of(shared).also { it.add(trade) }
        val lessons = Lessons(shared, trade)
        val desks = HashMap<UUID, Desk>()
        val crew = Crew(shared, trade.type) { place ->
            val desk = Desk(shared, trade, place.colony, place.hands) { place.building }
            desks[place.building.id] = desk
            newWorker(place, shared, desk)
        }
        return object : Running by crew {
            private fun desksOf(colony: Colony) = demand.hutsOf(colony, trade).mapNotNull { desks[it.id] }

            override fun keeps(building: Building, item: Material): Int = if (building.type == trade.type) desks[building.id]?.stillToFetch(item) ?: 0 else 0

            override fun requests(colony: Colony): List<Request> = shared.worldOf(colony)?.let { world -> desksOf(colony).flatMap { it.requests(world) } }.orEmpty()

            override fun menu(colony: Colony): List<MenuEntry> = if (trade.knowsAll) emptyList() else listOfNotNull(lessons.entry(colony))

            override fun hintFor(colony: Colony, request: Request): Hint? = lessons.hintFor(colony, request) ?: desksOf(colony).flatMapTo(HashSet()) { it.lacking }.let { lacking ->
                // It is taught, and what it is made of is not.
                trade.recipesFor(request).filter { it.precious == null }.flatMap { it.needs }.flatMap { it.any }.find { it in lacking }?.let { lessons.hintBehind(colony, it) }
            }

            override fun calls(colony: Colony): List<Call> = if (trade.knowsAll) emptyList() else demand.hutsOf(colony, trade).mapNotNull { lessons.callFor(colony, it) }

            private fun colonyOf(hut: Building) = if (trade.knowsAll) null else shared.colonies.all().find { colony -> colony.id == hut.colony && demand.hutsOf(colony, trade).any { it.id == hut.id } }

            override fun menuOf(building: Building): List<MenuEntry> = listOfNotNull(colonyOf(building)?.let { lessons.entry(it, building) })

            override fun callsOf(building: Building): List<Call> = listOfNotNull(colonyOf(building)?.let { lessons.callFor(it, building) })
        }
    }
}
