package graycolonycraft.guard

import graycolonycraft.building.Building
import graycolonycraft.building.Stores
import graycolonycraft.building.blockAt
import graycolonycraft.building.isUsable
import graycolonycraft.building.worn
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Chest
import org.bukkit.block.Container
import org.bukkit.enchantments.Enchantment
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack

/**
 * The armour of the guards. It stays in the chests of their tower while they wear copies of it, and is worn down there. The first guard has the best
 * piece of each kind, the second the next one. Nothing is remembered: a piece that is taken out of the chest is gone. Server thread only.
 */
internal class Armoury(private val stores: Stores) {
    private class Piece(val chest: Inventory, val slot: Int, val item: ItemStack)

    /** Of the guard with this [number], from 0 on. */
    fun of(world: World, tower: Building, number: Int): Map<EquipmentSlot, ItemStack> = piecesOf(world, tower, number).mapValues { it.value.item.clone() }

    /** It was hit: each piece loses so many [uses]. A plain one breaks in the end; one that is enchanted or named is taken off before. */
    fun wear(world: World, tower: Building, number: Int, uses: Int, at: Location) {
        for (piece in piecesOf(world, tower, number).values) {
            var now: ItemStack? = piece.item
            repeat(uses) { now = now?.let { if (it.isUsable) it.worn() else it } }
            piece.chest.setItem(piece.slot, now)
            if (now == null) world.playSound(at, Sound.ENTITY_ITEM_BREAK, 1f, 1f)
        }
    }

    private fun piecesOf(world: World, tower: Building, number: Int): Map<EquipmentSlot, Piece> {
        val all = stores.containersOf(world, tower).mapNotNull { stock ->
            when (val state = world.blockAt(stock.chest).getState(false)) {
                is Chest -> state.blockInventory
                is Container -> state.inventory
                else -> null
            }
        }.flatMap { chest -> chest.contents.withIndex().mapNotNull { (slot, item) -> item?.takeIf { it.amount == 1 && it.isUsable }?.let { Piece(chest, slot, it) } } }
        return KINDS.mapNotNull { (slot, kind) ->
            all.filter { kind().isTagged(it.item.type) }.sortedByDescending { worthOf(it.item) }.getOrNull(number)?.let { slot to it }
        }.toMap()
    }

    private companion object {
        /** The game's own lists are there only while a server runs. */
        val KINDS: List<Pair<EquipmentSlot, () -> Tag<Material>>> = listOf(
            EquipmentSlot.HEAD to { Tag.ITEMS_HEAD_ARMOR }, EquipmentSlot.CHEST to { Tag.ITEMS_CHEST_ARMOR },
            EquipmentSlot.LEGS to { Tag.ITEMS_LEG_ARMOR }, EquipmentSlot.FEET to { Tag.ITEMS_FOOT_ARMOR },
        )

        /** The best last. Those that are not in here, such as leather, count for less. */
        val MATERIALS = listOf("golden", "copper", "chainmail", "iron", "diamond", "netherite")

        fun worthOf(item: ItemStack) = MATERIALS.indexOf(item.type.key.key.substringBefore('_')) + item.getEnchantmentLevel(Enchantment.PROTECTION) * 0.4
    }
}
