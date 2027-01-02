package graycolonycraft.courier

import graycolonycraft.building.Building
import graycolonycraft.building.Stock
import graycolonycraft.building.Store
import graycolonycraft.building.Tool
import graycolonycraft.building.counted
import graycolonycraft.building.hasSeveral
import graycolonycraft.building.isOwnersBox
import graycolonycraft.building.isUsable
import graycolonycraft.building.singleOf
import graycolonycraft.building.some
import graycolonycraft.building.withArticle
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.feature.Goods
import graycolonycraft.feature.Labourer
import graycolonycraft.feature.NOBODY
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Waits
import graycolonycraft.feature.Workshop
import graycolonycraft.mine.workingLevel
import graycolonycraft.postbox.hasBrought
import graycolonycraft.postbox.orderedIn
import graycolonycraft.skill.Act
import graycolonycraft.skill.fits
import graycolonycraft.warehouse.Stop
import graycolonycraft.warehouse.WAREHOUSE
import graycolonycraft.warehouse.nearestTo
import graycolonycraft.warehouse.stopsFor
import graycolonycraft.warehouse.warehousesOf
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack

/**
 * Walks one [errand] after the other, which [all] choose. It takes and puts only at the container where it stands, and looks anew there what it finds.
 * What it carries always comes to a place with room: where it was to go, else into the nearest Warehouse, else into its own hut.
 */
internal class Courier(at: Workshop, private val shared: Shared, private val all: Couriers) : Labourer(at) {
    val colony: Colony get() = at.colony
    val hut: Building get() = at.building

    /** What it is on now. */
    var errand: Errand? = null
        private set

    /** The container that it walks to. It is looked at again only there. */
    private var goal: Store? = null

    /** Where in a Warehouse it puts its load, one container after the other. What has no room there any more is shared out anew behind the last one. */
    private var stops: List<Stop> = emptyList()

    /** When it could work the last time. */
    private var ableAt: Int? = null

    /** When it last got on with its [errand]: it set off, took or put something. The night does not count. */
    private var gotOnAt = 0

    /** Not while it starves, has nowhere to bring things, or nobody does the work. To eat it needs less than that. */
    val isAble: Boolean get() = isAwake && (errand == null || now() - gotOnAt <= 2 * MINUTE)

    private val isAwake: Boolean get() = ableAt?.let { now() - it <= MINUTE } == true

    /** So many stacks it carries: a row of a player's inventory for each level. */
    val slots: Int get() = ROW * hut.workingLevel.coerceIn(1, 5)

    /** Where it is, or its hut. */
    val place: Location? get() = at.personOf()?.body?.location

    /** What of [type] it still brings to where its [errand] goes. */
    fun has(type: Material): Int = hands.count(type)

    /** All of it, and it goes to [to]. */
    fun loadFor(to: Building) = Goods.Load(to, hands.contents.toMap(), hands.tool)

    fun carries(kind: Tool, level: Int): Boolean = hands.tool?.let { kind.fits(it, level) } == true

    val hasTool: Boolean get() = hands.tool != null

    override val doing: String
        get() = errand?.let { if (it.isLoaded) "the courier brings $load to the ${title(it.to)}" else "the courier goes to the ${title(it.from)} to fetch things for the ${title(it.to)}" }
            ?: "the courier looks for something to carry"

    /** The most of what is in its hands. */
    private val load: String
        get() {
            val most = hands.contents.maxByOrNull { it.value }?.let { counted(it.value, it.key.key.key) }
            val kinds = hands.contents.size - 1 + if (hands.tool != null && most != null) 1 else 0
            return (most ?: hands.tool?.let { withArticle(singleOf(it.type.key.key)) } ?: "something") + if (kinds > 0) " and ${some(kinds, "other kind")}" else ""
        }

    private fun nameOf(type: Material) = type.key.key.replace('_', ' ')

    private fun title(building: Building) = shared.builds.title(building)

    private fun now() = at.plugin.server.currentTick

    fun isColonist(who: Colonist) = isDoneBy(shared.people.personOf(who))

    override fun stands(ticks: Int) {
        ableAt = ableAt?.plus(ticks)
        gotOnAt += ticks
        errand?.let { all.waitLonger(it.to, ticks) }
    }

    override fun work(world: World, owner: Player) {
        if (!hasPerson()) throw Waits(NOBODY)
        val houses = shared.colonies.warehousesOf(colony).nearestTo((place ?: hut.corner.run { Location(world, x.toDouble(), y.toDouble(), z.toDouble()) }).run { BlockPosition(hut.corner.world, blockX, blockY, blockZ) })
        val house = houses.find { shared.stores.containersOf(world, it).isNotEmpty() }
        val isThere = house != null
        if (!isAwake) gotOnAt = now()
        if (isThere) ableAt = now()
        if (hands.isEmpty && hands.tool == null) {
            if (errand?.isLoaded == true) finish()
            if (houses.isEmpty()) throw Waits("the colony has no Warehouse, and everything is carried to or from there", told = true, brief = "no Warehouse", todo = "Build a Warehouse")
            if (!isThere) throw Waits(if (houses.size > 1) "no Warehouse can be used now" else "the Warehouse is not in use now")
            val next = errand ?: all.next(this, world)?.also { errand = it; gotOnAt = now() } ?: throw Waits("there is nothing to carry")
            return collect(world, next)
        }
        // After a start it does not know any more where that was to go. Food may have been forbidden on the way, and the owner may have cancelled what he had ordered.
        val now = errand?.takeUnless { shared.goods.isForbidden(it.to, hands.contents.keys) || it.isLoaded && it.to.isOwnersBox && stillOrdered(it.to).isEmpty() }
            ?: Errand(hut, house ?: hut, mutableMapOf()).also { it.isLoaded = true; it.isLeftover = true; errand = it; forgetsGoal() }
        // It goes to another place when that one is gone or not loaded any more.
        if (goal?.whyNot != null) forgetsGoal()
        if (now.isLoaded) bring(world, now, (listOf(now.to) + houses + hut).distinctBy { it.id }, owner) else collect(world, now)
    }

    /** It goes on with its errand, and walks to where that is by now. */
    fun hasMoved(now: Building) {
        forgetsGoal()
        errand?.hasMoved(now)
    }

    private fun forgetsGoal() {
        goal = null
        stops = emptyList()
    }

    /** What of the things in its hands the owner still waits for in his [box]. Nothing when that is gone. */
    private fun stillOrdered(box: Building): Map<Material, Int> =
        shared.colonies.orderedIn(box).mapValues { (type, count) -> minOf(count, hands.count(type)) }.filterValues { it > 0 }

    private fun finish() {
        errand?.let(all::isOver)
        errand = null
        forgetsGoal()
        wentWell()
    }

    // ---- To take

    /** A container as somebody sees it who fetches, and as it is, for the tools. One floor after the other. */
    private fun chestsOf(world: World, from: Building): List<Pair<Store, Stock>> = shared.goods.toFetch(world, from).zip(shared.stores.containersOf(world, from)).sortedBy { it.second.chest.y }

    private fun isSpare(world: World, from: Building, tool: ItemStack) =
        shared.goods.toolsIn(from, shared.stores.containersOf(world, from)).any { (_, tools) -> tools.any(tool::isSimilar) }

    private fun leftOf(errand: Errand): Map<Material, Int> = errand.items.mapValues { (type, count) -> count - hands.count(type) }.filterValues { it > 0 }

    private fun collect(world: World, errand: Errand) {
        var tool = errand.tool?.takeIf { hands.tool == null && (goal != null || isSpare(world, errand.from, it)) }
        fun offers(chest: Pair<Store, Stock>) = leftOf(errand).keys.any { chest.first.count(it.key.key) > 0 } ||
            tool?.let { chest.second.tools().any(it::isSimilar) } == true

        val next = goal ?: chestsOf(world, errand.from).find(::offers)?.second?.also { goal = it }
        if (next == null) {
            errand.isLoaded = true
            // Somebody else was there first.
            if (hands.isEmpty && hands.tool == null) finish()
            return
        }
        if (!isAt(world, next)) return
        goal = null
        val isFirst = hands.isEmpty && hands.tool == null
        if (isFirst) gotOnAt = now()
        if (!all.isStillWanted(errand, world, this)) {
            // What it has already it brings all the same.
            if (isFirst) this.errand = null else errand.isLoaded = true
            return
        }
        // A guard may wear by now what was spare when this errand began.
        tool = errand.tool?.takeIf { hands.tool == null && isSpare(world, errand.from, it) }
        val chest = chestsOf(world, errand.from).find { it.second.chest == next.chest }?.takeIf(::offers) ?: return
        swingAt(world, next.chest)
        for ((type, count) in leftOf(errand)) {
            val some = minOf(count, chest.first.count(type.key.key))
            if (some > 0) hands.takeOutOf(chest.first, type.key.key, some)
        }
        tool?.let { if (chest.second.takeOut(it)) hands.tool = it.clone() }
        gotOnAt = now()
        pause(HANDLE)
    }

    // ---- To bring

    private fun bring(world: World, errand: Errand, goals: List<Building>, owner: Player) {
        val types = hands.contents.keys.toList()
        fun fits(chest: Store) = types.any(chest::hasRoom) || hands.tool != null && chest.hasRoom()

        /** In a Warehouse things lie in order. Everywhere else the first container with room will do. */
        fun placeIn(building: Building): Store? {
            val chests = shared.stores.containersOf(world, building)
            if (building.isOwnersBox) return stillOrdered(building).keys.let { open -> chests.find { chest -> open.any(chest::hasRoom) } }
            if (building.type != WAREHOUSE) return chests.find(::fits)
            stops = world.stopsFor(chests, hands.contents, hands.tool)
            return stops.firstOrNull()?.chest
        }

        val next = goal ?: (stops.firstOrNull()?.chest ?: goals.firstNotNullOfOrNull(::placeIn))?.also { goal = it }
        if (next == null) {
            // Nobody waits for one who does not get on.
            ableAt = null
            val house = if (shared.colonies.hasSeveral(colony, WAREHOUSE)) "a Warehouse" else "the Warehouse"
            throw Waits("there is no room for the load, neither in $house nor in the hut", told = true, brief = "no room", todo = "Make room in $house")
        }
        if (!isAt(world, next)) return
        goal = null
        val stop = stops.firstOrNull()?.takeIf { it.chest.chest == next.chest }
        stops = stops.drop(1)
        val chest = shared.stores.containersOf(world, next.building).find { it.chest == next.chest }?.takeIf(::fits) ?: return
        if (chest.building.isOwnersBox) return bringOrdered(world, errand, chest)
        swingAt(world, chest.chest)
        // All Warehouses are one store.
        val isGoal = chest.building.id == errand.to.id || chest.building.type == WAREHOUSE && errand.to.type == WAREHOUSE
        for (type in types) {
            val before = hands.count(type)
            hands.putInto(chest, type, if (stop == null) before else minOf(before, stop.goods[type] ?: 0))
            if (isGoal && hands.count(type) < before) hasBrought(errand, type, before - hands.count(type))
        }
        val tool = hands.tool
        if (tool != null && stop?.takesTool != false && chest.putTool(tool)) {
            hands.tool = null
            if (isGoal) hasBrought(errand, tool.type, 1)
            if (!tool.isUsable) {
                val message = "The courier has brought the ${nameOf(tool.type)} of the ${title(errand.from)} to the ${title(chest.building)}: it is almost broken. Please repair it."
                owner.sendMessage(text(message, NamedTextColor.YELLOW))
            }
        }
        if (hands.isEmpty && hands.tool == null) finish()
        gotOnAt = now()
        pause(HANDLE)
    }

    /**
     * Into the box of the owner comes no more than he waits for, and that is no longer ordered in the same moment. The rest goes to a Warehouse.
     * After a crash the world is as it was saved last, and an order that was filled since then is not open again: he can order it anew.
     */
    private fun bringOrdered(world: World, errand: Errand, chest: Stock) {
        swingAt(world, chest.chest)
        for ((type, count) in stillOrdered(chest.building)) {
            val before = hands.count(type)
            hands.putInto(chest, type, count)
            val some = before - hands.count(type)
            if (some == 0) continue
            shared.colonies.hasBrought(chest.building, type, some)
            hasBrought(errand, type, some)
        }
        if (hands.isEmpty && hands.tool == null) finish()
        gotOnAt = now()
        pause(HANDLE)
    }

    private fun hasBrought(errand: Errand, type: Material, count: Int) {
        val stacks = all.hasCome(errand, type, count)
        if (stacks > 0) learns(Act.STACK_DELIVERED, stacks)
    }

    companion object {
        /** In ticks. */
        const val MINUTE = 20 * 60
        private const val HANDLE = 10
        private const val ROW = 9
    }
}
