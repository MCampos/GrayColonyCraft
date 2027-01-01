package graycolonycraft.placing

import graycolonycraft.building.BuildingItem
import graycolonycraft.building.Look
import graycolonycraft.command.STEP
import graycolonycraft.command.SWITCHED_OFF
import graycolonycraft.storage.SqliteColonyStorage
import graycolonycraft.storage.damageOwnerIndex
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.WorldCreator
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Directional
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.entity.PlayerMock

/** From the confirm of a player without a colony to the lectern that stands. */
class FoundingTest : HallTest() {
    private fun colonyNames() = SqliteColonyStorage(file).use { it.loadAll() }.map { it.name }

    private fun assertNotPlaced(by: PlayerMock = player) {
        assertEquals(1, carries(hall, by))
        assertEquals(Material.AIR, spot.type)
        assertTrue((by as SeeingPlayer).saved.isEmpty())
    }

    @Test
    fun `a lectern with eight planks around it is a Town Hall`() {
        val planks = ItemStack.of(Material.CHERRY_PLANKS)
        val grid = Array(9) { if (it == 4) ItemStack.of(Material.LECTERN) else planks }
        assertEquals(hall, BuildingItem.blueprintOf(server.getCraftingRecipe(grid, world)!!.result))
    }

    @Test
    fun `the confirm founds the colony around the lectern, with its four, and the Town Hall waits for a hut`() {
        player.inventory.setItemInMainHand(BuildingItem.of(hall))
        use()
        assertEquals(224, countShown())
        assertEquals(
            "This founds your colony \"Colony of Player0\", with its center here. This uses up one Town Hall. Below is what " +
                "it costs, paid from the chest of your Builder's Hut.",
            confirmSays(),
        )
        assertEquals(
            HALL_MATERIAL,
            player.openInventory.topInventory.contents.drop(MATERIAL_FROM).filterNotNull().associate { it.type to plain(it).single().substringAfter("Needed: ").toInt() },
        )
        press(BUTTON_CONFIRM)
        assertEquals(0, countShown())
        assertFalse(menuIsOpen())
        // Not before the colony is stored.
        assertNotPlaced()

        val (founded, colonists, rename) = next(player).split("\n")
        assertEquals("Your colony \"Colony of Player0\" is founded. Center: 100, 70, -19 in ${world.key}.", founded)
        // Whoever suits it best builds.
        assertTrue(Regex("Colonists: [A-Z][a-z]+(, [A-Z][a-z]+){3}").matches(colonists.replaceFirst(" (builder)", "")) && " (builder)" in colonists, colonists)
        assertEquals("To give it another name: /colony rename <name>", rename)
        val message = next(player)
        assertEquals(
            "The Town Hall is being built behind its lectern at 100, 70, -19 in ${world.key}: 223 steps, about 7 min 26 s. Work stops while you " +
                "are offline or far away. Nobody is seen building it, because the plugin Citizens is not running here. The material comes " +
                "from the chest of your Builder's Hut, which is built first. Use the lectern to see the progress. /colony build cancel " +
                "stops it; then break the lectern to get the block back.",
            message,
        )
        assertEquals(Material.LECTERN, spot.type)
        assertEquals(BlockFace.NORTH, (spot.blockData as Directional).facing)
        assertEquals(hall, BuildingItem.blueprintOf(spot))
        assertEquals(0, carries(hall))
        assertEquals(listOf(0), seeing.saved)
        tick(STEP)
        assertEquals(waits(NO_HUT), said())
        tick(STEP * 100)
        assertNull(said())
        assertEquals(1, hallBlocks())
        val info = reply("colony info")
        assertFalse("Town Hall: none" in info)
        assertTrue(info.endsWith("- Town Hall, level 1, at 98, 70, -16 in ${world.key}: under construction, 1 of 223 steps, waits: $NO_HUT"), info)
        restart {
            assertEquals(listOf("Colony of Player0"), colonyNames())
            assertEquals(listOf("town_hall"), stored().map { it.type })
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["may not found", "may not build", "mode", "too close", "room", "item", "you", "world"])
    fun `whatever is against it at the confirm, no colony is founded, and the menu says why`(why: String) {
        if (why == "too close") {
            val other = newPlayer("Other")
            other.location = Location(world, 200.0, 70.0, 0.0)
            found(other, "Beta")
        }
        if (why == "may not found") player.addAttachment(plugin, "graycolonycraft.command.create", false)
        player.inventory.setItemInMainHand(BuildingItem.of(hall))
        use()
        when (why) {
            "may not build" -> player.addAttachment(plugin, "graycolonycraft.command.build", false)
            "mode" -> player.gameMode = GameMode.ADVENTURE
            "room" -> world.getBlockAt(98, 74, -16).type = Material.BEDROCK
            "item" -> player.inventory.setItemInMainHand(ItemStack.of(Material.LECTERN))
            "you" -> player.location = Location(world, 100.5, 70.0, -18.5)
            // Past the event that ends the outline.
            "world" -> player.location = Location(server.createWorld(WorldCreator(NamespacedKey("test", "refuge")))!!, 100.5, 70.0, -20.5)
        }
        press(BUTTON_CONFIRM)
        val reason = when (why) {
            "may not found" -> "You do not have permission to found a colony (graycolonycraft.command.create)."
            "may not build" -> "You do not have permission to build (graycolonycraft.command.build)."
            "mode" -> "You cannot build in this game mode."
            "too close" -> "This place is too close to the colony \"Beta\": there would be no blocks between its land and yours, and there must be 200. " +
                "Go at least 277 blocks west."
            "room" -> "There is no room for the Town Hall: bedrock at 98, 74, -16 is in the way. It is not taken down, because it cannot be taken down."
            "item" -> "You have no Town Hall with you."
            "you" -> "You are in the way at 100, 70, -19."
            else -> "This place is in another world."
        }
        assertEquals(reason, said())
        assertEquals(reason, confirmSays())
        tick(STEP)
        assertNull(said())
        assertEquals(Material.AIR, spot.type)
        assertEquals(if (why == "item") 0 else 1, carries(hall))
        restart { assertEquals(if (why == "too close") listOf("Beta") else emptyList<String>(), colonyNames()) }
    }

    @Test
    fun `another building needs a colony first`() {
        confirm(hut)
        assertTrue(said()!!.startsWith("You have no colony yet."))
        restart { assertEquals(emptyList<String>(), colonyNames()) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["dead", "mode", "permission", "item", "place taken", "in the way", "other world", "not loaded", "event"])
    fun `what has changed before the colony is stored only stops the Town Hall, and it can be placed later`(what: String) {
        if (what == "event") onPlace { it.isCancelled = true }
        confirm()
        assertNull(said())
        val home = player.location
        when (what) {
            "dead" -> {
                player.health = 0.0
                // As with the game rule that lets the dead keep everything, which MockBukkit does not know.
                player.inventory.setItemInMainHand(BuildingItem.of(hall))
            }
            "mode" -> player.gameMode = GameMode.SPECTATOR
            "permission" -> player.addAttachment(plugin, "graycolonycraft.command.build", false)
            "item" -> player.inventory.clear()
            "place taken" -> world.getBlockAt(98, 72, -14).type = Material.BEDROCK
            "in the way" -> player.location = Location(world, 100.5, 70.0, -18.5)
            "other world" -> player.location = Location(server.createWorld(WorldCreator(NamespacedKey("test", "refuge")))!!, 0.5, 70.0, 0.5)
            "not loaded" -> world.unloadChunk(5, -1)
        }
        assertTrue(next(player).startsWith("Your colony \"Colony of Player0\" is founded."))
        val reason = when (what) {
            "dead" -> "You are dead."
            "mode" -> "You cannot build in this game mode."
            "permission" -> "You do not have permission to build (graycolonycraft.command.build)."
            "item" -> "You have no Town Hall with you."
            "place taken" -> "There is no room for the Town Hall: bedrock at 98, 72, -14 is in the way. It is not taken down, because it cannot be taken down."
            "in the way" -> "You are in the way at 100, 70, -19."
            "other world" -> "This place is in another world."
            "not loaded" -> "This place is not loaded yet. Please try again."
            else -> "The Town Hall cannot be put down: another plugin or a protected area does not allow the block at 100, 70, -19."
        }
        assertEquals("The Town Hall was not placed: $reason $NOTHING_TAKEN You can place it anywhere in your claim.", said())
        if (what == "not loaded") assertFalse(world.isChunkLoaded(5, -1))
        world.loadChunk(5, -1)
        assertEquals(Material.AIR, spot.type)
        assertEquals(if (what == "item") 0 else 1, carries(hall))
        assertTrue(seeing.saved.isEmpty())
        tick(STEP * 2)
        assertNull(said())
        assertEquals(emptyList<Any>(), colonies.buildingsOf(colonies.ownedBy(player.uniqueId)!!))
        if (what !in listOf("place taken", "in the way", "other world", "not loaded")) return

        // Later, a bit further on. The centre stays.
        player.location = home.add(0.0, 0.0, -10.0)
        confirm(at = spot.getRelative(0, 0, -10))
        assertTrue(next(player).startsWith("The Town Hall is being built"))
        val info = reply("colony info")
        assertTrue("\nCenter: 100, 70, -19 in " in info && "- Town Hall, level 1, at 98, 70, -26" in info, info)
    }

    @Test
    fun `who has left has a colony without a Town Hall, keeps the item, and reads it in the info`() {
        confirm()
        player.disconnect()
        val deadline = System.nanoTime() + 20_000_000_000
        while (colonies.ownedBy(player.uniqueId) == null) {
            check(System.nanoTime() < deadline) { "no colony" }
            tick(1)
        }
        tick(STEP)
        assertNotPlaced()
        player.reconnect()
        drain()
        assertTrue("\nTown Hall: none yet. Craft one from a lectern with eight planks around it, and use it in your claim.\n" in reply("colony info"))
        confirm()
        assertTrue(next(player).startsWith("The Town Hall is being built"))
    }

    @Test
    fun `a colony that cannot be stored now takes nothing, and the next try works`() {
        whileLocked {
            confirm()
            assertEquals("Your colony could not be saved, so nothing is built. Please try again later. $NOTHING_TAKEN", next(player))
        }
        assertNotPlaced()
        orderHall()
        restart { assertEquals(1, colonyNames().size) }
    }

    @Test
    fun `when nobody knows whether the colony is stored the item stays with the player`() {
        val other = newPlayer("Other")
        other.location = Location(world, 5000.0, 70.0, 0.0)
        found(other, "Beta")
        damageOwnerIndex(file, other.uniqueId)
        confirm()
        assertEquals("$SWITCHED_OFF $NOTHING_TAKEN", next(player))
        assertNotPlaced()
        confirm()
        assertEquals("Nothing is built: the colony database cannot be used. Please tell an administrator.", said())
        assertNotPlaced()
    }

    @Test
    fun `a second confirm while the first is on its way does nothing`() {
        player.inventory.setItemInMainHand(BuildingItem.of(hall).apply { amount = 2 })
        // The lock keeps the first one on its way, however fast the disk is.
        whileLocked {
            repeat(2) {
                use()
                press(BUTTON_CONFIRM)
            }
        }
        val said = generateSequence { next(player) }.take(3).toList()
        assertEquals(1, said.count { it == "Your colony is being founded. Please wait a moment." })
        assertEquals(1, said.count { "is founded" in it })
        assertEquals(1, said.count { it.startsWith("The Town Hall is being built") })
        assertEquals(1, carries(hall))
        // Waiting for the storage may have taken so many ticks that the outline has gone.
        use()
        press(BUTTON_CONFIRM)
        assertEquals("Your colony already has a Town Hall, at 98, 70, -16. There can be only one.", said())
        assertEquals(1, carries(hall))
        restart {
            assertEquals(1, colonyNames().size)
            assertEquals(1, stored().size)
        }
    }

    @Test
    fun `of two players who found near each other at once one is refused and keeps the item`() {
        val other = newPlayer("Other")
        other.location = Location(world, 124.5, 70.0, -20.5, 0f, 0f)
        whileLocked {
            confirm()
            confirm(at = hutSpot, by = other)
        }
        val reason = "This place is too close to the colony \"Colony of Player0\": there would be no blocks between its land and yours, and there must " +
            "be 200. Go at least 356 blocks east."
        assertEquals("$reason $NOTHING_TAKEN", next(other))
        assertEquals(1, carries(hall, other))
        assertEquals(Material.AIR, hutSpot.type)
        assertTrue(next(player).startsWith("Your colony"))
        assertEquals(Material.LECTERN, spot.type)
        restart { assertEquals(listOf("Colony of Player0"), colonyNames()) }
    }

    @Test
    fun `a name that somebody else has gets a number`() {
        val other = newPlayer("Other")
        other.location = Location(world, 5000.0, 70.0, 0.0)
        found(other, "colony of PLAYER0")
        confirm()
        assertTrue(next(player).startsWith("Your colony \"Colony of Player0 2\" is founded."))
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `the plugin stops while the colony is being stored, and nothing is lost`(stored: Boolean) {
        val stop = {
            confirm()
            server.pluginManager.disablePlugin(plugin)
        }
        if (stored) stop() else whileLocked(stop)
        assertEquals(if (stored) listOf("Colony of Player0") else emptyList(), colonyNames())
        assertEquals(emptyList<Any>(), stored())
        assertNotPlaced()
        server.pluginManager.enablePlugin(plugin)
        confirm()
        if (!stored) assertTrue(next(player).startsWith("Your colony"))
        assertTrue(next(player).startsWith("The Town Hall is being built"))
        assertEquals(0, carries(hall))
    }

    @ParameterizedTest
    @EnumSource(Look::class)
    fun `an older colony places its Town Hall as shown, and keeps its centre`(look: Look) {
        found()
        lookFrom(100, 70, -21, look.ordinal * 90f)
        val at = world.getBlockAt(100 + 2 * look.dx, 70, -21 + 2 * look.dz)
        player.inventory.setItemInMainHand(BuildingItem.of(hall))
        use(at.getRelative(BlockFace.DOWN))
        assertEquals("This uses up one Town Hall. Below is what it costs, paid from the chest of your Builder's Hut.", confirmSays())
        val lectern = shown().single { it.block.material == Material.LECTERN }
        press(BUTTON_CONFIRM)
        assertTrue(next(player).startsWith("The Town Hall is being built"))
        assertEquals(lectern.location, at.location)
        assertEquals(lectern.block, at.blockData)
        assertTrue("Colony \"Alpha\"\nLevel: 1\nCenter: 100, 70, -21 in" in reply("colony info"))
    }
}
