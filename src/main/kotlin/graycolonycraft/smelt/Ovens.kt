package graycolonycraft.smelt

import graycolonycraft.building.Building
import graycolonycraft.building.Hands
import graycolonycraft.building.blockAt
import graycolonycraft.building.hasLoaded
import graycolonycraft.colony.BlockPosition
import graycolonycraft.cook.FIRE
import graycolonycraft.food.item
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.inventory.ItemStack

/** What goes on in an oven. [COLD]: something lies in it, and nothing burns or will burn. */
internal enum class Fire { EMPTY, BURNS, DONE, COLD }

/** An oven of the smelter at one moment: [count] of [product] are in it, done or in the making. With [mayLoad] something new may go in. [fuel] lies in it. */
internal class Seen(
    val place: BlockPosition, val fire: Fire, val product: Material?, val count: Int, val isBlast: Boolean, val mayLoad: Boolean, private val fuel: ItemStack?,
) {
    /** How much of its fuel may burn to make [what]: charcoal not for charcoal. */
    fun fuelTo(what: Material): Int = fuel?.takeIf { it.type in FIRE && it.type != what }?.amount ?: 0
}

/** All ovens of the hut at one moment. [others] are in use by somebody else. [gone] is what somebody has taken out of them since the last look. */
internal class Kitchen(val ovens: List<Seen>, val others: Int, val gone: Map<Material, Int>) {
    /** Where [raw] can go in, the blast furnaces first: nothing else can use those. */
    fun freeFor(raw: Material): List<Seen> = ovens.filter { it.mayLoad && (!it.isBlast || raw in IN_BLAST) }.sortedByDescending { it.isBlast }
}

/**
 * The ovens of one Smeltery, and the only place where its worker puts something into them or takes it out. Each call looks at the block anew, moves real items
 * between the oven and the [hands] in one go, and does nothing when the oven is not as it should be. What is in an oven is saved with it and marked there, so
 * it is found again after a stop. Only what somebody has taken out is known by memory. Loads no chunk. Server thread only.
 */
internal class Ovens(private val hands: Hands, private val hut: () -> Building, private val now: () -> Int) {
    /** What should be in each. */
    private val inThem = HashMap<BlockPosition, Things>()

    /** Until when nothing new goes in, because somebody takes things out: a hopper below would get all that there is. */
    private val leftAlone = HashMap<BlockPosition, Int>()

    private fun placesIn(world: World): List<BlockPosition> {
        val building = hut()
        val design = building.design ?: return emptyList()
        if (building.corner.world != world.key.toString() || !world.hasLoaded(building.site, design)) return emptyList()
        return design.parts.filterValues { it.block == "furnace" || it.block == "blast_furnace" }.keys.map(building.site::at)
    }

    fun look(world: World): Kitchen {
        var others = 0
        val gone = HashMap<Material, Int>()
        leftAlone.values.removeIf { it <= now() }
        val seen = placesIn(world).mapNotNull { place ->
            val oven = SMELTS.ovenAt(world, place)
            if (oven == null) {
                // The whole of it is somebody else's now, or the block is gone and has dropped what was in it.
                if (world.blockAt(place).type in KINDS) others++
                inThem.remove(place)
                return@mapNotNull null
            }
            val count = (oven.raw?.amount ?: 0) + (oven.done?.amount ?: 0)
            val product = oven.raw?.let { SMELTS.makes.getValue(it.type) } ?: oven.done?.type
            val before = inThem[place]
            if (before != null && count < before.count) {
                gone.merge(before.product, before.count - count, Int::plus)
                leftAlone[place] = now() + LEFT_FOR
            }
            remember(place, product, count)
            val fire = when {
                product == null -> Fire.EMPTY
                oven.raw == null -> Fire.DONE
                oven.burns || oven.fuel != null -> Fire.BURNS
                else -> Fire.COLD
            }
            Seen(place, fire, product, count, world.blockAt(place).type == Material.BLAST_FURNACE, fire == Fire.EMPTY && place !in leftAlone, oven.fuel)
        }
        return Kitchen(seen, others, gone)
    }

    /**
     * Puts [count] of [raw] out of the hands into the empty oven at [place], with the coal for it. Fewer when the coal or the things in the hands are not enough:
     * nothing is to lie in a cold oven. The answer is how many. What is made does not burn for more of it: charcoal left in there comes into the hands.
     */
    fun load(world: World, place: BlockPosition, raw: Material, count: Int): Int {
        val oven = ovenAt(world, place)?.takeIf { it.isFree && place !in leftAlone } ?: return 0
        if (raw !in SMELTS.makes || raw !in IN_BLAST && world.blockAt(place).type == Material.BLAST_FURNACE) return 0
        val product = SMELTS.makes.getValue(raw)
        val fire = FIRE - product
        // In an empty oven that is its own, the fuel is its own too.
        oven.fuel?.takeIf { it.type == product && fire.any { type -> hands.count(type) > 0 } }?.let {
            oven.inventory.fuel = null
            hands.addKnown(it.type, it.amount)
        }
        val there = oven.inventory.fuel?.takeUnless { it.isEmpty }
        if (there?.type == product) return 0
        val fuel = if (there == null) fire.find { hands.count(it) > 0 } else there.type.takeIf { it in FIRE }
        val inOven = if (there != null && fuel != null) there.amount else 0
        val most = minOf(count, hands.count(raw), raw.maxStackSize)
        // What else somebody has put in to burn is taken as it is: when it is not enough, the oven is cold later.
        val some = if (fuel == null) (if (there == null) 0 else most) else minOf(most, (inOven + hands.count(fuel)) * A_COAL)
        if (some <= 0) return 0
        val more = if (fuel == null) 0 else maxOf(0, fuelFor(some) - inOven)
        check(hands.take(raw, some) && (more == 0 || hands.take(fuel!!, more)))
        // The mark first: without it the things would be somebody else's.
        oven.holds = raw.item
        oven.inventory.smelting = ItemStack.of(raw, some)
        if (more > 0) oven.inventory.fuel = ItemStack.of(fuel!!, inOven + more)
        remember(place, product, some)
        return some
    }

    /** Puts coal out of the hands into the cold oven at [place]. False: it is not cold any more, or there is none in the hands. */
    fun light(world: World, place: BlockPosition): Boolean {
        val oven = ovenAt(world, place)?.takeIf { it.raw != null && it.fuel == null && !it.burns } ?: return false
        val fuel = (FIRE - SMELTS.makes[oven.raw!!.type]).find { it != null && hands.count(it) > 0 } ?: return false
        val some = minOf(hands.count(fuel), fuelFor(oven.raw.amount))
        check(hands.take(fuel, some))
        oven.inventory.fuel = ItemStack.of(fuel, some)
        return true
    }

    /** Takes what is done into the hands, and [alsoRaw] what is not, when nothing burns under it. The answer is how many pieces were done. */
    fun empty(world: World, place: BlockPosition, alsoRaw: Boolean = false): Int {
        val oven = ovenAt(world, place) ?: return 0
        val raw = oven.raw
        val takesRaw = raw != null && alsoRaw && !oven.burns && oven.fuel == null
        val done = oven.done
        if (done != null) oven.inventory.result = null
        if (takesRaw) oven.inventory.smelting = null
        // The colony has had both before, as raw things.
        done?.let { hands.addKnown(it.type, it.amount) }
        if (takesRaw) hands.addKnown(raw.type, raw.amount)
        val left = if (raw == null || takesRaw) 0 else raw.amount
        remember(place, raw?.let { SMELTS.makes.getValue(it.type) }, left)
        return done?.amount ?: 0
    }

    private class Things(val product: Material, val count: Int)

    private fun remember(place: BlockPosition, product: Material?, count: Int) {
        if (product == null || count == 0) inThem.remove(place) else inThem[place] = Things(product, count)
    }

    private fun ovenAt(world: World, place: BlockPosition) = if (place in placesIn(world)) SMELTS.ovenAt(world, place) else null

    companion object {
        /** So many things one coal smelts, in every oven. */
        const val A_COAL = 8

        /** In ticks. */
        const val LEFT_FOR = 10 * 60 * 20
        private val KINDS = setOf(Material.FURNACE, Material.BLAST_FURNACE)

        /** How many coal it takes for [count] things. */
        fun fuelFor(count: Int): Int = (count + A_COAL - 1) / A_COAL
    }
}
