package graycolonycraft.smith

import graycolonycraft.building.Tool
import graycolonycraft.craft.SAWMILL
import graycolonycraft.feature.Request
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What the smith makes of what, and in which order. How that goes with what there is, see SmithTest. */
internal class ForgeTest {
    private fun recipesFor(kind: Tool) = BLACKSMITHS_HUT.recipesFor(Request("wooden_${kind.name.lowercase()}", 1, "a", kind = kind))

    @Test
    fun `who has no tool comes first, and else the order stays`() {
        val wanted = listOf(Request("lantern", 4, "a"), Request("wooden_axe", 1, "b", kind = Tool.AXE), Request("cauldron", 1, "c"), Request("wooden_pickaxe", 1, "d", kind = Tool.PICKAXE))
        assertEquals("bdac", BLACKSMITHS_HUT.inTurn(wanted).joinToString("") { it.who })
    }

    @Test
    fun `for a tool of any kind iron comes first, then stone, then diamond, and that one from level 4 on`() {
        val all = recipesFor(Tool.PICKAXE)
        assertEquals(listOf(Material.IRON_PICKAXE, Material.STONE_PICKAXE, Material.DIAMOND_PICKAXE), all.map { it.product })
        assertEquals(listOf(1, 1, 4), all.map { it.from })
        assertEquals(listOf(null, null, "diamonds"), all.map { it.precious })
        assertEquals(listOf(Material.SHEARS), recipesFor(Tool.SHEARS).map { it.product })
    }

    @Test
    fun `a trade that says nothing of tools makes none for who lacks one`() {
        val planks = SAWMILL.recipes.first().product.key.key
        assertEquals(1, SAWMILL.recipesFor(Request(planks, 1, "a")).size)
        assertTrue(SAWMILL.recipesFor(Request(planks, 1, "a", kind = Tool.AXE)).isEmpty())
    }

    @Test
    fun `it makes no bows and no fishing rods, and nothing else that uses up diamonds`() {
        assertEquals(setOf(Tool.BOW, Tool.FISHING_ROD), Tool.entries.filter { recipesFor(it).isEmpty() }.toSet())
        for (recipe in BLACKSMITHS_HUT.recipes) assertEquals(recipe.needs.any { Material.DIAMOND in it.any }, recipe.precious != null && recipe.from == DIAMOND_FROM, recipe.key)
        assertEquals(listOf(Material.LANTERN), BLACKSMITHS_HUT.recipesFor(Request("lantern", 1, "a")).map { it.product })
    }

    @Test
    fun `armour cannot be taught, because nobody could ask for it`() {
        assertTrue(ARMOUR.none { it in BLACKSMITHS_HUT.recipes || BLACKSMITHS_HUT.recipeFor(it.product.key.key) != null })
    }
}
