package graycolonycraft.warehouse

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Several
import graycolonycraft.building.Store
import graycolonycraft.building.Stores
import graycolonycraft.building.blockAt
import graycolonycraft.building.hasLoaded
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.feature.Running
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.block.Chest
import org.bukkit.block.Container

/** The type of the building. The database holds it. */
internal const val WAREHOUSE = "warehouse"

private const val INSTEAD = "For now, workers use the chests in their own huts"

/** Those of [colony] that are in use. All of them together are one store. Whether one is loaded and has its chests only [Stores.containersOf] knows. */
internal fun ColonyService.warehousesOf(colony: Colony): List<Building> = buildingsOf(colony).filter { it.type == WAREHOUSE && it.isInUse }

/** The nearest to [place] first. */
internal fun List<Building>.nearestTo(place: BlockPosition): List<Building> = if (size < 2) this else sortedBy { building ->
    val there = building.design?.let(building.site::middle) ?: building.corner
    val (x, z) = there.x - place.x to there.z - place.z
    x.toLong() * x + z.toLong() * z
}

/**
 * While it goes up, the design of the level below: the builder keeps the containers of that one. The new ones count when the level is
 * finished, because the order may be cancelled.
 */
private fun designInUse(warehouse: Building): Blueprint? =
    Blueprints.of(warehouse.type, if (warehouse.isUpgraded) warehouse.level - 1 else warehouse.level, warehouse.style)

/** Whether all of this [warehouse] is loaded. */
internal fun World.hasWhole(warehouse: Building): Boolean = designInUse(warehouse)?.let { hasLoaded(warehouse.site, it) } == true

/** For each slot of the container at [place] whether it is empty. Of a double chest only its own half, as in [Stock]. */
internal fun emptySlots(world: World, place: BlockPosition): List<Boolean> {
    val state = world.blockAt(place).getState(false) as Container
    return (if (state is Chest) state.blockInventory else state.inventory).contents.map { it == null || it.isEmpty }
}

/** Joins the containers of a colony's warehouses to the chests of each of its buildings. It loads no chunk. Server thread only. */
internal class Warehouses(
    private val server: Server,
    private val colonies: ColonyService,
    private val stores: Stores,
    /** What a building can fetch out of the other huts, container by container, see [graycolonycraft.feature.Goods.othersFor]. */
    private val others: (World, Building) -> List<Store>,
    /** Whether who works in a building goes to the warehouse with what has no room there, see [graycolonycraft.feature.Goods.bringsItself]. */
    private val bringsItself: (World, Building) -> Boolean = { _, _ -> true },
) : Running {
    /**
     * Something is put into the building's own chests first, and into the warehouse only when those have no room. It is taken out of its
     * own chests first, then out of those of the Builder's Huts, then out of the warehouse, then out of the other huts. While a courier works it alone
     * brings things to the warehouse. Of several warehouses the nearest one comes first, and one that is not loaded, has no chests or is not finished is
     * left out.
     *
     * Without a warehouse that can be used only these are left out. When its own chests are gone too, the own store says so.
     *
     * To be asked anew in each look, as everybody does. A store that is held for longer uses no warehouse and no Builder's Hut that is not in use
     * any more, but one that was asked for without a warehouse stays without.
     */
    override fun storeFor(building: Building, own: Store): Store {
        // A Builder's Hut that is not there yet is paid out of its own chest.
        if (!building.isInUse) return own
        val world = worldOf(building) ?: return own
        val warehouses = warehousesFor(building)
        val itself = building.type == WAREHOUSE
        // All of them may change or go while somebody holds the store, so they are looked up each time.
        fun elsewhere() = hutsFor(building).flatMap { stores.containersOf(world, it) }
        val usable = if (itself) 0 else warehouses.count { stores.containersOf(world, it).isNotEmpty() }
        if (itself && stores.containersOf(world, building).isEmpty()) return own
        if (!itself && usable == 0) {
            val warehouse = warehouses.singleOrNull()
            val without = when {
                warehouses.isEmpty() -> own
                warehouse == null -> Without(own, "the warehouses, none of which can be used now")
                else -> Without(own, "the warehouse, which ${if (isLoaded(world, warehouse)) "has no chests left" else "is not loaded"}")
            }
            if (own.whyNot != null) return without
            return Several(without.name, own, { own.from + elsewhere() + others(world, building) }, { own.into })
        }
        fun house() = warehousesFor(building).flatMap { stores.containersOf(world, it) }
        val house = if (usable > 1) "the warehouses" else "the warehouse"
        return Several(
            if (itself) "the warehouse" else if (bringsItself(world, building)) "${own.name}, with $house," else "${own.name}, which the courier empties,",
            own,
            { own.from + elsewhere() + house() + others(world, building) },
            { own.into + if (bringsItself(world, building)) house() else emptyList() },
            { !itself && !bringsItself(world, building) },
        )
    }

    /** The Builder's Huts but [building] itself, the nearest to it first. */
    private fun hutsFor(building: Building): List<Building> =
        neighboursOf(building).filter { it.type == Blueprints.BUILDERS_HUT.name && it.isInUse && it.id != building.id }.nearestTo(building.corner)

    /** All of its colony, itself too, as they are now. */
    private fun neighboursOf(building: Building): List<Building> =
        colonies.all().find { it.id == building.colony }?.let(colonies::buildingsOf).orEmpty()

    /** Those that are in use but [building] itself, the nearest to it first. */
    private fun warehousesFor(building: Building): List<Building> =
        neighboursOf(building).filter { it.type == WAREHOUSE && it.isInUse && it.id != building.id }.nearestTo(building.corner)

    private fun worldOf(building: Building): World? = server.worlds.find { it.key.toString() == building.corner.world }

    private fun isLoaded(world: World, warehouse: Building) = world.hasWhole(warehouse)

    override fun stateOf(building: Building): String? {
        if (building.type != WAREHOUSE) return null
        val world = worldOf(building) ?: return "not in use now, because nobody is near. $INSTEAD"
        if (!isLoaded(world, building)) return "not in use now, because nobody is near. ${insteadOf(building, world)}"
        val containers = stores.containersOf(world, building)
        if (containers.isEmpty()) return "not in use now, because its chests are gone. ${insteadOf(building, world)}"
        val empty = containers.flatMap { emptySlots(world, it.chest) }
        val free = empty.count { it }
        val gone = stores.placesIn(building, designInUse(building)!!).size - containers.size
        return "$free of ${empty.size} slots are empty" + (if (free == 0) ". ${insteadOf(building, world)}" else "") +
            if (gone > 0) ". Missing chests: $gone. Please put them back" else ""
    }

    /** Where the workers bring things while nothing goes into [warehouse]: to the others, as long as one of them has room. */
    private fun insteadOf(warehouse: Building, world: World): String {
        val others = warehousesFor(warehouse).map { stores.containersOf(world, it) }.filter { chests -> chests.any { it.hasRoom() } }
        return if (others.isEmpty()) INSTEAD else "For now, workers use the other Warehouse${if (others.size > 1) "s" else ""}"
    }

    /** Only the building's own chest, and its name says without [what] and why. */
    private class Without(own: Store, what: String) : Store by own {
        override val name = "${own.name}, without $what,"
    }
}
