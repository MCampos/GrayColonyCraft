package graycolonycraft.feature

import graycolonycraft.building.Counts
import graycolonycraft.building.CountsAtOnce
import graycolonycraft.building.Looks
import graycolonycraft.building.Store
import graycolonycraft.building.Tool
import graycolonycraft.building.counted
import graycolonycraft.building.plain
import org.bukkit.Material
import org.bukkit.inventory.ItemStack

/**
 * [whole], one of [all] containers of a hut, as those see it who do not work there: without what the hut [keeps] of each kind for its worker, which lies in
 * the last ones, and without tools and armour. Nobody puts anything in.
 */
internal class Spare(private val whole: Store, private val all: List<Store>, private val keeps: (Material) -> Int) : Store by whole, CountsAtOnce {
    override val from: List<Store> get() = listOf(this)
    override val into: List<Store> get() = emptyList()

    override fun count(item: String): Int = free(item, whole) { it }

    override fun countedBy(looks: Looks): Counts {
        val here = whole.counted(looks)
        return object : Counts {
            override fun count(item: String): Int = free(item, here) { it.counted(looks) }

            override fun special(item: String): Int = here.special(item)
        }
    }

    /**
     * What is [here] but for what the containers behind this one do not hold of what is kept. It asks only as many of them as it has to: a Warehouse keeps
     * nothing, and has hundreds.
     */
    private inline fun free(item: String, here: Counts, counted: (Store) -> Counts): Int {
        val some = here.count(item)
        if (some == 0) return 0
        val type = plain(item).type
        if (type.maxDurability > 0) return 0
        var left = keeps(type)
        if (left <= 0) return some
        for (i in all.indexOfFirst { it === whole } + 1 until all.size) {
            left -= counted(all[i]).count(item)
            if (left <= 0) return some
        }
        return maxOf(0, some - left)
    }

    override fun contents(): Map<Material, Int> {
        val counts = countedBy(Looks())
        return whole.contents().mapValues { (type, _) -> counts.count(type.key.key) }.filterValues { it > 0 }
    }

    override fun take(item: String, count: Int): Boolean = count <= count(item) && whole.take(item, count)

    override fun takeWhole(item: String, count: Int): Boolean = count <= count(item) && whole.takeWhole(item, count)

    override fun bestTool(kind: Tool, level: Int): ItemStack? = null

    override fun keptTool(kind: Tool): ItemStack? = null

    override fun takeTool(kind: Tool, level: Int): ItemStack? = null

    override fun putTool(tool: ItemStack): Boolean = false

    override fun hasRoom(type: Material?): Boolean = false

    override fun put(type: Material, count: Int): Int = count
}
