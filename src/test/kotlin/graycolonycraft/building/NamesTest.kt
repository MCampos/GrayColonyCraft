package graycolonycraft.building

import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** How a player reads of items. */
internal class NamesTest {
    @ParameterizedTest
    @CsvSource(
        "chest, 1 chest, 4 chests",
        "stick, 1 stick, 4 sticks",
        "torch, 1 torch, 4 torches",
        "oak_planks, 1 oak plank, 4 oak planks",
        "oak_stairs, 1 oak stair, 4 oak stairs",
        "brick, 1 brick, 4 bricks",
        "bricks, 1 block of bricks, 4 blocks of bricks",
        "stone_bricks, 1 stone brick, 4 stone bricks",
        "cobblestone, 1 cobblestone, 4 cobblestone",
        "grindstone, 1 grindstone, 4 grindstones",
        "glass, 1 glass, 4 glass",
        "glass_pane, 1 glass pane, 4 glass panes",
        "iron_boots, 1 pair of iron boots, 4 pairs of iron boots",
        "shears, 1 pair of shears, 4 pairs of shears",
        "potato, 1 potato, 4 potatoes",
        "sweet_berries, 1 sweet berry, 4 sweet berries",
        "wheat_seeds, 1 wheat seed, 4 wheat seeds",
        "bookshelf, 1 bookshelf, 4 bookshelves",
        "compass, 1 compass, 4 compasses",
        "cactus, 1 cactus, 4 cactuses",
        "lily_of_the_valley, 1 lily of the valley, 4 lilies of the valley",
        "carrot_on_a_stick, 1 carrot on a stick, 4 carrots on a stick",
        "iron_bars, 1 iron bar, 4 iron bars",
    )
    fun `a number comes with one or with many`(item: String, one: String, four: String) {
        assertEquals(one, counted(1, item))
        assertEquals(four, counted(4, item))
    }

    @Test
    fun `a list ends with and, and one of one kind is no list`() {
        assertEquals("", emptyList<String>().inOneList())
        assertEquals("bricks", listOf("bricks").inOneList())
        assertEquals("bricks and clay balls", listOf("brick", "clay_ball").map(::manyOf).inOneList())
        assertEquals("seeds, carrots or potatoes", listOf("seeds", "carrots", "potatoes").inOneList("or"))
        assertEquals("4 chests and 1 oak log", counted(linkedMapOf("chest" to 4, "oak_log" to 1)))
    }

    @Test
    fun `a name has its article, and a number of things its verb`() {
        assertEquals("an oak log", withArticle(singleOf("oak_log")))
        assertEquals("a pair of shears", withArticle(singleOf("shears")))
        assertTrue(areSeveral("oak_log"))
        assertTrue(areSeveral("bricks"))
        assertFalse(areSeveral("cobblestone"))
        assertEquals("1 item", some(1, "item"))
        assertEquals("0 items", some(0, "item"))
    }

    @Test
    fun `no name of the game comes out odd`() {
        for (item in Material.entries.filter { !it.name.startsWith("LEGACY_") }.map { it.key.key }) {
            val names = listOf(singleOf(item), manyOf(item))
            java.io.File("build/names.txt").appendText("$item | ${names[0]} | ${namesFor(2, item)}\n")
            assertTrue(names.all { it.isNotBlank() && '_' !in it && "sses" !in it.removeSuffix("es") }, "$item: $names")
        }
    }
}
