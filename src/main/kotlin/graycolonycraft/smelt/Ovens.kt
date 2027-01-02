package graycolonycraft.smelt

import graycolonycraft.building.Building
import graycolonycraft.building.Hands
import graycolonycraft.building.blockAt
import graycolonycraft.building.hasLoaded
import graycolonycraft.colony.BlockPosition
import graycolonycraft.cook.Oven
import graycolonycraft.food.item
import graycolonycraft.fuel.Fuel
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.inventory.ItemStack

/** What goes on in an oven. [COLD]: something lies in it, and nothing burns or will burn. */
internal enum class Fire { EMPTY, BURNS, DONE, COLD }

/** An oven of the smelter at one moment: [count] of [product] are in it, done or in the making. With [mayLoad] something new may go in. [fuel] lies in it, or an empty [hasBucket]. */
internal class Seen(
    val place: BlockPosition, val fire: Fire, val product: Material?, val count: Int, val isBlast: Boolean, val mayLoad: Boolean, private val fuel: ItemStack?,
    val hasBucket: Boolean,
) {
    /** How many things its fuel smelts, when that is one of those that [may] burn. */
    fun makes(may: List<Fuel>): Int = fuel?.let { there -> may.find { it.type == there.type }?.makes(there.amount) } ?: 0

    /** What of [may] lies in it and is enough for one thing at least. */
    fun fuelOf(may: List<Fuel>): Fuel? = fuel?.let { there -> may.find { it.type == there.type && it.makes(there.amount) > 0 } }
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
 *
 * What burns can be of the same kind as what is made, as charcoal is, or as what goes in, as logs are. So it is counted apart from that: [toBurn] is what of the
 * hands was fetched to burn, and only that burns. After a stop nobody knows that any more, and need not: then all goes home that is in the hands.
 */
internal class Ovens(
    private val hands: Hands,
    private val hut: () -> Building,
    private val now: () -> Int,
    /** What may burn to make something, the first before the others. */
    private val mayBurn: (Material) -> List<Fuel>,
) {
    private val forFire = HashMap<Material, Int>()

    /** How much of [type] in the hands is there to be burnt. */
    fun toBurn(type: Material): Int = minOf(forFire[type] ?: 0, hands.count(type))

    /** So many more of [type] have come into the hands to be burnt, or fewer when some have gone. */
    fun hasToBurn(type: Material, more: Int) {
        forFire[type] = toBurn(type) + more
    }

    /** The hands are empty. */
    fun hasNothingToBurn() = forFire.clear()

    /** How many things that smelts which is in the hands to be burnt, for what [may] burn. */
    fun makes(may: List<Fuel>): Int = may.sumOf { it.makes(toBurn(it.type)) }

    /** What of [may] is in the hands to be burnt and is enough for one thing at least. */
    fun fuelOf(may: List<Fuel>): Fuel? = may.find { it.makes(toBurn(it.type)) > 0 }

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
            Seen(place, fire, product, count, world.blockAt(place).type == Material.BLAST_FURNACE, fire == Fire.EMPTY && place !in leftAlone, oven.fuel, oven.bucket != null)
        }
        return Kitchen(seen, others, gone)
    }

    /**
     * Puts [count] of [raw] out of the hands into the empty oven at [place], with the fuel for it. Fewer when the fuel or the things in the hands are not enough:
     * nothing is to lie in a cold oven. The answer is how many. Fuel that lies there is used first. When it may not burn or is too little, it comes into the hands.
     */
    fun load(world: World, place: BlockPosition, raw: Material, count: Int): Int {
        val oven = ovenAt(world, place)?.takeIf { it.isFree && place !in leftAlone } ?: return 0
        if (raw !in SMELTS.makes || raw !in IN_BLAST && world.blockAt(place).type == Material.BLAST_FURNACE) return 0
        val product = SMELTS.makes.getValue(raw)
        val may = mayBurn(product)
        val there = oven.fuel
        fun most(fuel: Fuel) = minOf(fuel.type.maxStackSize, toBurn(fuel.type) + if (there?.type == fuel.type) there.amount else 0)
        val fuel = (may.filter { it.type == there?.type } + may).find { it.makes(most(it)) > 0 } ?: return 0
        // What is there to be burnt does not go in to be smelted.
        val some = listOf(count, hands.count(raw) - toBurn(raw), raw.maxStackSize, fuel.makes(most(fuel))).min()
        if (some <= 0) return 0
        check(hands.take(raw, some, place, inOneGo = true))
        // The mark first: without it the things would be somebody else's.
        oven.holds = raw.item
        oven.inventory.smelting = ItemStack.of(raw, some)
        val pieces = fuel.piecesFor(some)
        if (there?.type != fuel.type || there.amount < pieces) putFuel(oven, fuel, pieces)
        remember(place, product, some)
        return some
    }

    private fun putFuel(oven: Oven, fuel: Fuel, pieces: Int) {
        val there = oven.inventory.fuel?.takeUnless { it.isEmpty }
        val before = forFire.keys.associateWith(::toBurn)
        check(oven.putFuel(hands, fuel.type, pieces))
        forFire.putAll(before)
        there?.let { forFire.merge(it.type, it.amount, Int::plus) }
        forFire.merge(fuel.type, -pieces, Int::plus)
    }

    /** Puts fuel out of the hands into the cold oven at [place]. False: it is not cold any more, or there is none in the hands. */
    fun light(world: World, place: BlockPosition): Boolean {
        val oven = ovenAt(world, place)?.takeIf { it.raw != null && it.fuel == null && !it.burns } ?: return false
        val fuel = fuelOf(mayBurn(SMELTS.makes.getValue(oven.raw!!.type))) ?: return false
        putFuel(oven, fuel, minOf(toBurn(fuel.type), fuel.type.maxStackSize, fuel.piecesFor(oven.raw.amount)))
        return true
    }

    /** Takes what is done into the hands, with an empty bucket, and [alsoRaw] what is not, when nothing burns under it. The answer is how many pieces were done. */
    fun empty(world: World, place: BlockPosition, alsoRaw: Boolean = false): Int {
        val oven = ovenAt(world, place) ?: return 0
        val raw = oven.raw
        val takesRaw = raw != null && alsoRaw && !oven.burns && oven.fuel == null
        val done = oven.done
        if (done != null) oven.inventory.result = null
        if (takesRaw) oven.inventory.smelting = null
        oven.takeBucket(hands)
        // The colony has had both before, as raw things.
        done?.let { hands.addKnown(it.type, it.amount, place, inOneGo = true) }
        if (takesRaw) hands.addKnown(raw.type, raw.amount, place, inOneGo = true)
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
        /** In ticks. */
        const val LEFT_FOR = 10 * 60 * 20
        private val KINDS = setOf(Material.FURNACE, Material.BLAST_FURNACE)
    }
}
