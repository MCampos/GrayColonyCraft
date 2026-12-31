package graycolonycraft.growth

import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.StoreResult
import graycolonycraft.home.bedsOf
import java.util.UUID

/** However many beds there are. */
internal const val MOST_COLONISTS = 40

/**
 * The only way into a colony that stands. It keeps the limit: whoever joins is let in one after the other, so that two at the same moment
 * cannot both take the last place. Server thread only.
 */
internal class Newcomers(private val colonies: ColonyService) {
    /** By the id of the colony: somebody is on the way to the storage. */
    private val joining = mutableSetOf<UUID>()

    /** As many as there are beds, but never less than a new colony has. */
    fun limitOf(colony: Colony): Int = colonies.bedsOf(colony).all.coerceIn(Colonist.FIRST, MOST_COLONISTS)

    fun isBusy(colony: Colony): Boolean = colony.id in joining

    fun hasRoom(colony: Colony): Boolean = colonies.colonistsOf(colony).size < limitOf(colony)

    /** Whether there is a bed that nobody needs, and room. */
    fun hasBed(colony: Colony): Boolean = hasRoom(colony) && colonies.bedsOf(colony).free > 0

    /**
     * One more for [colony]. False, and nothing happens, when it is full or somebody else is joining just now. Otherwise [answer] runs on the
     * server thread, with null when nobody has come. [failed] as in [ColonyService.settle].
     */
    fun join(colony: Colony, child: Boolean, failed: (StoreResult) -> Unit = {}, answer: (Colonist?) -> Unit): Boolean {
        if (isBusy(colony) || !hasRoom(colony)) return false
        joining += colony.id
        colonies.settle(colony, child, failed) { new ->
            joining -= colony.id
            answer(new)
        }
        return true
    }
}
