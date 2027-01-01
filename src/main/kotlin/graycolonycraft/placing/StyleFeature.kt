package graycolonycraft.placing

import graycolonycraft.building.Style
import graycolonycraft.building.Styles
import graycolonycraft.colony.Colony
import graycolonycraft.colony.StoreResult
import graycolonycraft.command.SWITCHED_OFF
import graycolonycraft.command.refuse
import graycolonycraft.feature.Feature
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.entity.Player

private const val PAGE = "Building style"

/** The page in the menu of the Town Hall with the style that the owner is offered first, see [Placing]. */
internal object StyleFeature : Feature {
    override fun start(shared: Shared): Running = StylePage(shared)
}

private class StylePage(private val shared: Shared) : Running {
    private val colonies = shared.colonies

    override fun menu(colony: Colony): List<MenuEntry> {
        val lines = listOf(line("Now: ${Styles.titleOf(colonies.styleOf(colony))}")) + "Changes the style in which new buildings are shown first.".inLines()
        return listOf(MenuEntry(picture(Material.PAINTING, PAGE, lines)) { player -> shared.open(player, page(colony)) })
    }

    private fun page(colony: Colony) = ClickMenu(shared.plugin.server, PAGE, colony.owner) { Styles.offered().map { entry(colony, it) } }

    private fun entry(colony: Colony, style: Style): MenuEntry {
        val isPicked = colonies.styleOf(colony) == style.id
        val state = if (isPicked) line("The style of your colony", NamedTextColor.GREEN) else line("Click to pick it", NamedTextColor.YELLOW)
        val lines = "New buildings are shown in this style first. Existing buildings keep theirs, even when they are upgraded.".inLines() + state
        return MenuEntry(picture(Material.matchMaterial(style.block)!!, style.title, lines)) { player -> pick(player, colony, style) }
    }

    private fun pick(player: Player, shown: Colony, style: Style) {
        // It may have changed since the picture was drawn.
        val colony = colonies.ownedBy(player.uniqueId)?.takeIf { it.id == shown.id } ?: return player.refuse("This is no longer your colony.")
        if (colonies.styleOf(colony) == style.id) return
        colonies.restyle(colony, style.id) { result ->
            // The one who is there now: after leaving and coming back it is another object.
            val now = shared.plugin.server.getPlayer(colony.owner) ?: return@restyle
            when (result) {
                StoreResult.STORED -> {
                    val words = "New buildings are now shown in the style ${style.title} first. Existing buildings keep theirs."
                    now.sendMessage(text(words, NamedTextColor.GREEN))
                }
                StoreResult.FAILED -> now.refuse("The style could not be saved, so nothing has changed. Please try again later.")
                StoreResult.SWITCHED_OFF -> now.refuse(SWITCHED_OFF)
            }
            if ((now.openInventory.topInventory.holder as? ClickMenu)?.title == PAGE) shared.open(now, page(colony))
        }
    }
}
