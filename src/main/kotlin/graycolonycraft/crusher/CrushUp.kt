package graycolonycraft.crusher

import graycolonycraft.building.Building
import graycolonycraft.building.counted
import graycolonycraft.building.inOneList
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Settings
import graycolonycraft.craft.Recipe
import graycolonycraft.craft.UseUp
import graycolonycraft.craft.UseUpPage
import graycolonycraft.craft.many
import graycolonycraft.craft.words
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Purpose
import graycolonycraft.feature.Shared
import graycolonycraft.food.item
import graycolonycraft.food.worldOf
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material

/** What a Crusher makes out of what is over. */
internal class CrushUp(colonies: ColonyService) : UseUp(colonies) {
    /** What is made out of it in the end: gravel, when nothing else is chosen. */
    fun goal(crusher: Building): Recipe = CRUSHER.outOfSurplus.let { it.getOrNull(colonies.settingIn(crusher, Settings.USE_UP_FOR) ?: 0) ?: it.first() }

    /** All that leads to the [goal], the last step first. */
    fun steps(crusher: Building): List<Recipe> = CRUSHER.outOfSurplus.let { it.take(it.indexOf(goal(crusher)) + 1).reversed() }
}

/** The page for it: it has one button more for each thing that can be made. */
internal class CrushUpPage(private val shared: Shared, private val useUp: CrushUp) : UseUpPage(shared, useUp) {
    override fun summary(hut: Building) = "Makes ${useUp.goal(hut).product.many} and keeps ${useUp.above(hut)} of each kind"

    override val about = "When nobody needs anything from here, the grinder crushes what the colony has too much of."

    override fun now(hut: Building): String {
        val colony = shared.builds.colonyOf(hut)
        val tally = shared.worldOf(colony)?.let { shared.goods.Tally(it, colony) } ?: return UNKNOWN
        val there = useUp.steps(hut).reversed().associate { it.raw.item to tally.free(hut, it.raw, Purpose.SURPLUS, above = useUp.above(hut)) / 2 * 2 }.filterValues { it > 0 }
        return if (there.isEmpty()) NOTHING else if (useUp.isOn(hut)) "To crush now: ${counted(there)}" else "It would crush now: ${counted(there)}"
    }

    override val example = Material.COBBLESTONE

    override fun stays(hut: Building) = "So much ${useUp.steps(hut).reversed().map { it.raw.many }.inOneList()} always stays in the colony."

    override fun more(hut: Building): List<MenuEntry> = CRUSHER.outOfSurplus.mapIndexed { i, recipe -> choice(hut, i, recipe) }

    private fun choice(crusher: Building, index: Int, recipe: Recipe): MenuEntry {
        val isChosen = useUp.goal(crusher) === recipe
        val from: List<Component> = "Out of ${CRUSHER.outOfSurplus.take(index + 1).map { it.raw.many }.inOneList()}, 1 from 2 each time".inLines()
        val lines = from + if (isChosen) line("Chosen", NamedTextColor.GREEN) else line("Click to choose it", NamedTextColor.YELLOW)
        return MenuEntry(picture(recipe.product, "Make ${recipe.product.words}", lines)) { set(it, crusher, Settings.USE_UP_FOR, index) }
    }
}
