package graycolonycraft.smelt

import graycolonycraft.building.commonBuildingsOf
import graycolonycraft.building.counted
import graycolonycraft.craft.Crafter
import graycolonycraft.craft.Desk
import graycolonycraft.craft.Task
import graycolonycraft.craft.many
import graycolonycraft.feature.LOOK_TICKS
import graycolonycraft.feature.Purpose
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Waits
import graycolonycraft.feature.Workshop
import graycolonycraft.food.item
import graycolonycraft.fuel.FIRE
import graycolonycraft.fuel.Fuel
import graycolonycraft.fuel.FuelPage
import graycolonycraft.fuel.Fuels
import graycolonycraft.fuel.inWords
import graycolonycraft.skill.Act
import org.bukkit.Material
import org.bukkit.World
import kotlin.math.ceil

/**
 * Who works with the ovens of a Smeltery. It fetches what burns first and then what is to be smelted, shares a task out over the ovens that are free, and takes out
 * what is done; the game smelts. It begins nothing new while something of its own is in an oven: so all of that belongs to its task, or to none any more.
 *
 * Charcoal burns for charcoal too. What is burnt of it is made again on top of what is wanted, and it does not burn when no more would come out than goes in. So
 * there is always more afterwards, also when only one is lacking. Server thread only.
 */
internal class Smelter(at: Workshop, private val shared: Shared, private val desk: Desk, private val fuels: Fuels) : Crafter(at, shared, desk) {
    val lastCoal = LastCoal()
    private val now: Int get() = at.plugin.server.currentTick
    private val ovens = Ovens(at.hands, { at.building }, { now }, ::mayBurn).also { desk.toBurn = it::toBurn }

    /** On its way for fuel: as many times one as it is to have in its hands. */
    private var fire: Task? = null

    /** So much charcoal has gone into the ovens to make charcoal for this task. */
    private var burnt = 0

    /** What burns, and nobody can spare any of it for this task. */
    private val without = mutableSetOf<Material>()

    private var lackedAt: Int? = null

    /** What it had no fuel for was only for the minimum stock, which asks for none. */
    private var isForStore = false
    private var askedAt: Int? = null
    private var toldAt: Int? = null

    /** Why it could not do its last task, and since when. */
    private var stuck: Pair<Waits, Int>? = null

    /** It had something to smelt a moment ago, and nothing to burn that is not for the cook. */
    val lacksFuel: Boolean get() = !isForStore && lackedAt?.let { now - it < LACKS_FOR } == true && !lastCoal.isForCook(now)

    private fun seeCook() {
        askedAt = now
        lastCoal.see(now, shared.running.flatMap { it.requests(at.colony) })
    }

    private fun look(world: World): Kitchen {
        if (askedAt.let { it == null || now - it >= ASK_TICKS }) seeCook()
        val kitchen = ovens.look(world)
        if (kitchen.gone.isNotEmpty() && toldAt.let { it == null || now - it >= Ovens.LEFT_FOR }) {
            toldAt = now
            val what = counted(kitchen.gone.mapKeys { (type, _) -> type.item })
            at.tell("somebody has taken $what, or the material for that, out of an oven of $house. That oven is left alone for ten minutes")
        }
        return kitchen
    }

    override fun mayBegin(world: World): Boolean {
        fire = null
        without.clear()
        burnt = 0
        ovens.hasNothingToBurn()
        val all = look(world).ovens
        val left = all.filter { it.fire != Fire.EMPTY }
        // The word for it has ended. What is not smelted goes home as it is, when no fire burns under it.
        val next = left.find { it.fire != Fire.BURNS } ?: all.find { it.fire == Fire.EMPTY && it.hasBucket }
        if (next == null) {
            if (left.isNotEmpty()) burns()
            // It tries again now and then. Else it would give its word and take it back all the time, and the owner could not read why.
            stuck?.let { (why, since) -> if (now - since < TRIES_AGAIN) throw why }
            return true
        }
        empty(world, next)
        return false
    }

    override fun goOn(world: World, task: Task) {
        val product = task.recipe.product
        if (product !in SMELTS.makes.values) return super.goOn(world, task)
        val raw = task.takes.keys.single()
        val kitchen = look(world)
        val inUse = kitchen.ovens.filter { it.fire != Fire.EMPTY }
        if (inUse.isNotEmpty()) shared.wanted.goesOn(task.promise)
        inUse.find { it.fire == Fire.DONE }?.let { return empty(world, it) }
        val may = mayBurn(product)
        // Somebody has taken the fuel out.
        inUse.find { it.fire == Fire.COLD }?.let { cold ->
            if (!hasFuel(world, task, cold.count, isCold = true)) return
            if (ovens.makes(may) == 0) return empty(world, cold)
            doing = "the ${at.title} lights a fire"
            if (!isAt(world, cold) || !mayStillBurn(product, cold)) return
            swingAt(world, cold.place)
            counts(product) { ovens.light(world, cold.place) }
            return pause(STEP)
        }
        val free = kitchen.freeFor(raw)
        if (task.times == 0 || free.isEmpty()) {
            if (inUse.isNotEmpty()) burns()
            task.isOver = true
            if (task.times > 0) isStuck(noOven(kitchen))
            return
        }
        // The cook cannot get what lies in an oven, but he goes first all the same.
        val inOvens = free.sumOf { it.makes(may) }
        if (!hasFuel(world, task, task.times - inOvens)) return
        if (ovens.makes(may) + inOvens == 0) {
            if (inUse.isNotEmpty()) burns()
            task.isOver = true
            lackedAt = now
            isForStore = task.purpose != Purpose.NEED
            isStuck(
                if (fuels.of(at.building, product).isEmpty()) nothingMayBurn(product)
                else if (lastCoal.isForCook(now)) Waits("the last coal is left for the cook", ticks = AGAIN, brief = "no coal to spare")
                else if (isForStore) Waits("there is no coal to spare for what is kept in store", ticks = AGAIN, brief = "no coal to spare")
                else Waits("there is nothing to burn", told = true, ticks = AGAIN, advice = ". ${may.inWords().replaceFirstChar(Char::uppercase)} will do", brief = "nothing to burn", todo = "Put ${may.first().type.many} into $house"),
            )
        }
        lackedAt = null
        stuck = null
        val others = ovens.toBurn(raw)
        if (hands.count(raw) - others < task.times) return get(world, task, raw, 1, others)
        doing = "the ${at.title} fills an oven to make ${product.many}"
        // With nothing in its hands to burn, only one in which something lies.
        val oven = if (ovens.makes(may) > 0) free.first() else free.first { it.makes(may) > 0 }
        val fuel = oven.fuelOf(may) ?: ovens.fuelOf(may)!!
        if (fuel.type == product && oven.fuelOf(may) == null && task.times <= fuel.piecesFor(task.times)) {
            if (inUse.isNotEmpty()) burns()
            task.isOver = true
            if (burnt == 0) isStuck(Waits("there is too little left to make ${product.many} with ${product.many}", ticks = AGAIN, brief = "too little to begin"))
            return
        }
        if (!isAt(world, oven) || !mayStillBurn(product, oven)) return
        // What burns of the product itself is not there any more for who wants it.
        val lost = if (product == Material.CHARCOAL) burnt + ovens.toBurn(product) else 0
        val times = desk.timesLeft(task, inTheMaking = inUse.sumOf { it.count } - lost) ?: return staysInLine()
        task.times = times
        if (times == 0) return
        swingAt(world, oven.place)
        // As much for each as whole pieces of fuel smelt.
        val some = fuel.makes(fuel.wholeFor(ceil(times / free.size.toDouble()).toInt()))
        task.times -= counts(product) { ovens.load(world, oven.place, raw, minOf(some, times)) }
        pause(STEP)
    }

    /** What may burn for [product] now: what the owner has switched on, less what is left to the cook. What is in the hands of that goes home with the rest then. */
    private fun mayBurn(product: Material): List<Fuel> = fuels.of(at.building, product).filterNot { lastCoal.leaves(it.type, now) }

    private fun nothingMayBurn(product: Material) = Waits(
        "nothing may burn to make ${product.many}", told = true, ticks = AGAIN, advice = ". Choose what may burn at the sign of $house, under \"${FuelPage.TITLE}\"",
        brief = "no fuel is chosen", todo = "Choose a fuel at its sign",
    )

    /** Counts what [does] burns of [product] itself. */
    private fun <T> counts(product: Material, does: () -> T): T {
        val before = ovens.toBurn(product)
        return does().also { burnt += before - ovens.toBurn(product) }
    }

    /** Asked right before something goes into an oven: the cook may have begun to ask since the last look. */
    private fun mayStillBurn(product: Material, oven: Seen): Boolean {
        seeCook()
        val may = mayBurn(product)
        return ovens.makes(may) + oven.makes(may) > 0
    }

    /** True: it has in its hands what burns for [count] things, or as much as there is. Else it is on its way for that. For an oven that [isCold] nothing raw is needed. */
    private fun hasFuel(world: World, task: Task, count: Int, isCold: Boolean = false): Boolean {
        val may = mayBurn(task.recipe.product)
        val left = count - ovens.makes(may)
        if (left <= 0) {
            fire = null
            return true
        }
        val fetches = fire?.takeIf { on -> may.any { it.type == on.takes.keys.single() } } ?: run {
            fire = null
            val there = shared.colonies.commonBuildingsOf(at.colony).flatMap { shared.stores.containersOf(world, it) }.flatMapTo(HashSet()) { it.contents().keys }
            val open = may.filter { it.type in there && it.type !in without }
            if (open.isEmpty()) return true
            // What is free of anything else than coal is reckoned over all orders.
            if (open.first().type !in FIRE && !desk.isItsTurn()) {
                staysInLine()
                return false
            }
            fire = fetches(world, task, open, left, isCold)
            if (fire == null || open.first().type !in FIRE) return false
            fire!!
        }
        val type = fetches.takes.keys.single()
        val before = hands.count(type)
        get(world, fetches, type, 1, others = before - ovens.toBurn(type))
        ovens.hasToBurn(type, hands.count(type) - before)
        if (fetches.isOver) without += type
        if (fetches.isOver || ovens.toBurn(type) >= fetches.times) fire = null
        return false
    }

    /** How it gets what burns for [left] more things: the first of [open] of which enough is there for one at least. Null: none of them, and they are [without] now. */
    private fun fetches(world: World, task: Task, open: List<Fuel>, left: Int, isCold: Boolean): Task? {
        val product = task.recipe.product
        fun goesFor(type: Material, pieces: Int, purpose: Purpose) = Task(task.recipe, mapOf(type to 1), ovens.toBurn(type) + pieces, task.promise, emptyMap(), purpose)
        val first = open.first()
        if (first.type in FIRE) {
            if (first.type != product || isCold) return goesFor(first.type, first.piecesFor(left), if (first.type == product) Purpose.NEED else task.purpose)
            // More comes out than goes in, so the number that is kept in store does not hold it back.
            val all = first.toGain(left)
            task.times += all - left
            return goesFor(first.type, first.piecesFor(all), Purpose.NEED)
        }
        val tally = shared.goods.Tally(world, at.colony)
        for (fuel in open) {
            val spare = Fuels.spare(tally, at.building, fuel.type)
            var lacks = left
            if (fuel.type in task.takes && !isCold) {
                // The same pile is smelted and burnt.
                val there = tally.free(at.building, fuel.type, task.purpose) + hands.count(fuel.type)
                while (lacks > 0 && task.times + ovens.toBurn(fuel.type) + fuel.piecesFor(lacks) > there) {
                    lacks--
                    task.times--
                }
            }
            val pieces = minOf(spare, fuel.piecesFor(lacks))
            if (lacks > 0 && fuel.makes(ovens.toBurn(fuel.type) + pieces) > 0 && pieces > 0) return goesFor(fuel.type, pieces, Purpose.SURPLUS)
            task.times += left - lacks
            without += fuel.type
        }
        return null
    }

    private fun isAt(world: World, oven: Seen) = isAt(world, oven.place, at.building)

    private fun empty(world: World, oven: Seen) {
        doing = "the ${at.title} takes things out of an oven"
        if (!isAt(world, oven)) return
        swingAt(world, oven.place)
        learns(Act.PIECE_SMELTED, times = ovens.empty(world, oven.place, alsoRaw = oven.fire == Fire.COLD))
        pause(STEP)
    }

    /** It is free meanwhile, but it keeps its place in the line. */
    private fun burns(): Nothing = throw Waits("the ovens are burning", ticks = LOOK_TICKS)

    private fun isStuck(why: Waits): Nothing {
        stuck = why to now
        throw why
    }

    private fun noOven(kitchen: Kitchen): Waits = when {
        kitchen.others > 0 -> Waits("somebody else is using the ovens", told = true, ticks = AGAIN, advice = ". Smelting starts again as soon as one is empty", brief = "ovens in use", todo = "Empty an oven")
        kitchen.ovens.isNotEmpty() -> Waits("the ovens are left alone for ten minutes, because somebody has taken things out", ticks = AGAIN, brief = "ovens left alone")
        else -> Waits("the ovens of $house are gone", told = true, ticks = AGAIN, advice = ". Put a new one there", brief = "ovens are gone", todo = "Put a furnace there")
    }

    private companion object {
        // In ticks.
        const val STEP = 20
        const val AGAIN = 100
        const val ASK_TICKS = 40
        const val TRIES_AGAIN = 400
        const val LACKS_FOR = 600
    }
}
