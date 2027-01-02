package graycolonycraft.feature

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Counts
import graycolonycraft.building.DealtOut
import graycolonycraft.building.Hands
import graycolonycraft.building.Looks
import graycolonycraft.building.Several
import graycolonycraft.building.Stock
import graycolonycraft.building.Store
import graycolonycraft.building.Together
import graycolonycraft.building.Tool
import graycolonycraft.building.commonBuildingsOf
import graycolonycraft.building.counted
import graycolonycraft.building.hasLoaded
import graycolonycraft.building.hasRoom
import graycolonycraft.building.isOwnersBox
import graycolonycraft.building.isPrecious
import graycolonycraft.building.isUsable
import graycolonycraft.building.plain
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.cook.COOKHOUSE
import graycolonycraft.cook.Dish
import graycolonycraft.skill.ARMOUR
import graycolonycraft.skill.fits
import graycolonycraft.skill.tierOf
import graycolonycraft.warehouse.WAREHOUSE
import graycolonycraft.warehouse.nearestTo
import graycolonycraft.warehouse.warehousesOf
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.inventory.ItemStack
import java.util.UUID

/**
 * What lies in the chests of a colony's huts for others, and who lacks what. It moves real items between a chest and [Hands], each in one go, so
 * an item is always in exactly one place: also when a chest is full, gone, not loaded, or open before a player. Only plain items count, as in
 * [graycolonycraft.building.Store], and no tools. It loads no chunk. Server thread only.
 */
internal class Goods(private val shared: Shared) {
    /** The huts whose goods are for all: where somebody works, but not where the builder and the warehouse have their things. */
    fun huts(colony: Colony): List<Building> = shared.colonies.buildingsOf(colony)
        .filter { it.isInUse && it.type in Features.workplaces && it.type != Blueprints.BUILDERS_HUT.name && it.type != WAREHOUSE }

    /** What can be fetched from [hut] now, without what its worker keeps, and in the Builder's Hut without what the builder still needs. */
    fun spare(world: World, hut: Building): Map<Material, Int> = spare(world, hut, takes = false)

    private fun spare(world: World, hut: Building, takes: Boolean): Map<Material, Int> {
        val ordered = if (isBuildersHut(hut)) keptIn(hut, stillNeeded(world, hut, takes)) { contentsOf(containersOf(world, it)) } else emptyMap()
        return spareOf(hut, contentsOf(containersOf(world, hut)), ordered)
    }

    private fun spareOf(hut: Building, there: Map<Material, Int>, ordered: Map<Material, Int>): Map<Material, Int> =
        there.mapValues { (type, count) -> count - maxOf(keeps(hut, type), ordered[type] ?: 0) }.filter { (type, count) -> count > 0 && type.maxDurability <= 0 }

    private fun isBuildersHut(building: Building) = building.type == Blueprints.BUILDERS_HUT.name

    private fun buildersHuts(colony: UUID): List<Building> =
        shared.colonies.all().find { it.id == colony }?.let(shared.colonies::buildingsOf).orEmpty().filter { isBuildersHut(it) && it.isInUse }

    /** What of the [ordered] things stays in [hut]: what the older Builder's Huts do not hold [inside], so that no two of them keep the same. */
    private fun keptIn(hut: Building, ordered: Map<Material, Int>, inside: (Building) -> Map<Material, Int>): Map<Material, Int> {
        val before = buildersHuts(hut.colony).takeWhile { it.id != hut.id }.ifEmpty { return ordered }.map(inside)
        return ordered.mapValues { (type, count) -> maxOf(0, count - before.sumOf { it[type] ?: 0 }) }
    }

    private fun contentsOf(chests: List<Store>): Map<Material, Int> =
        chests.flatMap { it.contents().entries }.groupBy({ it.key }, { it.value }).mapValues { (_, counts) -> counts.sum() }

    /**
     * Each container of [building] by itself for somebody who fetches there, without what stays, as in [spare]. Out of the Warehouse all may go but tools.
     * What stays is reckoned once: ask anew at each visit. Nothing of what is its owner's alone.
     */
    fun toFetch(world: World, building: Building): List<Store> {
        if (building.isOwnersBox) return emptyList()
        val ordered = if (isBuildersHut(building)) keptIn(building, stillNeeded(world, building, takes = true)) { contentsOf(containersOf(world, it)) } else emptyMap()
        val chests = containersOf(world, building)
        return chests.map { Spare(it, chests) { type -> maxOf(keeps(building, type), ordered[type] ?: 0) } }
    }

    /**
     * For all buildings under construction in the colony of [hut] together, without what the builders have in their hands for them, see [DealtOut]. Somebody
     * who plans gets the answer of this tick; for who [takes] what a builder is at is counted now.
     */
    private fun stillNeeded(world: World, hut: Building, takes: Boolean = false): Map<Material, Int> {
        val colony = shared.colonies.all().find { it.id == hut.colony } ?: return emptyMap()
        val needed = HashMap<Material, Int>()
        val turn = shared.builds.inTurn(colony).ifEmpty { return needed }
        val carried = shared.builds.carried(world, colony)
        for (order in shared.builds.orders.of(colony, turn)) {
            val building = order.building
            fun add(type: Material, count: Int) = needed.merge(type, count - carried.take(order, type, count), Int::plus)
            val design = building.blueprint ?: continue
            // What stands already cannot be seen while its place is not loaded: then all of it counts. But of one under repair nearly all stands.
            // Holding the whole of it back would keep others from it, and crafters would make what lies there.
            add(Material.DIRT, shared.builds.dirtFor(world, building))
            if (building.corner.world == world.key.toString() && world.hasLoaded(building.site, design)) {
                shared.builds.stillMissing(world, building, turn, takes).byType.forEach(::add)
            } else if (building.state != BuildingState.UNDER_REPAIR && building.state != BuildingState.TAKEN_DOWN) {
                design.steps.groupingBy { it.item }.eachCount().forEach { (item, count) -> add(plain(item).type, count) }
            }
        }
        return needed
    }

    /**
     * Whether somebody carries the goods of a colony between the huts and the warehouse. Then who works in a hut puts everything there, see
     * [bringsItself], and waits a while for what it lacks, see [graycolonycraft.building.Carrier]. While nobody does, everybody goes himself.
     */
    var isCarried: (Colony) -> Boolean = { false }

    /** What somebody has in his hands for [to]: [things] and perhaps a [tool]. */
    class Load(val to: Building, val things: Map<Material, Int>, val tool: ItemStack? = null)

    /** What the couriers of a colony carry who get on. It is in no chest. */
    var onTheWay: (Colony) -> List<Load> = { emptyList() }

    /** How much of something stays in a hut because it was just brought there, whoever asks for it. */
    var stays: (Building, Material) -> Int = { _, _ -> 0 }

    /** What lies in the chests of a building and is in use all the same, piece by piece, so that it does not leave them: the armour of the guards. */
    var staying: (Building) -> List<ItemStack> = { emptyList() }

    /** The tools and the armour in each of the [chests] of [building], without what is [staying] there. Of two that are alike, one may stay and one go. */
    fun toolsIn(building: Building, chests: List<Stock>): List<Pair<Stock, List<ItemStack>>> {
        val stays = staying(building).toMutableList()
        return chests.map { chest -> chest to chest.tools().filterNot(stays::remove) }
    }

    /** The huts without room, by their ids, and since when. */
    private val fullSince = HashMap<UUID, Int>()

    /** Somebody wants to know what a worker sees, and that one does not look himself: [fullSince] stays as it is. */
    private var isOnlyAsked = false

    /**
     * Whether who works in [building] brings to the Warehouse what finds no room at home. Not while a courier can make room there, see [isCarried]: it may
     * be full of what stays, or of what finds no room in the Warehouse. Nor when it has been full for two minutes: the courier may have more urgent
     * things to do all the time.
     */
    fun bringsItself(world: World, building: Building): Boolean {
        val colony = shared.colonies.all().find { it.id == building.colony } ?: return true
        if (!isCarried(colony)) return true
        if (containersOf(world, building).any { it.hasRoom() }) {
            if (!isOnlyAsked) fullSince.remove(building.id)
            return false
        }
        val now = shared.plugin.server.currentTick
        val since = fullSince[building.id] ?: now.also { if (!isOnlyAsked) fullSince[building.id] = it }
        if (now - since > FULL_FOR) return true
        val house = shared.colonies.warehousesOf(colony).flatMap { containersOf(world, it) }
        return spare(world, building).keys.none { type -> house.any { it.hasRoom(type) } }
    }

    /** Whether the owner has forbidden one of [types], or all that is made of it, so that no cook wants it. Then nothing brings it to [building]. */
    fun isForbidden(building: Building, types: Set<Material>): Boolean {
        if (building.type != COOKHOUSE) return false
        val kept = shared.colonies.all().find { it.id == building.colony }?.let(shared.colonies::keptFoodOf).orEmpty()
        return types.any { Dish.isForbidden(it, kept) }
    }

    /** What the other huts can give who works in [building], each container by itself. */
    fun othersFor(world: World, building: Building): List<Store> {
        val colony = shared.colonies.all().find { it.id == building.colony } ?: return emptyList()
        return huts(colony).filter { it.id != building.id }.flatMap { hut ->
            val chests = containersOf(world, hut)
            chests.map { Spare(it, chests) { type -> keeps(hut, type) } }
        }
    }

    private fun keeps(hut: Building, item: Material): Int = shared.running.maxOfOrNull { it.keeps(hut, item) } ?: 0

    private fun containersOf(world: World, building: Building) = shared.stores.containersOf(world, building)

    /** Out of the chests of [building] into [hands], for who stands there: [count] of [item], or as many as are [spare] and as the hands hold. The answer is how many. */
    fun fetch(world: World, building: Building, hands: Hands, item: Material, count: Int): Int {
        var left = minOf(count, spare(world, building, takes = true)[item] ?: 0)
        val before = hands.count(item)
        for (chest in containersOf(world, building)) {
            while (left > 0 && hands.hasRoom(item)) {
                // What fills up a stack in the hands: if one more fits, all of it does.
                val some = minOf(left, chest.count(item.key.key), item.maxStackSize - hands.count(item) % item.maxStackSize)
                if (some == 0 || !hands.takeOutOf(chest, item.key.key, some)) break
                left -= some
            }
        }
        return hands.count(item) - before
    }

    /** Out of [hands] into the chests of [building], for who stands there: [count] of [item] or as many as fit. The rest stays in the hands. The answer is how many went in. */
    fun bring(world: World, building: Building, hands: Hands, item: Material, count: Int = hands.count(item)): Int {
        val before = hands.count(item)
        for (chest in containersOf(world, building)) {
            val left = minOf(before, count) - (before - hands.count(item))
            if (left > 0) hands.putInto(chest, item, left)
        }
        return before - hands.count(item)
    }

    /** What somebody can bring: for the buildings that the builders are at, to the chests of their huts, and what features ask for with [Request.to]. */
    fun lacking(world: World, colony: Colony): List<Request> = orders(world, colony).flatten().filter { it.isFirst } + asked(world, colony)

    /** What features ask for with [Request.to], but for tools. Of what is to be used up, and of what the owner has ordered, only as much as [free] allows. */
    fun asked(world: World, colony: Colony): List<Request> = Tally(world, colony).asked()

    private fun askedIn(colony: Colony) = shared.running.flatMap { it.requests(colony) }.filter { it.count > 0 && it.to != null && it.kind == null }

    // ---- What is spoken for

    /**
     * What lies where in [colony] now, for who has many questions about it at once: each container is read once, and what the features keep, lack and ask
     * for is asked once. Use it for one plan and forget it in the same tick: what comes or goes afterwards is not in it. Who takes something asks anew.
     */
    inner class Tally(private val world: World, private val colony: Colony) {
        private val buildings = shared.colonies.buildingsOf(colony)
        val huts: List<Building> = huts(colony)
        private val chests = HashMap<Building, List<Stock>>()
        private val insides = HashMap<Building, Map<Material, Int>>()
        private val shorts = HashMap<Building, List<Map<Material, Int>>>()
        private val requests by lazy(LazyThreadSafetyMode.NONE) { askedIn(colony) }
        private val ordered by lazy(LazyThreadSafetyMode.NONE) { buildings.firstOrNull()?.let { stillNeeded(world, it) }.orEmpty() }
        private val minimum by lazy(LazyThreadSafetyMode.NONE) { shared.minimum.of(colony) }
        private val lacking by lazy(LazyThreadSafetyMode.NONE) { if (isCarried(colony)) huts.map { it to runsShortOf(it) } else emptyList() }

        fun chestsOf(building: Building): List<Stock> = chests.getOrPut(building) { containersOf(world, building) }

        /** All plain items in its containers, but for what is its owner's alone. */
        private fun inside(building: Building): Map<Material, Int> = insides.getOrPut(building) { if (building.isOwnersBox) emptyMap() else contentsOf(chestsOf(building)) }

        fun count(building: Building, type: Material): Int = inside(building)[type] ?: 0

        /** As [Goods.spare]. */
        fun spare(hut: Building): Map<Material, Int> = spareOf(hut, inside(hut), if (isBuildersHut(hut)) keptIn(hut, ordered, ::inside) else emptyMap())

        /** What [hut] runs short of, one map for each feature, whoever brings it. */
        fun runsShortOf(hut: Building): List<Map<Material, Int>> = shorts.getOrPut(hut) { shared.running.map { it.runsShortOf(hut) { type -> count(hut, type) } } }

        /** As [Goods.asked]. */
        fun asked(): List<Request> = requests.mapNotNull { request ->
            val count = if (request.usesUp || request.isWish) minOf(request.count, freeElsewhere(request)) else request.count
            if (count > 0) request.with(count) else null
        }

        private fun freeElsewhere(request: Request): Int {
            val type = Material.matchMaterial(request.item) ?: return 0
            return maxOf(0, free(request.to!!, type, if (request.isForStore) Purpose.STORE else Purpose.NEED, request.isWish) - count(request.to, type))
        }

        /** Whether any of [type] lies where somebody could bring it to [building] from. */
        fun isThere(building: Building, type: Material): Boolean = inReach(building, type) > 0

        /** Whether the builder still needs some of [type]. */
        fun isForBuilder(type: Material): Boolean = (ordered[type] ?: 0) > 0

        /** Whether somebody else than [building] needs some of [type] for his work. */
        fun isForWork(building: Building, type: Material): Boolean =
            shortOf(lacking, building, type) > 0 || requests.any { it.isNeeded && it.item == type.key.key && it.to!!.id != building.id }

        /** As [Goods.free]. So many as [above] stay in any case. */
        fun free(building: Building, type: Material, purpose: Purpose = Purpose.NEED, isWish: Boolean = false, above: Int = 0): Int =
            maxOf(0, inReach(building, type) - maxOf(above, spokenFor(building, type, ordered, purpose, isWish)))

        /** How much of [type] is in all containers of [Goods.inReach] together. */
        private fun inReach(building: Building, type: Material): Int {
            val common = buildings.filter { it.id != building.id && isCommon(it) }.sumOf { count(it, type) }
            // As a [Spare] shows it: no tools, and not what the hut keeps.
            val others = if (type.maxDurability > 0) 0 else huts.filter { it.id != building.id }.sumOf { hut ->
                count(hut, type).let { if (it == 0) 0 else maxOf(0, it - keeps(hut, type)) }
            }
            return count(building, type) + common + others
        }

        /**
         * What others than [building] still need of [type]: all [orders] of the builder, what other huts run short of while a courier brings it, and what was
         * asked for before [building] did. Nobody holds something for longer than [HELD] by asking, or two could wait for each other. Who does not work for a
         * need leaves all that is asked for to the others, however long, and the minimum stock too: none of them ever waits for him. What the owner has ordered for
         * himself, [isWish], waits for all needs, and holds nothing back from them, but it may go below the minimum stock.
         */
        fun spokenFor(building: Building, type: Material, orders: Map<Material, Int>, purpose: Purpose = Purpose.NEED, isWish: Boolean = false): Int {
            val of = requests.filter { it.item == type.key.key }
            val asked = if (isWish) of.filter { it.isNeeded } + of.filter { it.isWish }.takeWhile { it.to!!.id != building.id }
            else if (purpose == Purpose.NEED) of.filter { it.isNeeded }.takeWhile { it.to!!.id != building.id }.filter(::isHeld)
            else of.filter { it.to!!.id != building.id && (!it.isForStore || purpose == Purpose.SURPLUS) }
            val kept = if (purpose == Purpose.NEED) 0 else minimum[type] ?: 0
            return (orders[type] ?: 0) + shortOf(lacking, building, type) + asked.sumOf { it.count } + kept
        }
    }

    /** Something lies ready in [owner], or is on its way there. [key] says which place that is: no other one has it. */
    private class Ready(val key: Any, val owner: Building, val count: Int)

    /** Of a request [count] lie ready in the [owner], or are on their way there. */
    class Place(val owner: Building, val count: Int, val isOnTheWay: Boolean)

    /** The [requests] without what lies ready for them or is on its way, see [ready]: nobody has to make that. Those that nobody can bring anything for are left out. */
    fun notReady(world: World, colony: Colony, requests: List<Request>): List<Request> = requests.zip(ready(world, colony, requests)).mapNotNull { (request, places) ->
        val left = request.count - (places ?: return@mapNotNull null).sumOf { it.count }
        if (left == 0) null else request.with(left)
    }

    /**
     * Where each of the [requests] lies ready, or is on its way to, in their order. The same thing is there for one of them only, the first.
     * For who asks counts only what gets to him, or he would wait for ever: he fetches it himself, or a courier brings it, each by its own rules. For the
     * builder it is only what is on its way; what lies there is off already. Null: nobody can bring anything for it, so it must not be made, or it would be
     * made again and again. It only looks: nothing is held, loaded or noted.
     */
    fun ready(world: World, colony: Colony, requests: List<Request>): List<List<Place>?> {
        val ordered by lazy(LazyThreadSafetyMode.NONE) { shared.colonies.buildingsOf(colony).firstOrNull()?.let { stillNeeded(world, it) }.orEmpty() }
        val ways = onTheWay(colony)
        fun coming(to: Building, type: Material) = ways.filter { it.to.id == to.id }.sumOf { it.things[type] ?: 0 }
        // What the orders of the builder have used does not count for a feature: all that they need is held back there, so both see the whole.
        val used = HashMap<Triple<Boolean, Any, String>, Int>()
        val seen = HashMap<UUID, List<Store>>()
        // Many ask, and the same containers answer: each is read once.
        val looks = Looks()
        val inHuts = HashMap<UUID, Counts>()
        fun inHut(hut: Building) = inHuts.getOrPut(hut.id) { Together(containersOf(world, hut).map { it.counted(looks) }) }
        val others = HashMap<UUID, List<Pair<Building, Counts>>>()
        val hasTool = HashMap<Triple<BlockPosition, Tool, Int>, Boolean>()
        // Only a container itself shows to everybody the same.
        fun shows(store: Store, kind: Tool, level: Int) =
            if (store is Stock) hasTool.getOrPut(Triple(store.chest, kind, level)) { store.bestTool(kind, level) != null } else store.bestTool(kind, level) != null
        val shorts by lazy(LazyThreadSafetyMode.NONE) { shortsIn(colony, ::inHut) }
        // Many may ask for tools, and all of them look at the same chests.
        val tools by lazy(LazyThreadSafetyMode.NONE) {
            shared.colonies.commonBuildingsOf(colony).map { place -> place to toolsIn(place, shared.stores.containersOf(world, place)).map { (chest, tools) -> chest.chest to tools }.filter { (_, tools) -> tools.isNotEmpty() } }
                .filter { (_, chests) -> chests.isNotEmpty() }
        }
        // Which tools those may use who ask for one of a kind, the fewest first.
        val tiers = requests.filter { it.kind != null }.groupBy({ it.kind }, { tierOf(it.level) }).mapValues { (_, all) -> all.distinct().sorted() }
        val minimum by lazy(LazyThreadSafetyMode.NONE) { shared.minimum.of(colony) }
        val askers = requests.filter { it.isOfFeature }.groupBy({ it.what }, { it.to?.id })
        return requests.map { request ->
            val to = request.to ?: return@map null
            val type = Material.matchMaterial(request.item)
            val thing = if (request.kind == null) request.item else request.what
            fun usedAs(ready: Ready, what: String) = used[Triple(request.isOfFeature, ready.key, what)] ?: 0
            fun sees() = seen.getOrPut(to.id) { seenBy(world, to) }
            fun toolsAt(kind: Tool, level: Int) = toolsReady(isCarried(colony), tools.filterNot { (place, _) -> isOthers(place, to) }, kind, level, sees().filter { shows(it, kind, level) }) +
                onTheWayFor(to, ways) { if (it.tool?.let { tool -> kind.fits(tool, level) } == true) 1 else 0 }
            // Who may use better tools leaves the others to those who may not. So for this one and for all who may use more there have to be enough.
            val tier = tierOf(request.level)
            val wider = request.kind?.let { kind -> tiers.getValue(kind).filter { it > tier }.map { level -> level to toolsAt(kind, level).associate { it.key to it.count } } }.orEmpty()
            // Never below 0: of what another one has used there, this one may see nothing.
            fun open(ready: Ready): Int {
                val kind = request.kind ?: return maxOf(0, ready.count - usedAs(ready, thing))
                fun usedUpTo(level: Int) = tiers.getValue(kind).filter { it <= level }.sumOf { usedAs(ready, "${kind.name} $it") }
                return maxOf(0, minOf(ready.count - usedUpTo(tier), wider.minOfOrNull { (level, counts) -> (counts[ready.key] ?: 0) - usedUpTo(level) } ?: Int.MAX_VALUE))
            }
            if (request.isStock) {
                if (type == null) return@map emptyList()
                fun left(building: Building) = maxOf(0, inHut(building).count(thing) - (used[Triple(true, building.id, thing)] ?: 0))
                // The builder takes what lies in his own huts first, and then what is in the Warehouses. Only the rest of what he needs is held back elsewhere.
                val own = buildersHuts(colony.id)
                var over = own.sumOf(::left) - (ordered[type] ?: 0)
                val lacked = maxOf(0, -over - own.sumOf { coming(it, type) }) + shortOf(shorts, to, type, ::coming)
                val held = maxOf(0, lacked - shared.colonies.warehousesOf(colony).sumOf(::left))
                val atBuilders = own.map { hut -> Ready(hut.id, hut, left(hut).coerceAtMost(maxOf(0, over))).also { over -= it.count } }
                val inOthers = materialReady(type, others.getOrPut(to.id) { othersIn(to, sees(), looks) }.filterNot { (hut, _) -> isCommon(hut) }, ::inHut)
                val ready = (ways.filter { it.to.type == WAREHOUSE }.map { Ready(it, it.to, it.things[type] ?: 0) } + inOthers).map { Ready(it.key, it.owner, open(it)) } + atBuilders
                var rest = (ready.sumOf { it.count } - held).coerceIn(0, request.count)
                return@map ready.mapNotNull { one ->
                    val share = minOf(rest, one.count)
                    rest -= share
                    used.merge(Triple(true, one.key, thing), share, Int::plus)
                    if (share > 0) Place(one.owner, share, one.key is Load) else null
                }
            }
            val places = when {
                request.kind != null -> toolsAt(request.kind, tier)
                type == null -> emptyList()
                else -> (if (request.isOfFeature) materialReady(type, others.getOrPut(to.id) { othersIn(to, sees(), looks) }, ::inHut) else emptyList()) + onTheWayFor(to, ways) { it.things[type] ?: 0 }
            }
            val kept = if (request.isForStore) minimum[type] ?: 0 else 0
            val held = if (request.kind != null || type == null || !request.isOfFeature) 0 else (ordered[type] ?: 0) + shortOf(shorts, to, type, ::coming) + kept
            val some = (places.sumOf(::open) - held).coerceIn(0, request.count)
            var left = some
            val found = mutableListOf<Place>()
            // First what is his own, then what lies in the hut of somebody who asks for the same and does not get it from there, then what all can have.
            val turn = askers[request.what].orEmpty()
            for (ready in places.sortedBy { if (it.owner.id == to.id) 0 else if (it.owner.id in turn) 1 else 2 }) {
                val share = minOf(left, open(ready))
                used.merge(Triple(request.isOfFeature, ready.key, if (request.kind != null) "${request.kind.name} $tier" else thing), share, Int::plus)
                left -= share
                if (share > 0) found += Place(ready.owner, share, ready.key is Load)
            }
            found
        }
    }

    /**
     * The containers that who works in [building] takes from himself, as he sees them: what [graycolonycraft.building.Stores.of] shows him. Nobody goes
     * there now, see [onlyAsked].
     */
    private fun seenBy(world: World, building: Building): List<Store> = onlyAsked { shared.stores.of(world, building)?.from.orEmpty() }

    /** To [look] up a store for somebody who does not work with it: it leaves no trace, see [isOnlyAsked]. */
    fun <T> onlyAsked(look: () -> T): T {
        val before = isOnlyAsked
        isOnlyAsked = true
        try {
            return look()
        } finally {
            isOnlyAsked = before
        }
    }

    /**
     * Where [type] lies that gets to him: what he sees in [others], because he fetches it himself when no courier brings it. No courier brings anything else.
     * But what a hut has just got stays there, see [stays], or two could take it from each other for ever: rather one is made too many.
     */
    private fun materialReady(type: Material, others: List<Pair<Building, Counts>>, inHut: (Building) -> Counts): List<Ready> = others.map { (hut, seen) ->
        val all = seen.count(type.key.key)
        Ready(hut.id, hut, if (isCommon(hut) || all == 0) all else minOf(all, inHut(hut).count(type.key.key) - stays(hut, type)).coerceAtLeast(0))
    }

    /** What who works in [to] [sees] in each other building. */
    private fun othersIn(to: Building, sees: List<Store>, looks: Looks): List<Pair<Building, Counts>> =
        sees.filter { it.building.id != to.id }.groupBy { it.building.id }.values.map { chests -> chests.first().building to Together(chests.map { it.counted(looks) }) }

    /** Everybody gets something from there. */
    private fun isCommon(building: Building) = building.type == WAREHOUSE || isBuildersHut(building)

    /** What comes to [to], or to where everybody gets something from. */
    private fun onTheWayFor(to: Building, ways: List<Load>, count: (Load) -> Int): List<Ready> =
        ways.filter { it.to.id == to.id || isCommon(it.to) }.map { Ready(it, it.to, count(it)) }

    /** Those of all [tools] of this [kind] that are allowed at [level] and get to him: he [sees] one there and takes it himself, or a courier brings one. Each counts once, however it gets there. */
    private fun toolsReady(isCarried: Boolean, tools: List<Pair<Building, List<Pair<BlockPosition, List<ItemStack>>>>>, kind: Tool, level: Int, sees: List<Store>): List<Ready> {
        val seen = sees.mapTo(HashSet()) { it.chest }
        return tools.map { (place, chests) ->
            Ready(place.id, place, chests.sumOf { (chest, inside) ->
                // While nobody carries anything, one in another hut gets to nobody, but one that is made now would not either.
                inside.count { kind.fits(it, level) && (chest in seen || if (isCarried) isBrought(place, it) else isInHut(place) && !isKept(place, it)) }
            })
        }
    }

    /** One builder does not take the tools of another one. */
    private fun isOthers(place: Building, to: Building) = isBuildersHut(to) && place.id != to.id && shared.builds.hasBuilder(place)

    private fun isInHut(place: Building) = place.type in Features.workplaces && !isCommon(place)

    /** Whether a courier may bring [tool] from [place] to who needs one. Those in the Builder's Hut are for the builder. */
    fun isBrought(place: Building, tool: ItemStack): Boolean = place.type == WAREHOUSE || isInHut(place) && isForWarehouse(place, tool)

    private fun isKept(hut: Building, tool: ItemStack) = shared.running.any { it.keepsTool(hut, tool) || it.keeps(hut, tool.type) > 0 }

    /** Why a courier takes [tool] out of [hut]: it is of no use for who works there, or it is precious and almost broken. What else is precious stays. */
    fun isForWarehouse(hut: Building, tool: ItemStack): Boolean =
        (CARRIED.any { it.all.isTagged(tool.type) } || shared.running.any { it.givesTool(hut, tool) }) && if (tool.isPrecious) !tool.isUsable else !isKept(hut, tool)

    /**
     * How much of [type] who works in [building] may use up now, over all places together: what lies ready, less what is [spokenFor]. This is the one
     * place that decides it. Ask before you set off, and again when you take: [toUseUp] does that.
     */
    fun free(world: World, building: Building, type: Material, purpose: Purpose = Purpose.NEED): Int {
        val colony = shared.colonies.all().find { it.id == building.colony } ?: return containersOf(world, building).sumOf { it.count(type.key.key) }
        return Tally(world, colony).free(building, type, purpose)
    }

    /**
     * How much of [type] is over in the colony for who works in [building], in his own hut too: beyond the minimum stock, all orders of the builder and all that
     * somebody asks for. Take it out of [toUseUp] with [Purpose.SURPLUS], which never gives more.
     */
    fun over(world: World, building: Building, type: Material): Int = free(world, building, type, Purpose.SURPLUS)

    /** Where who works in [building] gets what he uses up. It never gives more than is [free] at that moment, leaves [above] of each kind in any case, and takes from his own hut first. Null: he has no hut. */
    fun toUseUp(world: World, building: Building, purpose: Purpose = Purpose.NEED, above: Int = 0): Store? {
        val own = shared.stores.ownOf(world, building) ?: return null
        return Several(own.name, own, {
            val all = inReach(world, building)
            val kept = HashMap<Material, Int>()
            val ordered by lazy(LazyThreadSafetyMode.NONE) { stillNeeded(world, building, takes = true) }
            all.map { Spare(it, all) { type -> kept.getOrPut(type) { maxOf(above, spokenFor(world, building, type, ordered, purpose)) } } }
        }, { shared.stores.of(world, building)?.into.orEmpty() })
    }

    /** Every container that he may take from, his own first, then those of the nearest Warehouse, and those of the builder last. What other huts keep is not in it. */
    private fun inReach(world: World, building: Building): List<Store> {
        val all = shared.colonies.all().find { it.id == building.colony }?.let(shared.colonies::buildingsOf).orEmpty().filter { it.id != building.id }
        fun of(type: String) = all.filter { it.type == type }.nearestTo(building.corner).flatMap { containersOf(world, it) }
        return containersOf(world, building) + of(WAREHOUSE) + othersFor(world, building) + of(Blueprints.BUILDERS_HUT.name)
    }

    /** See [Tally.spokenFor]. It is reckoned at this moment. */
    private fun spokenFor(world: World, building: Building, type: Material, orders: Map<Material, Int>, purpose: Purpose): Int =
        shared.colonies.all().find { it.id == building.colony }?.let { Tally(world, it).spokenFor(building, type, orders, purpose) } ?: 0

    /** How much of [type] the others than [building] run short of, while a courier brings it. What is [coming] to them already is off. */
    private fun shortOf(shorts: List<Pair<Building, List<Map<Material, Int>>>>, building: Building, type: Material, coming: (Building, Material) -> Int = { _, _ -> 0 }): Int =
        shorts.filter { (hut, _) -> hut.id != building.id }.sumOf { (hut, all) -> maxOf(0, all.sumOf { it[type] ?: 0 } - coming(hut, type)) }

    /** What each hut runs short of, by what lies [inHut]. Nothing while no courier brings it. */
    private fun shortsIn(colony: Colony, inHut: (Building) -> Counts): List<Pair<Building, List<Map<Material, Int>>>> =
        if (!isCarried(colony)) emptyList() else huts(colony).map { hut ->
            val there = inHut(hut)
            hut to shared.running.map { it.runsShortOf(hut) { item -> there.count(item.key.key) } }
        }

    /** By the building and the item: since when it is asked for, and when that was last seen. */
    private val asks = HashMap<Pair<UUID, String>, Pair<Int, Int>>()

    private fun isHeld(request: Request): Boolean {
        val now = shared.plugin.server.currentTick
        asks.values.removeIf { now - it.second > HELD }
        val since = asks[request.to!!.id to request.item]?.first ?: now
        asks[request.to.id to request.item] = since to now
        return now - since <= HELD
    }

    /**
     * What the Builder's Huts lack for each building under construction, those that a builder is at first, see [Request.isFirst], then the others in their
     * order. Other than the page of the Town Hall it counts what is in the huts themselves, because the rest has to be carried there: to the hut of who is at
     * it, or to the oldest one. What lies in any of them is there, for that is not carried on. What an earlier building needs is not there for a later one.
     */
    fun orders(world: World, colony: Colony): List<List<Request>> {
        val turn = shared.builds.inTurn(colony).ifEmpty { return emptyList() }
        val stores = buildersHuts(colony.id).mapNotNull { hut -> shared.stores.ownOf(world, hut)?.takeIf { it.whyNot == null }?.let { hut to it } }.ifEmpty { return emptyList() }
        val looks = Looks()
        val chests = Together(stores.map { (_, store) -> store.counted(looks) })
        val carried = shared.builds.carried(world, colony)
        val left = HashMap<String, Int>()
        return shared.builds.orders.of(colony, turn).map { order ->
            val building = order.building
            val hut = stores.find { (hut, _) -> hut.id == order.post?.hut?.id }?.first ?: stores.first().first
            val design = building.blueprint?.takeIf { it.core != null && world.hasLoaded(building.site, it) } ?: return@map emptyList()
            // The ground comes first, so its dirt does too.
            val dirt = shared.builds.dirtFor(world, building)
            val steps = shared.builds.stillMissing(world, building, turn).byItem
            val all = if (dirt == 0) steps else mapOf("dirt" to dirt + (steps["dirt"] ?: 0)) + (steps - "dirt")
            all.mapNotNull { (item, needed) ->
                val rest = needed - carried.take(order, plain(item).type, needed)
                val there = left.getOrPut(item) { chests.count(item) }
                val used = minOf(there, rest)
                left[item] = there - used
                if (used == rest) null else Request(item, rest - used, "the ${shared.builds.title(building)}", hut, isFirst = order.post != null)
            }
        }
    }

    private companion object {
        /**
         * Swords, bows and the like stay in a hut, whatever they have been through: the guards have theirs in the chest of their tower. But not those
         * that were made for others, see [Running.givesTool]. Armour that the owner keeps in a hut stays there too; only a tower and the smith give theirs.
         */
        val CARRIED = Tool.entries - setOf(Tool.SWORD, Tool.BOW) - ARMOUR.toSet()

        /** In ticks. */
        const val FULL_FOR = 2 * 20 * 60
        const val HELD = 2 * 20 * 60
    }
}
