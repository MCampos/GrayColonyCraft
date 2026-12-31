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

/** One building for a [trade], with one worker, who is taught what to make. Its block is made with eight of [around]. */
internal abstract class TradeFeature(val trade: Trade, final override val designs: List<Blueprint>, private val around: Material) : Feature {
    final override val workplaces = listOf(Workplace(trade.type, trade.job))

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
            private fun deskOf(colony: Colony) = demand.hutOf(colony, trade)?.let { desks[it.id] }

            override fun keeps(building: Building, item: Material): Int = if (building.type == trade.type) desks[building.id]?.stillToFetch(item) ?: 0 else 0

            override fun requests(colony: Colony): List<Request> = shared.worldOf(colony)?.let { deskOf(colony)?.requests(it) }.orEmpty()

            override fun menu(colony: Colony): List<MenuEntry> = listOfNotNull(lessons.entry(colony))

            override fun hintFor(colony: Colony, request: Request): Hint? = lessons.hintFor(colony, request) ?: deskOf(colony)?.let { desk ->
                // It is taught, and what it is made of is not.
                trade.recipesFor(request).filter { it.precious == null }.flatMap { it.needs }.flatMap { it.any }.find { it in desk.lacking }?.let { lessons.hintBehind(colony, it) }
            }

            override fun calls(colony: Colony): List<Call> = listOfNotNull(lessons.callFor(colony))

            private fun colonyOf(hut: Building) = shared.colonies.all().find { it.id == hut.colony && demand.hutOf(it, trade)?.id == hut.id }

            override fun menuOf(building: Building): List<MenuEntry> = colonyOf(building)?.let(::menu).orEmpty()

            override fun callsOf(building: Building): List<Call> = colonyOf(building)?.let(::calls).orEmpty()
        }
    }
}
