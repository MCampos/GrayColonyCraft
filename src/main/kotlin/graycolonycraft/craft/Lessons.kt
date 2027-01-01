package graycolonycraft.craft

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.counted
import graycolonycraft.building.hasSeveral
import graycolonycraft.building.inOneList
import graycolonycraft.building.namesFor
import graycolonycraft.colony.Colony
import graycolonycraft.colony.StoreResult
import graycolonycraft.command.refuse
import graycolonycraft.feature.Call
import graycolonycraft.feature.Hint
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Request
import graycolonycraft.feature.Shared
import graycolonycraft.food.item
import graycolonycraft.mine.workingLevel
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import graycolonycraft.placing.recipesTitle
import graycolonycraft.placing.turnPage
import graycolonycraft.warehouse.WAREHOUSE
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.entity.Player

/** What the owner teaches the worker of a [trade]: its page in the menu of the Town Hall, and what he reads elsewhere when something wanted is not taught. */
internal class Lessons(private val shared: Shared, private val trade: Trade) {
    private val colonies = shared.colonies
    private val demand = Demand.of(shared)

    private fun Building.title() = shared.builds.title(this)

    private fun roomIn(hut: Building) = trade.roomAt(hut.workingLevel)

    // ---- Its page

    /** Of the only hut of the trade, or of all of them: that one opens a page with one for each. */
    fun entry(colony: Colony): MenuEntry? {
        val huts = demand.hutsOf(colony, trade)
        if (huts.size < 2) return huts.firstOrNull()?.let { entry(colony, it) }
        val title = recipesTitle(Blueprints.all[trade.type]?.title ?: trade.type)
        val untaught = demand.hutToTeach(colony, trade)?.let { demand.untaught(colony, trade, it) }.orEmpty().map { it.product }
        val lines = "Each of the ${huts.size} makes what you have taught it there".inLines() +
            (if (untaught.isEmpty()) emptyList() else "Needed, but not taught: ${untaught.inWords()}".inLines().map { it.color(NamedTextColor.RED) }) +
            line("Click to choose one", NamedTextColor.YELLOW)
        return MenuEntry(picture(trade.job.icon, title, lines)) { player ->
            shared.open(player, ClickMenu(player.server, title, colony.owner) { demand.hutsOf(colony, trade).map { entry(colony, it) } })
        }
    }

    fun entry(colony: Colony, hut: Building): MenuEntry {
        val untaught = demand.untaught(colony, trade, hut).map { it.product }
        val lines = listOf(line("Taught: ${colonies.taughtIn(hut).size} of ${roomIn(hut)}")) +
            (if (untaught.isEmpty()) emptyList() else "Needed, but not taught: ${untaught.inWords()}".inLines().map { it.color(NamedTextColor.RED) }) +
            line("Click to teach recipes", NamedTextColor.YELLOW)
        return MenuEntry(picture(trade.job.icon, "${hut.title()}: recipes", lines)) { open(it, colony, hut) }
    }

    private fun open(player: Player, colony: Colony, hut: Building) {
        val wanted = demand.of(colony).flatMap(trade::recipesFor).filter { it.precious == null }.toSet()
        val taught = colonies.taughtIn(hut)
        // The order stays as it is now, so that nothing moves away under the hand.
        val all = trade.recipes.sortedBy { if (it in wanted) 0 else if (it.key in taught) 1 else 2 }
        val pages = all.chunked(A_PAGE)
        var shown = 0
        shared.open(player, ClickMenu(player.server, recipesTitle(hut.title()), colony.owner) {
            val head = "Workers here only make what you have taught them, and only when somebody needs it. The next level has room for twice as many recipes.".inLines()
            val more = if (pages.size > 1) turnPage(shown, pages.size) { shown = it } else null
            listOf(MenuEntry(picture(trade.job.icon, "Taught: ${colonies.taughtIn(hut).size} of ${roomIn(now(hut) ?: hut)}", head))) +
                pages[shown].map { entry(colony, hut, it, it in wanted) } + listOfNotNull(more)
        })
    }

    private fun entry(colony: Colony, hut: Building, recipe: Recipe, isWanted: Boolean): MenuEntry {
        val house = if (colonies.hasSeveral(colony, WAREHOUSE)) "the Warehouses" else "the Warehouse"
        val isTaught = recipe.key in colonies.taughtIn(hut)
        val from = recipe.needs.map(::nameOf).inOneList()
        val lines = "Makes ${recipe.makes} from $from".inLines() + recipe.precious?.let { "Uses up $it from $house and the huts" }.orEmpty().inLines().map { it.color(NamedTextColor.RED) } + listOfNotNull(
            if (recipe.from > 1) line("From level ${recipe.from} on") else null,
            if (isWanted) line("Needed now", NamedTextColor.GOLD) else null,
            if (isTaught) line("Taught. Click to forget it", NamedTextColor.GREEN) else line("Not taught. Click to teach it", NamedTextColor.YELLOW),
        )
        return MenuEntry(picture(recipe.product, recipe.product.words.replaceFirstChar(Char::uppercase), lines)) { player ->
            if (isTaught) colonies.unlearn(hut, recipe.key) { answer(player, it, recipe) } else teach(player, hut, recipe)
        }
    }

    /** As in "8 planks of one kind" and "1 coal or charcoal". */
    private fun nameOf(need: Need): String {
        val items = need.any.map { it.item }
        val end = items.first().substringAfterLast('_')
        if (items.size > 4 && items.all { it.endsWith(end) }) return "${counted(need.count, end)} of ${if (need.count == 1) "any" else "one"} kind"
        return "${need.count} ${items.map { namesFor(need.count, it) }.inOneList("or")}"
    }

    // ---- Teaching

    private fun now(hut: Building): Building? = colonies.all().find { it.id == hut.colony }?.let(colonies::buildingsOf)?.find { it.id == hut.id && it.isInUse }

    private fun teach(player: Player, hut: Building, recipe: Recipe) {
        val now = now(hut) ?: return player.refuse("That building is no longer in use.")
        val taught = colonies.taughtIn(now)
        if (recipe.key in taught) return
        if (now.workingLevel < recipe.from) return player.refuse("The ${now.title()} has to be at level ${recipe.from} to make ${recipe.product.many}.")
        if (taught.size >= roomIn(now)) return player.refuse("The ${now.title()} knows ${taught.size} recipes and has no room for more. Make it forget one, or upgrade it.")
        colonies.teach(now, recipe.key) { answer(player, it, recipe) }
    }

    private fun answer(player: Player, result: StoreResult, recipe: Recipe) {
        if (result != StoreResult.STORED) player.refuse("That could not be saved, so nothing has changed for the recipe for ${recipe.product.many}.")
    }

    // ---- What is wanted and not taught

    /** Null: this trade does not make it, or it has been taught. */
    fun hintFor(colony: Colony, request: Request): Hint? {
        val hut = demand.hutToTeach(colony, trade) ?: return null
        val recipe = demand.toTeachFor(trade, request, demand.taughtIn(colony, trade)) ?: return null
        val what = recipe.product.many
        return if (colonies.taughtIn(hut).size >= roomIn(hut)) Hint("The ${hut.title()} has no room for the recipe for $what. Click to make it forget another one.") { open(it, colony, hut) }
        else Hint("Nobody has taught the ${hut.title()} to make $what. Click to teach it.") { teach(it, hut, recipe) }
    }

    /** Something is made here out of [type], and whoever could make that has not been taught it. */
    fun hintBehind(colony: Colony, type: Material): Hint? {
        val maker = demand.makerOf(colony, type.item)?.first ?: return null
        val hint = Lessons(shared, maker).hintFor(colony, Request(type.item, 1, "")) ?: return null
        return Hint("It is made from ${type.many}. ${hint.words}", hint.click)
    }

    fun callFor(colony: Colony, hut: Building): Call? {
        val title = hut.title()
        // The board asks often, and nobody minds some seconds.
        val untaught = demand.untaught(colony, trade, hut, age = 5 * Demand.SECOND).map { it.product }
        if (untaught.isNotEmpty()) return Call("$title: teach it", "Nobody has taught the $title what the colony needs: ${untaught.inWords()}.", "Teach it at its sign or at the Town Hall")
        return if (colonies.taughtIn(hut).isEmpty()) Call("$title: no recipe", "The $title does not know any recipes yet.", "Teach it at its sign or at the Town Hall", stops = false) else null
    }

    private companion object {
        /** With the head and the arrow it is a full menu. */
        const val A_PAGE = 52
    }
}
