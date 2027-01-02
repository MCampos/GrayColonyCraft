package graycolonycraft.home

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.designs.RESIDENCE_LEVELS
import graycolonycraft.building.designs.styledLevelsOf
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.feature.CoreRecipe
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Shared
import org.bukkit.Tag
import org.bukkit.inventory.RecipeChoice

/** Residences, and the colonists who sleep in them. */
internal object HomeFeature : Feature {
    /** The database holds it: never change it. */
    const val RESIDENCE = "residence"

    override val designs = RESIDENCE_LEVELS + styledLevelsOf(RESIDENCE)

    override val most = mapOf(RESIDENCE to 8)

    override fun recipes() = designs.take(1).map { CoreRecipe(it, RecipeChoice.MaterialChoice(Tag.WOOL)) }

    override fun start(shared: Shared): Homes {
        shared.people.pastimes += AtWorkplace(shared)
        return Homes(shared.plugin, shared.colonies, doors = shared.doors)
    }
}

/** [all] are in residences that are in use. Who has no home gets one of them within a second, so [free] is what is left after that. */
internal data class Beds(val all: Int, val free: Int)

/** The beds of [colony]. While a residence is upgraded, those of its lower level count. */
internal fun ColonyService.bedsOf(colony: Colony, type: String = HomeFeature.RESIDENCE): Beds {
    val all = buildingsOf(colony).filter { it.type == type }.sumOf { homeDesignOf(it)?.let(::bedsOf)?.size ?: 0 }
    return Beds(all, (all - colonistsOf(colony).size).coerceAtLeast(0))
}

/** What stands there for sure. Null: nobody can live there now. */
internal fun homeDesignOf(building: Building): Blueprint? = when {
    !building.isInUse -> null
    building.isUpgraded -> Blueprints.of(building.type, building.level - 1, building.style)
    else -> building.blueprint
}
