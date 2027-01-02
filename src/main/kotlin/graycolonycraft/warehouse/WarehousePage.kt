package graycolonycraft.warehouse

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.some
import graycolonycraft.command.refuse
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Shared
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.entity.Player
import java.util.UUID
import java.util.logging.Level

/** So many slots of a Warehouse are [used], and so many are [free]. */
internal class Room(val used: Int, val free: Int) {
    val all: Int get() = used + free

    /** Less than one slot of twenty is free, or less than five. */
    val isNearlyFull: Boolean get() = free < 5 || free * 20 < all
}

/** Who knows how full a Warehouse is, for its sign and its page. */
internal interface KnowsRoom {
    /** Null: [building] is none, or cannot be seen now because not all of it is loaded. Without any chests all is 0. */
    fun roomIn(building: Building): Room?

    /** Pictures of what lies in the Warehouse [building]. Empty: it is none. */
    fun contentsOf(building: Building): List<MenuEntry>
}

/** What the page of a Warehouse shows, and the button that sorts it. Everything is asked anew when it is drawn. It loads no chunk. Server thread only. */
internal class WarehousePage(private val shared: Shared) : KnowsRoom {
    private val server = shared.plugin.server
    private val stock = StockPage(shared)

    /** By the id of the Warehouse: when its owner has clicked on the button once. */
    private val chosen = HashMap<UUID, Int>()

    private fun worldOf(building: Building): World? = server.worlds.find { it.key.toString() == building.corner.world }

    private fun containersOf(world: World, building: Building) = shared.stores.containersOf(world, building)

    override fun roomIn(building: Building): Room? {
        val world = worldOf(building)?.takeIf { building.type == WAREHOUSE && it.hasWhole(building) } ?: return null
        val (free, used) = containersOf(world, building).flatMap { it.emptySlots() }.partition { it }
        return Room(used.size, free.size)
    }

    override fun contentsOf(building: Building): List<MenuEntry> {
        if (building.type != WAREHOUSE) return emptyList()
        val world = worldOf(building)?.takeIf { it.hasWhole(building) }
            ?: return listOf(MenuEntry(picture(Material.CHEST, "Nobody is near", "What lies here can only be seen while somebody is near.".inLines())))
        val slots = containersOf(world, building).flatMap { it.slots() }
        val stacks = slots.filterNotNull().groupBy { Group.of(it.type) }
        val room = stacks.values.sumOf { it.size }.let { Room(it, slots.size - it) }
        val warning = if (room.isNearlyFull) listOf(line(if (room.free == 0) "It is full" else "It is almost full", NamedTextColor.RED)) else emptyList()
        val all = MenuEntry(picture(Material.CHEST, "${room.used} of ${room.all} slots used", listOf(line("${room.free} free")) + warning))
        return listOf(all) + Group.entries.map { group ->
            val its = stacks[group].orEmpty()
            val words = if (its.isEmpty()) "Nothing" else "${some(its.sumOf { it.amount }, "item")} in ${some(its.size, "slot")}"
            MenuEntry(picture(group.icon, group.title, listOf(line(words))))
        }
    }

    // ---- The buttons

    fun menuOf(building: Building): List<MenuEntry> {
        if (building.type != WAREHOUSE) return emptyList()
        return sortingOf(building) + stock.entry(building)
    }

    private fun sortingOf(building: Building): List<MenuEntry> {
        if (building.level < SORTS_FROM) return listOf(MenuEntry(picture(Material.HOPPER, SORT, "Works from level $SORTS_FROM on.".inLines())))
        val refusal = refusal(building)
        val last = when {
            refusal != null -> refusal.inLines().map { it.color(NamedTextColor.RED) }
            isChosen(building) -> listOf(line("Click again to sort.", NamedTextColor.GREEN))
            else -> listOf(line("Click to sort.", NamedTextColor.YELLOW))
        }
        return listOf(MenuEntry(picture(Material.HOPPER, SORT, "Joins stacks and puts things of a kind together.".inLines() + last)) { clicked(it, building) })
    }

    private fun isChosen(building: Building) = chosen[building.id]?.let { server.currentTick - it < FORGOTTEN_TICKS } == true

    /** Why it cannot be sorted now. Null: it can. */
    private fun refusal(building: Building): String? {
        val title = shared.builds.title(building)
        val world = worldOf(building)
        return when {
            building.state != BuildingState.FINISHED -> "The $title is being worked on. Sort it when that is done."
            shared.colonies.otherPlaceOf(building) != null -> "The $title is being moved. Sort it when that is done."
            world == null || !world.hasWhole(building) -> "Not all of the $title is loaded. Go nearer to it."
            else -> {
                val containers = containersOf(world, building)
                if (containers.isEmpty()) "The $title has no chests left." else if (containers.any { it.isOpen }) "Somebody has a chest of the $title open." else null
            }
        }
    }

    private fun clicked(player: Player, shown: Building) {
        // It may have changed since the picture was drawn.
        val building = shared.colonies.buildingsOf(shared.builds.colonyOf(shown)).find { it.id == shown.id && it.level >= SORTS_FROM } ?: return
        val first = chosen[building.id].takeIf { isChosen(building) }
        refusal(building)?.let {
            chosen -= building.id
            return player.refuse(it)
        }
        if (first == null) {
            chosen[building.id] = server.currentTick
            return
        }
        if (server.currentTick - first < DOUBLE_CLICK_TICKS) return
        chosen -= building.id
        sort(player, worldOf(building)!!, building)
    }

    private fun sort(player: Player, world: World, building: Building) {
        val title = shared.builds.title(building)
        val sorting = Sorting(world.asChests(containersOf(world, building)))
        val isDone = try {
            sorting.write()
        } catch (e: Exception) {
            shared.plugin.logger.log(Level.SEVERE, "The Warehouse ${building.id} could not be sorted. Everything lies where it was", e)
            false
        }
        if (!isDone) return player.refuse("The $title could not be sorted. Everything is where it was.")
        // The server writes each chunk at another time. If it broke off in between, something would be there twice or not at all. So all is written now, and
        // waited for: only a server that breaks off during this one save can still do that.
        val isSaved = sorting.touched.distinctBy { it.x shr 4 to (it.z shr 4) }.size < 2 || save(world)
        val won = if (sorting.won > 0) " ${some(sorting.won, "more slot")} free now." else ""
        player.sendMessage(text("The $title is sorted.$won", NamedTextColor.GREEN))
        if (!isSaved) player.refuse("The world could not be saved just now. The server log says why.")
    }

    /** Whether it could be saved. */
    private fun save(world: World): Boolean = try {
        world.save(true)
        true
    } catch (e: Exception) {
        shared.plugin.logger.log(Level.SEVERE, "The world ${world.name} could not be saved after a Warehouse was sorted", e)
        false
    }

    private companion object {
        const val SORT = "Sort the chests"
        const val SORTS_FROM = 3

        /** A second click sooner than this belongs to a double click and confirms nothing: half a second. */
        const val DOUBLE_CLICK_TICKS = 10

        /** After half a minute a click is the first one again. */
        const val FORGOTTEN_TICKS = 600
    }
}
