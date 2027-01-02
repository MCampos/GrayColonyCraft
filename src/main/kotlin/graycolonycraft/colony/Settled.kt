package graycolonycraft.colony

import java.util.UUID

/**
 * The names of settings, see [ColonyService.settingIn] and [ColonyService.settingOf]. The database holds them: never rename one. A new one needs no step in
 * Migrations.kt. A switch is 0 or 1.
 */
object Settings {
    /** Of a building, a switch: it uses up what is over in the store, above [USE_UP_ABOVE]. */
    const val USE_UP = "use_up"

    /** Of a building: so many of an item stay in the store when [USE_UP] is on. */
    const val USE_UP_ABOVE = "use_up_above"

    /** Of a Crusher: what it makes out of what is over. 0 is gravel, 1 sand, and 2 clay. */
    const val USE_UP_FOR = "use_up_for"

    /** Of a Composter, a switch for each kind that could become bone meal: this and the name of the item, as in "composts minecraft:oak_sapling". */
    const val COMPOSTS = "composts "

    /** Of a building, a switch: its worker uses bone meal. */
    const val BONE_MEAL = "bone_meal"

    /** Of a Lumberjack's Hut, a switch: trees with a bee nest are cut down too. */
    const val CUT_BEE_NESTS = "cut_bee_nests"

    /** Of a building with ovens, a switch for each fuel: this and the name of the item, as in "burns minecraft:coal". */
    const val BURNS = "burns "

    /** Of a School, a switch: the children write on paper. */
    const val USE_PAPER = "use_paper"

    /** Of a School, for each child with a place there: this and the id of the child. The seat times 100, and the level of Intelligence that it came with. */
    const val PUPIL = "pupil "

    /** Of a Town Hall: the traveler who waits there, as [graycolonycraft.skill.Traveler.number]. */
    const val TRAVELER = "traveler"

    /** Of a building: up to this level it goes again by itself after a move, one level after another. */
    const val GOES_UP_TO = "goes_up_to"

    /** Of a player, a switch: buildings that are not finished are shown in outline. */
    const val OUTLINE = "outline"
}

/** What is still to be brought to a building: [left] pieces of [item], as in "minecraft:oak_log". This version may not know the item. */
data class PostOrder(val id: UUID, val item: String, val left: Int)

/**
 * Values by their owner and their name: what the storage has, and what is on its way there. The last change counts at once; one that could not be stored is
 * left out, whatever came after it. Server thread only.
 */
internal class Settled<V : Any>(stored: Map<UUID, Map<String, V>>) {
    private val stored = stored.toMutableMap()

    /** In the order of the calls. */
    private val underWay = mutableListOf<Change<V>>()

    /** Not a data class: the same may be on its way twice. */
    class Change<V : Any>(val owner: UUID, val name: String, val value: V?) {
        fun after(all: Map<String, V>): Map<String, V> = if (value == null) all - name else all + (name to value)
    }

    /** Everybody of whom something is stored. */
    val owners: Set<UUID> get() = stored.keys.toSet()

    fun of(owner: UUID): Map<String, V> {
        val all = stored[owner].orEmpty()
        return if (underWay.isEmpty()) all else underWay.filter { it.owner == owner }.fold(all) { before, change -> change.after(before) }
    }

    /** Null [value]: it goes. Give what comes back to [end] when the storage has answered. */
    fun begin(owner: UUID, name: String, value: V?): Change<V> = Change(owner, name, value).also(underWay::add)

    /** [counts]: it is stored, and its owner is still there. */
    fun end(change: Change<V>, counts: Boolean) {
        underWay -= change
        if (counts) stored[change.owner] = change.after(stored[change.owner].orEmpty())
    }

    fun forget(owner: UUID) {
        stored -= owner
    }
}
