package graycolonycraft.composter

import graycolonycraft.building.blockAt
import graycolonycraft.building.designs.COMPOSTER_BINS
import graycolonycraft.colony.BlockPosition
import graycolonycraft.craft.Crafter
import graycolonycraft.craft.Demand
import graycolonycraft.craft.Desk
import graycolonycraft.craft.Task
import graycolonycraft.craft.many
import graycolonycraft.feature.Request
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Waits
import graycolonycraft.feature.Workshop
import graycolonycraft.food.item
import org.bukkit.Effect
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.block.data.Levelled
import kotlin.math.ceil
import kotlin.random.Random

/**
 * Who works at the composters. It puts one thing after another into them, each with the chance that it has in the game, and takes out the bone meal. How full a
 * composter is stands in the world alone: so it goes on where somebody else or an earlier day has left off, and whatever a player puts in or takes out is right.
 *
 * It makes what somebody asks for, and with the switch also what nobody asks for, always out of what is over, see [Composting.open]. One load is of one kind, the one
 * of which most is over. Server thread only.
 */
internal class Gardener(
    at: Workshop,
    private val shared: Shared,
    private val desk: Desk,
    private val composting: Composting,
    /** From 0 to 1. */
    private val chance: () -> Double = Random::nextDouble,
) : Crafter(at, shared, desk) {
    private class Bin(val place: BlockPosition, val level: Int) {
        val isReady get() = level > LAYERS
        val isOpen get() = level < LAYERS
    }

    /** Until then it does not count again what is over. */
    private var restsUntil = 0

    /** Somebody waits for bone meal, and there is nothing to make it of. */
    private var stuck: Waits? = null
    val lacksPlants: Boolean get() = stuck != null

    /** Before it goes on it has to ask how much is still wanted: some bone meal more is on its way. */
    private var asks = false

    /** Since when each composter is full and not ready. */
    private val fullSince = HashMap<BlockPosition, Int>()

    private val now: Int get() = at.plugin.server.currentTick

    private fun bins(world: World): List<Bin> {
        val building = at.building
        val parts = building.design!!.parts
        return COMPOSTER_BINS.filter { parts[it]?.block == COMPOSTER.table }.map(building.site::at).mapNotNull { place ->
            world.blockAt(place).takeIf { it.type == Material.COMPOSTER }?.let { Bin(place, (it.blockData as Levelled).level) }
        }
    }

    private fun gone() = Waits("the composters of $house are gone", told = true, ticks = AGAIN, advice = ". Put a new one there", brief = "composters are gone", todo = "Put a composter there")

    /** What is ready comes out first, whoever has filled it. */
    override fun mayBegin(world: World): Boolean {
        val bins = bins(world).ifEmpty { throw gone() }
        val ready = bins.find { it.isReady } ?: return true
        empty(world, ready)
        return false
    }

    private fun wish(): Request? = Demand.of(shared).of(at.colony).find { it.item == PRODUCT.item && it.kind == null }

    override fun usesUp(world: World): Boolean {
        val building = at.building
        val wish = wish()
        if (wish == null) {
            stuck = null
            if (!composting.isOn(building)) return false
        }
        if (now < restsUntil) {
            stuck?.let { throw it }
            return false
        }
        // To count what is over costs as much as a look at the list.
        if (!desk.isItsTurn()) {
            staysInLine()
            return true
        }
        val open = composting.open(shared.goods.Tally(world, at.colony), building, isAsked = wish != null)
        val (type, count) = open.maxByOrNull { it.value } ?: run {
            restsUntil = now + RESTS
            stuck = if (wish == null) null else Waits("somebody needs bone meal, but there are no plants to spare for it", ticks = AGAIN, brief = "no plants to spare")
            stuck?.let {
                idle = it
                throw it
            }
            return false
        }
        stuck = null
        idle = null
        val each = itemsFor(type)
        // A few more, because it may take more than usual. What is left over goes back.
        val most = if (wish == null) count else minOf(count, each * (wish.count + 1))
        desk.useUp(COMPOSTER.recipe, mapOf(type to 1), most, composting.stays(building, type, wish != null), wish, each)
        asks = false
        return true
    }

    /** What the owner has set is still so, and what nobody has asked for gives way to what somebody asks for. */
    private fun isStillSet(task: Task): Boolean {
        val (building, type) = at.building to task.takes.keys.single()
        if (!composting.takes(building, type)) return false
        return !task.promise.isUnasked || composting.isOn(building) && composting.stays(building, type, isAsked = false) <= task.above && wish() == null
    }

    override fun goOn(world: World, task: Task) {
        val bins = bins(world)
        if (bins.isEmpty() || !isStillSet(task)) {
            task.isOver = true
            return
        }
        val type = task.takes.keys.single()
        if (hands.count(type) < task.times) return get(world, task, type, 1)
        shared.wanted.goesOn(task.promise)
        val next = bins.filter { it.isOpen }.maxByOrNull { it.level }
        if (task.times > 0 && next != null) return fill(world, task, type, next, inTheMaking = bins.count { !it.isOpen })
        bins.find { it.isReady }?.let { return empty(world, it) }
        val full = bins.filter { !it.isOpen }
        if (full.isEmpty()) {
            task.isOver = true
            return
        }
        doing = "the ${at.title} waits for the composter"
        full.forEach { ripens(world, it) }
    }

    /** The game makes the bone meal ready by itself, a second after the last layer. Should it ever not do that, nobody waits for it in vain. */
    private fun ripens(world: World, bin: Bin) {
        fullSince.values.removeIf { now - it > AGAIN }
        if (now - fullSince.getOrPut(bin.place) { now } < RIPE) return
        fullSince -= bin.place
        setLevel(world, bin.place, LAYERS + 1)
        world.playSound(middleOf(world, bin.place), Sound.BLOCK_COMPOSTER_READY, 1f, 1f)
    }

    private fun fill(world: World, task: Task, type: Material, bin: Bin, inTheMaking: Int) {
        doing = "the ${at.title} puts ${type.many} into a composter"
        if (!isAt(world, bin.place, at.building)) return
        if (asks) {
            if ((desk.timesLeft(task, inTheMaking) ?: return staysInLine()) == 0) {
                // What is full already is still taken out.
                task.times = 0
                return
            }
            asks = false
        }
        swingAt(world, bin.place)
        if (!hands.take(type, 1)) return
        task.times--
        val raises = bin.level == 0 || chance() < type.compostChance
        if (raises) setLevel(world, bin.place, bin.level + 1)
        world.playEffect(Location(world, bin.place.x.toDouble(), bin.place.y.toDouble(), bin.place.z.toDouble()), Effect.COMPOSTER_FILL_ATTEMPT, raises)
        if (raises && bin.level + 1 == LAYERS) asks = true
        pause(COMPOSTER.ticksFor(at.building.level))
    }

    private fun empty(world: World, bin: Bin) {
        doing = "the ${at.title} takes bone meal out of a composter"
        if (!isAt(world, bin.place, at.building)) return
        swingAt(world, bin.place)
        setLevel(world, bin.place, 0)
        // What it is made of has counted when it came in.
        hands.addKnown(PRODUCT, 1)
        world.playSound(middleOf(world, bin.place), Sound.BLOCK_COMPOSTER_EMPTY, 1f, 1f)
        learns(COMPOSTER.act)
        asks = true
        pause(STEP)
    }

    private fun setLevel(world: World, place: BlockPosition, level: Int) {
        val block = world.blockAt(place)
        block.blockData = (block.blockData as Levelled).also { it.level = level }
    }

    private fun middleOf(world: World, place: BlockPosition) = Location(world, place.x + 0.5, place.y + 0.5, place.z + 0.5)

    companion object {
        val PRODUCT = Material.BONE_MEAL

        // In ticks.
        private const val RESTS = 200
        private const val AGAIN = 100
        private const val RIPE = 40
        private const val STEP = 10

        /** So many of [type] become one piece of bone meal, on the average. The first always makes a layer. */
        fun itemsFor(type: Material): Int = ceil(1 + (LAYERS - 1) / type.compostChance.toDouble()).toInt()
    }
}
