package graycolonycraft.smith

import graycolonycraft.building.Job
import graycolonycraft.building.Tool
import graycolonycraft.craft.Need
import graycolonycraft.craft.Recipe
import graycolonycraft.craft.Trade
import graycolonycraft.feature.Request
import graycolonycraft.skill.isArmour
import graycolonycraft.skill.levelFor
import org.bukkit.Material

// What the smith makes. RecipesTest holds each line against the recipes of the game. No gold and no netherite.

private fun make(product: Material, vararg needs: Need, makes: Int = 1) = Recipe(product, makes, needs.toList())

private fun iron(count: Int) = Need(count, listOf(Material.IRON_INGOT))

private fun nuggets(count: Int) = Need(count, listOf(Material.IRON_NUGGET))

private fun stick(count: Int) = Need(count, listOf(Material.STICK))

private fun one(type: Material, count: Int = 1) = Need(count, listOf(type))

/** Of each kind of tool so many pieces of the material, and so many sticks. */
private val shapes = mapOf(Tool.PICKAXE to (3 to 2), Tool.AXE to (3 to 2), Tool.SHOVEL to (1 to 2), Tool.HOE to (2 to 2), Tool.SWORD to (2 to 1))

private fun tools(of: String, vararg any: Material, from: Int = 1, precious: String? = null): Map<Tool, Recipe> = shapes.mapValues { (kind, counts) ->
    val product = requireNotNull(Material.matchMaterial("${of}_${kind.name.lowercase()}"))
    Recipe(product, 1, listOf(Need(counts.first, any.toList()), stick(counts.second)), from = from, precious = precious)
}

private val ofIron = tools("iron", Material.IRON_INGOT) + (Tool.SHEARS to make(Material.SHEARS, iron(2)))
private val ofStone = tools("stone", Material.COBBLESTONE, Material.COBBLED_DEEPSLATE, Material.BLACKSTONE)
private val ofDiamond = tools("diamond", Material.DIAMOND, from = DIAMOND_FROM, precious = "diamonds")

/** For guards who may wear it and have none. Armour is made of iron only. */
private val armour = mapOf(
    Tool.HELMET to make(Material.IRON_HELMET, iron(5)), Tool.CHESTPLATE to make(Material.IRON_CHESTPLATE, iron(8)),
    Tool.LEGGINGS to make(Material.IRON_LEGGINGS, iron(7)), Tool.BOOTS to make(Material.IRON_BOOTS, iron(4)),
)

private val planks = listOf(
    Material.OAK_PLANKS, Material.SPRUCE_PLANKS, Material.BIRCH_PLANKS, Material.JUNGLE_PLANKS, Material.ACACIA_PLANKS, Material.DARK_OAK_PLANKS,
    Material.MANGROVE_PLANKS, Material.CHERRY_PLANKS, Material.PALE_OAK_PLANKS, Material.POPLAR_PLANKS, Material.BAMBOO_PLANKS, Material.CRIMSON_PLANKS,
    Material.WARPED_PLANKS,
)

/** What the buildings have of iron, what that is made of, and the torch that is in each lantern. */
private val things = listOf(
    make(Material.IRON_NUGGET, iron(1), makes = 9),
    make(Material.TORCH, Need(1, listOf(Material.COAL, Material.CHARCOAL)), stick(1), makes = 4),
    make(Material.LANTERN, nuggets(8), one(Material.TORCH)),
    make(Material.IRON_CHAIN, nuggets(2), iron(1)),
    make(Material.BUCKET, iron(3)),
    make(Material.CAULDRON, iron(7)),
    make(Material.IRON_BLOCK, iron(9)),
    make(Material.ANVIL, one(Material.IRON_BLOCK, 3), iron(4)),
    make(Material.STONECUTTER, iron(1), one(Material.STONE, 3)),
    make(Material.SMITHING_TABLE, iron(2), Need(4, planks)),
    make(Material.BLAST_FURNACE, iron(5), one(Material.FURNACE), one(Material.SMOOTH_STONE, 3)),
)

private val shaped = (ofIron.values + ofStone.values + ofDiamond.values + armour.values).map { it.product }.toSet()
private val blades = listOf(ofIron, ofStone, ofDiamond).flatMap { of -> listOfNotNull(of[Tool.SWORD], of[Tool.AXE], of[Tool.HOE], of[Tool.SHEARS]) }.map { it.product }.toSet()

/** From this level on diamond is worked, when the owner has taught it. */
internal const val DIAMOND_FROM = 4

internal object BLACKSMITHS_HUT : Trade("blacksmiths_hut", Job.BLACKSMITH, "smithing_table", ofIron.values + armour.values + things + ofStone.values + ofDiamond.values) {
    /**
     * A tool of any kind of iron, then of stone, then of diamond: nobody waits for iron with bare hands, and diamond is the last that is used up. Only what
     * the one who asks may use.
     */
    override fun recipesFor(request: Request): List<Recipe> =
        request.kind?.let { kind -> listOfNotNull(ofIron[kind], armour[kind], ofStone[kind], ofDiamond[kind]).filter { levelFor(it.product) <= request.level } } ?: super.recipesFor(request)

    /** Blades are ground, and all other tools and the armour are beaten into shape. */
    override fun stationsFor(product: Material): List<String> = when (product) {
        in blades -> listOf("grindstone", "anvil")
        in shaped -> listOf("anvil", "grindstone")
        else -> emptyList()
    }

    /** Tools of those who have none come before all other things, and armour is one of these. In each of the two the order stays. */
    override fun inTurn(wanted: List<Request>): List<Request> = wanted.sortedBy { if (it.kind != null && !it.kind.isArmour) 0 else 1 }
}
