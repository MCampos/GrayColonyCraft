package graycolonycraft.courier

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Stock
import graycolonycraft.building.Tool
import graycolonycraft.building.isOwnersBox
import graycolonycraft.building.worth
import graycolonycraft.colony.Colony
import graycolonycraft.feature.Shared
import graycolonycraft.skill.TOP_LEVEL
import graycolonycraft.skill.fits
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.inventory.ItemStack

/** The containers of one [building] as they were at the [Survey]. [spare] is what may be fetched there, and [tools] are those that are not in use there. */
internal class Place(val building: Building, private val chests: List<Stock>, val spare: Map<Material, Int>, val tools: List<ItemStack>) {
    /** What of each kind still fits beside its like, without an empty slot. */
    private val gaps by lazy(LazyThreadSafetyMode.NONE) {
        chests.flatMap { it.slots() }.filterNotNull().filter { it.amount < it.maxStackSize && it.isSimilar(ItemStack.of(it.type)) }.groupBy { it.type }.mapValues { (_, stacks) -> stacks.sumOf { it.maxStackSize - it.amount } }
    }

    private val slots = chests.flatMap { it.emptySlots() }
    val empty = slots.count { it }
    val isAlmostFull = empty * 4 <= slots.size

    /** Of what there is a stack that is not full. Read once: many ask, and a large building has hundreds of chests. */
    private val partlyFull by lazy(LazyThreadSafetyMode.NONE) { chests.flatMapTo(HashSet()) { it.partlyFull() } }

    fun count(type: Material) = chests.sumOf { it.count(type.key.key) }

    fun hasRoom(type: Material) = empty > 0 || type in partlyFull

    /** As much of [things], the first first, as has room here together. */
    fun fitting(things: Map<Material, Int>): MutableMap<Material, Int> {
        var left = empty
        val all = LinkedHashMap<Material, Int>()
        for ((type, count) in things) {
            val gap = gaps[type] ?: 0
            val some = minOf(count, gap + left * type.maxStackSize)
            if (some <= 0) continue
            all[type] = some
            left -= (maxOf(0, some - gap) + type.maxStackSize - 1) / type.maxStackSize
        }
        return all
    }

    fun awayFrom(here: Location): Double = chests.first().chest.run { (x - here.x) * (x - here.x) + (z - here.z) * (z - here.z) }

    fun awayFrom(other: Place): Double = other.chests.first().chest.run { awayFrom(Location(null, x.toDouble(), y.toDouble(), z.toDouble())) }
}

/** What lies where in a colony and who lacks what, at one moment. One serves all couriers of the colony until something was carried. It loads nothing. */
internal class Survey(private val shared: Shared, world: World, colony: Colony, warehouses: List<Building>, val at: Int) {
    /** The Warehouses that can be used now. Together they are one store, so nothing is carried from one to another. */
    val houses: List<Place>
    val huts: List<Place>

    /** The Builder's Huts. Together they are one store too. */
    val builders: List<Place>

    /** The boxes of the owner to which something is ordered. Nobody takes anything out of them: they have nothing to spare. The others are not looked at. */
    val boxes: List<Place>
    val all: List<Place>

    /** The places that have some of it to spare, in the order of [all]. */
    private val givers: Map<Material, List<Place>>

    /** For the buildings that the builders are at, and for those that wait for a builder, in their order. */
    val urgent: List<Lack>
    val later: List<Lack>

    /** What features ask for. */
    val asked: List<Lack>

    /** What the owner has ordered into his [boxes], as far as nobody else needs it. */
    val wishes: List<Lack>

    /**
     * What a hut runs short of, before its worker lacks it. Less than what it keeps, so it is never carried away again. Then the material for the minimum stock.
     * What the Warehouses themselves lack is not in it: it comes there as all that is over in the huts does.
     */
    val stocks: List<Lack>

    init {
        // Only for now: it knows nothing of what is carried later.
        val tally = shared.goods.Tally(world, colony)
        fun look(building: Building): Place? = tally.chestsOf(building).takeIf { it.isNotEmpty() }?.let { Place(building, it, tally.spare(building), shared.goods.toolsIn(building, it).flatMap { (_, tools) -> tools }) }
        houses = warehouses.mapNotNull(::look)
        huts = tally.huts.mapNotNull(::look)
        builders = shared.colonies.buildingsOf(colony).filter { it.type == Blueprints.BUILDERS_HUT.name && it.isInUse }.mapNotNull(::look)
        val ordered = shared.colonies.buildingsOf(colony).filter { it.isOwnersBox && it.isInUse && shared.colonies.ordersIn(it).isNotEmpty() }
        boxes = ordered.mapNotNull { box -> tally.chestsOf(box).takeIf { it.isNotEmpty() }?.let { Place(box, it, emptyMap(), emptyList()) } }
        all = houses + huts + builders + boxes
        givers = all.flatMap { place -> place.spare.keys.map { it to place } }.groupBy({ it.first }, { it.second })
        val (first, others) = shared.goods.orders(world, colony).flatten().partition { it.isFirst }
        urgent = first.mapNotNull(::lackOf)
        later = others.mapNotNull(::lackOf)
        val (needed, rest) = tally.asked().partition { it.isNeeded }
        val (wished, forStore) = rest.partition { it.isWish }
        asked = needed.mapNotNull(::lackOf)
        wishes = wished.mapNotNull(::lackOf)
        stocks = huts.flatMap { hut -> tally.runsShortOf(hut.building).flatMap { it.entries }.map { (type, count) -> Lack(hut.building, type, count) } } + forStore.mapNotNull(::lackOf)
    }

    fun giversOf(type: Material): List<Place> = givers[type].orEmpty()

    private fun lackOf(request: graycolonycraft.feature.Request): Lack? =
        Material.matchMaterial(request.item)?.let { Lack(request.to ?: return null, it, request.count) }

    /** See [graycolonycraft.feature.Goods.isForWarehouse]. */
    fun isForWarehouse(hut: Place, tool: ItemStack): Boolean = shared.goods.isForWarehouse(hut.building, tool)

    /** Each tool of this [kind] that is worth more than [worth], is allowed at [level] and may be brought to [to], the best one first, with where it is. See [graycolonycraft.feature.Goods.isBrought]. */
    fun toolsFor(to: Building, kind: Tool, worth: Double, level: Int = TOP_LEVEL): List<Pair<Place, ItemStack>> = all.filter { it.building.id != to.id }.flatMap { place ->
        place.tools.filter { kind.fits(it, level) && it.worth > worth }
            .filter { shared.goods.isBrought(place.building, it) }.map { place to it }
    }.sortedByDescending { it.second.worth }
}
