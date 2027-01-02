package graycolonycraft.colony

import java.util.Locale
import java.util.UUID

/** What a player can be allowed to do in a colony. The database holds the [id]s: never rename one. */
enum class Right(val title: String) {
    DOORS("Use doors"),
    CHESTS("Open chests"),
    BLOCKS("Place and break blocks"),

    /** Also to upgrade, to move, to mend and to stop it. */
    BUILD("Build, upgrade and move"),

    /** Settings, recipes and workers. */
    MANAGE("Change settings"),
    MESSAGES("Get the colony's messages"),
    FRIENDS("Add friends");

    val id: String get() = name.lowercase(Locale.ROOT)
}

/**
 * What a player is to a colony, the one who may most first. [rights] are those that the rank has until the owner switches something. The database holds the [id]s:
 * never rename one.
 */
enum class Rank(val title: String, val rights: Set<Right>) {
    /** Exactly one player, and nothing can be switched for him. */
    OWNER("Owner", Right.entries.toSet()),
    OFFICER("Officer", Right.entries.toSet()),
    FRIEND("Friend", setOf(Right.DOORS, Right.CHESTS, Right.BLOCKS)),

    /** Everybody who is nothing else. */
    NEUTRAL("Neutral", setOf(Right.DOORS)),
    HOSTILE("Hostile", emptySet());

    val id: String get() = name.lowercase(Locale.ROOT)

    /** Whether the owner can switch [right] for this rank. Who is no friend never gives ranks: he could make himself one. */
    fun canHave(right: Right) = this != OWNER && (right != Right.FRIENDS || this == OFFICER || this == FRIEND)

    companion object {
        /** Those that a player can be given. */
        val GIVEN = listOf(OFFICER, FRIEND, NEUTRAL, HOSTILE)
    }
}

/**
 * The [rank] that a player has in a colony. [name] is what he was called when he was last seen. Not [told]: he has to read it yet. One who is [Rank.NEUTRAL] again
 * is kept only until then.
 */
data class Member(val rank: Rank, val name: String, val told: Boolean)

/** A switch of the owner of a colony. */
data class RightOfRank(val rank: Rank, val right: Right)

/** One player of the list of a colony, by his [id]. */
data class Listed(val id: UUID, val member: Member)
