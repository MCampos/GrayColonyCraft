package graycolonycraft.postbox

import graycolonycraft.building.Building
import graycolonycraft.building.manyOf
import graycolonycraft.colony.Colony
import graycolonycraft.colony.PostOrder
import graycolonycraft.colony.StoreResult
import graycolonycraft.command.refuse
import graycolonycraft.craft.Demand
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Purpose
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Wanted
import graycolonycraft.feature.readyOf
import graycolonycraft.food.item
import graycolonycraft.food.worldOf
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import graycolonycraft.placing.turnPage
import graycolonycraft.warehouse.hasWhole
import graycolonycraft.warehouse.warehousesOf
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import java.util.UUID
import kotlin.math.abs

/**
 * The page of a box: what the Warehouses hold, what could be made, and what is ordered already. Everybody can read it, and only the owner's clicks do something.
 * Only plain items are offered, no tools, weapons or armor. Everything is asked anew when it is drawn. It loads no chunk. Server thread only.
 */
internal class PostboxPage(private val shared: Shared) {
    private val colonies = shared.colonies
    private val demand get() = Demand.of(shared)

    private enum class View { STORE, OTHERS, ORDERS }

    /** Where he is. */
    private class State {
        var view = View.STORE
        var page = 0

        /** The item that he is about to order, and how many. */
        var chosen: Material? = null
        var number = 1

        /** The order that the last click wanted to cancel. The next one on it confirms that. */
        var cancels: UUID? = null
        var cancelsAt = 0

        fun show(next: View) {
            view = next
            page = 0
            cancels = null
        }

        fun choose(type: Material) {
            chosen = type
            number = 1
        }
    }

    fun open(player: Player, colony: Colony, box: Building) {
        val state = State()
        val own = { item: ItemStack -> { who: Player -> pick(who, state, item) } }
        shared.open(player, ClickMenu(player.server, shared.builds.title(box), colony.owner, own) {
            val chosen = state.chosen
            when {
                colonies.buildingsOf(colony).none { it.id == box.id } -> listOf(MenuEntry(picture(Material.PAPER, "This box is no longer there", emptyList())))
                chosen != null -> numberOf(colony, box, state, chosen)
                state.view == View.ORDERS -> orders(colony, box, state)
                else -> items(colony, box, state)
            }
        })
    }

    // ---- What there is, and what could be made

    /** All plain items in the Warehouses, the most first. Null: there is none, or not all of it is loaded. */
    private fun inStore(colony: Colony): Map<Material, Int>? {
        val world = shared.worldOf(colony) ?: return null
        val houses = colonies.warehousesOf(colony)
        if (houses.isEmpty() || !houses.all(world::hasWhole)) return null
        return houses.flatMap { shared.stores.containersOf(world, it) }.flatMap { it.contents().entries }.filter { it.key.maxDurability <= 0 }
            .groupBy({ it.key }, { it.value }).mapValues { (_, counts) -> counts.sum() }.toList().sortedWith(compareBy({ -it.second }, { it.first.item })).toMap(LinkedHashMap())
    }

    private fun items(colony: Colony, box: Building, state: State): List<MenuEntry> {
        val store = inStore(colony)
        val ordered = colonies.orderedIn(box)
        val open = colonies.ordersIn(box).size
        val orders = MenuEntry(picture(Material.WRITABLE_BOOK, "Your orders", listOf(line("Open: $open of $MOST_ORDERS"), CLICK_TO_SEE))) { state.show(View.ORDERS) }
        val isStore = state.view == View.STORE
        val other = if (isStore) MenuEntry(picture(Material.CRAFTING_TABLE, "Not in store", "What your crafters can make for you.".inLines() + CLICK_TO_SEE)) { state.show(View.OTHERS) }
        else MenuEntry(picture(Material.BARREL, "In store", "What lies in your Warehouses.".inLines() + CLICK_TO_SEE)) { state.show(View.STORE) }
        val help = MenuEntry(picture(Material.PAPER, "How to order", "Click an item here or in your inventory, then say how many.".inLines() + "A courier brings them to this box.".inLines()))
        val all = if (isStore) store.orEmpty().map { (type, count) ->
            entry(state, type, count, listOf(line("In store: $count", NamedTextColor.GREEN)), ordered)
        } else demand.products(colony).filterKeys { it.maxDurability <= 0 && it.isItem && it !in store.orEmpty() }.toList().sortedByDescending { it.second }.map { (type, isTaught) ->
            entry(state, type, 1, if (isTaught) listOf(line("Your crafters can make it", NamedTextColor.GREEN)) else "Nobody has been taught to make it yet".inLines(), ordered)
        }
        val nothing = when {
            all.isNotEmpty() -> emptyList()
            !isStore -> listOf(note("Nothing else can be made", "Crafters such as the Sawmill make things for you."))
            store == null && colonies.warehousesOf(colony).isEmpty() -> listOf(note("No Warehouse", "Couriers bring things out of a Warehouse. Build one first."))
            store == null -> listOf(note("Not known now", "Not all of your Warehouses are loaded."))
            else -> listOf(note("Nothing is in store", "There are no plain items in your Warehouses."))
        }
        val pages = all.chunked(A_PAGE).ifEmpty { listOf(nothing) }
        state.page = state.page.coerceIn(pages.indices)
        return listOf(orders, other, help) + pages[state.page] + if (pages.size > 1) listOf(turnPage(state.page, pages.size) { state.page = it }) else emptyList()
    }

    private fun note(title: String, words: String) = MenuEntry(picture(Material.PAPER, title, words.inLines()))

    private fun entry(state: State, type: Material, count: Int, about: List<Component>, ordered: Map<Material, Int>): MenuEntry {
        val lines = about + listOfNotNull(ordered[type]?.let { line("Ordered: $it", NamedTextColor.YELLOW) }, line("Click to order some", NamedTextColor.YELLOW))
        return MenuEntry(pictureOf(type, count, lines)) { state.choose(type) }
    }

    private fun pictureOf(type: Material, number: Int, lines: List<Component>) =
        picture(type, nameOf(type), lines).also { it.amount = number.coerceIn(1, it.maxStackSize) }

    private fun nameOf(type: Material) = type.item.replace('_', ' ').replaceFirstChar(Char::uppercase)

    /** One like an [item] of his own, which stays with him. */
    private fun pick(player: Player, state: State, item: ItemStack) {
        val type = item.type
        when {
            type.maxDurability > 0 -> player.refuse("Tools, weapons and armor cannot be ordered here.")
            !item.isSimilar(ItemStack.of(type)) -> player.refuse("Only plain items can be ordered: nothing with a name, an enchantment or something inside.")
            else -> state.choose(type)
        }
    }

    // ---- How many

    private fun numberOf(colony: Colony, box: Building, state: State, type: Material): List<MenuEntry> {
        // What the whole box holds of it.
        val most = SLOTS * type.maxStackSize
        state.number = state.number.coerceIn(1, most)
        fun change(by: Int): MenuEntry {
            // From the first one a whole stack, and not one more.
            val next = (if (state.number == 1 && by > 1) by else state.number + by).coerceIn(1, most)
            val button = picture(if (by > 0) Material.LIME_DYE else Material.RED_DYE, if (by > 0) "$by more" else "${-by} less", listOf(line("Order $next", NamedTextColor.YELLOW)))
            return MenuEntry(button.also { it.amount = abs(by) }) { state.number = next }
        }
        val store = inStore(colony)?.let { it[type] ?: 0 }
        val lines = listOf(line("In store: ${store ?: "not known"}"), line("You order: ${state.number}", NamedTextColor.YELLOW))
        val order = picture(Material.LIME_CONCRETE, "Order ${state.number}", "A courier brings them to this box.".inLines() + line("Click to order", NamedTextColor.YELLOW))
        return listOf(MenuEntry(pictureOf(type, state.number, lines))) + STEPS.map(::change) + MenuEntry(order) { player ->
            if (order(player, colony, box, type, state.number)) state.chosen = null
        } + MenuEntry(picture(Material.ARROW, "Back", emptyList())) { state.chosen = null }
    }

    /** It counts at once: the page that is drawn next shows it. False: it is not ordered, and the player has read why. */
    private fun order(player: Player, colony: Colony, box: Building, type: Material, number: Int): Boolean {
        val refusal = when {
            colonies.buildingsOf(colony).none { it.id == box.id } -> "This box is no longer there."
            colonies.ordersIn(box).size >= MOST_ORDERS -> "This box already has $MOST_ORDERS open orders. Cancel one, or wait until something has come."
            else -> null
        }
        if (refusal != null) {
            player.refuse(refusal)
            return false
        }
        colonies.order(box, type.key.toString(), number) { result ->
            if (result != StoreResult.STORED) player.refuse("That could not be saved, so the ${manyOf(type.item)} are not ordered.")
        }
        return true
    }

    // ---- What is ordered

    private fun orders(colony: Colony, box: Building, state: State): List<MenuEntry> {
        val why = Reasons(colony, box)
        val all = colonies.ordersIn(box)
        val back = MenuEntry(picture(Material.ARROW, "Back", emptyList())) { state.show(View.STORE) }
        if (all.isEmpty()) return listOf(back, note("No orders", "Everything you ordered has come."))
        return listOf(back) + all.map { entry(box, state, it, why) }
    }

    private fun entry(box: Building, state: State, order: PostOrder, why: Reasons): MenuEntry {
        val type = order.type
        val click = if (state.cancels == order.id) line("Click again to cancel it", NamedTextColor.RED) else line("Click to cancel it", NamedTextColor.YELLOW)
        val lines = listOf(line("Still to come: ${order.left}", NamedTextColor.YELLOW)) + (type?.let(why::of) ?: "This version of the game does not know it, so nobody can bring it.".inLines()) + click
        val image = if (type != null) pictureOf(type, order.left, lines) else picture(Material.PAPER, order.item, lines)
        return MenuEntry(image) { player ->
            val now = shared.plugin.server.currentTick
            if (state.cancels != order.id) {
                state.cancels = order.id
                state.cancelsAt = now
            } else if (now - state.cancelsAt >= DOUBLE_CLICK_TICKS) {
                state.cancels = null
                colonies.cancel(box, order) { result -> if (result != StoreResult.STORED) player.refuse("That could not be saved, so the order goes on.") }
            }
        }
    }

    /** Why things ordered into [box] have not come yet, as it is at this moment. It looks at the chests only when it is asked. */
    private inner class Reasons(private val colony: Colony, private val box: Building) {
        private val world = shared.worldOf(colony)
        private val standing: Map<String, Wanted.Standing> by lazy(LazyThreadSafetyMode.NONE) {
            shared.wanted.answer(colony, age = ANSWER_AGE).all.filter { it.request.isWish && it.request.to?.id == box.id }.associateBy { it.request.item }
        }
        private val tally by lazy(LazyThreadSafetyMode.NONE) { world?.let { shared.goods.Tally(it, colony) } }
        private val chests by lazy(LazyThreadSafetyMode.NONE) { world?.let { shared.stores.containersOf(it, box) }.orEmpty() }

        fun of(type: Material): List<Component> {
            fun waits(words: String) = words.inLines()
            if (colonies.warehousesOf(colony).isEmpty()) return waits("Waits: there is no Warehouse.")
            if (!shared.goods.isCarried(colony)) return waits("Waits: no courier is at work.")
            if (chests.isEmpty()) return waits("Waits: nobody is near the box.")
            if (chests.none { it.hasRoom(type) }) return waits("Waits: the box is full. Take something out.")
            // It was ordered a moment ago.
            val one = standing[type.item] ?: return waits("Nobody has looked for it yet.")
            val there = shared.readyOf(colony, one).flatMap { "${it.count} ${it.words}".inLines() }
            val made = one.made.groupBy({ shared.builds.title(it.first) }, { it.second }).flatMap { (title, counts) -> "The $title makes ${counts.sum()}".inLines() }
            return (there + made).map { it.color(NamedTextColor.GREEN) } + if (one.nobody > 0) "${one.nobody}: ${whyNobody(type, one)}".inLines() else emptyList()
        }

        /** Some of it is neither there for the owner nor made. */
        private fun whyNobody(type: Material, one: Wanted.Standing): String {
            val tally = tally
            if (tally != null && tally.free(box, type, Purpose.SURPLUS) == 0 && tally.isThere(box, type)) {
                return if (tally.isForBuilder(type)) "the builder needs it first" else "the workers need it first"
            }
            shared.running.firstNotNullOfOrNull { it.hintFor(colony, one.request) }?.let { return it.words.replace(CLICKS, "") }
            val recipe = demand.knownFor(colony, type) ?: return "nobody can make it. Bring some to a Warehouse."
            val material = recipe.needs.map { need -> need.any.first() }.distinct().joinToString(" and ") { manyOf(it.item) }
            return "your crafters make it as soon as they have time and $material"
        }
    }

    private companion object {
        /** So many things on one page, in whole rows with what stands before them. */
        const val A_PAGE = 42
        const val SLOTS = 27
        const val MOST_ORDERS = 20
        const val DOUBLE_CLICK_TICKS = 10
        const val ANSWER_AGE = 20
        val STEPS = listOf(-64, -16, -1, 1, 16, 64)
        val CLICK_TO_SEE = line("Click to see", NamedTextColor.YELLOW)

        /** A click does something else here. */
        val CLICKS = Regex(" Click [^.]*\\.")
    }
}
