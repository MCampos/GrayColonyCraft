package graycolonycraft.upgrade

import graycolonycraft.building.Blueprint
import graycolonycraft.building.designs.BUILDERS_HUT_LEVELS
import graycolonycraft.building.designs.LUMBERJACKS_HUT_LEVELS
import graycolonycraft.building.designs.TOWN_HALL_LEVELS
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared

/** The owner orders the next level of a building in the menu of the Town Hall. The work on it is that of [graycolonycraft.building.Builds]. */
internal object UpgradeFeature : Feature {
    /** Of the first three buildings, whose level 1 belongs to other features. The later ones bring all their levels themselves. */
    override val designs: List<Blueprint> = listOf(BUILDERS_HUT_LEVELS, TOWN_HALL_LEVELS, LUMBERJACKS_HUT_LEVELS).flatMap { it.drop(1) }

    override fun start(shared: Shared): Running = Upgrades(shared)
}
