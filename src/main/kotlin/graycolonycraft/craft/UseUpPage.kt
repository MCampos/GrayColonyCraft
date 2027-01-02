package graycolonycraft.craft

import graycolonycraft.building.Building
import graycolonycraft.colony.Right
import graycolonycraft.colony.Settings
import graycolonycraft.colony.StoreResult
import graycolonycraft.command.SWITCHED_OFF
import graycolonycraft.command.refuse
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Shared
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import graycolonycraft.placing.useUpTitle
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.entity.Player
import kotlin.math.abs

/** The page of a building about what is over in the colony: a switch, how much stays, and what belongs to this kind of building, see [more]. */
internal abstract class UseUpPage(private val shared: Shared, private val useUp: UseUp) {
    private val colonies = shared.colonies

    /** How it is set at [hut], in a sentence, while it is on. */
    protected abstract fun summary(hut: Building): String

    /** What its worker does, in a sentence. */
    protected abstract val about: String

    /** What he would take from [hut] in this moment, by the same count that he goes by himself. */
    protected abstract fun now(hut: Building): String

    /** The picture of what always stays, and a sentence about it. */
    protected abstract val example: Material
    protected abstract fun stays(hut: Building): String

    /** The buttons behind those that all such pages have. */
    protected abstract fun more(hut: Building): List<MenuEntry>

    /** The button that opens it. Who may not click on it reads here how it is set. */
    fun entry(hut: Building): MenuEntry {
        val state = if (!useUp.isOn(hut)) listOf(line("OFF", NamedTextColor.RED)) else listOf(line("ON", NamedTextColor.GREEN)) + summary(hut).inLines()
        return MenuEntry(picture(Material.HOPPER, TITLE, state + line("Click to see and to change it", NamedTextColor.YELLOW))) { open(it, hut) }
    }

    protected fun open(player: Player, hut: Building) {
        val colony = shared.builds.colonyOf(hut)
        shared.open(player, ClickMenu(player.server, useUpTitle(shared.builds.title(hut)), colony) {
            listOf(head(hut), switch(hut), number(hut)) + STEPS.map { change(hut, it) } + more(hut)
        })
    }

    private fun head(hut: Building): MenuEntry {
        val lines = about.inLines() + "What is kept in store and what anybody asks for is left alone.".inLines() + now(hut).inLines().map { it.color(NamedTextColor.GREEN) }
        return MenuEntry(picture(Material.HOPPER, TITLE, lines))
    }

    private fun switch(hut: Building): MenuEntry {
        val isOn = useUp.isOn(hut)
        val lines = listOf(line(if (isOn) "Click to switch it off" else "Click to switch it on", NamedTextColor.YELLOW))
        return MenuEntry(picture(if (isOn) Material.LIME_DYE else Material.GRAY_DYE, if (isOn) "ON" else "OFF", lines)) { set(it, hut, Settings.USE_UP, if (isOn) 0 else 1) }
    }

    private fun number(hut: Building): MenuEntry =
        MenuEntry(picture(example, "Keep ${useUp.above(hut)} of each kind", stays(hut).inLines()))

    private fun change(hut: Building, by: Int): MenuEntry {
        val next = (useUp.above(hut) + by).coerceIn(0, UseUp.MOST)
        val button = picture(if (by > 0) Material.LIME_DYE else Material.RED_DYE, if (by > 0) "$by more" else "${-by} less", listOf(line("Keep $next", NamedTextColor.YELLOW)))
        return MenuEntry(button.also { it.amount = abs(by).coerceAtMost(it.maxStackSize) }) { set(it, hut, Settings.USE_UP_ABOVE, next) }
    }

    /** To what the picture has offered, whatever has been clicked since. It counts at once: the page that is drawn next shows it. Null: as at first. */
    protected fun set(player: Player, hut: Building, name: String, value: Int?) {
        val colony = colonies.where(player.uniqueId, Right.MANAGE, hut.colony) ?: return player.refuse("This is no longer your colony.")
        val now = colonies.buildingsOf(colony).find { it.id == hut.id } ?: return player.refuse("This building is no longer there.")
        colonies.setIn(now, name, value) { result ->
            if (result == StoreResult.SWITCHED_OFF) player.refuse(SWITCHED_OFF)
            else if (result != StoreResult.STORED) player.refuse("That could not be saved, so nothing has changed.")
        }
    }

    internal companion object {
        const val TITLE = "Use up what is over"
        const val UNKNOWN = "Not known now"
        const val NOTHING = "Nothing is over now"
        private val STEPS = listOf(-256, -64, -16, 16, 64, 256)
    }
}
