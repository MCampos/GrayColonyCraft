package graycolonycraft.cook

import graycolonycraft.building.Building
import graycolonycraft.building.Job
import graycolonycraft.building.Workplace
import graycolonycraft.building.designs.COOKHOUSE_LEVELS
import graycolonycraft.colony.Colony
import graycolonycraft.feature.CoreRecipe
import graycolonycraft.feature.Crew
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Hint
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.food.FOODS
import graycolonycraft.food.item
import graycolonycraft.fuel.Burns
import graycolonycraft.fuel.FIRE
import graycolonycraft.fuel.FuelPage
import graycolonycraft.fuel.Fuels
import graycolonycraft.fuel.inWords
import org.bukkit.Material
import org.bukkit.inventory.RecipeChoice
import java.util.UUID

/** The type of the building. The database holds it: never change it. */
internal const val COOKHOUSE = "cookhouse"

/** The Cookhouse and its cook. That the colonists eat there is in [graycolonycraft.food.pantriesOf]. */
internal object CookFeature : Feature {
    override val designs = COOKHOUSE_LEVELS
    override val workplaces = listOf(Workplace(COOKHOUSE, Job("cook", "Cook", "Cook ", Material.SMOKER)))

    override val most = mapOf(COOKHOUSE to 4)

    override fun recipes() = listOf(CoreRecipe(designs.first(), RecipeChoice.MaterialChoice(Material.BRICK)))

    override fun start(shared: Shared): Running {
        shared.plugin.server.pluginManager.registerEvents(OvenMarks, shared.plugin)
        val cooks = HashMap<UUID, Cook>()
        val fuels = Fuels(shared.colonies, wood = Burns.EVERYTHING)
        val page = FuelPage(shared, fuels)
        val crew = Crew(shared, COOKHOUSE) { place -> Cook(place, shared, fuels, cooks::values).also { cooks[place.building.id] = it } }
        return object : Running by crew {
            /** What it cooks with, what it has cooked and all other food is for the people who come here. */
            override fun keeps(building: Building, item: Material): Int =
                if (building.type != COOKHOUSE) 0
                else if (item in Dish.products) cooks[building.id]?.keeps(item) ?: Int.MAX_VALUE
                else if (item in FOODS || item in Dish.ingredients || item in FIRE && fuels.of(building).any { it.type == item }) Int.MAX_VALUE else 0

            override fun menuOf(building: Building): List<MenuEntry> = if (building.type == COOKHOUSE) listOf(page.entry(building)) else emptyList()

            override fun hintFor(colony: Colony, request: Request): Hint? {
                if (!request.isForStore || Dish.products.none { it.item == request.item } || request.item in shared.colonies.keptFoodOf(colony)) return null
                if (shared.colonies.buildingsOf(colony).none { it.type == COOKHOUSE && it.isInUse && shared.colonies.workerOf(it) != null }) return null
                return Hint("The cook makes it once there are enough meals for three days, if all that goes into it is there.")
            }

            override fun requests(colony: Colony): List<Request> = shared.colonies.buildingsOf(colony)
                .filter { it.isInUse && cooks[it.id]?.lacksFuel == true && shared.colonies.workerOf(it) != null }
                .mapNotNull { kitchen ->
                    // All else it burns only when nobody needs it, so it does not ask for that.
                    val fire = fuels.of(kitchen).filter { it.type in FIRE }
                    fire.firstOrNull()?.let { Request(it.type.item, 8, "the ${shared.builds.title(kitchen)}, to burn ${fire.inWords()}", kitchen) }
                }
        }
    }
}
