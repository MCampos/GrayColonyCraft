package graycolonycraft.lumber

import graycolonycraft.building.Stock
import graycolonycraft.building.Tool
import graycolonycraft.building.isUsable
import org.bukkit.inventory.ItemStack

/**
 * The shears of a hut, a copy in [item]. They stay in their chest while the lumberjack cuts leaves, and wear there: so a death, a stop or a crash can neither
 * lose nor double them, and when they are taken out of the chest he has none. Look them up anew for each use.
 */
internal class Shears private constructor(private val chest: Stock, private val slot: Int, val item: ItemStack) {
    /** They are as [now] after one use. Null: broken. */
    fun wear(now: ItemStack?) = chest.set(slot, now)

    companion object {
        /** The first usable ones in these [containers], or null. */
        fun of(containers: List<Stock>): Shears? = containers.firstNotNullOfOrNull { chest ->
            chest.slots().withIndex().firstNotNullOfOrNull { (slot, item) ->
                item?.takeIf { it.amount == 1 && Tool.SHEARS.all.isTagged(it.type) && it.isUsable }?.let { Shears(chest, slot, it.clone()) }
            }
        }
    }
}
