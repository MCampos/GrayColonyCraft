package graycolonycraft.crusher

import graycolonycraft.building.Building
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Settings
import graycolonycraft.craft.Recipe

/** What the owner has set at a Crusher about what is over in the colony. At first it leaves all of that alone. Server thread only. */
internal class UseUp(private val colonies: ColonyService) {
    fun isOn(crusher: Building): Boolean = colonies.settingIn(crusher, Settings.USE_UP) == 1

    /** So many of each kind stay in the colony in any case. */
    fun above(crusher: Building): Int = colonies.settingIn(crusher, Settings.USE_UP_ABOVE) ?: AT_FIRST

    /** What is made out of it in the end: gravel, when nothing else is chosen. */
    fun goal(crusher: Building): Recipe = CRUSHER.recipes.let { it.getOrNull(colonies.settingIn(crusher, Settings.USE_UP_FOR) ?: 0) ?: it.first() }

    /** All that leads to the [goal], the last step first. */
    fun steps(crusher: Building): List<Recipe> = CRUSHER.recipes.let { it.take(it.indexOf(goal(crusher)) + 1).reversed() }

    companion object {
        /** Four stacks. */
        const val AT_FIRST = 256

        /** More than any colony needs of one kind. */
        const val MOST = 6400
    }
}
