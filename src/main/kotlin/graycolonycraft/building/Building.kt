package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.feature.Features
import java.time.Instant
import java.util.UUID

/**
 * The database holds these names, and those of [Look]: never rename one. A new one needs a step in Migrations.kt, so that an older version refuses
 * the file. [UNDER_REPAIR] is in use at its own level, and the builder has something to do there. [TAKEN_DOWN]: nothing more comes there, and the builder takes
 * away what stands, see [Building.replaces].
 */
enum class BuildingState { UNDER_CONSTRUCTION, FINISHED, UNDER_REPAIR, TAKEN_DOWN }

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
    /**
     * The id of the building that moves. This one is the other half of the move: first the new place, which takes over when it is ready, and after that what is
     * left at the old place. It is never in use itself, and has no number. Null for every ordinary building.
     */
    val replaces: UUID? = null,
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
    val isInUse: Boolean get() = replaces == null && (state != BuildingState.UNDER_CONSTRUCTION || isUpgraded)

    /** While it goes up from the level below to this one. */
    val isUpgraded: Boolean get() = state == BuildingState.UNDER_CONSTRUCTION && level > 1

    /** What lies in it belongs to its owner alone, see [Blueprint.isOwnersBox]. */
    internal val isOwnersBox: Boolean get() = Features.designs[type]?.first()?.isOwnersBox == true

    fun isAtPlaceOf(other: Building): Boolean = corner == other.corner && look == other.look
}

/** The buildings of [colony] whose things are for all who live there, without what is its owner's alone. Ask here before you look into the chests of all. */
internal fun ColonyService.commonBuildingsOf(colony: Colony): List<Building> = buildingsOf(colony).filterNot { it.isOwnersBox }

/**
 * This building and the [new] one that replaces it, after both have changed their places, with the designs that stand there. Everything that goes by the id of this
 * building goes on at the new place. The other one is from then on what is left of the old one, and [at] is when taking it down counts as ordered.
 */
internal fun Building.changedOver(new: Building, at: Instant): Pair<Building, Building> {
    require(new.replaces == id) { "${new.id} does not replace $id" }
    return copy(level = new.level, corner = new.corner, look = new.look, style = new.style, state = BuildingState.FINISHED) to
        new.copy(level = level, corner = corner, look = look, style = style, state = BuildingState.TAKEN_DOWN, orderedAt = at)
}
