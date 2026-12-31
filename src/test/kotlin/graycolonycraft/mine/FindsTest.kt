package graycolonycraft.mine

import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

internal class FindsTest {
    @Test
    fun `what it finds at the end is modest, and more at a higher level`() {
        val random = Random(1)
        val found = (1..4).map { level -> (1..100_000).groupingBy { Finds.one(level, random) }.eachCount() }
        found.forEachIndexed { i, counts ->
            val rates = Finds.rates[i]
            assertEquals(rates.keys + Material.COBBLESTONE, counts.keys)
            for ((type, rate) in rates) assertEquals(rate / 1000, counts[type]!! / 100_000.0, 0.004, "$type at level ${i + 1}")
            assertTrue(counts[Material.COBBLESTONE]!! > 85_000)
        }
        assertTrue(Finds.rates.dropLast(1).none { Material.DIAMOND in it })
        for ((lower, higher) in Finds.rates.zipWithNext()) assertTrue(lower.all { (type, rate) -> higher[type]!! > rate })
    }
}
