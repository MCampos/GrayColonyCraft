package graycolonycraft.craft

import graycolonycraft.building.Blueprints
import graycolonycraft.building.designs.BLACKSMITHS_HUT_LEVELS
import graycolonycraft.building.designs.SAWMILL_LEVELS
import graycolonycraft.building.designs.SMELTERY_LEVELS
import graycolonycraft.building.designs.STONEMASONS_HUT_LEVELS
import graycolonycraft.composter.COMPOSTED
import graycolonycraft.composter.COMPOSTER
import graycolonycraft.composter.LAYERS
import graycolonycraft.crusher.CRUSHER
import graycolonycraft.feature.Features
import graycolonycraft.smelt.IN_BLAST
import graycolonycraft.smelt.SMELTERY
import graycolonycraft.smelt.SMELTS
import graycolonycraft.smith.BLACKSMITHS_HUT
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The table of what the trades make, held against the recipes of the game itself: game_recipes.tsv is read out of the server's own jar. What a [CRUSHER] makes
 * the game does not know, so that has a list of its own here. A [COMPOSTER] makes one thing out of many kinds.
 */
internal class RecipesTest {
    private val trades = listOf(SAWMILL, STONEMASONS_HUT, SMELTERY, BLACKSMITHS_HUT)
    private val all = (trades + CRUSHER + COMPOSTER).flatMap { it.recipes }

    /** The product and how many, what it takes: how many of one of which. */
    private class Row(val type: String, val product: String, val makes: Int, val needs: Map<Set<String>, Int>)

    private val game: Map<String, List<Row>> = javaClass.getResource("/game_recipes.tsv")!!.readText().lines().filter { it.isNotEmpty() }.map { line ->
        val (type, product, makes, needs) = line.split('\t')
        Row(type, product, makes.toInt(), needs.split(" + ").associate { it.substringAfter(' ').split('|').toSet() to it.substringBefore(' ').toInt() })
    }.groupBy { it.product }

    @Test
    fun `every recipe is one of the game, with its yield, whatever is chosen where it leaves a choice`() {
        for ((type, recipes) in trades.map { it.type to it.recipes }) for (recipe in recipes) {
            val rows = game[recipe.product.key.key].orEmpty().filter { (it.type == "stonecutting") == (recipe.atOnce > 1) && it.makes == recipe.makes }
            // One option for each need, and the first of the others: that finds every wrong one.
            for ((i, need) in recipe.needs.withIndex()) for (option in need.any) {
                val takes = recipe.needs.mapIndexed { k, other -> (if (k == i) option else other.any.first()).key.key to other.count }.toMap()
                val fits = rows.any { row -> row.needs.size == takes.size && takes.all { (type, count) -> row.needs.entries.any { type in it.key && it.value == count } } }
                assertTrue(fits, "$type: ${recipe.makes} ${recipe.product} out of $takes")
            }
        }
        assertEquals(listOf(162, 87, 8, 31), trades.map { it.recipes.size })
    }

    @Test
    fun `an oven makes one out of one, and a blast furnace gets only what it can smelt`() {
        fun made(type: String, raw: Material, product: Material) = game.getValue(product.key.key).any { it.type == type && it.makes == 1 && it.needs.keys.single().contains(raw.key.key) }
        for ((raw, product) in SMELTS.makes) {
            assertTrue(made("smelting", raw, product), "$raw")
            assertEquals(made("blasting", raw, product), raw in IN_BLAST, "$raw")
        }
        val byHand = SMELTERY.recipes.filter { it.product !in SMELTS.makes.values }
        assertEquals(setOf(Material.GLASS_PANE, Material.BRICKS), byHand.map { it.product }.toSet())
        assertTrue(byHand.all { recipe -> game.getValue(recipe.product.key.key).any { it.type == "shaped" } })
    }

    @Test
    fun `nothing is made out of gold or netherite, and of diamond only tools`() {
        val all = (SMELTERY.recipes + BLACKSMITHS_HUT.recipes).associate { it.product.key.key to it.needs.flatMap { need -> need.any }.map { of -> of.key.key } }
        assertTrue((all.keys + all.values.flatten()).none { "gold" in it || "netherite" in it })
        assertEquals(setOf("axe", "pickaxe", "shovel", "hoe", "sword").map { "diamond_$it" }.toSet(), all.filterValues { "diamond" in it }.keys)
    }

    @Test
    fun `a Crusher makes gravel, sand and clay, each one out of two, and four clay balls out of a clay block`() {
        val table = CRUSHER.recipes.map { recipe -> recipe.needs.single().let { Triple(it.any.single().key.key, it.count, recipe.makes) } to recipe.product.key.key }
        assertEquals(listOf(Triple("cobblestone", 2, 1) to "gravel", Triple("gravel", 2, 1) to "sand", Triple("sand", 2, 1) to "clay", Triple("clay", 1, 4) to "clay_ball"), table)
        assertEquals(CRUSHER.recipes.take(3), CRUSHER.outOfSurplus)
        // In the game four balls make a block again: nothing is gained by it.
        assertEquals(mapOf(setOf("clay_ball") to 4), game.getValue("clay").single().needs)
        assertTrue(CRUSHER.recipes.all { it.from == 1 && it.precious == null } && CRUSHER.knowsAll)
        assertEquals(listOf(1, 2, 4, 8, 16), (1..5).map { CRUSHER.atOnce(CRUSHER.recipes.first(), it) })
        assertTrue(trades.none { it.knowsAll })
    }

    @Test
    fun `no trade that players can build is left out here`() {
        assertEquals((trades + CRUSHER + COMPOSTER).map { it.type }.toSet(), Features.standard.filterIsInstance<TradeFeature>().map { it.trade.type }.toSet())
    }

    /**
     * Whoever makes something, and out of that something else, never comes back to where he began, with more of it or with less. Nothing in the code stops at a
     * depth. But each step asks for its material only when it is its turn, so each makes the wait longer: the longest way of all goes from cobblestone to
     * stairs of bricks. Who makes it longer should know it.
     */
    @Test
    fun `the ways of all trades together go in one direction only, and at most seven deep`() {
        val made = all.associateBy { it.product }
        assertEquals(all.size, made.size, "two trades make the same")
        fun depth(type: Material, above: Set<Material>): Int {
            assertTrue(type !in above, "$type is made out of itself: $above")
            val recipe = made[type] ?: return 0
            return 1 + recipe.needs.flatMap { it.any }.maxOf { depth(it, above + type) }
        }
        val deepest = made.keys.maxOf { depth(it, emptySet()) }
        assertEquals(7, deepest)
    }

    /**
     * Growing is the other half of the circle. A piece of bone meal brings a crop on by five of its seven stages at most, and a ripe one gives three seeds more than were
     * sown, at most and not on the average. A tree takes about four pieces, and gives two or three saplings.
     * Seven things at least go in for one piece. So with its own seeds alone it always needs more than it gives.
     */
    @Test
    fun `bone meal out of seeds does not pay for itself by what it makes grow`() {
        val need = COMPOSTER.recipe.needs.single()
        assertEquals(LAYERS to 1, need.count to COMPOSTER.recipe.makes)
        val seedsForOne = 5.0 / 7 * 3
        assertTrue(seedsForOne < need.count / 3.0, "$seedsForOne")
        // Nobody makes any of what goes in, and nothing else is made of bone meal.
        assertTrue(all.none { it.product in COMPOSTED })
        assertTrue(all.none { recipe -> recipe.needs.any { Material.BONE_MEAL in it.any } })
        assertTrue(all.none { recipe -> recipe !== COMPOSTER.recipe && recipe.needs.any { one -> one.any.any(COMPOSTED::contains) } })
    }

    @Test
    fun `it is known for each item of all designs who makes it`() {
        val designs = Features.designs.values.flatten() + SAWMILL_LEVELS + STONEMASONS_HUT_LEVELS + SMELTERY_LEVELS + BLACKSMITHS_HUT_LEVELS + Blueprints.all.values
        val items = designs.flatMap { design -> design.steps.filter { it !== design.core }.map { it.item } }.toSet()
        val makers = items.groupBy { item -> (trades + CRUSHER + COMPOSTER).find { it.recipeFor(item) != null }?.type }
        assertEquals(NOBODY, makers[null].orEmpty().toSortedSet())
        assertTrue(makers.getValue("sawmill").size >= 20 && makers.getValue("stonemasons_hut").size >= 4, "$makers")
    }

    @Test
    fun `there is room for ten recipes, and twice as many with each level`() {
        assertEquals(listOf(10, 20, 40, 80, 160), (1..5).map(Trade::room))
        assertTrue(trades.all { it.recipes.size <= it.roomAt(5) && it.roomAt(4) == 80 })
        assertEquals(listOf(80, 72, 64, 56, 48), (1..5).map(Crafter::ticksAt))
    }

    private companion object {
        /** What is grown, dug, or made by the owner. */
        val NOBODY = sortedSetOf(
            "andesite", "blue_wool", "campfire", "carved_pumpkin", "cobblestone", "dark_oak_log", "dirt",
            "grindstone", "hay_block", "lectern", "oak_leaves", "oak_log", "red_wool", "smoker", "spruce_log", "water_bucket",
        )
    }
}
