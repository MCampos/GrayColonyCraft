package graycolonycraft.feature

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Counts
import graycolonycraft.building.Looks
import graycolonycraft.building.Stock
import graycolonycraft.building.Together
import graycolonycraft.building.counted
import graycolonycraft.building.hasLoaded
import graycolonycraft.colony.Colony
import graycolonycraft.warehouse.WAREHOUSE
import graycolonycraft.warehouse.hasWhole
import graycolonycraft.warehouse.warehousesOf
import org.bukkit.Material
import org.bukkit.World

/**
 * The minimum stock of a colony: so many of an item are to lie in all its Warehouses together. It is a goal and not a lock: whoever needs something may take
 * it. Only what is made for the stock itself never takes another item below its number, see [Purpose]. Server thread only.
 */
internal class Minimum(private val shared: Shared) {
    /** What the names in the list mean. The game takes long to find that out. Null: this version has no such item. */
    private val known = HashMap<String, Material?>()

    private fun itemOf(name: String): Material? {
        if (name !in known) known[name] = Material.matchMaterial(name)?.takeIf { it.isItem && it.maxDurability <= 0 }
        return known[name]
    }

    /** The list as the owner has made it, without what this version of the game does not know. */
    fun of(colony: Colony): Map<Material, Int> {
        val stored = shared.colonies.minimumStockOf(colony).ifEmpty { return emptyMap() }
        val all = LinkedHashMap<Material, Int>()
        for ((name, number) in stored) itemOf(name)?.let { all[it] = number }
        return all
    }

    /** What lies in all Warehouses together. Null: there is none in use, or not all that lies there can be seen now. */
    fun inStore(world: World, colony: Colony): Counts? = chestsOf(world, colony)?.let { countsIn(it.values) }

    /** The containers of each Warehouse. Null as [inStore]. */
    private fun chestsOf(world: World, colony: Colony): Map<Building, List<Stock>>? {
        val houses = shared.colonies.warehousesOf(colony)
        return if (houses.isEmpty() || !houses.all(world::hasWhole)) null else houses.associateWith { shared.stores.containersOf(world, it) }
    }

    private fun countsIn(chests: Collection<List<Stock>>): Counts = Looks().let { looks -> Together(chests.flatten().map { it.counted(looks) }) }

    /**
     * What the Warehouses hold less of than they should, whether or not it lies ready elsewhere, see [Goods.ready]. Nothing while a part of the colony is not
     * loaded, or what lies there would be made once more, and nothing that finds no room in any Warehouse.
     */
    fun requests(world: World, colony: Colony): List<Request> {
        val list = of(colony).ifEmpty { return emptyList() }
        val chests = chestsOf(world, colony)?.filterValues { it.isNotEmpty() } ?: return emptyList()
        val to = chests.keys.firstOrNull() ?: return emptyList()
        val huts = shared.goods.huts(colony) + shared.colonies.buildingsOf(colony).filter { it.type == Blueprints.BUILDERS_HUT.name && it.isInUse }
        if (huts.any { hut -> hut.design?.let { world.hasLoaded(hut.site, it) } == false }) return emptyList()
        val there = countsIn(chests.values)
        val isRoom by lazy(LazyThreadSafetyMode.NONE) { chests.values.any { all -> all.any { it.hasRoom() } } }
        val partlyFull by lazy(LazyThreadSafetyMode.NONE) { chests.values.flatten().flatMapTo(HashSet()) { it.partlyFull() } }
        return list.mapNotNull { (type, number) ->
            val lacking = number - there.count(type.key.key)
            if (lacking <= 0 || !isRoom && type !in partlyFull) null else Request(type.key.key, lacking, "the store", to, isForStore = true)
        }
    }
}

/** What somebody uses things up for. It says how much he has to leave to the others, see [Goods.free]. */
internal enum class Purpose {
    /** A building, or what somebody needs for his work. */
    NEED,

    /** What the owner has ordered for himself: after all needs, but before the minimum stock, and out of that too. */
    WISH,

    /** The minimum stock: after all needs, and nothing goes below its own number for it. */
    STORE,

    /** Nobody has asked for it. It gets only what is over when all others have what they want, also those who work for the minimum stock. */
    SURPLUS,
}

/** The minimum stock lacks it, and not somebody who makes something for that. */
internal val Request.isStock: Boolean get() = isForStore && to?.type == WAREHOUSE
