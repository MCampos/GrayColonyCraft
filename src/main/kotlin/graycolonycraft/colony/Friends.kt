package graycolonycraft.colony

import java.util.UUID

/**
 * Who may do what in which colony. This is the one place that decides it, for blocks as for menus and commands; only a server admin can do more, on the land, see
 * `protection/Claims.kt`. Server thread only, and everything is answered from memory: [may] is asked at every click.
 *
 * A change counts at once, and no more when storing it fails.
 */
class Friends internal constructor(private val storage: ColonyStorage, private val write: (String, () -> Unit, (StoreResult) -> Unit) -> Unit) {
    /** By the id of the colony, and the names are the ids of the players. */
    private val members = Settled(storage.loadMembers().mapValues { (_, all) -> all.mapKeys { it.key.toString() } })

    /** By the id of the colony. The names are made by [nameOf]. */
    private val switches = Settled(storage.loadRights().mapValues { (_, all) -> all.mapKeys { nameOf(it.key) } })

    /** What comes out of the two, by the id of the colony. A colony that is not in it has nobody and nothing of its own. */
    private val known = HashMap<UUID, Known>()

    private class Known(val members: Map<UUID, Member>, val officers: List<UUID>, val rights: Map<Rank, Set<Right>>)

    init {
        (members.owners + switches.owners).forEach(::renew)
    }

    private fun nameOf(of: RightOfRank) = "${of.rank.id} ${of.right.id}"

    private fun renew(colony: UUID) {
        val all = members.of(colony).mapKeys { UUID.fromString(it.key) }
        val set = switches.of(colony)
        val rights = Rank.entries.associateWith { rank ->
            Right.entries.filterTo(HashSet()) { right -> set[nameOf(RightOfRank(rank, right))]?.takeIf { rank.canHave(right) } ?: (right in rank.rights) }
        }
        known[colony] = Known(all, all.filterValues { it.rank == Rank.OFFICER }.keys.toList(), rights)
    }

    fun rankOf(player: UUID, colony: Colony): Rank =
        if (player == colony.owner) Rank.OWNER else known[colony.id]?.members?.get(player)?.rank ?: Rank.NEUTRAL

    /** Whether the player with this id may do this in [colony]. The owner may do everything, whatever is stored. */
    fun may(player: UUID, right: Right, colony: Colony): Boolean = player == colony.owner || allows(colony, rankOf(player, colony), right)

    /** Whether everybody of this [rank] may do this. */
    fun allows(colony: Colony, rank: Rank, right: Right): Boolean = rank == Rank.OWNER || right in (known[colony.id]?.rights?.getValue(rank) ?: rank.rights)

    /** Everybody with a rank of his own, the highest first, and then by their names. */
    fun listOf(colony: Colony): List<Listed> = known[colony.id]?.members.orEmpty().filterValues { it.rank != Rank.NEUTRAL }
        .map { Listed(it.key, it.value) }.sortedWith(compareBy({ it.member.rank }, { it.member.name.lowercase() }))

    /** The ids of the officers of [colony]. Asked at many looks, so it is a list that is ready. */
    fun officersOf(colony: Colony): List<UUID> = known[colony.id]?.officers.orEmpty()

    /** Whether [colony] goes on while this [player] is on the server: its owner or an officer. */
    fun runs(player: UUID, colony: Colony): Boolean = rankOf(player, colony) <= Rank.OFFICER

    fun memberOf(player: UUID, colony: Colony): Member? = known[colony.id]?.members?.get(player)

    /** Why [by] may not give the [player] this [rank], for him to read, or null. */
    fun whyNot(by: UUID, player: UUID, rank: Rank, colony: Colony): String? {
        val now = rankOf(player, colony)
        return when {
            !may(by, Right.FRIENDS, colony) -> "You may not change who is a friend of \"${colony.name}\"."
            now == Rank.OWNER || rank == Rank.OWNER -> "The owner stays the owner."
            by != colony.owner && (now == Rank.OFFICER || rank == Rank.OFFICER) -> "Only the owner can change who is an officer."
            else -> null
        }
    }

    /** Gives the [player], who is called [name], this [rank]. The caller has asked [whyNot]. He has to be told of it, see [told]. */
    fun give(colony: Colony, player: UUID, name: String, rank: Rank, answer: (StoreResult) -> Unit) {
        require(rank != Rank.OWNER && player != colony.owner) { "the owner stays the owner" }
        put(colony, player, Member(rank, name, told = false), answer)
    }

    /** He has read it, and is called [name] now. */
    fun told(colony: Colony, player: UUID, name: String) {
        val now = memberOf(player, colony) ?: return
        if (now.rank == Rank.NEUTRAL) put(colony, player, null) {} else if (!now.told || now.name != name) put(colony, player, now.copy(name = name, told = true)) {}
    }

    private fun put(colony: Colony, player: UUID, member: Member?, answer: (StoreResult) -> Unit) {
        val change = members.begin(colony.id, player.toString(), member)
        renew(colony.id)
        write("The rank of the player $player in the colony ${colony.id}", { storage.setMember(colony.id, player, member) }) { result ->
            members.end(change, result == StoreResult.STORED)
            renew(colony.id)
            answer(result)
        }
    }

    /** Switches it [on] or off for everybody of a rank. Only the owner does that; the caller has asked. */
    fun switch(colony: Colony, of: RightOfRank, on: Boolean, answer: (StoreResult) -> Unit) {
        require(of.rank.canHave(of.right)) { "${of.right} cannot be switched for ${of.rank}" }
        // What is as at first needs no row.
        val value = on.takeIf { it != of.right in of.rank.rights }
        val change = switches.begin(colony.id, nameOf(of), value)
        renew(colony.id)
        write("What a rank may do in the colony ${colony.id}", { storage.setRight(colony.id, of, value) }) { result ->
            switches.end(change, result == StoreResult.STORED)
            renew(colony.id)
            answer(result)
        }
    }
}
