package graycolonycraft.building.designs

import graycolonycraft.building.Blueprint

/** Narrow and tall: stone below, a frame of dark oak with light boards, a steep roof, upper floors that jut out. The database holds the name. */
const val MEDIEVAL = "medieval"

/** Broad and low: walls of spruce logs, a grey roof of stone slabs, a ridge that rises at both ends. The database holds the name. */
const val NORDIC = "nordic"

/**
 * The first seven buildings in the two other styles, each type with its levels in order. Ground, front, core, beds and stores are those of [Designs],
 * for the farm those of [LARGE_FARM_LEVELS].
 * The four later buildings have all three styles in lists of their own: [COURIERS_HUT_LEVELS], [FISHERS_HUT_LEVELS], [COOKHOUSE_LEVELS] and
 * [GUARD_TOWER_LEVELS], each with the standard one first. Nothing here can be built before somebody registers it.
 */
val STYLED_LEVELS: List<Blueprint> = MEDIEVAL_LEVELS + NORDIC_LEVELS

/** The levels of this [type] in the other styles than the standard one, for the feature that registers it. */
internal fun styledLevelsOf(type: String): List<Blueprint> = STYLED_LEVELS.filter { it.name == type }
