package graycolonycraft.building

import net.kyori.adventure.text.Component.text
import org.bukkit.Material
import org.bukkit.enchantments.Enchantment
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import kotlin.random.Random

internal class ToolsTest {
    @BeforeEach
    fun start() {
        MockBukkit.mock()
    }

    @AfterEach
    fun stop() = MockBukkit.unmock()

    private fun tool(type: Material, damage: Int = 0, vararg enchantments: Pair<Enchantment, Int>) = ItemStack.of(type).apply {
        editMeta(Damageable::class.java) { meta ->
            if (damage > 0) meta.damage = damage
            enchantments.forEach { (kind, level) -> meta.addEnchant(kind, level, true) }
        }
    }

    private val ItemStack.damage get() = (itemMeta as Damageable).damage

    /** Oak log 2.0, stone 1.5 and obsidian 50, with the times of the game's wiki. */
    @Test
    fun `a block takes as long as for a player`() {
        assertEquals(60, ticksToBreak(2f, 1f, true))
        assertEquals(10, ticksToBreak(2f, 6f, true))
        assertEquals(8, ticksToBreak(2f, 8f, true))
        assertEquals(150, ticksToBreak(1.5f, 1f, false))
        assertEquals(188, ticksToBreak(50f, 8f, true))
        assertEquals(1, ticksToBreak(0f, 1f, true))
        assertNull(ticksToBreak(-1f, 8f, true))
    }

    @Test
    fun `the faster one is worth more, and Efficiency counts`() {
        val order = listOf(
            tool(Material.WOODEN_AXE), tool(Material.STONE_AXE), tool(Material.COPPER_AXE), tool(Material.IRON_AXE), tool(Material.DIAMOND_AXE),
            tool(Material.NETHERITE_AXE), tool(Material.IRON_AXE, 0, Enchantment.EFFICIENCY to 2), tool(Material.DIAMOND_AXE, 0, Enchantment.EFFICIENCY to 5),
        )
        assertEquals(order, order.shuffled(Random(1)).sortedBy { it.worth })
        assertEquals(tool(Material.WOODEN_AXE).worth, tool(Material.GOLDEN_AXE).worth)
    }

    @Test
    fun `shears are a kind of tool, and nothing else is among them`() {
        assertEquals(listOf(Material.SHEARS), Material.entries.filter { !it.isLegacy && Tool.SHEARS.all.isTagged(it) })
        assertEquals(listOf(Tool.SHEARS), Tool.entries.filter { it.all.isTagged(Material.SHEARS) })
    }

    /** No other tool can have Lure or Luck of the Sea. The numbers are those from before there were rods. */
    @Test
    fun `of fishing rods the one with more Lure and Luck of the Sea is worth more, and every other tool is worth what it was`() {
        val rods = listOf(
            tool(Material.FISHING_ROD), tool(Material.FISHING_ROD, 9, Enchantment.LURE to 1), tool(Material.FISHING_ROD, 0, Enchantment.LUCK_OF_THE_SEA to 2),
            tool(Material.FISHING_ROD, 0, Enchantment.LURE to 3, Enchantment.LUCK_OF_THE_SEA to 3),
        )
        assertEquals(rods, rods.shuffled(Random(1)).sortedBy { it.worth })
        assertEquals(listOf(2.0, 3.0, 4.0, 8.0), rods.map { it.worth })
        assertTrue(Tool.FISHING_ROD.all.isTagged(Material.FISHING_ROD))
        val before = mapOf("netherite" to 9.0, "diamond" to 8.0, "iron" to 6.0, "copper" to 5.0, "stone" to 4.0, "golden" to 2.0, "wooden" to 2.0)
        for ((made, worth) in before) for (kind in listOf("axe", "pickaxe", "hoe", "shovel", "sword")) {
            val type = Material.matchMaterial("${made}_$kind")!!
            assertEquals(worth, tool(type).worth, "$type")
            assertEquals(worth + 10, tool(type, 0, Enchantment.EFFICIENCY to 3, Enchantment.UNBREAKING to 3).worth, "$type")
        }
        assertEquals(2.0, tool(Material.BOW, 0, Enchantment.POWER to 5).worth)
    }

    @Test
    fun `a plain tool is used up, and a precious one keeps its last use`() {
        val most = Material.IRON_AXE.maxDurability.toInt()
        val plain = tool(Material.IRON_AXE, most - 1)
        assertFalse(plain.isPrecious)
        assertTrue(plain.isUsable)
        assertNull(plain.worn())
        val enchanted = tool(Material.IRON_AXE, most - 2, Enchantment.SILK_TOUCH to 1)
        assertTrue(enchanted.isPrecious)
        assertTrue(enchanted.isUsable)
        val last = enchanted.worn()!!
        assertEquals(most - 1, last.damage)
        assertFalse(last.isUsable)
        val named = tool(Material.IRON_AXE, most - 1).apply { editMeta { it.customName(text("Mine")) } }
        assertFalse(named.isUsable)
    }

    @Test
    fun `it wears by one each time, less with Unbreaking, and not at all when it is unbreakable`() {
        assertEquals(1, tool(Material.STONE_PICKAXE).worn()!!.damage)
        var it = tool(Material.DIAMOND_PICKAXE, 0, Enchantment.UNBREAKING to 3)
        val random = Random(7)
        repeat(1000) { _ -> it = it.worn(random)!! }
        assertTrue(it.damage in 200..300, "${it.damage}")
        val forever = tool(Material.IRON_AXE).apply { editMeta { it.isUnbreakable = true } }
        assertEquals(forever, forever.worn())
        assertTrue(forever.isUsable)
    }

    /** How many of 1500 uses [tool] has felt in hands in which it lasts so much longer. */
    private fun feltBy(tool: ItemStack, lasting: Double): Int {
        val random = Random(7)
        return (1..1500).fold(tool) { now, _ -> now.worn(random, lasting)!! }.damage
    }

    @Test
    fun `in skilled hands it feels fewer uses, and Unbreaking counts besides`() {
        val plain = tool(Material.NETHERITE_PICKAXE)
        assertEquals(1500, feltBy(plain, 1.0))
        assertEquals(1250.0, feltBy(plain, 1.2).toDouble(), 60.0)
        assertEquals(1000.0, feltBy(plain, 1.5).toDouble(), 75.0)
        assertEquals(754.0, feltBy(plain, 1.99).toDouble(), 80.0)
        val enchanted = tool(Material.NETHERITE_PICKAXE, 0, Enchantment.UNBREAKING to 1)
        assertEquals(750.0, feltBy(enchanted, 1.0).toDouble(), 80.0)
        assertEquals(500.0, feltBy(enchanted, 1.5).toDouble(), 75.0)
    }

    @Test
    fun `without skill the dice fall as ever`() {
        val (before, now) = Random(3) to Random(3)
        var tool = tool(Material.DIAMOND_PICKAXE, 0, Enchantment.UNBREAKING to 2)
        repeat(300) {
            val feels = before.nextInt(3) == 0
            val next = tool.worn(now, 1.0)!!
            assertEquals(tool.damage + if (feels) 1 else 0, next.damage)
            tool = next
        }
    }
}
