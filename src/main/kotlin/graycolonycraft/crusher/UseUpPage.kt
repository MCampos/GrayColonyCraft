package graycolonycraft.crusher

import graycolonycraft.building.Building
import graycolonycraft.building.counted
import graycolonycraft.building.inOneList
import graycolonycraft.colony.Settings
import graycolonycraft.colony.StoreResult
import graycolonycraft.command.SWITCHED_OFF
import graycolonycraft.command.refuse
import graycolonycraft.craft.Recipe
import graycolonycraft.craft.many
import graycolonycraft.craft.words
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Purpose
import graycolonycraft.feature.Shared
import graycolonycraft.food.item
import graycolonycraft.food.worldOf
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import graycolonycraft.placing.useUpTitle
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.entity.Player
import kotlin.math.abs

/** The page of a Crusher about what is over in the colony: a switch, how much stays, and what is made out of the rest. */
internal class UseUpPage(private val shared: Shared, private val useUp: UseUp) {
    private val colonies = shared.colonies

    /** The button that opens it. Who may not click on it reads here how it is set. */
    fun entry(crusher: Building): MenuEntry {
        val state = if (!useUp.isOn(crusher)) listOf(line("OFF", NamedTextColor.RED))
        else listOf(line("ON", NamedTextColor.GREEN)) + "Makes ${useUp.goal(crusher).product.many} and keeps ${useUp.above(crusher)} of each kind".inLines()
        return MenuEntry(picture(Material.HOPPER, TITLE, state + line("Click to see and to change it", NamedTextColor.YELLOW))) { open(it, crusher) }
    }

    private fun open(player: Player, crusher: Building) {
        val colony = shared.builds.colonyOf(crusher)
        shared.open(player, ClickMenu(player.server, useUpTitle(shared.builds.title(crusher)), colony.owner) {
            listOf(now(crusher), switch(crusher), number(crusher)) + STEPS.map { change(crusher, it) } + CRUSHER.recipes.mapIndexed { i, recipe -> choice(crusher, i, recipe) }
        })
    }

    /** What it would take in this moment, by the same count that it goes by itself. */
    private fun now(crusher: Building): MenuEntry {
        val colony = shared.builds.colonyOf(crusher)
        val tally = shared.worldOf(colony)?.let { shared.goods.Tally(it, colony) }
        val there = tally?.let { all ->
            useUp.steps(crusher).reversed().associate { it.raw.item to all.free(crusher, it.raw, Purpose.SURPLUS, above = useUp.above(crusher)) / 2 * 2 }.filterValues { it > 0 }
        }
        val words = when {
            there == null -> "Not known now"
            there.isEmpty() -> "Nothing is over now"
            useUp.isOn(crusher) -> "To crush now: ${counted(there)}"
            else -> "It would crush now: ${counted(there)}"
        }
        val lines = "When nobody needs anything from here, the grinder crushes what the colony has too much of.".inLines() +
            "What is kept in store and what anybody asks for is left alone.".inLines() + words.inLines().map { it.color(NamedTextColor.GREEN) }
        return MenuEntry(picture(Material.HOPPER, TITLE, lines))
    }

    private fun switch(crusher: Building): MenuEntry {
        val isOn = useUp.isOn(crusher)
        val lines = listOf(line(if (isOn) "Click to switch it off" else "Click to switch it on", NamedTextColor.YELLOW))
        return MenuEntry(picture(if (isOn) Material.LIME_DYE else Material.GRAY_DYE, if (isOn) "ON" else "OFF", lines)) { set(it, crusher, Settings.USE_UP, if (isOn) 0 else 1) }
    }

    private fun number(crusher: Building): MenuEntry {
        val kinds = useUp.steps(crusher).reversed().map { it.raw.many }.inOneList()
        return MenuEntry(picture(Material.COBBLESTONE, "Keep ${useUp.above(crusher)} of each kind", "So much $kinds always stays in the colony.".inLines()))
    }

    private fun change(crusher: Building, by: Int): MenuEntry {
        val next = (useUp.above(crusher) + by).coerceIn(0, UseUp.MOST)
        val button = picture(if (by > 0) Material.LIME_DYE else Material.RED_DYE, if (by > 0) "$by more" else "${-by} less", listOf(line("Keep $next", NamedTextColor.YELLOW)))
        return MenuEntry(button.also { it.amount = abs(by).coerceAtMost(it.maxStackSize) }) { set(it, crusher, Settings.USE_UP_ABOVE, next) }
    }

    private fun choice(crusher: Building, index: Int, recipe: Recipe): MenuEntry {
        val isChosen = useUp.goal(crusher) === recipe
        val from = "Out of ${CRUSHER.recipes.take(index + 1).map { it.raw.many }.inOneList()}, 1 from 2 each time".inLines()
        val lines = from + if (isChosen) line("Chosen", NamedTextColor.GREEN) else line("Click to choose it", NamedTextColor.YELLOW)
        return MenuEntry(picture(recipe.product, "Make ${recipe.product.words}", lines)) { set(it, crusher, Settings.USE_UP_FOR, index) }
    }

    /** To what the picture has offered, whatever has been clicked since. It counts at once: the page that is drawn next shows it. */
    private fun set(player: Player, crusher: Building, name: String, value: Int) {
        val colony = colonies.ownedBy(player.uniqueId)?.takeIf { it.id == crusher.colony } ?: return player.refuse("This is no longer your colony.")
        val now = colonies.buildingsOf(colony).find { it.id == crusher.id } ?: return player.refuse("This building is no longer there.")
        colonies.setIn(now, name, value) { result ->
            if (result == StoreResult.SWITCHED_OFF) player.refuse(SWITCHED_OFF)
            else if (result != StoreResult.STORED) player.refuse("That could not be saved, so nothing has changed.")
        }
    }

    internal companion object {
        const val TITLE = "Use up what is over"
        private val STEPS = listOf(-256, -64, -16, 16, 64, 256)
    }
}
