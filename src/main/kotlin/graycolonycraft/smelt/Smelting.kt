package graycolonycraft.smelt

import graycolonycraft.building.Job
import graycolonycraft.cook.OvenTrade
import graycolonycraft.craft.Need
import graycolonycraft.craft.Recipe
import graycolonycraft.craft.Trade
import org.bukkit.Material
import org.bukkit.NamespacedKey

private fun make(product: Material, count: Int, vararg any: Material, makes: Int = 1) = Recipe(product, makes, listOf(Need(count, any.toList())))

/** What an oven makes, one out of one. Of the ores only the raw iron: an ore that somebody has brought home as a block is his. No gold. */
private val smelted = listOf(
    make(Material.IRON_INGOT, 1, Material.RAW_IRON),
    make(Material.GLASS, 1, Material.SAND, Material.RED_SAND),
    make(Material.STONE, 1, Material.COBBLESTONE),
    make(Material.SMOOTH_STONE, 1, Material.STONE),
    make(Material.BRICK, 1, Material.CLAY_BALL),
    make(
        Material.CHARCOAL, 1, Material.OAK_LOG, Material.SPRUCE_LOG, Material.BIRCH_LOG, Material.JUNGLE_LOG, Material.ACACIA_LOG, Material.DARK_OAK_LOG,
        Material.MANGROVE_LOG, Material.CHERRY_LOG, Material.PALE_OAK_LOG, Material.POPLAR_LOG,
    ),
)

/** What the smelter makes by hand out of that: otherwise nobody would. RecipesTest holds both lists against the recipes of the game. */
private val byHand = listOf(make(Material.GLASS_PANE, 6, Material.GLASS, makes = 16), make(Material.BRICKS, 4, Material.BRICK))

internal val SMELTERY = Trade("smeltery", Job.SMELTER, "furnace", smelted + byHand)

/** What a blast furnace takes. All else needs a furnace. */
internal val IN_BLAST = setOf(Material.RAW_IRON)

/** The smelter's ovens. Worlds have the mark: never change it. */
internal val SMELTS = OvenTrade(
    NamespacedKey("graycolonycraft", "smelter"),
    smelted.flatMap { recipe -> recipe.needs.single().any.map { it to recipe.product } }.toMap(),
    setOf(Material.FURNACE, Material.BLAST_FURNACE),
)
