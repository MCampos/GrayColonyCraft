package graycolonycraft.placing

import graycolonycraft.command.STEP
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.block.BlockMock

private const val ASKS = "Will be taken down, and may be yours: 1 oak planks."

/** What the menu says about the ground, and what is confirmed with it. The builder of these tests carries nothing. */
class GroundMenuTest : HallTest() {
    private fun planks(x: Int, y: Int, z: Int) = world.getBlockAt(x, y, z).also {
        it.type = Material.OAK_PLANKS
        (it as BlockMock).setDrops(listOf(ItemStack.of(Material.OAK_PLANKS)))
    }

    private fun needed(): List<Pair<Material, Int>> = (MATERIAL_FROM until player.openInventory.topInventory.size)
        .mapNotNull { player.openInventory.topInventory.getItem(it) }.map { it.type to it.amount }

    @Test
    fun `at a flat place the menu says nothing about the ground`() {
        found()
        take()
        use()
        assertFalse("Will be" in confirmSays(), confirmSays())
        assertEquals(MATERIAL.toList(), needed())
    }

    @Test
    fun `what may be the player's is in the menu, is confirmed with the building, and comes into the chest`() {
        found()
        val planks = planks(100, 71, -17)
        world.getBlockAt(99, 69, -17).type = Material.AIR
        world.getBlockAt(99, 68, -17).type = Material.STONE
        take()
        use()
        assertTrue(ASKS in confirmSays(), confirmSays())
        assertTrue("Will be filled with dirt: 1 blocks." in confirmSays(), confirmSays())
        assertEquals(Material.DIRT to 1, needed().first())
        press(BUTTON_CONFIRM)
        assertTrue(next(player).startsWith("The Builder's Hut is being built"))
        tick(STEP * 5)
        assertTrue(planks.isEmpty)
        assertEquals(1, chest().contents.filterNotNull().filter { it.type == Material.OAK_PLANKS }.sumOf { it.amount })
        drain()
        assertTrue("the builder fills the ground, 0 of 1 blocks, waits: its chest has no dirt, and the ground needs 1" in reply("colony info"))
        chest().addItem(ItemStack.of(Material.DIRT))
        tick(STEP * 5)
        assertEquals(Material.DIRT, world.getBlockAt(99, 69, -17).type)
        drain()
        assertFalse("the ground" in reply("colony info"))
    }

    @Test
    fun `what stands there only since the menu was opened is not taken without asking`() {
        found()
        take()
        use()
        val planks = planks(100, 71, -17)
        press(BUTTON_CONFIRM)
        assertEquals("Something stands here now that may be yours. Look again at what will be taken down.", said())
        assertTrue(menuIsOpen())
        assertEquals(1, carried())
        press(BUTTON_CANCEL)
        use()
        assertTrue(ASKS in confirmSays(), confirmSays())
        press(BUTTON_CONFIRM)
        assertTrue(next(player).startsWith("The Builder's Hut is being built"))
        tick(STEP * 5)
        assertTrue(planks.isEmpty)
    }

    @Test
    fun `while the outline is moved the player reads that something may be his`() {
        found()
        planks(100, 71, -16)
        take()
        use()
        player.closeInventory()
        player.isSneaking = true
        use(spot.getRelative(0, -1, 1))
        val bar = PlainTextComponentSerializer.plainText().serialize(player.nextActionBar()!!)
        assertEquals("It fits, but something that may be yours will be taken down. Use it again to see what", bar)
    }

    @Test
    fun `the first Town Hall takes down what was confirmed with it`() {
        planks(98, 72, -14)
        orderHall()
        assertEquals(1, colonies.all().size)
        assertEquals(Material.LECTERN, spot.type)
        assertEquals(Material.STONE, spot.getRelative(BlockFace.DOWN).type)
    }
}
