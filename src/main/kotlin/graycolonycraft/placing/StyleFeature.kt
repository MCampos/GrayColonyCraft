package graycolonycraft.placing

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Style
import graycolonycraft.building.Styles
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Settings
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

/** Turns the outlines of unfinished buildings on or off for [player]. They come and go within a second. */
internal fun ColonyService.switchOutlines(player: Player) {
    val isOn = !seesOutlines(player.uniqueId)
    setFor(player.uniqueId, Settings.OUTLINE, if (isOn) 1 else 0) { result ->
        if (result == StoreResult.STORED) return@setFor
        player.refuse(if (result == StoreResult.FAILED) "This could not be saved, so nothing has changed. Please try again later." else SWITCHED_OFF)
    }
}

private class StylePage(private val shared: Shared) : Running {
    private val colonies = shared.colonies

    override fun menu(colony: Colony): List<MenuEntry> {
        val lines = listOf(line("Now: ${Styles.titleOf(colonies.styleOf(colony))}")) + "Changes the style in which new buildings are shown first.".inLines()
        return listOf(MenuEntry(picture(Material.PAINTING, PAGE, lines)) { player -> shared.open(player, page(colony)) })
    }

    /** On the page of a Builder's Hut: whether its owner sees what is still to be built. */
    override fun menuOf(building: Building): List<MenuEntry> {
        if (building.type != Blueprints.BUILDERS_HUT.name || building.replaces != null) return emptyList()
        val owner = shared.builds.colonyOf(building).owner
        val isOn = colonies.seesOutlines(owner)
        val lines = "Near your unfinished buildings you see the blocks that are still to come. Nobody else sees them.".inLines() +
            line(if (isOn) "Click to turn it off" else "Click to turn it on", NamedTextColor.YELLOW)
        return listOf(MenuEntry(picture(OUTLINE_ICON, outlineTitle(isOn), lines)) { player -> if (player.uniqueId == owner) colonies.switchOutlines(player) })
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
