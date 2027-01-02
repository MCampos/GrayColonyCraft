package graycolonycraft.guard

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.OpenWay
import graycolonycraft.building.Rooms
import graycolonycraft.building.Side
import graycolonycraft.building.blockAt
import graycolonycraft.building.carriesWalkers
import graycolonycraft.building.describe
import graycolonycraft.building.harmBeside
import graycolonycraft.building.isBeside
import graycolonycraft.building.letsThrough
import graycolonycraft.building.placeOutside
import graycolonycraft.building.posts
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Right
import graycolonycraft.colony.StoreResult
import graycolonycraft.colony.hearersOf
import graycolonycraft.command.refuse
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Shared
import graycolonycraft.feature.whyPaused
import graycolonycraft.home.House
import graycolonycraft.home.homeDesignOf
import graycolonycraft.hutsign.KeepsNews
import graycolonycraft.placing.Clickable
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerToggleSneakEvent
import org.bukkit.inventory.EquipmentSlot
import java.util.UUID
import kotlin.math.abs

/** What the guards of one tower are to do. */
internal sealed interface Order {
    data object Patrol : Order

    /** They stand with their feet in the block [at], or beside that. */
    data class Hold(val at: BlockPosition) : Order

    /** They come along with this player. */
    data class Follow(val player: UUID, val name: String) : Order
}

/** Whether [player] may tell the guards of [colony] what to do. This is the one place that decides it. */
internal fun ColonyService.mayGiveOrders(player: Player, colony: Colony): Boolean = friends.may(player.uniqueId, Right.MANAGE, colony)

/**
 * The orders of all towers. To hold a place is stored, to follow is not: when that ends, what was before goes on. It also hears which block a player clicks
 * for his guards, and gives up an order that can no longer be done. Server thread only.
 */
internal class Orders(private val shared: Shared) : Listener {
    /** A player who is to click a block for a tower. */
    private class Pick(val tower: UUID, var until: Int) {
        /** The block that he has clicked, while a way from there is looked for. */
        var place: BlockPosition? = null
        var way: OpenWay? = null
    }

    private val colonies = shared.colonies
    private val server = shared.plugin.server

    /** By the id of the player. */
    private val picks = HashMap<UUID, Pick>()

    // The others by the id of the tower.
    private val leaders = HashMap<UUID, Order.Follow>()

    /** A place that was given up. It counts at once, also when that cannot be stored. */
    private val lost = HashMap<UUID, BlockPosition>()

    /** For how many looks the place could not be used. */
    private val bad = HashMap<UUID, Int>()

    /** Where each guard stands or goes to, so that no two stand in one block. */
    private val places = HashMap<Guard, BlockPosition>()

    /** The places to which a guard has found no way since its order began. */
    private val failed = HashMap<Guard, MutableSet<BlockPosition>>()

    init {
        server.pluginManager.registerEvents(this, shared.plugin)
    }

    fun of(tower: Building): Order = leaders[tower.id] ?: colonies.holdOf(tower)?.takeIf { it != lost[tower.id] }?.let(Order::Hold) ?: Order.Patrol

    private fun nameOf(tower: Building) = "the ${shared.builds.title(tower)}"

    private fun colonyOf(tower: Building) = colonies.all().find { it.id == tower.colony }

    private fun towerWith(id: UUID): Building? = colonies.all().firstNotNullOfOrNull { colony -> colonies.buildingsOf(colony).find { it.id == id && it.isInUse } }

    private fun worldOf(tower: Building) = server.worlds.find { it.key.toString() == tower.corner.world }

    // ---- The buttons

    fun entries(tower: Building): List<MenuEntry> {
        val now = of(tower)
        fun button(icon: Material, title: String, words: String, isNow: Boolean, click: String, work: (Player) -> Unit): MenuEntry {
            val last = if (isNow) line("This is their order now", NamedTextColor.GREEN) else null
            val lines = words.inLines() + listOfNotNull(last) + line(click, NamedTextColor.YELLOW)
            return MenuEntry(picture(icon, if (isNow) "$title (now)" else title, lines)) { player ->
                val colony = colonyOf(tower)
                if (colony != null && colonies.mayGiveOrders(player, colony)) work(player)
            }
        }
        val place = (now as? Order.Hold)?.at?.let { " They stand at ${it.words()}." }.orEmpty()
        return listOf(
            button(Material.LEATHER_BOOTS, "Patrol", "The guards walk from building to building.", now == Order.Patrol, "Click to give this order") { patrol(it, tower) },
            button(Material.SHIELD, "Hold", "The guards stay at a block that you choose.$place", now is Order.Hold, "Click, then right-click the block") { picks(it, tower) },
            button(Material.LEAD, "Follow me", "The guards come along with you inside your land.", now is Order.Follow, "Click to give this order") { follow(it, tower) },
        )
    }

    private fun tell(player: Player, words: String, colour: NamedTextColor = NamedTextColor.GREEN) = player.sendMessage(text(words, colour))

    /** In the news of its sign. */
    private fun notes(tower: Building) {
        val words = when (val order = of(tower)) {
            Order.Patrol -> "Order: patrol"
            is Order.Hold -> "Order: hold at ${order.at.words()}"
            is Order.Follow -> "Order: follow ${order.name}"
        }
        shared.running.firstNotNullOfOrNull { it as? KeepsNews }?.note(tower, words)
    }

    private fun patrol(player: Player, tower: Building) {
        picks -= player.uniqueId
        leaders -= tower.id
        if (colonies.holdOf(tower) != null) store(player, tower, null) else notes(tower)
        tell(player, "The guards of ${nameOf(tower)} patrol.")
    }

    private fun store(player: Player, tower: Building, at: BlockPosition?) {
        lost -= tower.id
        bad -= tower.id
        colonies.hold(tower, at) { result ->
            if (result != StoreResult.STORED) player.refuse("The order for ${nameOf(tower)} could not be saved. Please give it again.")
            notes(tower)
        }
    }

    // ---- To follow

    private fun follow(player: Player, tower: Building) {
        picks -= player.uniqueId
        val new = Order.Follow(player.uniqueId, player.name)
        if (leaders[tower.id] == new) return
        whyNotLed(new, colonyOf(tower) ?: return)?.let { return player.refuse("The guards cannot follow you: $it.") }
        leaders[tower.id] = new
        notes(tower)
        tell(player, "The guards of ${nameOf(tower)} follow you inside your land, until you give another order.")
    }

    /** Who leads the guards with this [order]. Null: he is not there. */
    fun leaderOf(order: Order.Follow): Player? = server.getPlayer(order.player)?.takeIf { !it.isDead }

    private fun whyNotLed(order: Order.Follow, colony: Colony): String? {
        val player = leaderOf(order) ?: return "you are not there"
        val here = player.location
        return when {
            !colonies.mayGiveOrders(player, colony) -> "this is not your land"
            !colony.claim.containsBlock(here.world.key.toString(), here.blockX, here.blockZ) -> "you are not in your land"
            else -> null
        }
    }

    private fun stopsFollowing(tower: UUID, why: String?) {
        val order = leaders.remove(tower) ?: return
        val building = towerWith(tower) ?: return
        notes(building)
        val next = if (of(building) is Order.Hold) "go back to their place" else "patrol again"
        if (why != null) leaderOf(order)?.let { tell(it, "The guards of ${nameOf(building)} no longer follow you, because $why. They $next.", NamedTextColor.YELLOW) }
    }

    /** At once: a moment later he may be back. */
    private fun isGone(player: Player) {
        picks -= player.uniqueId
        leaders.filterValues { it.player == player.uniqueId }.keys.toList().forEach { stopsFollowing(it, null) }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun on(event: PlayerQuitEvent) = isGone(event.player)

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: PlayerDeathEvent) = isGone(event.player)

    @EventHandler(priority = EventPriority.MONITOR)
    fun on(event: PlayerChangedWorldEvent) = isGone(event.player)

    // ---- To hold a place

    private fun picks(player: Player, tower: Building) {
        picks[player.uniqueId] = Pick(tower.id, server.currentTick + PICK_TICKS)
        // The page is shown anew after the click, so it is shut a tick later.
        server.scheduler.runTask(shared.plugin, Runnable { if (player.openInventory.topInventory.holder is Clickable) player.closeInventory() })
        tell(player, "Right-click the block where the guards shall stand, within ${PICK_TICKS / 20} seconds. Left-click or sneak to stop.")
    }

    private fun givesUp(player: Player, why: String = "") {
        if (picks.remove(player.uniqueId) != null) tell(player, "${why}The order of the guards has not changed.", NamedTextColor.YELLOW)
    }

    /** Before all others: this click is for the guards, and opens, sets and breaks nothing. */
    @EventHandler(priority = EventPriority.LOWEST)
    fun on(event: PlayerInteractEvent) {
        val pick = picks[event.player.uniqueId] ?: return
        when (event.action) {
            Action.RIGHT_CLICK_BLOCK -> {
                event.isCancelled = true
                if (event.hand == EquipmentSlot.HAND) picked(event.player, pick, event.clickedBlock!!)
            }
            Action.LEFT_CLICK_BLOCK, Action.LEFT_CLICK_AIR -> {
                event.isCancelled = true
                givesUp(event.player)
            }
            else -> Unit
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: PlayerToggleSneakEvent) {
        if (event.isSneaking) givesUp(event.player)
    }

    private fun picked(player: Player, pick: Pick, block: Block) {
        val tower = towerWith(pick.tower) ?: return givesUp(player, "The tower is not there any more. ")
        val colony = colonyOf(tower) ?: return
        val at = feetOn(block)
        pick.way = null
        pick.until = server.currentTick + PICK_TICKS
        val refusal = whyNot(colony, tower, at)
            ?: if (tower.posts > 1 && beside(block.world, colony, at).isEmpty()) "there is no room beside it for the second guard" else null
        if (refusal != null) return player.refuse("The guards cannot stand there: $refusal. Click another block.")
        val design = tower.design!!
        pick.place = at
        pick.way = OpenWay(block.world, listOf(at), tower.site.middle(design), maxOf(design.width, design.depth) / 2 + NEAR_TOWER)
    }

    /** On top of [block], or in it, when that is grass or a carpet. */
    private fun feetOn(block: Block): BlockPosition {
        val isOpen = block.letsThrough() && !block.isDoorway()
        val feet = if (!isOpen) block.getRelative(0, 1, 0) else if (block.getRelative(0, -1, 0).run { letsThrough() && !isEmpty }) block.getRelative(0, -1, 0) else block
        return BlockPosition(feet.world.key.toString(), feet.x, feet.y, feet.z)
    }

    private fun found(player: Player, pick: Pick, way: OpenWay) {
        val at = pick.place!!
        pick.way = null
        pick.until = server.currentTick + PICK_TICKS
        if (way.place == null) return player.refuse("The guards cannot get there on foot. Click another block.")
        val tower = towerWith(pick.tower) ?: return givesUp(player, "The tower is not there any more. ")
        val colony = colonyOf(tower) ?: return
        whyNot(colony, tower, at)?.let { return player.refuse("The guards cannot stand there: $it. Click another block.") }
        picks -= player.uniqueId
        leaders -= tower.id
        store(player, tower, at)
        tell(player, "The guards of ${nameOf(tower)} hold their place at ${at.words()}.")
    }

    /** Why nobody can hold [at]. Null: nothing is known against it, also while it is not loaded. */
    private fun whyNot(colony: Colony, tower: Building, at: BlockPosition): String? {
        if (!colony.claim.containsBlock(at.world, at.x, at.z)) return "it is outside your land"
        val design = homeDesignOf(tower) ?: return null
        val (middle, range) = tower.site.middle(design) to rangeOf(design.level)
        val (x, z) = (at.x - middle.x).toDouble() to (at.z - middle.z).toDouble()
        if (x * x + z * z > range * range) return "it is too far from ${nameOf(tower)}, which reaches ${range.toInt()} blocks"
        val world = worldOf(tower) ?: return null
        if (!world.isChunkLoaded(at.x shr 4, at.z shr 4)) return null
        if (!world.carries(at)) return "there is no room to stand"
        world.harmBeside(at)?.let { return "${it.describe()} hurts" }
        if (isOnSite(colony, at)) return "the builder works there"
        return if (isIndoors(colony, at)) "it is inside a building" else null
    }

    private fun isIndoors(colony: Colony, at: BlockPosition): Boolean = colonies.buildingsOf(colony).any { building ->
        val design = homeDesignOf(building)?.takeIf { building.corner.world == at.world && at.y in building.corner.y..building.corner.y + it.height } ?: return@any false
        House(building, design).holds(Location(null, at.x + 0.5, at.y.toDouble(), at.z + 0.5)) && Rooms.of(design).behindDoor.any { building.site.at(it) == at }
    }

    /** The builder waits as long as somebody stands where he builds. */
    private fun siteAt(colony: Colony, at: BlockPosition): Building? = colonies.buildingsOf(colony).find {
        it.state != BuildingState.FINISHED && it.corner.world == at.world && it.design?.let { design -> !it.site.isBeside(design, at.x + 0.5, at.z + 0.5, HALF) } == true
    }

    fun isOnSite(colony: Colony, at: BlockPosition): Boolean = siteAt(colony, at) != null

    /** Where [being] gets out of the building that goes up around [at]. */
    fun besideSite(colony: Colony, being: LivingEntity, at: BlockPosition): BlockPosition? =
        siteAt(colony, at)?.let { site -> being.world.placeOutside(being, site.site, site.design!!, places.values) }

    /** Whether a guard can stand at [at] of the land of [colony]: in the open, and where nothing hurts. It loads nothing. */
    fun isGood(world: World, colony: Colony, at: BlockPosition): Boolean = colony.claim.containsBlock(at.world, at.x, at.z) &&
        world.isChunkLoaded(at.x shr 4, at.z shr 4) && world.carries(at) && world.harmBeside(at) == null && !isOnSite(colony, at) && !isIndoors(colony, at)

    /** One step from [at], for another guard. */
    private fun beside(world: World, colony: Colony, at: BlockPosition): List<BlockPosition> = listOf(0, 1, -1).flatMap { up ->
        Side.entries.map { at.copy(x = at.x + it.dx, y = at.y + up, z = at.z + it.dz) }
    }.filter { isGood(world, colony, it) }

    /** Where [guard] of [tower] stands who holds [at]: there, or right beside that when somebody else has it. Null: there is no room for him. */
    fun placeAt(guard: Guard, tower: Building, world: World, at: BlockPosition): BlockPosition? {
        val colony = colonyOf(tower) ?: return null
        places[guard]?.takeIf { it == at || isNextTo(it, at) && isGood(world, colony, it) }?.let { return it }
        return (sequenceOf(at) + sequence { yieldAll(beside(world, colony, at)) }).find { !isTaken(guard, it) && it !in failed[guard].orEmpty() }?.also { places[guard] = it }
    }

    private fun isNextTo(one: BlockPosition, other: BlockPosition) = abs(one.x - other.x) + abs(one.z - other.z) == 1 && abs(one.y - other.y) <= 1

    fun isTaken(guard: Guard, at: BlockPosition): Boolean = places.any { (who, place) -> who !== guard && place == at }

    fun takes(guard: Guard, at: BlockPosition) {
        places[guard] = at
    }

    fun leaves(guard: Guard) {
        places -= guard
        failed -= guard
    }

    /** [guard] of [tower] has found no way to its place for a long time. It tries another one beside it. When that is so for each guard, the order is given up. */
    fun cannotReach(guard: Guard, tower: Building) {
        val order = of(tower) as? Order.Hold ?: return
        places.remove(guard)?.let { failed.getOrPut(guard, ::HashSet) += it }
        if (failed.keys.count { it.building.id == tower.id } < colonies.workersOf(tower).size) return
        failed.keys.removeIf { it.building.id == tower.id }
        loses(tower, order.at, "they find no way there")
    }

    /** It is there: then there is a way. */
    fun reached(guard: Guard) {
        failed -= guard
    }

    private fun loses(tower: Building, at: BlockPosition, why: String) {
        lost[tower.id] = at
        bad -= tower.id
        colonies.hold(tower, null) { result -> if (result == StoreResult.STORED && colonies.holdOf(tower) == null) lost -= tower.id }
        notes(tower)
        val next = if (of(tower) is Order.Follow) "will patrol afterwards" else "patrol again"
        val colony = colonyOf(tower) ?: return
        for (hearer in colonies.hearersOf(colony, server)) tell(hearer, "The guards of ${nameOf(tower)} can no longer stand at ${at.words()}: $why. They $next.", NamedTextColor.YELLOW)
    }

    // ---- Again and again

    /** Every look of the guards: the ways that are looked for. */
    fun look() {
        if (picks.isEmpty()) return
        for ((id, pick) in picks.toList()) {
            val player = server.getPlayer(id)
            if (player == null) {
                picks -= id
                continue
            }
            val way = pick.way
            if (way != null) {
                if (!way.goesOn()) found(player, pick, way)
            } else if (server.currentTick >= pick.until) givesUp(player, "You have not clicked a block. ")
        }
    }

    /** Once a second, for each [tower] in use: whether its order can still be done. */
    fun check(colony: Colony, tower: Building) {
        leaders[tower.id]?.let { order -> whyNotLed(order, colony)?.let { stopsFollowing(tower.id, it) } }
        val at = colonies.holdOf(tower)?.takeIf { it != lost[tower.id] }
        // Its owner has to read it.
        if (at == null || server.whyPaused(colonies, colony, tower) != null) return
        val why = whyNot(colony, tower, at)
        // Something may be there for a moment only.
        if (why == null) bad -= tower.id else if (bad.merge(tower.id, 1, Int::plus)!! >= BAD_LOOKS) loses(tower, at, why)
    }

    /** Only these [towers] and [guards] are still there. */
    fun keep(towers: Set<UUID>, guards: Collection<Guard>) {
        for (all in listOf(leaders.keys, lost.keys, bad.keys)) all.retainAll(towers)
        places.keys.retainAll(guards.toSet())
        failed.keys.retainAll(guards.toSet())
    }

    private companion object {
        /** 30 seconds. */
        const val PICK_TICKS = 600
        const val BAD_LOOKS = 5

        /** In blocks: a way that comes so near to the walls of the tower leads there. */
        const val NEAR_TOWER = 3

        /** Half the width of a body. */
        const val HALF = 0.3

        fun BlockPosition.words() = "$x, $y, $z"

        fun Block.isDoorway() = Tag.DOORS.isTagged(type) || Tag.FENCE_GATES.isTagged(type)

        /** Whether somebody can stand with the feet at [at], also on a slab or a stair. */
        fun World.carries(at: BlockPosition): Boolean {
            if (at.y - 1 < minHeight || at.y + 1 >= maxHeight) return false
            return blockAt(at.copy(y = at.y - 1)).type.carriesWalkers() && listOf(at, at.copy(y = at.y + 1)).map(::blockAt).all { it.letsThrough() && !it.isDoorway() }
        }
    }
}
