package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import java.time.Instant
import java.util.UUID

/**
 * The database holds these names, and those of [Look]: never rename one. A new one needs a step in Migrations.kt, so that an older version refuses
 * the file. [UNDER_REPAIR] is in use at its own level, and the builder has something to do there.
 */
enum class BuildingState { UNDER_CONSTRUCTION, FINISHED, UNDER_REPAIR }

/**
 * A building of a colony, as it is stored. How far it has come is not in here: only the world knows that. [type] is the name of
 * a [Blueprint], which a later version of the plugin may not have any more. [createdAt] is stored in whole milliseconds.
 * [orderedAt], in whole microseconds, is when its owner has ordered what the builder does there, or did last: the building itself, its next level or its
 * repair. The builder goes by it, see [Builds.inTurn].
 */
data class Building(
    val id: UUID,
    val colony: UUID,
    val type: String,
    val level: Int,
    val corner: BlockPosition,
    val look: Look,
    val state: BuildingState,
    val createdAt: Instant,
    /** Which of several looks it has, see [Blueprint.style]. */
    val style: String = Blueprint.STYLE,
    val orderedAt: Instant = createdAt,
) {
    val site: Site get() = Site(corner, look)

    /** The design of this type, level and style. Null: this version of the plugin does not know it. */
    val blueprint: Blueprint? get() = Blueprints.of(type, level, style)

    /**
     * What to go by for its place: [blueprint], or the [lowest] level when this version does not know this one. While it goes up it is the higher
     * one from the first moment. All levels have the same ground and the same core, see [Blueprint.whyNotOn]. Null: the type is unknown.
     */
    val design: Blueprint? get() = blueprint ?: lowest

    /** Level 1 in its style, or in the standard one of its size when this version does not know its style. */
    val lowest: Blueprint?
        get() = Blueprints.of(type, 1, style) ?: (if (Styles.isLarge(style)) Blueprints.of(type, 1, Styles.largeOf(Blueprint.STYLE)) else null) ?: Blueprints.all[type]

    /** It is finished, also when it is mended just now, or it was at a lower level and goes up to a higher one. */
    val isInUse: Boolean get() = state != BuildingState.UNDER_CONSTRUCTION || isUpgraded

    /** While it goes up from the level below to this one. */
    val isUpgraded: Boolean get() = state == BuildingState.UNDER_CONSTRUCTION && level > 1
}
