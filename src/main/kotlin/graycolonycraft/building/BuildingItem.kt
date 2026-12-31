package graycolonycraft.building

import graycolonycraft.feature.Features
import io.papermc.paper.persistence.PersistentDataContainerView
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Server
import org.bukkit.block.Block
import org.bukkit.block.BlockState
import org.bukkit.block.TileState
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.RecipeChoice
import org.bukkit.inventory.ShapedRecipe
import org.bukkit.persistence.PersistentDataType

/**
 * What starts a building: a chest or a lectern with a mark in its data. In an inventory it is an item, in the world a block with
 * the same mark. The plugin itself only ever turns one into the other. Only the mark counts, never the name. To add one, give its blueprint a core that holds data, as a chest or a barrel does,
 * and give its [graycolonycraft.feature.Feature] a recipe.
 */
object BuildingItem {
    /** Its value is the name of the blueprint. Items and blocks in the world have it: never change either. */
    private val mark = NamespacedKey("graycolonycraft", "building")

    private fun recipes() = Features.all.flatMap { it.recipes() }.map { surrounded(it.design, it.around) }

    /** One core with eight of [around]. */
    private fun surrounded(blueprint: Blueprint, around: RecipeChoice) =
        ShapedRecipe(NamespacedKey("graycolonycraft", blueprint.name), of(blueprint)).shape("aaa", "ama", "aaa")
            .setIngredient('a', around).setIngredient('m', requireNotNull(Material.matchMaterial(blueprint.core!!.item)))

    fun addRecipes(server: Server) = recipes().forEach {
        // It is there already when only the plugin was started again.
        server.removeRecipe(it.key)
        server.addRecipe(it)
    }

    /** The recipe book of the game shows only what a player has discovered. */
    fun showRecipes(player: Player) {
        player.discoverRecipes(recipes().map { it.key })
    }

    fun of(blueprint: Blueprint): ItemStack {
        val core = requireNotNull(blueprint.core) { "${blueprint.name} does not start with a block" }
        val item = ItemStack.of(requireNotNull(Material.matchMaterial(core.item)))
        item.editMeta {
            it.itemName(text(blueprint.title))
            it.lore(
                listOf(
                    text("Use it on the ground to see the building", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                ),
            )
            it.persistentDataContainer.set(mark, PersistentDataType.STRING, blueprint.name)
        }
        return item
    }

    /** The building that [item] starts, or null for any other item. */
    fun blueprintOf(item: ItemStack?): Blueprint? = item?.persistentDataContainer?.let(::blueprintIn)

    /** The building that [block] starts or has started, or null for any other block. */
    fun blueprintOf(block: Block): Blueprint? =
        if (couldBeCore(block)) blueprintOf(block.getState(false)) else null

    fun blueprintOf(state: BlockState): Blueprint? = (state as? TileState)?.persistentDataContainer?.let(::blueprintIn)

    private fun blueprintIn(data: PersistentDataContainerView) =
        data.get(mark, PersistentDataType.STRING)?.let(Blueprints.all::get)?.takeIf { it.core != null }

    /** Whether some building starts with a block of this type. */
    fun couldBeCore(block: Block) = Blueprints.all.values.any { block.isOf(it.core?.parts?.values?.first()) }

    /** Makes the core of [blueprint] that has just been put down at [block] what the item was. */
    fun markBlock(block: Block, blueprint: Blueprint) {
        val state = block.state as TileState
        state.persistentDataContainer.set(mark, PersistentDataType.STRING, blueprint.name)
        state.update()
    }

    /** Takes one item for [blueprint] from [player], in creative mode too: the block is worth one. False when there is none. */
    fun takeOne(player: Player, blueprint: Blueprint): Boolean {
        val inventory = player.inventory
        val slot = inventory.contents.indices.find { blueprintOf(inventory.getItem(it))?.name == blueprint.name } ?: return false
        val item = inventory.getItem(slot)!!
        inventory.setItem(slot, if (item.amount > 1) item.clone().apply { amount -= 1 } else null)
        return true
    }
}
