package graycolonycraft.fuel

import graycolonycraft.building.Building
import graycolonycraft.building.Counts
import graycolonycraft.building.Looks
import graycolonycraft.building.Together
import graycolonycraft.building.commonBuildingsOf
import graycolonycraft.building.counted
import graycolonycraft.building.some
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Right
import graycolonycraft.colony.StoreResult
import graycolonycraft.command.SWITCHED_OFF
import graycolonycraft.command.refuse
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Shared
import graycolonycraft.food.item
import graycolonycraft.food.worldOf
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.fuelTitle
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import graycolonycraft.placing.turnPage
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.entity.Player
import java.util.Locale

/** The page "Fuel" of a building with ovens: what may burn there. Each building has its own choice, see [Fuels]. */
internal class FuelPage(private val shared: Shared, private val fuels: Fuels) {
    /** The button that opens it. Who may not click on it reads here what burns. */
    fun entry(building: Building): MenuEntry {
        val lines = state(building) + line("Click to choose what may burn", NamedTextColor.YELLOW)
        return MenuEntry(picture(Material.COAL, TITLE, lines)) { open(it, building) }
    }

    private fun state(building: Building) = fuels.of(building).let { on ->
        if (on.isEmpty()) listOf(line("Nothing may burn here", NamedTextColor.RED)) else "May burn: ${on.inWords()}".inLines()
    }

    private fun open(player: Player, building: Building) {
        val colony = shared.builds.colonyOf(building)
        val there = there(colony)
        // The order stays as it is now, so that nothing moves away under the hand.
        val all = Fuel.all.sortedBy { if (fuels.stateOf(building, it) != Burns.NOTHING) 0 else if (there != null && there.count(it.type.item) > 0) 1 else 2 }
        val pages = all.chunked(A_PAGE)
        var shown = 0
        shared.open(player, ClickMenu(player.server, fuelTitle(shared.builds.title(building)), colony) {
            val now = there(colony)
            val head = state(building) + "Coal burns first, then charcoal, then what burns shortest.".inLines() + "Of all else, workers burn only what nobody needs.".inLines()
            listOf(MenuEntry(picture(Material.FURNACE, TITLE, head))) + pages[shown].map { entry(building, it, now) } + turnPage(shown, pages.size) { shown = it }
        })
    }

    /** What lies in the chests of all buildings, but for what is the owner's alone. Null: nobody can see that now. */
    private fun there(colony: Colony): Counts? = shared.worldOf(colony)?.let { world ->
        val looks = Looks()
        Together(shared.colonies.commonBuildingsOf(colony).flatMap { shared.stores.containersOf(world, it) }.map { it.counted(looks) })
    }

    private fun entry(building: Building, fuel: Fuel, there: Counts?): MenuEntry {
        val burns = fuels.stateOf(building, fuel)
        val next = fuels.after(fuel, burns)
        val state = when (burns) {
            Burns.EVERYTHING -> line("ON", NamedTextColor.GREEN)
            Burns.ONLY_CHARCOAL -> line("ON, but only to make charcoal", NamedTextColor.GREEN)
            Burns.NOTHING -> line("OFF", NamedTextColor.RED)
        }
        val click = when (next) {
            Burns.EVERYTHING -> "Click to switch it on"
            Burns.ONLY_CHARCOAL -> "Click to burn it only to make charcoal"
            Burns.NOTHING -> "Click to switch it off"
        }
        val lines = listOf(state, line(worth(fuel)), line("In all chests now: ${there?.count(fuel.type.item) ?: "not known"}")) +
            (if (fuel.type == Material.LAVA_BUCKET) listOf(line("The empty bucket is kept")) else emptyList()) + line(click, NamedTextColor.YELLOW)
        return MenuEntry(picture(fuel.type, fuel.type.item.replace('_', ' ').replaceFirstChar(Char::uppercase), lines)) { set(it, building, fuel, next) }
    }

    /** To what the picture has offered, whatever has been clicked since. */
    private fun set(player: Player, building: Building, fuel: Fuel, burns: Burns) {
        val colony = shared.colonies.where(player.uniqueId, Right.MANAGE, building.colony) ?: return player.refuse("This is no longer your colony.")
        if (shared.colonies.buildingsOf(colony).none { it.id == building.id }) return player.refuse("This building is no longer there.")
        fuels.set(building, fuel, burns) { result ->
            if (result == StoreResult.SWITCHED_OFF) player.refuse(SWITCHED_OFF)
            else if (result != StoreResult.STORED) player.refuse("That could not be saved, so nothing has changed for the ${fuel.type.item.replace('_', ' ')}.")
        }
    }

    internal companion object {
        const val TITLE = "Fuel"

        /** With the head and the arrow it is a full menu. */
        const val A_PAGE = 52

        /** How much one piece of [fuel] is worth in an oven. */
        fun worth(fuel: Fuel): String {
            val things = fuel.ticks.toDouble() / Fuel.IN_FURNACE
            if (things < 1) return "It takes ${fuel.piecesFor(1)} for one item"
            val number = String.format(Locale.ROOT, "%.1f", things).removeSuffix(".0")
            return "One is enough for ${if (number == "1") some(1, "item") else "$number items"}"
        }
    }
}
