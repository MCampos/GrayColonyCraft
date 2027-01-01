package graycolonycraft.building

import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.feature.Spare
import org.bukkit.Material
import org.bukkit.Server
import org.bukkit.inventory.ItemStack
import java.util.UUID

/** A place for one builder: a [hut] in use, or none while the colony has no such hut. [worker] is null while nobody has it. */
internal class BuildPost(val colony: Colony, val hut: Building?, val worker: Colonist?) {
    val id: UUID get() = hut?.id ?: colony.id
}

/** An unfinished building, and who is at it. Null: it waits for a builder. */
internal data class Order(val building: Building, val post: BuildPost?)

/**
 * Who builds what. A colony has one list of orders, and each Builder's Hut one builder. A free one takes the first order that nobody has and that can go on,
 * and keeps it until it is finished. Only when nothing has gone on there for [STANDSTILL] ticks without the owner, and another order can go on, he leaves it.
 * He comes back when he is free again and it can go on. So nobody walks to and fro, and no two are ever at one building.
 *
 * A builder who is alone goes by the same rule. Nothing of this is stored: after a start it is found anew. Server thread only.
 */
internal class Orders(
    private val server: Server,
    private val colonies: ColonyService,
    private val jobs: Map<UUID, BuildJob>,
    private val inTurn: (Colony) -> List<Building>,
    /** What a builder lacks for the next steps of a building. Empty: it can go on. Null: it cannot, and that is not for material. */
    private val lacking: (BuildPost, Building) -> Set<Material>?,
    /** All that a building still needs. Null: that cannot be told now. */
    private val needed: (Building) -> Map<Material, Int>?,
    private val handsOf: (BuildPost) -> Hands?,
) {
    /** What an order that was left, or passed over, was waiting for, and until when nobody tries it again. [wasBegun]: somebody was there. */
    private class Left(val short: MutableSet<Material>, val until: Int, val wasBegun: Boolean)

    /** By the id of the post: the id of the building. */
    private val held = HashMap<UUID, UUID>()

    /** By the id of the building. */
    private val left = HashMap<UUID, Left>()

    /** By the id of the post: who worked there at the last look. */
    private val workers = HashMap<UUID, UUID>()

    /** One for each Builder's Hut in use, the oldest first, or the one of who builds without a hut. */
    fun postsOf(colony: Colony): List<BuildPost> {
        val huts = colonies.buildingsOf(colony).filter { it.type == Blueprints.BUILDERS_HUT.name && it.isInUse }
        if (huts.isEmpty()) return listOf(BuildPost(colony, null, colonies.colonistsOf(colony).find { colonies.lifeOf(it).job == Job.BUILDER.id }))
        return huts.map { BuildPost(colony, it, colonies.workerOf(it)) }
    }

    /** Those with somebody. When nobody builds at all, the first one: then its order says so. */
    fun manned(colony: Colony): List<BuildPost> = postsOf(colony).let { all -> all.filter { it.worker != null }.ifEmpty { all.take(1) } }

    /** Whether there is one builder in [colony], who is at the first order of the list, and he has left none. */
    fun isByTheList(colony: Colony): Boolean {
        val post = manned(colony).singleOrNull() ?: return false
        val open = inTurn(colony).filter { it.id in jobs }
        return held[post.id] == open.firstOrNull()?.id && open.none { wasLeft(it) && !wasPassedOver(it) }
    }

    /** All orders of [colony]: first those that somebody is at, then the others, each in the order of the list. */
    fun of(colony: Colony, turn: List<Building> = inTurn(colony)): List<Order> {
        val posts = manned(colony)
        val (taken, open) = turn.map { Order(it, holderIn(posts, it)) }.partition { it.post != null }
        return taken + open
    }

    private fun holderIn(posts: List<BuildPost>, building: Building): BuildPost? = if (building.id !in jobs) null else posts.find { held[it.id] == building.id }

    /** Who is at [building]. Null: nobody, and nothing may be done there. */
    fun holderOf(building: Building, colony: Colony): BuildPost? = holderIn(manned(colony), building)

    /** What the builder of [post] is at. */
    fun heldBy(post: BuildPost, turn: List<Building> = inTurn(post.colony)): Building? = manned(post.colony).let { posts -> turn.find { holderIn(posts, it)?.id == post.id } }

    /** Whether [building] waits for a builder who is at another one. */
    fun waits(building: Building, colony: Colony, turn: List<Building>): Boolean {
        return building in turn && turn.any { it.id in jobs } && holderOf(building, colony) == null
    }

    /** Whether somebody has gone away from [building], or passed it over, because it waits for something. */
    fun wasLeft(building: Building) = building.id in left

    /** Whether [building] could not be begun when its turn came, and nobody has been there since. */
    fun wasPassedOver(building: Building) = left[building.id]?.wasBegun == false

    /** The material for which [building] was left or passed over, the first that was lacking first. */
    fun leftFor(building: Building): List<Material> = left[building.id]?.short.orEmpty().toList()

    /** Gives each free builder something to do. Once a second for each colony, and as soon as an order comes or ends. */
    fun look(colony: Colony) {
        val posts = manned(colony)
        val open = inTurn(colony).filter { it.id in jobs }
        letGo(colony, posts, open)
        for (post in posts) {
            val now = open.find { it.id == held[post.id] }
            val free = open.filter { it.id !in held.values }
            if (now == null) {
                give(post, free.find { canGoOn(post, it) } ?: free.firstOrNull() ?: continue, isAlone = posts.size == 1)
            } else if (post.hut == null && payerOfAll(free) != null && (isStuck(now) || lacking(post, now) == null)) {
                jobs.getValue(now.id).changeBuilder()
                give(post, payerOfAll(free)!!)
            } else if (isStuck(now)) {
                val other = free.find { canGoOn(post, it) } ?: continue
                val lacks = jobs.getValue(now.id).lacks?.let { plain(it.first).type }
                left[now.id] = Left(listOfNotNull(lacks).toCollection(LinkedHashSet()), if (lacks == null) server.currentTick + NOT_AGAIN else 0, wasBegun = true)
                // Or he would be asked for there too.
                jobs.getValue(now.id).changeBuilder()
                give(post, other)
            }
        }
    }

    /** The first Builder's Hut, without which nothing else can be paid. So nobody waits elsewhere for it, whatever it lacks itself. Null: not among them. */
    private fun payerOfAll(free: List<Building>): Building? = free.find { it.type == Blueprints.BUILDERS_HUT.name && !it.isInUse }

    /** Posts that are gone or that nobody has any more keep no order, and a new builder is another body. */
    private fun letGo(colony: Colony, posts: List<BuildPost>, open: List<Building>) {
        val there = jobs.keys
        val ids = open.map { it.id }.toSet()
        val without = held.filter { (post, order) -> order !in there || order in ids && posts.none { it.id == post } }
        for ((post, order) in without) {
            held.remove(post)
            jobs[order]?.changeBuilder()
        }
        left.keys.retainAll(there)
        for (post in postsOf(colony)) {
            val who = post.worker?.id
            val before = if (who == null) workers.remove(post.id) else workers.put(post.id, who)
            if (before != null && before != who) held[post.id]?.let { jobs[it]?.changeBuilder() }
        }
    }

    private fun give(post: BuildPost, building: Building, isAlone: Boolean = false) {
        held[post.id] = building.id
        left.remove(building.id)
        val job = jobs.getValue(building.id)
        // It may still have another builder, or know this one from before he was elsewhere.
        if (!isAlone || !job.isFresh) job.begin()
    }

    private fun canGoOn(post: BuildPost, building: Building): Boolean {
        val before = left[building.id]
        if (before != null && server.currentTick < before.until) return false
        val short = lacking(post, building) ?: return false
        // What comes of it from now on is kept for it, or orders that come later could use it up for ever.
        if (short.isNotEmpty()) left.getOrPut(building.id) { Left(LinkedHashSet(), 0, wasBegun = false) }.short += short
        return short.isEmpty()
    }

    /** Nothing has gone on at [building] for a while, and by itself nothing will. */
    private fun isStuck(building: Building): Boolean = standsStill(building) && jobs[building.id]?.needsOwner == true

    private fun standsStill(building: Building): Boolean = jobs[building.id]?.standsSince?.let { server.currentTick - it >= STANDSTILL } == true

    /**
     * What the builder of [post] has to leave where it is while he is at [building]: what the orders before it still need. Of one that stands still, or was
     * left, that is only what it waits for, so that it holds up nobody and goes on some day.
     */
    fun keptFrom(post: BuildPost, building: Building): Map<Material, Int> {
        val posts = manned(post.colony)
        val kept = HashMap<Material, Int>()
        for (other in inTurn(post.colony).takeWhile { it.id != building.id }) {
            val holder = holderIn(posts, other)
            if (holder?.id == post.id) continue
            val only = if (holder != null && !isStuck(other)) null else waitsFor(other)
            if (only?.isEmpty() == true) continue
            val hands = holder?.let(handsOf)
            for ((type, count) in needed(other) ?: continue) {
                if (only != null && type !in only) continue
                val left = count - (hands?.count(type) ?: 0)
                if (left > 0) kept.merge(type, left, Int::plus)
            }
        }
        return kept
    }

    private fun waitsFor(building: Building): Set<Material> =
        left[building.id]?.short ?: setOfNotNull(jobs[building.id]?.takeIf { isStuck(building) }?.lacks?.let { plain(it.first).type })

    /**
     * What the builder of [post], who stands still at [building], gives back although he needs it there: an order before it waits for that.
     */
    fun givenUpBy(post: BuildPost, building: Building): Set<Material> {
        // He asks in the middle of a try, when it is not known yet what comes of it.
        if (!standsStill(building)) return emptySet()
        return inTurn(post.colony).takeWhile { it.id != building.id }.flatMapTo(HashSet()) { waitsFor(it) }
    }

    companion object {
        /** In ticks: 30 seconds. */
        const val STANDSTILL = 30 * 20

        /** So long nobody tries an order again that waits for something else than material: 5 minutes. */
        const val NOT_AGAIN = 5 * 60 * 20

        /** So many of the next steps have to be paid for, or all the rest, before a builder sets off to another building. */
        const val AHEAD = 16
    }
}

/**
 * What the builders of a colony carry, for who goes over its orders: each thing counts for one of them only. Who is at an order has his things for that one
 * first. What is over is there for those that nobody is at: he uses it there next, or brings it back. Make a new one for each list.
 */
internal class DealtOut(loads: List<Pair<UUID?, Hands>>) {
    private val left = loads.map { (post, hands) -> post to HashMap(hands.contents) }

    /** How many of the [needed] pieces of [type] for [order] are in the hands. They are off for all later ones. Ask for the orders as [Orders.of] has them. */
    fun take(order: Order, type: Material, needed: Int): Int {
        var open = needed
        for ((post, things) in left) {
            if (open == 0) break
            if (order.post != null && order.post.id != post) continue
            val some = minOf(open, things[type] ?: continue)
            things[type] = things.getValue(type) - some
            open -= some
        }
        return needed - open
    }
}

/**
 * [whole], as a builder sees it who leaves there what others need, see [Orders.keptFrom]. The room in it is for everybody. What is [kept]
 * lies in the last containers, and is asked anew each time.
 */
internal class SharedStore(
    private val whole: Store,
    /** Whether the tools in this container are for somebody else. */
    private val isOthers: (Store) -> Boolean = { false },
    private val kept: () -> Map<Material, Int>,
) : Store by whole, CountsAtOnce {
    override val from: List<Store>
        get() {
            val all = whole.from
            val stays = kept()
            return all.map { one -> Part(one, Spare(one, all) { stays[it] ?: 0 }, isOthers(one)) }
        }
    override val into: List<Store> get() = whole.into

    override fun count(item: String): Int = from.sumOf { it.count(item) }
    override fun special(item: String): Int = whole.special(item)
    override fun countedBy(looks: Looks): Counts = Together(from.map { it.counted(looks) })
    override fun contents(): Map<Material, Int> =
        from.flatMap { it.contents().entries }.groupBy({ it.key }, { it.value }).mapValues { (_, counts) -> counts.sum() }

    override fun take(item: String, count: Int): Boolean = count <= count(item) && whole.take(item, count)
    override fun takeWhole(item: String, count: Int): Boolean = count <= count(item) && whole.takeWhole(item, count)

    override fun bestTool(kind: Tool, level: Int): ItemStack? = placeWith(kind, level)?.bestTool(kind, level)
    override fun takeTool(kind: Tool, level: Int): ItemStack? = placeWith(kind, level)?.takeTool(kind, level)

    override fun keptTool(kind: Tool): ItemStack? = from.mapNotNull { it.keptTool(kind) }.maxByOrNull { it.worth }

    /** One container: plain things as [seen], all else as it is, but without the tools when they are [others]. */
    private class Part(private val whole: Store, private val seen: Spare, private val others: Boolean) : Store by whole, CountsAtOnce {
        override fun bestTool(kind: Tool, level: Int): ItemStack? = if (others) null else whole.bestTool(kind, level)
        override fun takeTool(kind: Tool, level: Int): ItemStack? = if (others) null else whole.takeTool(kind, level)
        override fun keptTool(kind: Tool): ItemStack? = if (others) null else whole.keptTool(kind)
        override val from: List<Store> get() = listOf(this)
        override val into: List<Store> get() = listOf(this)
        override fun count(item: String): Int = seen.count(item)
        override fun countedBy(looks: Looks): Counts = seen.countedBy(looks)
        override fun contents(): Map<Material, Int> = seen.contents()
        override fun take(item: String, count: Int): Boolean = seen.take(item, count)
        override fun takeWhole(item: String, count: Int): Boolean = seen.takeWhole(item, count)
    }
}
