package graycolonycraft.food

import graycolonycraft.colony.Life
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** What is eaten next, and what it does, for one life. */
internal class KindsTest {
    private fun ate(vararg meals: Pair<String, Int>, lived: Int = 100) = Life(lived = lived, happiness = 10.0, meals = meals.toMap())

    @Test
    fun `within a kind the food changes too`() {
        val there = setOf(Material.CARROT, Material.APPLE, Material.COOKED_COD, Material.COD)
        assertEquals(Material.CARROT, nextFood(Life(), there, emptySet()))
        assertEquals(Material.APPLE, nextFood(Life(lived = 9, meals = mapOf("carrot" to 3, "cooked_cod" to 4)), there, emptySet()))
        assertEquals(Material.COOKED_COD, nextFood(Life(lived = 9, meals = mapOf("carrot" to 4, "apple" to 1, "cooked_cod" to 3)), there, emptySet()))
        assertEquals(Material.COD, nextFood(Life(), there, setOf("carrot", "apple", "cooked_cod")))
        assertNull(nextFood(Life(), setOf(Material.GOLDEN_CARROT), emptySet()))
    }

    @Test
    fun `a meal gives its benefit for one day, once, and several kinds give theirs at once`() {
        val plain = ate("bread" to 100)
        assertEquals(1.25, speedOf(plain), 1e-9)
        assertEquals(1.25 * 1.15, speedOf(ate("cooked_beef" to 81)), 1e-9)
        assertEquals(1.25, speedOf(ate("cooked_beef" to 80)), 1e-9)
        assertEquals(1.25 * 1.15, speedOf(ate("cooked_beef" to 81, "cooked_rabbit" to 100, "cooked_chicken" to 90)), 1e-9)
        assertEquals(listOf(10.0, 7.5, 10.0), listOf(plain, ate("carrot" to 81), ate("carrot" to 80)).map(::hungerOf))
        assertEquals(listOf(1, 2, 1), listOf(plain, ate("cooked_cod" to 81), ate("cooked_cod" to 80)).map(::healingOf))
        assertEquals(listOf(1.0, 0.8, 1.0), listOf(plain, ate("cooked_salmon" to 81), ate("cooked_salmon" to 80)).map(::harmOf))
        assertEquals(listOf(4.0, 6.0, 4.0), listOf(plain, ate("cookie" to 81), ate("cookie" to 80)).map(::aimOf))
        val both = ate("cooked_beef" to 99, "carrot" to 99)
        assertEquals(1.25 * 1.15 to 7.5, speedOf(both) to hungerOf(both))
        // What is raw only fills.
        val raw = ate("beef" to 100, "cod" to 100, "potato" to 100)
        assertEquals(listOf(1.25, 10.0, 1.0), listOf(speedOf(raw), hungerOf(raw), harmOf(raw)))
        assertEquals(1, healingOf(raw))
    }

    @Test
    fun `three kinds in three days make faster, and all five more`() {
        val three = arrayOf("bread" to 41, "carrot" to 41, "cooked_cod" to 60)
        assertEquals(1.25 * 1.05, speedOf(ate(*three)), 1e-9)
        assertEquals(1.25, speedOf(ate(*three, lived = 101)), 1e-9)
        assertEquals(1.25, speedOf(ate("carrot" to 60, "apple" to 60, "melon_slice" to 60, "bread" to 60)), 1e-9)
        assertEquals(1.25 * 1.05, speedOf(ate(*three, "cookie" to 60)), 1e-9)
        assertEquals(1.25 * 1.10, speedOf(ate(*three, "cookie" to 60, "cooked_beef" to 60)), 1e-9)
        assertEquals(1.25 * 1.25, speedOf(ate(*three, "cookie" to 60, "cooked_beef" to 100)), 1e-9)
    }
}
