package graycolonycraft.courier

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Stock
import graycolonycraft.building.Tool
import graycolonycraft.building.isUsable
import graycolonycraft.building.worth
import graycolonycraft.colony.Colony
import graycolonycraft.feature.Shared
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.inventory.ItemStack

/** The containers of one [building] as they were at the [Survey]. [spare] is what may be fetched there. */
internal class Place(val building: Building, private val chests: List<Stock>, val spare: Map<Material, Int>) {
    private val slots = chests.flatMap { it.emptySlots() }
    val empty = slots.count { it }
    val isAlmostFull = empty * 4 <= slots.size
    val tools: List<ItemStack> = chests.flatMap { it.tools() }

    fun count(type: Material) = chests.sumOf { it.count(type.key.key) }

    fun hasRoom(type: Material) = empty > 0 || chests.any { it.hasRoom(type) }

    fun awayFrom(here: Location): Double = chests.first().chest.run { (x - here.x) * (x - here.x) + (z - here.z) * (z - here.z) }
}

/** What lies where in a colony and who lacks what, at one moment. One serves all couriers of the colony until something was carried. It loads nothing. */
internal class Survey(private val shared: Shared, world: World, colony: Colony, warehouse: Building, val at: Int) {
    private fun look(world: World, building: Building): Place? =
        shared.stores.containersOf(world, building).takeIf { it.isNotEmpty() }?.let { Place(building, it, shared.goods.spare(world, building)) }

    val house: Place? = look(world, warehouse)
    val huts: List<Place> = shared.goods.huts(colony).mapNotNull { look(world, it) }
    val builders: Place? = shared.colonies.buildingsOf(colony).find { it.type == Blueprints.BUILDERS_HUT.name && it.isInUse }?.let { look(world, it) }
    val all: List<Place> = listOfNotNull(house) + huts + listOfNotNull(builders)

    /** For each building under construction, the one that the builder is at first. */
    val orders: List<List<Lack>> = shared.goods.orders(world, colony).map { it.mapNotNull(::lackOf) }

    /** What features ask for. */
    val asked: List<Lack> = shared.goods.asked(world, colony).mapNotNull(::lackOf)

    /** What a hut runs short of, before its worker lacks it. Less than what it keeps, so it is never carried away again. */
    val stocks: List<Lack> = huts.flatMap { hut ->
        shared.running.flatMap { it.runsShortOf(hut.building, hut::count).entries }.map { (type, count) -> Lack(hut.building, type, count) }
    }

    private fun lackOf(request: graycolonycraft.feature.Request): Lack? =
        Material.matchMaterial(request.item)?.let { Lack(request.to ?: return null, it, request.count) }

    /** See [graycolonycraft.feature.Goods.isForWarehouse]. */
    fun isForWarehouse(hut: Place, tool: ItemStack): Boolean = shared.goods.isForWarehouse(hut.building, tool)

    /** Each tool of this [kind] that is worth more than [worth] and may be brought to [to], the best one first, with where it is. See [graycolonycraft.feature.Goods.isBrought]. */
    fun toolsFor(to: Building, kind: Tool, worth: Double): List<Pair<Place, ItemStack>> = all.filter { it.building.id != to.id }.flatMap { place ->
        place.tools.filter { kind.all.isTagged(it.type) && it.isUsable && it.worth > worth }
            .filter { shared.goods.isBrought(place.building, it) }.map { place to it }
    }.sortedByDescending { it.second.worth }
}
