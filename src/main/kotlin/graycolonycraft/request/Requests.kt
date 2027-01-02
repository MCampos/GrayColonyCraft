package graycolonycraft.request

import graycolonycraft.building.Building
import graycolonycraft.colony.Colony
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Wanted
import graycolonycraft.feature.isStock
import graycolonycraft.feature.readyOf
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
 * then for the buildings that wait for the builder, and behind all that what the owner has ordered for himself and what is kept in store. It only looks, and loads no chunk. Server thread only.
 */
internal class Requests(private val shared: Shared) : Running {
    override fun menu(colony: Colony): List<MenuEntry> {
        val missing = shared.wanted.answer(colony)
        val (needed, others) = missing.all.partition { it.request.isNeeded }
        val (wishes, stock) = others.partition { it.request.isWish }
        val open = needed.count { it.nobody > 0 }
        val lines = when {
            open > 0 -> listOf(line("Missing: $open", NamedTextColor.RED), line("Click to see what and for whom"))
            missing.unknown.isNotEmpty() -> listOf(line("Click to see what is not known"))
            needed.any { it.there.isNotEmpty() } -> listOf(line("All that is missing is there or being made", NamedTextColor.GREEN), line("Click to see it"))
            needed.isNotEmpty() -> listOf(line("All that is missing is being made", NamedTextColor.GREEN), line("Click to see it"))
            wishes.isNotEmpty() -> listOf(line("Nothing is missing", NamedTextColor.GREEN), line("Click to see what you have ordered"))
            stock.isNotEmpty() -> listOf(line("Nothing is missing", NamedTextColor.GREEN), line("Click to see what the store lacks"))
            else -> listOf(line("Nothing is missing", NamedTextColor.GREEN))
        }
        return listOf(
            MenuEntry(picture(Material.WRITABLE_BOOK, "Requests", lines)) { player ->
                shared.open(player, ClickMenu(player.server, "Requests", colony) { page(colony, shared.wanted.answer(colony)) })
            },
        )
    }

    private fun page(colony: Colony, missing: Wanted.Answer): List<MenuEntry> {
        val (needed, others) = missing.all.partition { it.request.isNeeded }
        val (wishes, stock) = others.partition { it.request.isWish }
        fun open(all: List<Wanted.Standing>) = all.filter { it.nobody > 0 }.map { entry(colony, it.request.with(it.nobody)) }
        fun underWay(all: List<Wanted.Standing>) = all.flatMap { one -> one.made.map { (maker, count) -> made(one.request.with(count), maker) } } + all.flatMap { ready(colony, it) }
        val all = open(needed) + underWay(needed) + missing.unknown.map { MenuEntry(picture(Material.PAPER, "Not known", it.inLines())) } + open(wishes) + underWay(wishes) + open(stock) + underWay(stock)
        return when {
            all.isEmpty() -> listOf(MenuEntry(picture(Material.PAPER, "Nothing is missing", emptyList())))
            all.size <= SLOTS -> all
            else -> all.take(SLOTS - 1) + MenuEntry(picture(Material.PAPER, "And ${all.size - SLOTS + 1} more", emptyList()))
        }
    }

    private fun entry(colony: Colony, request: Request): MenuEntry {
        val hint = shared.running.firstNotNullOfOrNull { it.hintFor(colony, request) }
        val head = when {
            request.isWish -> listOf(line("You ordered it"), line("Still to get: ${request.count}", NamedTextColor.YELLOW)) + "For ${request.who}".inLines()
            request.isStock -> listOf(line("Kept in store"), line("Still to get: ${request.count}", NamedTextColor.YELLOW))
            request.isForStore -> listOf(line("Still to get: ${request.count}", NamedTextColor.YELLOW)) + "For ${request.who}, to make what is kept in store".inLines()
            else -> listOf(line("Missing: ${request.count}", NamedTextColor.RED)) + "For ${request.who}".inLines()
        }
        val lines = head +
            hint?.words?.inLines().orEmpty().map { it.color(NamedTextColor.YELLOW) }
        return MenuEntry(pictureOf(request, lines), click = hint?.click)
    }

    /** Nobody has to do anything about it. */
    private fun ready(colony: Colony, one: Wanted.Standing): List<MenuEntry> = shared.readyOf(colony, one).map { where ->
        val lines = "${where.count} ${where.words}".inLines().map { it.color(NamedTextColor.GREEN) } + "For ${one.request.who}".inLines()
        MenuEntry(pictureOf(one.request.with(where.count), lines))
    }

    private fun made(request: Request, maker: Building): MenuEntry =
        MenuEntry(pictureOf(request, "The ${shared.builds.title(maker)} makes ${request.count}".inLines().map { it.color(NamedTextColor.GREEN) } + "For ${request.who}".inLines()))

    private fun pictureOf(request: Request, lines: List<Component>): ItemStack {
        val type = Material.matchMaterial(request.item)?.takeIf { it.isItem }
        val name = request.item.replace('_', ' ').replaceFirstChar(Char::uppercase)
        return picture(type ?: Material.PAPER, name, lines).also { it.amount = request.count.coerceIn(1, it.maxStackSize) }
    }
}
