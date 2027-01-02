package graycolonycraft.craft

import graycolonycraft.building.Building
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Settings

/** What the owner has set at a building about what is over in the colony. At first it leaves all of that alone. Server thread only. */
internal open class UseUp(protected val colonies: ColonyService) {
    fun isOn(hut: Building): Boolean = colonies.settingIn(hut, Settings.USE_UP) == 1

    /** So many of each kind stay in the colony in any case. */
    fun above(hut: Building): Int = colonies.settingIn(hut, Settings.USE_UP_ABOVE) ?: AT_FIRST

    companion object {
        /** Four stacks. */
        const val AT_FIRST = 256

        /** More than any colony needs of one kind. */
        const val MOST = 6400
    }
}
