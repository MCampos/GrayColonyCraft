package graycolonycraft.colony

import java.util.UUID

/** Why a colony cannot be founded; each holds the colony that is in the way. */
sealed interface Refusal {
    val existing: Colony

    data class OwnerHasColony(override val existing: Colony) : Refusal
    data class NameTaken(override val existing: Colony) : Refusal
    data class ClaimOverlaps(override val existing: Colony) : Refusal
}

/** A set of colonies in memory and the rules between them. Not safe for use by several threads. */
class Colonies(initial: Collection<Colony>) {
    private val all = initial.toMutableList()

    fun all(): List<Colony> = all.toList()

    fun add(colony: Colony) {
        all += colony
    }

    /** Puts [colony] in the place of the one with the same id. */
    fun replace(colony: Colony) = all.replaceAll { if (it.id == colony.id) colony else it }

    fun ownedBy(owner: UUID): Colony? = all.find { it.owner == owner }

    /** The colony whose claim holds the block, at any height. */
    fun at(world: String, x: Int, z: Int): Colony? = all.find { it.claim.containsBlock(world, x, z) }

    /** What forbids [new] beside these colonies, or null. */
    fun refusalFor(new: Colony): Refusal? {
        ownedBy(new.owner)?.let { return Refusal.OwnerHasColony(it) }
        nameRefusalFor(new)?.let { return it }
        all.find { it.claim.overlaps(new.claim) }?.let { return Refusal.ClaimOverlaps(it) }
        return null
    }

    /** Another one than [colony] that has its name, in whatever capitals, or null. */
    fun nameRefusalFor(colony: Colony): Refusal.NameTaken? =
        all.find { it.id != colony.id && it.name.equals(colony.name, ignoreCase = true) }?.let(Refusal::NameTaken)
}
