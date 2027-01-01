package graycolonycraft.skill

import graycolonycraft.building.Tool
import graycolonycraft.building.worth
import org.bukkit.Material
import org.bukkit.enchantments.Enchantment
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit

internal class EquipmentTest {
    @BeforeEach
    fun start() {
        MockBukkit.mock()
    }

    @AfterEach
    fun stop() = MockBukkit.unmock()

    @Test
    fun `each material has its level, armour too, and rods, bows and shears are for everybody`() {
        val levels = listOf("wooden_axe" to 1, "golden_hoe" to 1, "stone_sword" to 1, "iron_axe" to 8, "diamond_pickaxe" to 20, "netherite_shovel" to 35) +
            listOf("leather_boots" to 1, "chainmail_helmet" to 1, "iron_helmet" to 8, "diamond_leggings" to 20, "netherite_chestplate" to 35) +
            listOf("bow" to 1, "fishing_rod" to 1, "shears" to 1)
        for ((name, level) in levels) assertEquals(level, levelFor(Material.matchMaterial(name)!!), name)
        for (tool in Tool.entries - ARMOUR.toSet()) for (type in tool.all.values) assertEquals(tool.hasLimit, type.key.key.substringBefore('_') in setOf("wooden", "stone", "copper", "golden", "iron", "diamond", "netherite"), "$type")
    }

    @Test
    fun `armour has levels too, and is worth the more the better it protects`() {
        assertTrue(ARMOUR.all { it.hasLimit && it.isArmour })
        assertFalse(Tool.SWORD.isArmour)
        fun helmet(of: String, protection: Int = 0) = ItemStack.of(Material.matchMaterial("${of}_helmet")!!).apply { if (protection > 0) addUnsafeEnchantment(Enchantment.PROTECTION, protection) }
        val order = listOf("leather", "golden", "copper", "chainmail", "iron").map { helmet(it) } + helmet("iron", 2) + helmet("diamond") + helmet("iron", 4) + helmet("netherite")
        assertEquals(order, order.reversed().sortedBy { it.worth })
        assertTrue(order.all { it.worth > 0 })
        assertEquals(listOf(4, 5, 6, 7), listOf(1, 8, 20, 35).map { level -> listOf("leather", "golden", "copper", "chainmail", "iron", "diamond", "netherite").count { Tool.HELMET.fits(helmet(it), level) } })
        assertEquals("Any boots of leather, gold, copper or chain will do" to "Any helmet up to iron will do", anyOf(Tool.BOOTS, 1) to anyOf(Tool.HELMET, 8))
        assertEquals("There are diamond boots, but Edith needs Strength 20 for them and has 14", ToolLimit(14, "Edith", Skill.STRENGTH).whyNot(Material.DIAMOND_BOOTS))
    }

    @Test
    fun `a level allows what is made for it and for all below`() {
        val pickaxes = listOf("wooden", "stone", "golden", "iron", "diamond", "netherite").map { Material.matchMaterial("${it}_pickaxe")!! }
        val allowed = listOf(1, 7, 8, 19, 20, 34, 35, 99).map { level -> pickaxes.count { Tool.PICKAXE.fits(ItemStack.of(it), level) } }
        assertEquals(listOf(3, 3, 4, 4, 5, 5, 6, 6), allowed)
        assertEquals(listOf(1, 1, 8, 8, 20, 20, 35, 35), listOf(1, 7, 8, 19, 20, 34, 35, 99).map(::tierOf))
        assertFalse(Tool.PICKAXE.fits(ItemStack.of(Material.STONE_AXE), 99))
        assertTrue(Tool.BOW.fits(ItemStack.of(Material.BOW), 1))
    }

    @Test
    fun `the words say what will do, what to bring and why one does not`() {
        val levels = listOf(1, 8, 20, 35)
        assertEquals(
            listOf(
                "Any axe of wood, gold, stone or copper will do", "Any axe up to iron will do", "Any axe up to diamond will do", "Any axe will do",
            ),
            levels.map { anyOf(Tool.AXE, it) },
        )
        assertEquals(listOf("a stone axe", "an iron axe", "an axe", "an axe"), levels.map { oneOf(Tool.AXE, it) })
        assertEquals("Any fishing rod will do" to "a fishing rod", anyOf(Tool.FISHING_ROD, 1) to oneOf(Tool.FISHING_ROD, 1))
        assertEquals("shears", oneOf(Tool.SHEARS, 1))
        val limit = ToolLimit(14, "Edith", Skill.STRENGTH)
        assertEquals("There is a diamond pickaxe, but Edith needs Strength 20 for it and has 14", limit.whyNot(Material.DIAMOND_PICKAXE))
        assertEquals("There is an iron sword, but Edith needs Strength 8 for it and has 7", ToolLimit(7, "Edith", Skill.STRENGTH).whyNot(Material.IRON_SWORD))
    }

    @Test
    fun `the next material is the lowest that is not allowed yet`() {
        assertEquals(listOf("iron" to 8, "diamond" to 20, "netherite" to 35, null), listOf(1, 8, 20, 35).map(::nextMaterialAfter))
    }
}
