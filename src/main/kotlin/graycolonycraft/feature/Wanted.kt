package graycolonycraft.feature

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Counts
import graycolonycraft.building.DealtOut
import graycolonycraft.building.Looks
import graycolonycraft.building.Order
import graycolonycraft.building.counted
import graycolonycraft.building.hasLoaded
import graycolonycraft.building.needsOf
import graycolonycraft.building.plain
import graycolonycraft.building.withDirt
import graycolonycraft.colony.Colony
import org.bukkit.Material
import org.bukkit.World
import java.util.IdentityHashMap
import java.util.UUID

/** Somebody makes [count] more of [what] for others, see [Wanted.promise]. */
internal class Promise(
    val maker: Building,
    val what: String,
    count: Int,
    internal val who: UUID,
    internal var workedAt: Int,
    /** See [Request.isForStore]. */
    val isForStore: Boolean = false,
    /** It is made out of what is over. No request counts on it. */
    val isUnasked: Boolean = false,
) {
    /** How many are still to come. */
    var count = count
        internal set
}

/**
 * What a colony lacks, the most urgent first, and who makes it: first for the buildings that the builders are at, then what the features ask for, then
 * for the buildings that wait for a builder, then what the owner has ordered for himself, and at last for the [Minimum] stock. It only looks, and loads no chunk. Never ask it from inside [Running.requests]. Nothing of it is
 * stored. Server thread only.
 */
internal class Wanted(private val shared: Shared) {
    /** [requests] are what nobody makes, [made] what somebody has promised, and [unknown] the reasons why more may be missing. */
    internal class Missing(val requests: List<Request>, val unknown: List<String>, val made: List<Pair<Request, Building>>)

    /** How a [request] stands: what of it is [there] and only has to be brought, what is [made] by whom, and how many [nobody] has or makes. */
    internal class Standing(val request: Request, val there: List<Goods.Place>, val made: List<Pair<Building, Int>>) {
        val nobody: Int = request.count - there.sumOf { it.count } - made.sumOf { it.second }
    }

    /** All that is asked for, the most urgent first, with the reasons why more may be missing. */
    internal class Answer(val all: List<Standing>, val unknown: List<String>, internal val at: Int)

    /** The last one of each colony, by its id. */
    private val answers = HashMap<UUID, Answer>()

    private val promises = mutableListOf<Promise>()
    private val now: Int get() = shared.plugin.server.currentTick

    /** For the owner. What a feature asks for is in it as it says, also when it lies ready somewhere and has only to be brought. */
    fun missing(colony: Colony): Missing {
        val unknown = mutableListOf<String>()
        return split(colony, all(colony, unknown), unknown)
    }

    /**
     * For who makes things: what lies nowhere in the colony and nobody has promised. Two that ask one after the other never get the same. What a feature
     * asks for without [Request.to] is not in it: nobody could bring it. It looks at every order, so ask it once a second at most.
     */
    fun toMake(colony: Colony): List<Request> = if (worldOf(colony) == null) emptyList() else look(colony).all.filter { it.nobody > 0 && canGetTo(it.request) }.map { it.request.with(it.nobody) }

    /**
     * For the owner: where that is what the colony lacks. It may be [age] ticks old, because it costs as much as [toMake]. Whoever asks that one has
     * brought this up to date too.
     */
    fun answer(colony: Colony, age: Int = 0): Answer = answers[colony.id]?.takeIf { now - it.at < age } ?: look(colony)

    /**
     * What is lacking in [building], as in [answer]. In the Builder's Hut that is the material for all that is ordered. What only the minimum stock lacks or
     * the owner has ordered for himself is not in it: nobody has to see to that.
     */
    fun lackingIn(colony: Colony, building: Building, age: Int): List<Standing> = answer(colony, age).all.filter { it.request.to?.id == building.id && it.request.isNeeded }

    /** Without a Builder's Hut in use nothing gets to the builder, and it would be made again and again. */
    private fun canGetTo(request: Request) = if (request.isOfFeature) request.to != null else request.to?.isInUse == true

    private fun look(colony: Colony): Answer {
        val unknown = mutableListOf<String>()
        val all = all(colony, unknown)
        val can = all.filter(::canGetTo)
        val world = worldOf(colony)
        val ready = if (world == null) emptyList() else shared.goods.ready(world, colony, can)
        val places = can.zip(ready).toMap(IdentityHashMap())
        val left = can.map { request -> request.with(request.count - places[request].orEmpty().sumOf { it.count }) }
        val made = can.zip(promisedTo(colony, left)).toMap(IdentityHashMap())
        return Answer(all.map { Standing(it, places[it].orEmpty(), made[it].orEmpty()) }, unknown, now).also { answers[colony.id] = it }
    }

    private fun worldOf(colony: Colony): World? = shared.plugin.server.worlds.find { it.key.toString() == colony.centre.world }

    // ---- Who makes it

    /**
     * Whoever works in [maker] makes [count] of what [request] asks for, or as many as nobody else makes. Null: none is wanted, or nobody works there.
     * The word ends by itself two minutes after the last [goesOn], and when that worker or the building is gone.
     */
    fun promise(maker: Building, request: Request, count: Int = request.count): Promise? {
        val colony = shared.colonies.all().find { it.id == maker.colony } ?: return null
        val who = shared.colonies.workerOf(maker)?.id ?: return null
        val some = minOf(count, toMake(colony).filter { it.what == request.what }.sumOf { it.count })
        return if (some <= 0) null else Promise(maker, request.what, some, who, now, request.isForStore).also { promises += it }
    }

    /** Whoever works in [maker] makes [count] of [item] out of what is over, without a request. Null: nobody works there. For the rest it is as [promise]. */
    fun promiseUnasked(maker: Building, item: String, count: Int): Promise? {
        val who = shared.colonies.workerOf(maker)?.id ?: return null
        return Promise(maker, "$item out of what is over", count, who, now, isUnasked = true).also { promises += it }
    }

    /** One step of the work for it is done. False: the word has ended meanwhile, and another one may have given his. */
    fun goesOn(promise: Promise): Boolean {
        if (!isOn(promise)) return false
        promise.workedAt = now
        return true
    }

    /** So many of them lie in a chest now. Not before: until then nobody else sees them. */
    fun haveCome(promise: Promise, count: Int) {
        promise.count = maxOf(0, promise.count - count)
        if (promise.count == 0) promises -= promise
    }

    fun end(promise: Promise) {
        promises -= promise
    }

    fun isOn(promise: Promise): Boolean {
        forget()
        return promise in promises
    }

    private fun forget() {
        promises.removeIf { now - it.workedAt > HOLDS || workerOf(it) != it.who }
    }

    /** How many of [promise] somebody still needs. Fewer than promised when an order was given up, or a player has brought some. */
    fun stillWanted(promise: Promise): Int {
        val colony = shared.colonies.all().find { it.id == promise.maker.colony } ?: return 0
        if (!isOn(promise)) return 0
        if (promise.isUnasked) return promise.count
        val before = promises.takeWhile { it !== promise }.filter { it.maker.colony == colony.id && it.what == promise.what }.sumOf { it.count }
        return (notThere(colony).filter { it.what == promise.what }.sumOf { it.count } - before).coerceIn(0, promise.count)
    }

    private fun workerOf(promise: Promise): UUID? = shared.colonies.all().find { it.id == promise.maker.colony }
        ?.let { shared.colonies.buildingsOf(it).find { building -> building.id == promise.maker.id && building.isInUse } }
        ?.let { shared.colonies.workerOf(it)?.id }

    /** What of [all] is promised goes to the first who need it. */
    private fun promisedTo(colony: Colony, all: List<Request>): List<List<Pair<Building, Int>>> {
        forget()
        val left = promises.filter { it.maker.colony == colony.id }.associateWith { it.count }.toMutableMap()
        return all.map { request ->
            var rest = request.count
            left.keys.filter { it.what == request.what }.mapNotNull { promise ->
                val some = minOf(rest, left.getValue(promise))
                left[promise] = left.getValue(promise) - some
                rest -= some
                if (some == 0) null else promise.maker to some
            }
        }
    }

    private fun split(colony: Colony, all: List<Request>, unknown: List<String>): Missing {
        val promised = all.zip(promisedTo(colony, all))
        val open = promised.mapNotNull { (request, makers) -> (request.count - makers.sumOf { it.second }).let { if (it == 0) null else request.with(it) } }
        return Missing(open, unknown, promised.flatMap { (request, makers) -> makers.map { (maker, count) -> request.with(count) to maker } })
    }

    // ---- What is lacking

    private fun all(colony: Colony, unknown: MutableList<String>): List<Request> {
        // What an earlier building needs is not there for a later one.
        val used = HashMap<String, Int>()
        val (first, later) = shared.builds.orders.of(colony).partition { it.post != null }
        val payers = Payers(colony)
        val carried = if (first.isEmpty() && later.isEmpty()) null else worldOf(colony)?.let { shared.builds.carried(it, colony) }
        fun of(orders: List<Order>) = orders.flatMap { ofBuilding(colony, it, payers, used, carried, unknown) }
        val now = of(first)
        val (needed, others) = shared.running.flatMap { it.requests(colony) }.filter { it.count > 0 }.partition { it.isNeeded }
        val (wishes, forStore) = others.partition { it.isWish }
        return now + needed + of(later) + wishes + forStore + worldOf(colony)?.let { shared.minimum.requests(it, colony) }.orEmpty()
    }

    /** [all] without what lies ready for it or is on its way. */
    private fun notThere(colony: Colony): List<Request> {
        val world = worldOf(colony) ?: return emptyList()
        return shared.goods.notReady(world, colony, all(colony, mutableListOf()).filter(::canGetTo))
    }

    private fun worldOf(building: Building): World? = shared.plugin.server.worlds.find { it.key.toString() == building.corner.world }

    /** What there is of everything in one store, and why it cannot be used. */
    private class Payer(val whyNot: String?, val counts: Counts?)

    /** The stores that pay for the orders of [colony], for one list: each is looked at once, however many orders it pays for. */
    private inner class Payers(private val colony: Colony) {
        private val looks = Looks()
        private val known = HashMap<Pair<UUID, UUID?>, Payer>()

        /** Of a [hut] that pays for itself its own, else that of the colony. */
        fun of(world: World, hut: Building?): Payer = known.getOrPut(world.uid to hut?.id) {
            val store = shared.goods.onlyAsked { if (hut != null) shared.stores.of(world, hut) else shared.stores.ofColony(world, colony) }
            val whyNot = store?.whyNot
            Payer(whyNot, if (whyNot == null) store?.counted(looks) else null)
        }
    }

    /** [used] of the chests of the colony is for the buildings before this one, and what is gone of what its builders have [carried]. */
    private fun ofBuilding(
        colony: Colony,
        order: Order,
        payers: Payers,
        used: MutableMap<String, Int>,
        carried: DealtOut?,
        unknown: MutableList<String>,
    ): List<Request> {
        val building = order.building
        val design = building.blueprint ?: return emptyList()
        // One without a core is free.
        if (design.core == null) return emptyList()
        val title = "the ${shared.builds.title(building)}"
        val world = worldOf(building)
        if (world == null || !world.hasLoaded(building.site, design)) {
            unknown += "$title: its place is not loaded, because nobody is near"
            return emptyList()
        }
        // The chest of a hut that is not in use yet pays for nothing else.
        val ownChest = shared.builds.isFirstHut(building)
        val payer = payers.of(world, building.takeIf { ownChest })
        payer.whyNot?.let {
            unknown += "$title: $it"
            return emptyList()
        }
        val store = payer.counts
        val hut = if (ownChest) building else order.post?.hut ?: shared.colonies.buildingsOf(colony).find { it.type == Blueprints.BUILDERS_HUT.name && it.isInUse }
        return withDirt(needsOf(shared.builds.missingItems(world, building), store), shared.builds.dirtFor(world, building), store).mapNotNull { need ->
            // What a builder carries and does not use here he brings back.
            val ofChest = need.needed - (carried?.take(order, plain(need.item).type, need.needed) ?: 0)
            val usedBefore = if (ownChest) 0 else used[need.item] ?: 0
            if (!ownChest) used[need.item] = usedBefore + ofChest
            val lacks = ofChest - maxOf(0, need.inChest - usedBefore)
            if (lacks > 0) Request(need.item, lacks, title, hut, isOfFeature = false, isFirst = order.post != null) else null
        }
    }

    private companion object {
        /** In ticks. */
        const val HOLDS = 2 * 20 * 60
    }
}
