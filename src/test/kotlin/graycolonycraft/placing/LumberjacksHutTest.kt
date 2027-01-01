package graycolonycraft.placing

import graycolonycraft.building.Blueprints
import graycolonycraft.building.BuildingItem
import graycolonycraft.building.Cell
import graycolonycraft.command.STEP
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.event.Event
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.RecipeChoice
import org.bukkit.inventory.ShapedRecipe
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The Lumberjack's Hut through the whole plugin, from its item to the colonist who works there. Its chest comes to [spot]. */
class LumberjacksHutTest : HallTest() {
    private val lodge = Blueprints.LUMBERJACKS_HUT

    /** Counted by hand, without the chest. */
    private val material = mapOf(
        Material.COBBLESTONE_STAIRS to 1,
        Material.COBBLESTONE to 20,
        Material.SPRUCE_PLANKS to 20,
        Material.OAK_LOG to 46,
        Material.OAK_DOOR to 1,
        Material.GLASS to 8,
        Material.TORCH to 1,
        Material.SPRUCE_STAIRS to 30,
    )

    private fun lodgeLine() = reply("colony info").lines().single { it.startsWith("- Lumberjack's Hut") }.substringAfter("${world.key}: ")

    private fun orderLodge() {
        found()
        finishHut()
        confirm(lodge)
        val answer = answer()
        assertTrue(answer.startsWith("The Lumberjack's Hut is being built behind its chest at 100, 70, -19"), answer)
        val material = "The material comes from the chest of your Builder's Hut, which is built first. To see what is needed, sneak and use that chest with an empty hand."
        assertTrue(material in answer, answer)
    }

    @Test
    fun `its design costs what was counted, has a closed roof and walls, and its chest is outside`() {
        val cost = lodge.steps.filter { it !== lodge.core }.groupingBy { it.item }.eachCount()
        assertEquals(material.mapKeys { it.key.key.key }, cost)
        assertEquals("chest", lodge.core!!.item)
        assertEquals(0 to 0, lodge.core!!.cell.run { y to z })
        fun at(x: Int, y: Int, z: Int) = lodge.parts[Cell(x, y, z)]
        for (x in 0..6) for (z in 1..5) {
            assertTrue((3..5).any { at(x, it, z) != null }, "a hole in the roof over $x, $z")
            if (x in 1..5 && z in 2..4) continue
            for (y in 1..2) assertTrue(at(x, y, z) != null, "a hole in the wall at $x, $y, $z")
        }
        val torch = lodge.parts.entries.single { it.value.block == "wall_torch" }.key
        assertEquals("oak_log", at(torch.x, torch.y, torch.z + 1)!!.block)
    }

    @Test
    fun `a chest with eight logs around it is one`() {
        val recipe = server.recipeIterator().asSequence().filterIsInstance<ShapedRecipe>().single { BuildingItem.blueprintOf(it.result) === lodge }
        val around = recipe.shape.joinToString("")
        assertEquals(9, around.length)
        val middle = recipe.choiceMap[around[4]] as RecipeChoice
        assertTrue(middle.test(ItemStack.of(Material.CHEST)))
        val edge = recipe.choiceMap[around[0]] as RecipeChoice
        assertEquals(List(8) { around[0] }, around.toList().filterIndexed { i, _ -> i != 4 })
        for (log in listOf(Material.OAK_LOG, Material.POPLAR_LOG, Material.MANGROVE_LOG)) assertTrue(edge.test(ItemStack.of(log)))
        assertFalse(edge.test(ItemStack.of(Material.OAK_PLANKS)))
    }

    @Test
    fun `the hut of the builder pays for it, and when it stands the second colonist is the lumberjack everywhere`() {
        orderLodge()
        val names = colonies.colonistsOf(colonies.all().single()).map { it.name }
        fun colonists(second: String) = "Colonists: ${names[0]} (builder), $second, ${names[2]}, ${names[3]}"
        assertTrue(colonists(names[1]) in reply("colony info"))
        material.forEach { (type, count) -> assertTrue(hutChest().addItem(ItemStack.of(type, count)).isEmpty()) }
        tick(STEP * 128)
        assertTrue("Your Lumberjack's Hut is finished." in drain())
        assertTrue(hutChest().isEmpty)
        assertTrue(colonists("${names[1]} (lumberjack)") in reply("colony info"))
        // In the tests Citizens does not run.
        assertEquals("finished, the lumberjack waits: there is no grown tree to cut down within 32 blocks of the hut", lodgeLine())

        val chest = (spot.state as org.bukkit.block.Chest).blockInventory
        for (i in 0 until chest.size) chest.setItem(i, ItemStack.of(Material.DIRT))
        tick(20 * 130)
        assertEquals(listOf("The lumberjack waits: the chest of the hut has no empty slot. Work goes on by itself as soon as possible."), drain())
        assertEquals("finished, the lumberjack waits: the chest of the hut has no empty slot", lodgeLine())
    }

    @Test
    fun `a visitor cannot open its chest or break it`() {
        orderLodge()
        val visitor = newPlayer("Visitor")
        visitor.location = Location(world, 100.5, 70.0, -21.5)
        assertEquals(Event.Result.DENY, use(spot, by = visitor).useInteractedBlock())
        assertTrue(org.bukkit.event.block.BlockBreakEvent(spot, visitor).also(server.pluginManager::callEvent).isCancelled)
        assertFalse(use(spot).useInteractedBlock() == Event.Result.DENY)
    }
}
