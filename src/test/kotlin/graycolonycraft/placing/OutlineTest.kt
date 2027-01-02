package graycolonycraft.placing

import graycolonycraft.building.BuildingItem
import graycolonycraft.building.Look
import graycolonycraft.building.Side
import io.papermc.paper.event.server.ServerResourcesReloadedEvent
import net.kyori.adventure.text.Component.text
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Directional
import org.bukkit.entity.Sheep
import org.bukkit.event.Event
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource

private const val FIVE_MINUTES = 5 * 60 * 20L

/** From the recipe to the outline and its menu, up to the confirm. */
class OutlineTest : PlacingTest() {
    private fun crafted(planks: Material) = server.getCraftingRecipe(
        Array(9) { ItemStack.of(if (it == 4) Material.CHEST else planks) }, world,
    )?.result

    @Test
    fun `a chest with eight planks of any kind around it is a Builder's Hut, and the recipe book shows it`() {
        for (planks in listOf(Material.OAK_PLANKS, Material.WARPED_PLANKS, Material.BAMBOO_PLANKS)) assertTrue(isMarked(crafted(planks)))
        assertNull(crafted(Material.COBBLESTONE))
        val key = NamespacedKey("graycolonycraft", "builders_hut")
        assertTrue(player.hasDiscoveredRecipe(key))
        player.undiscoverRecipe(key)
        restart()
        assertTrue(player.hasDiscoveredRecipe(key))
        assertTrue(isMarked(crafted(Material.OAK_PLANKS)))

        // As /minecraft:reload does it.
        server.clearRecipes()
        player.undiscoverRecipe(key)
        ServerResourcesReloadedEvent(ServerResourcesReloadedEvent.Cause.COMMAND).callEvent()
        assertTrue(player.hasDiscoveredRecipe(key))
        assertTrue(isMarked(crafted(Material.OAK_PLANKS)))
    }

    @Test
    fun `only the mark counts, not the name`() {
        found()
        val named = ItemStack.of(Material.CHEST)
        named.editMeta { it.itemName(text("Builder's Hut")); it.customName(text("Builder's Hut")) }
        player.inventory.setItemInMainHand(named)
        assertFalse(use().useItemInHand() == Event.Result.DENY)
        assertEquals(0, countShown())

        val renamed = BuildingItem.of(hut)
        renamed.editMeta { it.customName(text("Chest")) }
        player.inventory.setItemInMainHand(renamed)
        assertEquals(Event.Result.DENY, use().useItemInHand())
        assertTrue(menuIsOpen())
    }

    @ParameterizedTest
    @EnumSource(Look::class)
    fun `the outline shows the hut behind the chest, with its front to the player, and changes nothing`(look: Look) {
        found()
        take()
        lookFrom(100, 70, -21, look.ordinal * 90f)
        val spot = world.getBlockAt(100 + 2 * look.dx, 70, -21 + 2 * look.dz)
        val before = world()
        val event = use(spot.getRelative(BlockFace.DOWN))
        assertEquals(Event.Result.DENY, event.useItemInHand())
        assertEquals(Event.Result.DENY, event.useInteractedBlock())
        val site = siteAt(position(spot), look)
        val expected = hut.parts.map { (cell, part) ->
            val at = site.at(cell)
            Location(world, at.x.toDouble(), at.y.toDouble(), at.z.toDouble()) to server.createBlockData(site.blockString(part))
        }.toMap()
        assertEquals(76, expected.size)
        assertEquals(expected, shown().associate { it.location to it.block })
        val chest = shown().single { it.block.material == Material.CHEST }
        assertEquals(spot.location, chest.location)
        assertEquals(look.turnedTo(Side.TOWARDS).name, (chest.block as Directional).facing.name)
        assertEquals(before, world())
        assertEquals("This uses up one Builder's Hut. Below is what you have to put into its chest afterwards.", confirmSays())
        assertEquals(1, carried())
    }

    @Test
    fun `a plant at the spot is replaced, at the side of a block the chest comes beside it`() {
        found()
        take()
        spot.type = Material.SHORT_GRASS
        use(spot)
        assertEquals(spot.location, shown().single { it.block.material == Material.CHEST }.location)
        press(BUTTON_CANCEL)
        world.getBlockAt(101, 70, -19).type = Material.STONE
        use(world.getBlockAt(101, 70, -19), BlockFace.WEST)
        assertEquals(spot.location, shown().single { it.block.material == Material.CHEST }.location)
    }

    @Test
    fun `turning goes round the chest, left and right`() {
        found()
        take()
        use()
        fun facing() = (shown().single { it.block.material == Material.CHEST }.block as Directional).facing
        val seen = listOf(BUTTON_LEFT, BUTTON_LEFT, BUTTON_RIGHT, BUTTON_RIGHT, BUTTON_RIGHT).map {
            press(it)
            assertEquals(76, countShown())
            assertEquals(spot.location, shown().single { it.block.material == Material.CHEST }.location)
            facing()
        }
        assertEquals(listOf(BlockFace.WEST, BlockFace.SOUTH, BlockFace.WEST, BlockFace.NORTH, BlockFace.EAST), seen)

        // Two clicks in one tick are one: a client may send hundreds.
        repeat(2) { player.simulateInventoryClick(player.openInventory, ClickType.LEFT, BUTTON_LEFT) }
        tick(1)
        assertEquals(BlockFace.NORTH, facing())
        assertTrue(menuIsOpen())
    }

    @Test
    fun `two players see only their own outline, and one ending leaves the other`() {
        found()
        take()
        use()
        val other = newPlayer("Other").also { it.isOp = true }
        other.location = Location(world, 100.5, 70.0, -20.5, 180f, 0f)
        other.inventory.setItemInMainHand(BuildingItem.of(hut))
        use(world.getBlockAt(100, 69, -23), by = other)
        assertEquals(76, shown().size)
        assertEquals(76, shown(other).size)
        assertEquals(emptySet<Any>(), shown().toSet().intersect(shown(other).toSet()))
        press(BUTTON_CANCEL)
        assertEquals(0, shown().size)
        assertEquals(76, shown(other).size)
        assertTrue(menuIsOpen(other))
    }

    @Test
    fun `closing the menu keeps the outline, and using the item again on anything opens it`() {
        found()
        take()
        use()
        val first = shown().toSet()
        val sheep = world.spawn(Location(world, 105.5, 70.0, -25.5), Sheep::class.java)
        val ways = listOf<() -> Unit>(
            { use(null) }, { use(world.getBlockAt(90, 69, -30)) }, { assertTrue(useOn(sheep).isCancelled) },
            { player.isSneaking = true; use(null) },
        )
        for (way in ways) {
            player.closeInventory()
            tick(1)
            assertEquals(first, shown().toSet())
            assertFalse(menuIsOpen())
            way()
            assertTrue(menuIsOpen())
            assertEquals(first, shown().toSet())
        }
    }

    @Test
    fun `sneaking on another block moves the outline there, without the menu, and turns its front to the player`() {
        found()
        take()
        use()
        press(BUTTON_LEFT)
        player.closeInventory()
        player.isSneaking = true
        lookFrom(95, 70, -30, 180f)
        use(world.getBlockAt(95, 69, -31))
        assertFalse(menuIsOpen())
        assertEquals(76, countShown())
        val chest = shown().single { it.block.material == Material.CHEST }
        assertEquals(Location(world, 95.0, 70.0, -31.0), chest.location)
        assertEquals(BlockFace.SOUTH, (chest.block as Directional).facing)
    }

    @Test
    fun `the first use on air or on a being shows nothing, and the being does not get the item`() {
        found()
        take()
        assertEquals(Event.Result.DENY, use(null).useItemInHand())
        assertTrue(useOn(world.spawn(Location(world, 105.5, 70.0, -25.5), Sheep::class.java)).isCancelled)
        assertEquals(0, countShown())
        assertFalse(menuIsOpen())
        assertEquals(1, carried())
    }

    @Test
    fun `the other hand works too`() {
        found()
        player.inventory.setItemInOffHand(BuildingItem.of(hut))
        use(hand = EquipmentSlot.OFF_HAND)
        press(BUTTON_CONFIRM)
        assertTrue(next(player).startsWith("The Builder's Hut is being built"))
        assertEquals(0, carried())
    }

    @Test
    fun `where another plugin forbids it, for spectators and without the permission there is no outline`() {
        found()
        take()
        use { it.setUseItemInHand(Event.Result.DENY) }
        for (mode in listOf(GameMode.ADVENTURE, GameMode.SPECTATOR)) {
            player.gameMode = mode
            assertEquals(Event.Result.DENY, use().useItemInHand())
        }
        player.gameMode = GameMode.SURVIVAL
        assertNull(said())
        player.addAttachment(plugin, "graycolonycraft.command.build", false)
        assertEquals(Event.Result.DENY, use().useItemInHand())
        assertEquals("You do not have permission to build (graycolonycraft.command.build).", said())
        assertEquals(0, countShown())
    }

    @Test
    fun `without a usable database the item stays and is never placed`() {
        take()
        restart { file.toFile().writeText("this is not a database ".repeat(100)) }
        assertEquals(Event.Result.DENY, use().useItemInHand())
        assertEquals("Colonies are switched off: the colony database cannot be used. Please tell an administrator.", said())
        assertEquals(0, countShown())
        assertEquals(1, carried())
    }

    @Test
    fun `no kind of click or drag moves anything, and only a plain click on a button does something`() {
        found()
        take(3)
        player.inventory.setItem(9, ItemStack.of(Material.LIME_CONCRETE, 5))
        use()
        val view = player.openInventory
        fun contents() = view.topInventory.contents.toList() to player.inventory.contents.toList()
        val before = contents()
        val outline = shown().toSet()
        val plain = setOf(ClickType.LEFT, ClickType.RIGHT)
        // The other two styles. The first is picked already, so a click there changes nothing.
        val buttons = setOf(BUTTON_LEFT, BUTTON_RIGHT, Outline.SWITCH, BUTTON_CONFIRM, BUTTON_CANCEL, BUTTON_STYLES + 1, BUTTON_STYLES + 2)
        for (click in ClickType.entries - setOf(ClickType.CREATIVE)) {
            for (slot in 0 until view.topInventory.size + 36) {
                if (click in plain && slot in buttons) continue
                assertTrue(player.simulateInventoryClick(view, click, slot).isCancelled, "$click on $slot")
                tick(1)
            }
        }
        val drag = InventoryDragEvent(view, null, ItemStack.of(Material.DIRT), false, mapOf(3 to ItemStack.of(Material.DIRT)))
        server.pluginManager.callEvent(drag)
        assertTrue(drag.isCancelled)
        assertEquals(before, contents())
        assertEquals(outline, shown().toSet())
        assertTrue(menuIsOpen())
        assertNull(said())
    }

    @Test
    fun `a menu of somebody else is left alone`() {
        val chest = server.createInventory(null, 9)
        val view = player.openInventory(chest)!!
        assertFalse(player.simulateInventoryClick(view, ClickType.LEFT, 1).isCancelled)
        val drag = InventoryDragEvent(view, null, ItemStack.of(Material.DIRT), false, mapOf(3 to ItemStack.of(Material.DIRT)))
        server.pluginManager.callEvent(drag)
        assertFalse(drag.isCancelled)
    }

    @ParameterizedTest
    @ValueSource(strings = ["cancel", "time", "leave", "death", "world", "stop"])
    fun `every end takes the outline and the menu away and keeps the item`(end: String) {
        found()
        take()
        use()
        when (end) {
            "cancel" -> press(BUTTON_CANCEL)
            "time" -> {
                tick(FIVE_MINUTES - 1)
                assertEquals(76, countShown())
                tick(1)
            }
            "leave" -> player.disconnect()
            "death" -> player.health = 0.0
            "world" -> PlayerChangedWorldEvent(player, world).callEvent()
            "stop" -> server.pluginManager.disablePlugin(plugin)
        }
        assertEquals(0, countShown())
        assertFalse(menuIsOpen())
        if (end != "death") assertEquals(1, carried())
        assertEquals(Material.AIR, spot.type)
    }

    @Test
    fun `a use, a turn and a move begin the 5 minutes again`() {
        found()
        take()
        use()
        val ways = listOf<() -> Unit>(
            { press(BUTTON_LEFT) }, { use(null) }, { player.isSneaking = true; use(world.getBlockAt(100, 69, -18)) },
        )
        for (way in ways) {
            tick(FIVE_MINUTES - 10)
            assertEquals(76, countShown())
            way()
        }
        tick(FIVE_MINUTES - 10)
        assertEquals(76, countShown())
        tick(10)
        assertEquals(0, countShown())
    }

    @Test
    fun `what is gone from the outline comes back at the next use, and nothing is left at the end`() {
        found()
        take()
        use()
        shown().take(5).forEach { it.remove() }
        use(null)
        assertEquals(76, countShown())
        press(BUTTON_CANCEL)
        assertEquals(0, countShown())
    }

    @Test
    fun `where the place is not loaded nothing is drawn, no chunk is loaded, and the menu says so`() {
        found()
        take()
        for (z in -4..1) world.unloadChunk(5, z)
        lookFrom(100, 70, -21, 0f)
        use(world.getBlockAt(97, 69, -19))
        assertEquals(0, countShown())
        assertEquals("This place is not loaded yet. Please try again.", confirmSays())
        assertFalse(world.isChunkLoaded(5, -2))
    }

    @Test
    fun `a second plugin start leaves one recipe and works`() {
        restart()
        found()
        take()
        use()
        assertEquals(76, countShown())
        assertEquals(1, server.recipeIterator().asSequence().count { isMarked(it.result) })
    }
}
