package graycolonycraft.smelt

import graycolonycraft.building.counted
import graycolonycraft.building.placeFor
import graycolonycraft.cook.FIRE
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
import graycolonycraft.skill.Act
import org.bukkit.Material
import org.bukkit.World
import kotlin.math.ceil

/**
 * Who works with the ovens of a Smeltery. It fetches coal first and then what is to be smelted, shares a task out over the ovens that are free, and takes out
 * what is done; the game smelts. It begins nothing new while something of its own is in an oven: so all of that belongs to its task, or to none any more.
 * Server thread only.
 */
internal class Smelter(at: Workshop, private val shared: Shared, private val desk: Desk) : Crafter(at, shared, desk) {
    val lastCoal = LastCoal()
    private val now: Int get() = at.plugin.server.currentTick
    private val ovens = Ovens(at.hands, { at.building }, { now })

    /** On its way for coal: as many times one as it still lacks. */
    private var fire: Task? = null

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
        val left = look(world).ovens.filter { it.fire != Fire.EMPTY }
        // The word for it has ended. What is not smelted goes home as it is, when no fire burns under it.
        val next = left.find { it.fire != Fire.BURNS }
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
        // Somebody has taken the coal out.
        inUse.find { it.fire == Fire.COLD }?.let { cold ->
            if (!hasFuel(world, task, Ovens.fuelFor(cold.count))) return
            if (fuelIn(product) == 0) return empty(world, cold)
            doing = "the ${at.title} lights a fire"
            if (!isAt(world, cold) || !mayStillBurn(product, cold)) return
            swingAt(world, cold.place)
            ovens.light(world, cold.place)
            return pause(STEP)
        }
        val free = kitchen.freeFor(raw)
        if (task.times == 0 || free.isEmpty()) {
            if (inUse.isNotEmpty()) burns()
            task.isOver = true
            if (task.times > 0) isStuck(noOven(kitchen))
            return
        }
        // As much for each as whole coals smelt.
        val some = minOf(task.times, Ovens.fuelFor(ceil(task.times / free.size.toDouble()).toInt()) * Ovens.A_COAL)
        // The cook cannot get what lies in an oven, but he goes first all the same.
        val inOvens = if (lastCoal.isForCook(now)) 0 else free.sumOf { it.fuelTo(product) }
        if (!hasFuel(world, task, Ovens.fuelFor(task.times) - inOvens)) return
        if (fuelIn(product) + inOvens == 0) {
            if (inUse.isNotEmpty()) burns()
            task.isOver = true
            lackedAt = now
            isForStore = task.purpose != Purpose.NEED
            isStuck(
                if (lastCoal.isForCook(now)) Waits("the last coal is left for the cook", ticks = AGAIN, brief = "no coal to spare")
                else if (isForStore) Waits("there is no coal to spare for what is kept in store", ticks = AGAIN, brief = "no coal to spare")
                else Waits("there is nothing to burn", told = true, ticks = AGAIN, advice = ". Coal or charcoal will do", brief = "nothing to burn", todo = "Put coal into $house"),
            )
        }
        lackedAt = null
        stuck = null
        if (hands.count(raw) < task.times) return get(world, task, raw, 1)
        doing = "the ${at.title} fills an oven to make ${product.many}"
        // With nothing in its hands to burn, only one in which something lies.
        val oven = if (fuelIn(product) > 0) free.first() else free.first { it.fuelTo(product) > 0 }
        if (!isAt(world, oven) || !mayStillBurn(product, oven)) return
        val times = desk.timesLeft(task, inTheMaking = inUse.sumOf { it.count }) ?: return staysInLine()
        task.times = times
        if (times == 0) return
        swingAt(world, oven.place)
        task.times -= ovens.load(world, oven.place, raw, minOf(some, times))
        pause(STEP)
    }

    /** What burns for [product]. Charcoal is not made with charcoal: in the hands that is what has been made. */
    private fun fuelsFor(product: Material) = FIRE.filter { it != product }

    /** What it may burn of what is in its hands: nothing while the cook asks. Then that goes home with the rest. */
    private fun fuelIn(product: Material) = if (lastCoal.isForCook(now)) 0 else fuelsFor(product).sumOf { hands.count(it) }

    /** Asked right before coal goes into an oven: the cook may have begun to ask since the last look. */
    private fun mayStillBurn(product: Material, oven: Seen): Boolean {
        seeCook()
        return !lastCoal.isForCook(now) && fuelIn(product) + oven.fuelTo(product) > 0
    }

    /** True: it has [count] pieces of coal in its hands, or as many as there are. Else it is on its way for them. */
    private fun hasFuel(world: World, task: Task, count: Int): Boolean {
        val left = count - fuelIn(task.recipe.product)
        if (left <= 0) return true
        if (lastCoal.isForCook(now)) return true
        val fetches = fire ?: run {
            val there = shared.colonies.buildingsOf(at.colony).flatMap { shared.stores.containersOf(world, it) }.flatMapTo(HashSet()) { it.contents().keys }
            val type = fuelsFor(task.recipe.product).find { it in there && it !in without } ?: return true
            Task(task.recipe, mapOf(type to 1), left + hands.count(type), task.promise, emptyMap()).also { fire = it }
        }
        val type = fetches.takes.keys.single()
        get(world, fetches, type, 1)
        if (fetches.isOver) without += type
        if (fetches.isOver || hands.count(type) >= fetches.times) fire = null
        return false
    }

    private fun isAt(world: World, oven: Seen) = isAt(world, oven.place) { from -> world.placeFor(oven.place, at.building.site, at.building.design!!, from) }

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
