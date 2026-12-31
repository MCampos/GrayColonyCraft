package graycolonycraft.cook

import graycolonycraft.building.blockAt
import graycolonycraft.building.plain
import graycolonycraft.colony.BlockPosition
import graycolonycraft.food.item
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.block.Furnace
import org.bukkit.inventory.FurnaceInventory
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType

/**
 * Who works with ovens: [mark] is the key under which an oven remembers what he has put in, [makes] what comes out for what goes in, and [uses] the
 * kinds of ovens. Worlds have the marks: never change one, and give each trade its own.
 */
internal class OvenTrade(val mark: NamespacedKey, val makes: Map<Material, Material>, private val uses: Set<Material>) {
    /** The oven at [place] as it is now. Null: there is none any more of these kinds, or it is used by somebody else. */
    fun ovenAt(world: World, place: BlockPosition): Oven? =
        // Not a snapshot: what is changed here is changed in the oven.
        (world.blockAt(place).getState(false) as? Furnace)?.takeIf { it.type in uses }?.let { Oven(place, it, this) }?.takeIf { it.isIts }
}

/** One oven as [trade] sees it, at one moment. */
internal class Oven(val place: BlockPosition, state: Furnace, private val trade: OvenTrade) {
    private val data = state.persistentDataContainer
    val inventory: FurnaceInventory = state.inventory
    val burns = state.burnTime > 0
    val raw: ItemStack? = inventory.smelting?.takeUnless { it.isEmpty }
    val done: ItemStack? = inventory.result?.takeUnless { it.isEmpty }
    val fuel: ItemStack? = inventory.fuel?.takeUnless { it.isEmpty }

    val isFree get() = raw == null && done == null

    /** What its worker has put in, or nothing when only fuel of his own is left. It is in the data of the oven, so it is saved with what is in it. */
    var holds: String?
        get() = data.get(trade.mark, PersistentDataType.STRING)
        set(value) = if (value == null) data.remove(trade.mark) else data.set(trade.mark, PersistentDataType.STRING, value)

    /** Whether nobody else has something in it. */
    val isIts: Boolean
        get() {
            // An empty bucket, for example.
            if (fuel?.type?.isFuel == false) return false
            if (isFree) return fuel == null || holds != null
            val (from, to) = trade.makes.entries.find { it.key.item == holds } ?: return false
            return (raw == null || raw.isPlain && raw.type == from) && (done == null || done.isPlain && done.type == to)
        }

    init {
        // Somebody has emptied it. What comes in next may be his.
        if (isFree && holds != null) holds = if (fuel == null) null else ""
    }

    private val ItemStack.isPlain get() = plain(type.item).isSimilar(this)
}
