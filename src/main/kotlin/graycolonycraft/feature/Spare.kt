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

    override fun count(item: String): Int {
        val type = plain(item).type
        val here = whole.count(item)
        if (here == 0 || type.maxDurability > 0) return 0
        val before = all.takeWhile { it !== whole }.sumOf { it.count(item) }
        return (all.sumOf { it.count(item) } - keeps(type) - before).coerceIn(0, here)
    }

    override fun countedBy(looks: Looks): Counts {
        val here = whole.counted(looks)
        val hut = all.map { it.counted(looks) }
        val before = hut.take(all.indexOfFirst { it === whole })
        return object : Counts {
            override fun count(item: String): Int {
                val some = here.count(item)
                if (some == 0) return 0
                val type = plain(item).type
                if (type.maxDurability > 0) return 0
                return (hut.sumOf { it.count(item) } - keeps(type) - before.sumOf { it.count(item) }).coerceIn(0, some)
            }

            override fun special(item: String): Int = here.special(item)
        }
    }

    override fun contents(): Map<Material, Int> {
        val counts = countedBy(Looks())
        return whole.contents().mapValues { (type, _) -> counts.count(type.key.key) }.filterValues { it > 0 }
    }

    override fun take(item: String, count: Int): Boolean = count <= count(item) && whole.take(item, count)

    override fun takeWhole(item: String, count: Int): Boolean = count <= count(item) && whole.takeWhole(item, count)

    override fun bestTool(kind: Tool, level: Int): ItemStack? = null

    override fun takeTool(kind: Tool, level: Int): ItemStack? = null

    override fun putTool(tool: ItemStack): Boolean = false

    override fun hasRoom(type: Material?): Boolean = false

    override fun put(type: Material, count: Int): Int = count
}
