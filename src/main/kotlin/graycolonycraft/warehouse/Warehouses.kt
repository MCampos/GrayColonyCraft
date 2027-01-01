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
import graycolonycraft.colony.ColonyService
import graycolonycraft.feature.Running
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.block.Chest
import org.bukkit.block.Container

/** The type of the building. The database holds it. */
internal const val WAREHOUSE = "warehouse"

private const val INSTEAD = "Until then, workers use the chests in their own huts"

/** For each slot of the container at [place] whether it is empty. Of a double chest only its own half, as in [Stock]. */
internal fun emptySlots(world: World, place: BlockPosition): List<Boolean> {
    val state = world.blockAt(place).getState(false) as Container
    return (if (state is Chest) state.blockInventory else state.inventory).contents.map { it == null || it.isEmpty }
}

/** Joins the containers of a colony's warehouse to the chests of each of its buildings. It loads no chunk. Server thread only. */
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
     * own chests first, then out of those of the Builder's Hut, then out of the warehouse, then out of the other huts. While a courier works it alone
     * brings things to the warehouse.
     *
     * Without a warehouse that can be used only that one is left out. When its own chests are gone too, the own store says so.
     *
     * To be asked anew in each look, as everybody does. A store that is held for longer uses no warehouse and no Builder's Hut that is not in use
     * any more, but one that was asked for without a warehouse stays without.
     */
    override fun storeFor(building: Building, own: Store): Store {
        // A Builder's Hut that is not there yet is paid out of its own chest.
        if (!building.isInUse) return own
        val world = worldOf(building) ?: return own
        val warehouse = warehouseOf(building)
        val itself = building.id == warehouse?.id
        // All of them may change or go while somebody holds the store, so they are looked up each time.
        fun elsewhere() = hutOf(building)?.let { stores.containersOf(world, it) }.orEmpty()
        if (warehouse == null || stores.containersOf(world, warehouse).isEmpty()) {
            val without = if (warehouse == null || itself) own else Without(own, if (isLoaded(world, warehouse)) "has no chests left" else "is not loaded")
            if (itself || own.whyNot != null) return without
            return Several(without.name, own, { own.from + elsewhere() + others(world, building) }, { own.into })
        }
        fun house() = if (itself) emptyList() else warehouseOf(building)?.let { stores.containersOf(world, it) }.orEmpty()
        return Several(
            if (itself) "the warehouse" else if (bringsItself(world, building)) "${own.name}, with the warehouse," else "${own.name}, which the courier empties,",
            own,
            { own.from + elsewhere() + house() + others(world, building) },
            { own.into + if (bringsItself(world, building)) house() else emptyList() },
            { !itself && !bringsItself(world, building) },
        )
    }

    /** The Builder's Hut, unless [building] is that hut. */
    private fun hutOf(building: Building): Building? =
        neighboursOf(building).find { it.type == Blueprints.BUILDERS_HUT.name && it.isInUse && it.id != building.id }

    /** All of its colony, itself too, as they are now. */
    private fun neighboursOf(building: Building): List<Building> =
        colonies.all().find { it.id == building.colony }?.let(colonies::buildingsOf).orEmpty()

    private fun warehouseOf(building: Building): Building? = neighboursOf(building).find { it.type == WAREHOUSE && it.isInUse }

    private fun worldOf(building: Building): World? = server.worlds.find { it.key.toString() == building.corner.world }

    private fun isLoaded(world: World, warehouse: Building) = designInUse(warehouse)?.let { world.hasLoaded(warehouse.site, it) } == true

    /**
     * While it goes up, the design of the level below: the builder keeps the containers of that one. The new ones count when the level is
     * finished, because the order may be cancelled.
     */
    private fun designInUse(warehouse: Building): Blueprint? =
        Blueprints.of(warehouse.type, if (warehouse.isUpgraded) warehouse.level - 1 else warehouse.level, warehouse.style)

    override fun stateOf(building: Building): String? {
        if (building.type != WAREHOUSE) return null
        val world = worldOf(building)?.takeIf { isLoaded(it, building) } ?: return "not in use now, because nobody is near. $INSTEAD"
        val containers = stores.containersOf(world, building)
        if (containers.isEmpty()) return "not in use now, because its chests are gone. $INSTEAD"
        val empty = containers.flatMap { emptySlots(world, it.chest) }
        val free = empty.count { it }
        val gone = stores.placesIn(building, designInUse(building)!!).size - containers.size
        return "$free of ${empty.size} slots are empty" + (if (free == 0) ". $INSTEAD" else "") +
            if (gone > 0) ". Missing chests: $gone. Please put them back" else ""
    }

    /** Only the building's own chest, and its name says why. */
    private class Without(own: Store, reason: String) : Store by own {
        override val name = "${own.name}, without the warehouse, which $reason,"
    }
}
