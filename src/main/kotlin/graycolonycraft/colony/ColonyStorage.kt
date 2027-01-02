package graycolonycraft.colony

import graycolonycraft.building.Building
import graycolonycraft.road.Road
import graycolonycraft.road.StoredRoads
import graycolonycraft.skill.Skills
import java.time.Instant
import java.util.UUID

/** The stored data is damaged, newer than this plugin or not ours. It was not changed, and trying again does not help. */
class UnusableStorageException(message: String) : Exception(message)

/** A failure that can pass, such as a full disk. Nothing was committed; trying again later can help. */
class PassingStorageException(cause: Throwable) : Exception(cause.message, cause)

/** Where colonies, their buildings and colonists are kept. Every call may block, so none belongs on the server thread while the server runs. */
interface ColonyStorage : AutoCloseable {
    fun loadAll(): List<Colony>

    /** Of all colonies, the oldest first. */
    fun loadBuildings(): List<Building>

    /** Of all colonies, in [Colonist.ORDER]. */
    fun loadColonists(): List<Colonist>

    /** How each colonist lives, by its id. */
    fun loadLives(): Map<UUID, Life>

    /** What each colonist can, by its id. Who has not begun yet is not in it. */
    fun loadSkills(): Map<UUID, Skills>

    /** Who has not begun yet, but had work before there were skills: [Skills.hadWork] by the id of the colonist. */
    fun loadHadWork(): Map<UUID, String>

    /**
     * Stores [colony] with its first [colonists] unless a rule forbids it beside the stored ones; then nothing is stored and the refusal comes back.
     * Check and store are one step: of two calls at the same moment that exclude each other, one is refused.
     *
     * Throws [PassingStorageException] when a later call may work. After any other failure, nothing may be stored any more.
     */
    fun create(colony: Colony, colonists: List<Colonist>): Refusal?

    /** Stores the name of [colony] unless another one has it; then the refusal comes back. Check and store are one step. Throws like [create]. */
    fun rename(colony: Colony): Refusal?

    /**
     * Stores the land that [Colonies.grown] gives the [colony] with this id beside the stored ones, with its Town Hall at level [hall] and these finished [towers].
     * The colony comes back with it. Check and store are one step. Throws like [create].
     */
    fun grow(colony: UUID, hall: Int, towers: Collection<TowerLand>): Colony

    /** Stores the style of the colony with this id. Throws like [create]. */
    fun restyle(colony: UUID, style: String)

    /** Of those who have died, by the id of their colony. */
    fun loadDeadNames(): Map<UUID, Set<String>>

    /** What the owner of each colony wants nobody to eat, by the id of the colony: names of items. */
    fun loadKeptFood(): Map<UUID, Set<String>>

    /** Nobody of the [colony] with this id is to eat [item], or they may again. The colony must be stored. Throws like [create]. */
    fun keepFood(colony: UUID, item: String, keep: Boolean)

    /** All or none. Their colonies must be stored. Throws like [create], as the next ones do. */
    fun add(colonists: List<Colonist>)

    /**
     * One that lives like this from the start, and can this: all of it or nothing. Null: that begins later. Its colony must be stored.
     * With [waitedAt], the id of a Town Hall, it was the traveler there: in the same step [Settings.TRAVELER] goes.
     */
    fun add(colonist: Colonist, life: Life, skills: Skills? = null, waitedAt: UUID? = null)

    /** It has died: everything that is known of it goes, and its name is one of the [loadDeadNames]. Nothing when it is not stored. */
    fun remove(colonist: Colonist)

    /** All or none, by the id of the colonist. Who is not stored is left out. */
    fun update(lives: Map<UUID, Life>)

    /** Both by the id of the colonist: all of it or nothing. Who is not stored is left out. */
    fun update(lives: Map<UUID, Life>, skills: Map<UUID, Skills>)

    /** Its colony must be stored. */
    fun add(building: Building)

    /**
     * Stores the state, the level and the time of the order of [building]. Only [changeOver] changes its place: when it is stored at another one than here,
     * nothing is written and this throws [PassingStorageException].
     */
    fun update(building: Building)

    /**
     * [old] and the [new] one that replaces it become what [graycolonycraft.building.changedOver] says: both or none. When one of them is stored with another
     * place, state or level than here, nothing is written and this throws [PassingStorageException]: something else was written on the way.
     */
    fun changeOver(old: Building, new: Building, at: Instant)

    /** What is known of it goes too. */
    fun remove(building: Building)

    /** What the workers of each building have been taught, by the id of the building: keys of recipes, the oldest first. */
    fun loadTaught(): Map<UUID, Set<String>>

    /** Who works in the [building] with this id knows [recipe] from now on, or no more. Nothing when the building is not stored. Throws like [create]. */
    fun teach(building: UUID, recipe: String, knows: Boolean)

    /** The ids of the buildings in which nothing is slaughtered. */
    fun loadNoSlaughter(): Set<UUID>

    /** Whether the [building] with this id slaughters from now on. Nothing when the building is not stored. Throws like [create]. */
    fun letSlaughter(building: UUID, on: Boolean)

    /** How many of each item each colony is to have in store, by the id of the colony, in the order in which the items came. */
    fun loadMinimumStock(): Map<UUID, Map<String, Int>>

    /** The [colony] with this id is to have [number] of [item] in store. 0: no certain number any more. The colony must be stored. Throws like [create]. */
    fun keepInStore(colony: UUID, item: String, number: Int)

    /** What is still to be brought, by the id of the building, the oldest first. */
    fun loadOrders(): Map<UUID, List<PostOrder>>

    /** One more for the [building] with this id, behind all others. Nothing when the building is not stored. Throws like [create]. */
    fun add(building: UUID, order: PostOrder)

    /** So many are [left] to come of the order with this id. With 0 it is gone. Nothing when it is not stored. Throws like [create]. */
    fun leave(order: UUID, left: Int)

    /** What is set in each building, by its id and the name of the setting. */
    fun loadBuildingSettings(): Map<UUID, Map<String, Int>>

    /** Null: it is as at first again. Nothing when the building is not stored. Throws like [create]. */
    fun setInBuilding(building: UUID, name: String, value: Int?)

    /** Where the guards of a tower stand, by the id of the tower. */
    fun loadHolds(): Map<UUID, BlockPosition>

    /** Null: they patrol again. Nothing when the building is not stored. Throws like [create]. */
    fun hold(building: UUID, at: BlockPosition?)

    /** What each player has set, by the id of the player and the name of the setting. */
    fun loadPlayerSettings(): Map<UUID, Map<String, Int>>

    /** Null: it is as at first again. Throws like [create]. */
    fun setForPlayer(player: UUID, name: String, value: Int?)

    /** Who has a rank in each colony: by the id of the colony, and then by that of the player. */
    fun loadMembers(): Map<UUID, Map<UUID, Member>>

    /** Null: the [player] is as everybody else in the [colony] with this id. The colony must be stored. Throws like [create]. */
    fun setMember(colony: UUID, player: UUID, member: Member?)

    /** What the owner of each colony has switched, by the id of the colony. */
    fun loadRights(): Map<UUID, Map<RightOfRank, Boolean>>

    /** Null: it is as at first again. The [colony] with this id must be stored. Throws like [create]. */
    fun setRight(colony: UUID, of: RightOfRank, allowed: Boolean?)

    /** The roads of all colonies, the oldest first. What this version cannot read is left out and stays as it is stored. */
    fun loadRoads(): StoredRoads

    /** With all its points, or nothing. Its colony must be stored. Throws like [create], as the next two do. */
    fun add(road: Road)

    /** Stores the kinds, the state and the time of the order of [road]. Its place never changes. Nothing when it is not stored. */
    fun update(road: Road)

    /** Its points go too. */
    fun remove(road: Road)
}
