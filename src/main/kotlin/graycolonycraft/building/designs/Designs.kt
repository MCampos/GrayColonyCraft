package graycolonycraft.building.designs

import graycolonycraft.building.Blueprint

/**
 * Every building with its levels, the first one first, by the name that all its levels share. All levels of a building have the same ground,
 * front, core and door. Nothing here can be built before somebody registers it.
 */
object Designs {
    val all: Map<String, List<Blueprint>> = listOf(
        BUILDERS_HUT_LEVELS, TOWN_HALL_LEVELS, LUMBERJACKS_HUT_LEVELS, WAREHOUSE_LEVELS, RESIDENCE_LEVELS, LARGE_FARM_LEVELS, MINE_LEVELS,
    ).associateBy { it.first().name }
}
