package graycolonycraft.request

import graycolonycraft.building.Building
import graycolonycraft.colony.Colony
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Wanted
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.inventory.ItemStack

/** What fits into a menu of the game. */
private const val SLOTS = 54

/**
 * The page of the Town Hall's menu that says what is missing: first for the building that the builder is at, then what the features ask for,
 * then for the buildings that wait for the builder. It only looks, and loads no chunk. Server thread only.
 */
internal class Requests(private val shared: Shared) : Running {
    internal fun missing(colony: Colony): Wanted.Missing = shared.wanted.missing(colony)

    override fun menu(colony: Colony): List<MenuEntry> {
        val missing = missing(colony)
        val lines = when {
            missing.requests.isNotEmpty() -> listOf(line("Missing: ${missing.requests.size}", NamedTextColor.RED), line("Click to see what and for whom"))
            missing.unknown.isNotEmpty() -> listOf(line("Click to see what is not known"))
            missing.made.isNotEmpty() -> listOf(line("All that is missing is being made", NamedTextColor.GREEN), line("Click to see it"))
            else -> listOf(line("Nothing is missing", NamedTextColor.GREEN))
        }
        return listOf(
            MenuEntry(picture(Material.WRITABLE_BOOK, "Requests", lines)) { player ->
                shared.open(player, ClickMenu(player.server, "Requests", colony.owner) { page(colony, missing(colony)) })
            },
        )
    }

    private fun page(colony: Colony, missing: Wanted.Missing): List<MenuEntry> {
        val all = missing.requests.map { entry(colony, it) } + missing.made.map { (request, maker) -> made(request, maker) } + missing.unknown.map { MenuEntry(picture(Material.PAPER, "Not known", it.inLines())) }
        return when {
            all.isEmpty() -> listOf(MenuEntry(picture(Material.PAPER, "Nothing is missing", emptyList())))
            all.size <= SLOTS -> all
            else -> all.take(SLOTS - 1) + MenuEntry(picture(Material.PAPER, "And ${all.size - SLOTS + 1} more", emptyList()))
        }
    }

    private fun entry(colony: Colony, request: Request): MenuEntry {
        val hint = shared.running.firstNotNullOfOrNull { it.hintFor(colony, request) }
        val lines = listOf(line("Missing: ${request.count}", NamedTextColor.RED)) + "For ${request.who}".inLines() +
            hint?.words?.inLines().orEmpty().map { it.color(NamedTextColor.YELLOW) }
        return MenuEntry(pictureOf(request, lines), hint?.click)
    }

    private fun made(request: Request, maker: Building): MenuEntry =
        MenuEntry(pictureOf(request, "The ${shared.builds.title(maker)} makes ${request.count}".inLines().map { it.color(NamedTextColor.GREEN) } + "For ${request.who}".inLines()))

    private fun pictureOf(request: Request, lines: List<Component>): ItemStack {
        val type = Material.matchMaterial(request.item)?.takeIf { it.isItem }
        val name = request.item.replace('_', ' ').replaceFirstChar(Char::uppercase)
        return picture(type ?: Material.PAPER, name, lines).also { it.amount = request.count.coerceIn(1, it.maxStackSize) }
    }
}
