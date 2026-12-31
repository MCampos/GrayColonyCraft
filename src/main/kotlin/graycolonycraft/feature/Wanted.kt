package graycolonycraft.feature

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Counts
import graycolonycraft.building.Looks
import graycolonycraft.building.counted
import graycolonycraft.building.hasLoaded
import graycolonycraft.building.needsOf
import graycolonycraft.building.withDirt
import graycolonycraft.colony.Colony
import org.bukkit.Material
import org.bukkit.World
import java.util.UUID

/** Somebody makes [count] more of [what] for others, see [Wanted.promise]. */
internal class Promise(val maker: Building, val what: String, count: Int, internal val who: UUID, internal var workedAt: Int) {
    /** How many are still to come. */
    var count = count
        internal set
}

/**
 * What a colony lacks, the most urgent first, and who makes it: first for the building that the builder is at, then what the features ask for, then
 * for the buildings that wait for the builder. It only looks, and loads no chunk. Never ask it from inside [Running.requests]. Nothing of it is
 * stored. Server thread only.
 */
internal class Wanted(private val shared: Shared) {
    /** [requests] are what nobody makes, [made] what somebody has promised, and [unknown] the reasons why more may be missing. */
    internal class Missing(val requests: List<Request>, val unknown: List<String>, val made: List<Pair<Request, Building>>)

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
    fun toMake(colony: Colony): List<Request> = split(colony, notThere(colony), emptyList()).requests

    // ---- Who makes it

    /**
     * Whoever works in [maker] makes [count] of what [request] asks for, or as many as nobody else makes. Null: none is wanted, or nobody works there.
     * The word ends by itself two minutes after the last [goesOn], and when that worker or the building is gone.
     */
    fun promise(maker: Building, request: Request, count: Int = request.count): Promise? {
        val colony = shared.colonies.all().find { it.id == maker.colony } ?: return null
        val who = shared.colonies.workerOf(maker)?.id ?: return null
        val some = minOf(count, toMake(colony).filter { it.what == request.what }.sumOf { it.count })
        return if (some <= 0) null else Promise(maker, request.what, some, who, now).also { promises += it }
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
        val before = promises.takeWhile { it !== promise }.filter { it.maker.colony == colony.id && it.what == promise.what }.sumOf { it.count }
        return (notThere(colony).filter { it.what == promise.what }.sumOf { it.count } - before).coerceIn(0, promise.count)
    }

    private fun workerOf(promise: Promise): UUID? = shared.colonies.all().find { it.id == promise.maker.colony }
        ?.let { shared.colonies.buildingsOf(it).find { building -> building.id == promise.maker.id && building.isInUse } }
        ?.let { shared.colonies.workerOf(it)?.id }

    /** What of [all] is promised goes to the first who need it. */
    private fun split(colony: Colony, all: List<Request>, unknown: List<String>): Missing {
        forget()
        val left = promises.filter { it.maker.colony == colony.id }.associateWith { it.count }.toMutableMap()
        val made = mutableListOf<Pair<Request, Building>>()
        val open = all.mapNotNull { request ->
            var rest = request.count
            for (promise in left.keys.filter { it.what == request.what }) {
                val some = minOf(rest, left.getValue(promise))
                if (some == 0) continue
                left[promise] = left.getValue(promise) - some
                rest -= some
                made += request.with(some) to promise.maker
            }
            if (rest == 0) null else request.with(rest)
        }
        return Missing(open, unknown, made)
    }

    // ---- What is lacking

    private fun all(colony: Colony, unknown: MutableList<String>): List<Request> {
        // What an earlier building needs is not there for a later one.
        val used = HashMap<String, Int>()
        val usedOfHands = HashMap<String, Int>()
        val payers = Payers(colony)
        val turn = shared.builds.inTurn(colony)
        val first = turn.firstOrNull()?.let { ofBuilding(colony, it, payers, used, usedOfHands, unknown, isFirst = true) }.orEmpty()
        val asked = shared.running.flatMap { it.requests(colony) }.filter { it.count > 0 }
        return first + asked + turn.drop(1).flatMap { ofBuilding(colony, it, payers, used, usedOfHands, unknown) }
    }

    /** [all] without what lies ready for it or is on its way. */
    private fun notThere(colony: Colony): List<Request> {
        val world = shared.plugin.server.worlds.find { it.key.toString() == colony.centre.world } ?: return emptyList()
        val all = all(colony, mutableListOf())
        val (asked, ordered) = all.partition { it.isOfFeature }
        // Without a Builder's Hut in use nothing gets to the builder, and it would be made again and again.
        val (first, later) = ordered.filter { it.to?.isInUse == true }.partition { it.isFirst }
        return shared.goods.notReady(world, colony, first + asked + later)
    }

    private fun worldOf(building: Building): World? = shared.plugin.server.worlds.find { it.key.toString() == building.corner.world }

    /** What there is of everything in one store, and why it cannot be used. */
    private class Payer(val whyNot: String?, val counts: Counts?)

    /** The stores that pay for the orders of [colony], for one list: each is looked at once, however many orders it pays for. */
    private inner class Payers(private val colony: Colony) {
        private val looks = Looks()
        private val known = HashMap<Pair<UUID, UUID?>, Payer>()

        /** Of a [hut] of the builder its own, else that of the colony. */
        fun of(world: World, hut: Building?): Payer = known.getOrPut(world.uid to hut?.id) {
            val store = shared.goods.onlyAsked { if (hut != null) shared.stores.of(world, hut) else shared.stores.ofColony(world, colony) }
            val whyNot = store?.whyNot
            Payer(whyNot, if (whyNot == null) store?.counted(looks) else null)
        }
    }

    /** [used] of the chest of the colony, and [usedOfHands] of what its builder carries, is for the buildings before this one. */
    private fun ofBuilding(
        colony: Colony,
        building: Building,
        payers: Payers,
        used: MutableMap<String, Int>,
        usedOfHands: MutableMap<String, Int>,
        unknown: MutableList<String>,
        isFirst: Boolean = false,
    ): List<Request> {
        val design = building.blueprint ?: return emptyList()
        // One without a core is free.
        if (design.core == null) return emptyList()
        val title = "the ${shared.builds.title(building)}"
        val world = worldOf(building)
        if (world == null || !world.hasLoaded(building.site, design)) {
            unknown += "$title: its place is not loaded, because nobody is near"
            return emptyList()
        }
        val ownChest = building.type == Blueprints.BUILDERS_HUT.name
        val payer = payers.of(world, building.takeIf { ownChest })
        payer.whyNot?.let {
            unknown += "$title: $it"
            return emptyList()
        }
        val store = payer.counts
        val hut = if (ownChest) building else shared.colonies.buildingsOf(colony).find { it.type == Blueprints.BUILDERS_HUT.name && it.isInUse }
        val hands = shared.builds.handsAt(world, building.site)
        return withDirt(needsOf(shared.builds.missingItems(world, building), store, hands), shared.builds.dirtFor(world, building), store, hands).mapNotNull { need ->
            // What the builder carries and does not use here he brings back.
            val before = usedOfHands[need.item] ?: 0
            val ofHands = minOf(need.needed, maxOf(0, need.carried - before))
            usedOfHands[need.item] = before + ofHands
            val ofChest = need.needed - ofHands
            // The chest of a hut that is not in use yet pays for nothing else.
            val paysForAll = !ownChest || building.isInUse
            val usedBefore = if (paysForAll) used[need.item] ?: 0 else 0
            if (paysForAll) used[need.item] = usedBefore + ofChest
            val lacks = ofChest - maxOf(0, need.inChest - usedBefore)
            if (lacks > 0) Request(need.item, lacks, title, hut, isOfFeature = false, isFirst = isFirst) else null
        }
    }

    private companion object {
        /** In ticks. */
        const val HOLDS = 2 * 20 * 60
    }
}
