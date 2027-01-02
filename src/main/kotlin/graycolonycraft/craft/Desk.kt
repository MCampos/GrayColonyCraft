package graycolonycraft.craft

import graycolonycraft.building.Building
import graycolonycraft.building.Hands
import graycolonycraft.building.commonBuildingsOf
import graycolonycraft.colony.Colony
import graycolonycraft.feature.Promise
import graycolonycraft.feature.Purpose
import graycolonycraft.feature.Request
import graycolonycraft.feature.Shared
import graycolonycraft.food.item
import graycolonycraft.mine.workingLevel
import graycolonycraft.food.worldOf
import graycolonycraft.warehouse.WAREHOUSE
import org.bukkit.Material
import org.bukkit.World

/** What somebody makes just now: [recipe] so many [times] more, each time out of [takes]. Its word for it is [promise]. So much of [takes] others [lacked] when it began. */
internal class Task(
    val recipe: Recipe,
    val takes: Map<Material, Int>,
    var times: Int,
    val promise: Promise,
    val lacked: Map<Material, Int>,
    /** What it is made for, and so how much of [takes] is left to others. */
    val purpose: Purpose = if (promise.isForStore) Purpose.STORE else Purpose.NEED,
    /** So many of each of [takes] stay in the colony in any case. */
    val above: Int = 0,
) {
    /** Nothing more is made. What is in the hands goes into the chest. */
    var isOver = false
}

/**
 * What one maker of a [trade] does next, and what it lacks for the rest. It goes through all that is wanted, the most urgent first: what can be made takes its
 * material off for those behind it, and for what cannot be made the material is asked for. That is an entry of the list then, so whoever can make it
 * finds it there, also this one itself. What is for the minimum stock comes after all else, and so does its material. Server thread only.
 */
internal class Desk(private val shared: Shared, val trade: Trade, private val colony: Colony, private val hands: Hands, private val hutNow: () -> Building) {
    /** [need] of [type] for this hut. Of what lies in its own chest [others] are spoken for. */
    private class Ask(val type: Material, val need: Int, val others: Int, val isForStore: Boolean)

    private val demand = Demand.of(shared)
    private var asks: List<Ask> = emptyList()

    /** What it asks for the material of, see [Demand.asksFor], and the material that another hut of the trade asks for. */
    private var asksFor: Set<String> = emptySet()
    private var askedByOthers: Set<Material> = emptySet()
    val hut: Building get() = hutNow()

    /** What it is at. */
    var task: Task? = null

    /** How much of something in the [hands] is only there to be burnt. It may be of the same kind as what is made, or as what that is made of, and counts as neither. */
    var toBurn: (Material) -> Int = { 0 }

    private fun inHands(type: Material) = hands.count(type) - toBurn(type)

    private var next: Choice? = null

    /** See [Demand.turn]. */
    fun isItsTurn(): Boolean = demand.turn(colony, this)

    /** There is something for [begin]. */
    val hasNext: Boolean get() = next != null
    val lacking: Set<Material> get() = asks.mapTo(LinkedHashSet()) { it.type } + askedByOthers

    /** Of what is wanted this hut could make these, see [Request.what], also when there is nothing to make them of. As it was at the last look. */
    var wanted: Set<String> = emptySet()
        private set

    /** At the last look there was something that is wanted and could be made at once, whatever it is at. */
    var canMakeWanted = false
        private set

    private class Choice(val request: Request, val recipe: Recipe, val takes: Map<Material, Int>, val times: Int)

    /** Of one material: how many are [free] for this hut, how many it may use up [forStore], and how many lie in its own chest, see [ownOf]. */
    private class Count(val free: Int, val forStore: Int, val own: Int)

    /** A look at the list as it was [wanted] then: what of it is [left] to count, and in which tick it went on last. */
    private class Round(val wanted: List<Request>, val left: ArrayDeque<Material>, var at: Int) {
        val counted = HashMap<Material, Count>()
    }

    private var round: Round? = null

    /**
     * Goes on with a look at the whole list. How much of a material is free is worked out over all orders, so it counts one in a [Demand.turn]. True: it was
     * the last one. What can be made first is for [begin] then, and what is lacking is asked for.
     */
    fun look(world: World): Boolean {
        demand.looks(hut)
        val now = shared.plugin.server.currentTick
        var round = round?.takeIf { now - it.at <= OLD }
        if (round == null) {
            val wanted = demand.of(colony)
            if (!isItsTurn()) return false
            round = Round(wanted, toCount(world, wanted), now).also { this.round = it }
        } else {
            if (!isItsTurn()) return false
            val type = round.left.removeFirst()
            // What the task has yet to fetch lies there too, but it is spoken for.
            val tally = shared.goods.Tally(world, colony)
            val forStore = if (round.wanted.any { it.isForStore }) tally.free(hut, type, Purpose.STORE) else 0
            round.counted[type] = Count(maxOf(0, tally.free(hut, type) - stillToFetch(type)), maxOf(0, forStore - stillToFetch(type)), ownOf(world, type))
            round.at = now
        }
        if (round.left.isNotEmpty()) return false
        this.round = null
        plan(round)
        return true
    }

    /** Every material that [plan] may ask for and that lies in some chest of the colony. Of the others nothing is free. */
    private fun toCount(world: World, wanted: List<Request>): ArrayDeque<Material> {
        val there = shared.colonies.commonBuildingsOf(colony).flatMap { shared.stores.containersOf(world, it) }.flatMapTo(HashSet()) { it.contents().keys }
        val needs = wanted.flatMap(::knownFor).distinct().flatMap { it.needs }
        val behind = needs.filter { it.any.size > 1 }.flatMap { it.any }.mapNotNull { demand.knownFor(colony, it) }.flatMap { it.needs }
        return (needs + behind).flatMap { it.any }.distinct().filterTo(ArrayDeque()) { it in there }
    }

    /** By which recipes this hut can make what [request] asks for, the one to be used first in front. */
    private fun knownFor(request: Request): List<Recipe> {
        val taught = shared.colonies.knownIn(hut, trade)
        return trade.recipesFor(request).filter { it.key in taught && hut.workingLevel >= it.from }
    }

    /** What this hut could make and somebody asks for, but it lies in the Warehouse already and only has to be brought. */
    fun readyInWarehouse(): List<Material> = shared.wanted.answer(colony, age = OLD).all
        .filter { one -> one.there.any { it.owner.type == WAREHOUSE && !it.isOnTheWay } }.mapNotNull { knownFor(it.request).firstOrNull()?.product }.distinct()

    private fun plan(round: Round) {
        val free = HashMap<Material, Int>()
        fun freeOf(type: Material): Int = free[type] ?: round.counted[type]?.free ?: 0
        // What those who need something still wait for. The minimum stock leaves it to them.
        val reserved = HashMap<Material, Int>()
        fun freeForStore(type: Material): Int {
            val counted = round.counted[type] ?: return 0
            return maxOf(0, counted.forStore - (counted.free - freeOf(type)) - (reserved[type] ?: 0))
        }
        var first: Choice? = null
        val mine = HashSet<String>()
        val others = HashSet<Material>()

        /** Each of [wanted] gets its material out of what is [open] to it. The answer is what is lacking for them. */
        fun goThrough(wanted: List<Request>, isForStore: Boolean, open: (Material) -> Int): List<Ask> {
            val needs = LinkedHashMap<Material, Int>()
            val heldFor = HashMap<Material, Int>()
            for (all in wanted.groupBy { it.what }.values) {
                val known = knownFor(all.first())
                // The first that can be made now. When none can, its material is asked for.
                val recipe = known.find { it.needs.all { need -> need.any.any { type -> open(type) >= need.count } } } ?: known.find { it.precious == null } ?: continue
                val times = recipe.timesFor(all.sumOf { it.count })
                val takes = recipe.needs.associate { choose(it, open) to it.count }
                val possible = minOf(times, takes.minOf { (type, count) -> open(type) / count })
                if (!isForStore) takes.forEach { (type, count) -> reserved.merge(type, count * (times - possible), Int::plus) }
                if (possible > 0) {
                    takes.forEach { (type, count) -> free[type] = freeOf(type) - count * possible }
                    if (first == null) first = Choice(all.first().with(all.sumOf { it.count }), recipe, takes, minOf(possible, trade.load * trade.atOnce(recipe, hut.workingLevel)))
                    continue
                }
                val short = takes.filter { (type, count) -> open(type) < count }
                val what = all.first().what
                if (demand.asksFor(colony, trade, hut, what)) {
                    mine += what
                    short.forEach { (type, count) -> needs.merge(type, count * times, Int::plus) }
                } else {
                    others += short.keys
                }
                // It waits for this alone, so what is there of it stays for it. Else those behind could take it away again and again.
                short.keys.singleOrNull()?.let { heldFor.merge(it, open(it), Int::plus); free[it] = 0 }
            }
            return needs.map { (type, need) ->
                val own = round.counted[type]?.own ?: 0
                Ask(type, need, own - minOf(own, open(type) + (heldFor[type] ?: 0)), isForStore)
            }
        }

        val (forStore, needed) = trade.inTurn(round.wanted).partition { it.isForStore }
        asks = goThrough(needed, isForStore = false, ::freeOf) + goThrough(forStore, isForStore = true, ::freeForStore)
        demand.keepOnly(hut, mine)
        asksFor = mine
        askedByOthers = others
        next = if (task == null) first else null
        wanted = round.wanted.filter { knownFor(it).isNotEmpty() }.mapTo(HashSet()) { it.what }
        canMakeWanted = first != null
    }

    /**
     * Takes up [recipe] out of what is over, though nobody has asked for it: so many [times] at most, each time out of [takes]. So many of them stay as [above] says.
     * It has to be its turn, see [isItsTurn]. With a [wish] it is for that one, and still only out of what is over. Where it takes more than one of these times to get
     * one of the product, [each] says how many.
     */
    fun useUp(recipe: Recipe, takes: Map<Material, Int>, times: Int, above: Int, wish: Request? = null, each: Int = 1) {
        val some = minOf(times, trade.load * trade.atOnce(recipe, hut.workingLevel))
        val count = (some * recipe.makes + each - 1) / each
        val promise = (if (wish == null) shared.wanted.promiseUnasked(hut, recipe.product.item, count) else shared.wanted.promise(hut, wish, count)) ?: return
        task = Task(recipe, takes, some, promise, takes.mapValues { (type, _) -> lackedOf(type) }, Purpose.SURPLUS, above)
    }

    /** Gives its word for the first that can be made. The look is some ticks old: it gets less of it, or no [task], when it is not wanted any more. */
    fun begin() {
        if (!isItsTurn()) return
        val next = next.also { this.next = null } ?: return
        val promise = shared.wanted.promise(hut, next.request, next.times * next.recipe.makes) ?: return
        task = Task(next.recipe, next.takes, minOf(next.times, next.recipe.timesFor(promise.count)), promise, next.takes.mapValues { (type, _) -> lackedOf(type) })
    }

    /** The one of which most lies ready, else the one that somebody here can make, best at once. */
    private fun choose(need: Need, freeOf: (Material) -> Int): Material =
        need.any.singleOrNull() ?: need.any.filter { freeOf(it) >= need.count }.maxByOrNull(freeOf) ?: need.any.maxBy { type ->
            val known = demand.knownFor(colony, type)
            if (known == null) 0 else if (known.needs.all { of -> of.any.any { freeOf(it) >= of.count } }) 2 else 1
        }

    /**
     * Whether the task may go on: it is wanted by the one who has given his word, it is taught, and nobody with a better right has come to lack what is in the
     * [hands] for it, see [lackedOf]. Only a lack that has grown since the task began counts, or it would put its material back and fetch it again for ever.
     */
    fun isStillRight(task: Task): Boolean = shared.wanted.isOn(task.promise) && task.recipe.key in shared.colonies.knownIn(hut, trade) &&
        task.takes.keys.none { hands.count(it) > 0 && lackedOf(it) > (task.lacked[it] ?: 0) }

    /**
     * How much of [type] those lack for whom [graycolonycraft.feature.Goods.free] holds it for as long as they need it: the orders of the builder, and the huts
     * that run short of it while a courier brings it. What a feature only asks for is not in it: that is held for two minutes, then this hut could fetch it
     * again. So one load at most is used up before them, see [Trade.load].
     */
    private fun lackedOf(type: Material): Int {
        val ordered = demand.of(colony).filter { !it.isOfFeature && it.item == type.item }.sumOf { it.count }
        if (!shared.goods.isCarried(colony)) return ordered
        val world = shared.worldOf(colony) ?: return ordered
        fun countIn(building: Building, of: Material) = shared.stores.containersOf(world, building).sumOf { it.count(of.item) }
        val short = shared.goods.huts(colony).filter { it.id != hut.id }.sumOf { other -> shared.running.sumOf { it.runsShortOf(other) { of -> countIn(other, of) }[type] ?: 0 } }
        if (short == 0) return ordered
        return ordered + maxOf(0, short - shared.colonies.buildingsOf(colony).filter { it.type == WAREHOUSE }.sumOf { countIn(it, type) })
    }

    /** What the task needs and is in a chest yet. While its word is on, that stays in the hut. */
    fun stillToFetch(type: Material): Int {
        val now = task?.takeIf { !it.isOver && shared.wanted.isOn(it.promise) } ?: return 0
        return maxOf(0, (now.takes[type] ?: 0) * now.times - inHands(type))
    }

    /**
     * How often the task has still to be done, asked anew: an order may have been given up, or somebody has brought some. What it has made and holds in its
     * [hands] counts as made, and so does what is [inTheMaking], as in an oven: until that lies in a chest, the list still wants it. 0: no more. Null: it is not its turn, see [isItsTurn].
     */
    fun timesLeft(task: Task, inTheMaking: Int): Int? {
        if (!isItsTurn()) return null
        val wanted = shared.wanted.stillWanted(task.promise) - inHands(task.recipe.product) - inTheMaking
        return if (wanted <= 0 || !shared.wanted.goesOn(task.promise)) 0 else minOf(task.times, task.recipe.timesFor(wanted))
    }

    /**
     * The task is over: [deliver] puts what is in the [hands] into a chest, and is true when they are empty. What has come there is off the list in the same
     * tick, or somebody would make it again, or nobody would. With empty hands its word ends, and there is no [task] any more.
     */
    fun putAway(deliver: () -> Boolean): Boolean {
        val now = task ?: return deliver()
        val before = inHands(now.recipe.product)
        val isEmpty = deliver()
        shared.wanted.haveCome(now.promise, before - inHands(now.recipe.product))
        if (isEmpty) {
            shared.wanted.end(now.promise)
            task = null
        }
        return isEmpty
    }

    /**
     * In its own chest, and what a courier has lately brought to another hut of the trade, which that one has no use for now: for who asks it is not there,
     * see [graycolonycraft.feature.Goods.stays], but this hut may take it. So it is not brought or made a second time when this one goes on in its place.
     */
    private fun ownOf(world: World, type: Material): Int = countIn(world, hut, type) + demand.hutsOf(colony, trade).filter { it.id != hut.id }.sumOf { other ->
        val stays = shared.goods.stays(other, type)
        if (stays <= 0) 0 else minOf(stays, countIn(world, other, type) - shared.running.maxOf { it.keeps(other, type) }).coerceAtLeast(0)
    }

    private fun countIn(world: World, building: Building, type: Material) = shared.stores.containersOf(world, building).sumOf { it.count(type.item) }

    /** What it lacks in its own chest. It must not ask for the list of [demand]. */
    fun requests(world: World): List<Request> = if (shared.colonies.workerOf(hut) == null || !demand.stillAsksFor(hut, asksFor)) emptyList() else asks.mapNotNull { ask ->
        val left = ask.need - maxOf(0, ownOf(world, ask.type) - ask.others)
        if (left <= 0) null else Request(ask.type.item, left, "the ${shared.builds.title(hut)}", hut, usesUp = true, isForStore = ask.isForStore)
    }

    private companion object {
        /** In ticks. Who has slept in between begins its look anew. */
        const val OLD = 200
    }
}
