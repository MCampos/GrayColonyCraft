package graycolonycraft.courier

import graycolonycraft.building.Building
import graycolonycraft.building.Job
import graycolonycraft.building.Workplace
import graycolonycraft.building.designs.COURIERS_HUT_LEVELS
import graycolonycraft.colony.Colonist
import graycolonycraft.feature.CoreRecipe
import graycolonycraft.feature.Crew
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Workshop
import org.bukkit.Material
import org.bukkit.inventory.RecipeChoice

/** The Courier's Hut and who works there. */
internal object CourierFeature : Feature {
    /** The database holds it: never change it. */
    const val TYPE = "couriers_hut"

    override val designs = COURIERS_HUT_LEVELS
    override val workplaces = listOf(Workplace(TYPE, Job("courier", "Courier", "Courier ", Material.BUNDLE)))
    override val most = mapOf(TYPE to 8)

    override fun recipes() = listOf(CoreRecipe(designs.first(), RecipeChoice.MaterialChoice(Material.PAPER)))

    override fun start(shared: Shared): Running = start(shared) { }

    /** [seen] hears of each place where a courier begins to work. */
    fun start(shared: Shared, seen: (Workshop) -> Unit): Running {
        val couriers = Couriers(shared)
        shared.goods.isCarried = couriers::isCarried
        shared.goods.onTheWay = couriers::onTheWay
        shared.goods.stays = couriers::keptOf
        shared.stores.carrier = couriers
        val crew = Crew(shared, TYPE) { place ->
            seen(place)
            Courier(place, shared, couriers).also(couriers::add)
        }
        return object : Running by crew {
            override fun about(colonist: Colonist): List<String> = crew.about(colonist) + listOfNotNull(couriers.lineOf(colonist))

            override fun hasMoved(before: Building, now: Building) {
                crew.hasMoved(before, now)
                couriers.hasMoved(now)
            }
        }
    }
}
