package graycolonycraft.craft

import graycolonycraft.building.Job
import graycolonycraft.building.Tool
import graycolonycraft.feature.Request
import org.bukkit.Material

// What the trades make. CraftRecipesTest holds each line against the recipes of the game.

private fun item(name: String): Material = requireNotNull(Material.matchMaterial(name)) { "there is no item $name" }

private fun of(count: Int, vararg any: String) = Need(count, any.map(::item))

private fun make(count: Int, product: String, vararg needs: Need) = Recipe(item(product), count, needs.toList())

private val trees = listOf("oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry", "pale_oak", "poplar")
private val woods = trees + listOf("bamboo", "crimson", "warped")
private val colours = listOf(
    "white", "light_gray", "gray", "black", "brown", "red", "orange", "yellow", "lime", "green", "cyan", "light_blue", "blue", "purple", "magenta", "pink",
)

/** What planks of a [wood] are made of, as it grows first. */
private fun logsOf(wood: String): List<String> = when (wood) {
    "bamboo" -> listOf("bamboo_block", "stripped_bamboo_block")
    "crimson", "warped" -> listOf("${wood}_stem", "stripped_${wood}_stem", "${wood}_hyphae", "stripped_${wood}_hyphae")
    else -> listOf("${wood}_log", "stripped_${wood}_log", "${wood}_wood", "stripped_${wood}_wood")
}

private fun planks(count: Int) = of(count, *woods.map { "${it}_planks" }.toTypedArray())

private fun slabs(count: Int) = of(count, *woods.map { "${it}_slab" }.toTypedArray())

private fun ofWood(wood: String): List<Recipe> {
    val planks = "${wood}_planks"
    val logs = logsOf(wood)
    return listOf(
        make(if (wood == "bamboo") 2 else 4, planks, of(1, *logs.toTypedArray())),
        make(4, "${wood}_stairs", of(6, planks)),
        make(6, "${wood}_slab", of(3, planks)),
        make(3, "${wood}_fence", of(4, planks), of(2, "stick")),
        make(1, "${wood}_fence_gate", of(2, planks), of(4, "stick")),
        make(3, "${wood}_door", of(6, planks)),
        make(2, "${wood}_trapdoor", of(6, planks)),
        make(3, "${wood}_sign", of(6, planks), of(1, "stick")),
        make(6, "${wood}_shelf", of(6, logs[1])),
    )
}

/** What somebody may lack to work with, and nobody else makes. */
private val ofString = mapOf(
    Tool.FISHING_ROD to make(1, "fishing_rod", of(3, "stick"), of(2, "string")),
    Tool.BOW to make(1, "bow", of(3, "stick"), of(3, "string")),
)

private val SAWN = Regex("_(planks|stairs|slab|fence|fence_gate)$")

internal object SAWMILL : Trade(
    "sawmill", Job.SAWYER, "crafting_table",
    listOf(
        make(4, "stick", planks(2)),
        make(3, "ladder", of(7, "stick")),
        make(1, "chest", planks(8)),
        make(1, "barrel", planks(6), slabs(2)),
        make(1, "crafting_table", planks(4)),
        make(1, "composter", slabs(7)),
        make(1, "bookshelf", planks(6), of(3, "book")),
        make(1, "loom", planks(2), of(2, "string")),
        make(1, "cartography_table", planks(4), of(2, "paper")),
        make(1, "fletching_table", planks(4), of(2, "flint")),
    ) + ofString.values + make(4, "arrow", of(1, "flint"), of(1, "stick"), of(1, "feather")) + woods.flatMap(::ofWood) +
        colours.map { make(1, "${it}_bed", of(3, "${it}_wool"), planks(3)) } + colours.map { make(3, "${it}_carpet", of(2, "${it}_wool")) },
) {
    override fun recipesFor(request: Request): List<Recipe> = request.kind?.let { listOfNotNull(ofString[it]) } ?: super.recipesFor(request)

    /** What is only cut: the stonecutter in the hall is the saw. */
    override fun stationsFor(product: Material): List<String> = if (SAWN.containsMatchIn(product.key.key)) listOf("stonecutter") else emptyList()

    /** Without a rod nobody can fish at all, so what somebody works with comes before all other things. In each of the two the order stays. */
    override fun inTurn(wanted: List<Request>): List<Request> = wanted.sortedBy { if (it.kind != null) 0 else 1 }
}

/**
 * A stone that can be cut: [block] itself [out] of others, the rawest first, and [shapes] out of it or of those. All that the stonecutter makes of a stone it
 * makes of what that stone is cut from too, and with the same yield.
 */
private class Stone(val block: String, val out: List<String> = emptyList(), val shapes: String = "stairs slab wall") {
    fun recipes(): List<Recipe> {
        val name = if (block.endsWith("bricks") || block.endsWith("tiles")) block.dropLast(1) else block
        val from = of(1, *(out + block).toTypedArray())
        val itself = if (out.isEmpty()) emptyList() else listOf(cut(1, block, of(1, *out.toTypedArray())))
        return itself + shapes.split(' ').filter { it.isNotEmpty() }.map { cut(if (it == "slab") 2 else 1, "${name}_$it", from) }
    }

    /** A step at the stonecutter is about as much as one at the crafting table. */
    private fun cut(count: Int, product: String, from: Need) = Recipe(item(product), count, listOf(from), atOnce = 4)
}

private val stones = listOf(
    Stone("cobblestone"),
    Stone("stone", shapes = "stairs slab"),
    Stone("stone_bricks", listOf("stone")),
    Stone("chiseled_stone_bricks", listOf("stone", "stone_bricks"), shapes = ""),
    Stone("smooth_stone", shapes = "slab"),
    Stone("bricks"),
    Stone("mossy_cobblestone"),
    Stone("mossy_stone_bricks"),
    Stone("andesite"), Stone("polished_andesite", listOf("andesite"), shapes = "stairs slab"),
    Stone("diorite"), Stone("polished_diorite", listOf("diorite"), shapes = "stairs slab"),
    Stone("granite"), Stone("polished_granite", listOf("granite"), shapes = "stairs slab"),
    Stone("cobbled_deepslate"),
    Stone("polished_deepslate", listOf("cobbled_deepslate")),
    Stone("deepslate_bricks", listOf("cobbled_deepslate", "polished_deepslate")),
    Stone("deepslate_tiles", listOf("cobbled_deepslate", "polished_deepslate", "deepslate_bricks")),
    Stone("chiseled_deepslate", listOf("cobbled_deepslate"), shapes = ""),
    Stone("tuff"),
    Stone("polished_tuff", listOf("tuff")),
    Stone("tuff_bricks", listOf("tuff", "polished_tuff")),
    Stone("chiseled_tuff", listOf("tuff"), shapes = ""),
    Stone("chiseled_tuff_bricks", listOf("tuff", "polished_tuff", "tuff_bricks"), shapes = ""),
    Stone("sandstone"), Stone("cut_sandstone", listOf("sandstone"), shapes = "slab"),
    Stone("chiseled_sandstone", listOf("sandstone"), shapes = ""), Stone("smooth_sandstone", shapes = "stairs slab"),
    Stone("red_sandstone"), Stone("cut_red_sandstone", listOf("red_sandstone"), shapes = "slab"),
    Stone("chiseled_red_sandstone", listOf("red_sandstone"), shapes = ""), Stone("smooth_red_sandstone", shapes = "stairs slab"),
    Stone("mud_bricks"),
)

internal val STONEMASONS_HUT = Trade(
    "stonemasons_hut", Job.STONEMASON, "stonecutter",
    listOf(make(1, "furnace", of(8, "cobblestone", "cobbled_deepslate", "blackstone"))) +
        // No design has a wall in it, so nobody asks for one: they stand last on the page.
        stones.flatMap { it.recipes() }.sortedBy { it.key.endsWith("_wall") },
)
