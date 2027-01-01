package graycolonycraft.command

import graycolonycraft.storage.SqliteColonyStorage
import graycolonycraft.storage.damageOwnerIndex
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.entity.PlayerMock
import kotlin.io.path.readBytes
import kotlin.io.path.writeText

private const val HOW = "A colony begins with a Town Hall. Craft one from a lectern with eight planks around it, and use it on the ground."

/** `/colony create`, `info` and `rename` through the whole plugin, on a real database file in the plugin's data folder. */
class CreateAndInfoCommandTest : HutTest() {
    private fun reply(command: String, sender: PlayerMock): String {
        assertTrue(sender.performCommand(command))
        return next(sender)
    }

    private fun names() = SqliteColonyStorage(file).use { it.loadAll() }.map { it.name }

    @Test
    fun `create founds nothing and tells how, info shows the colony, also after a restart`() {
        assertEquals("You have no colony yet. $HOW", reply("colony info"))
        assertEquals(HOW, reply("colony create New Town"))
        assertEquals("You have no colony yet. $HOW", reply("colony info"))
        found(player, "New Town")
        val info = reply("colony info")
        val colonists = info.split("\n")[4]
        assertTrue(Regex("Colonists: [A-Z][a-z]+ \\(builder\\)(, [A-Z][a-z]+){3}").matches(colonists), colonists)
        val start = "Colony \"New Town\"\nLevel: 1\nCenter: 100, 70, -21 in ${world.key}\nClaim: 176 x 176 blocks. With the " +
            "Town Hall at level 2: 208 x 208 blocks\n$colonists\n" +
            "Town Hall: none yet. Craft one from a lectern with eight planks around it, and use it in your claim.\n"
        // Between them are the lines of the features.
        assertTrue(info.startsWith(start) && info.endsWith("\nBuildings: none"), info)

        restart { assertEquals(listOf("New Town"), names()) }
        assertEquals(info, reply("colony info"))
    }

    @Test
    fun `rename gives the colony another name, also after a restart`() {
        found()
        orderHut()
        // It waits until this is gone, however many ticks the storage takes.
        world.getBlockAt(100, 70, -19).type = Material.DIRT
        fun answer(command: String) = reply(command, player).let { if (it.startsWith("The hut waits")) next(player) else it }
        assertEquals("Your colony is now called \"New Town\".", answer("colony rename  New   Town"))
        assertTrue(answer("colony info").startsWith("Colony \"New Town\"\n"))
        // The log of a building that was ordered before has the new name too.
        world.getBlockAt(100, 70, -19).type = Material.AIR
        tick(STEP * (STEPS + 1))
        assertEquals("Your hut is finished.", drain().last())
        assertTrue(log.any { "The hut of the colony \"New Town\"" in it.message && "is finished" in it.message })
        // Its own name in other capitals is free.
        assertEquals("Your colony is now called \"NEW TOWN\".", reply("colony rename NEW TOWN"))
        restart { assertEquals(listOf("NEW TOWN"), names()) }
        assertTrue(reply("colony info").startsWith("Colony \"NEW TOWN\"\n"))
    }

    @Test
    fun `a missing, bad or taken name is refused with the reason, and the old one stays`() {
        assertEquals("You have no colony yet. $HOW", reply("colony rename Beta"))
        found()
        val other = newPlayer("Other")
        other.location = player.location.add(5000.0, 0.0, 0.0)
        found(other, "Beta")
        assertEquals("Usage: /colony rename <name>", reply("colony rename"))
        assertEquals("A colony name has 3 to 32 characters: letters A to Z, digits, spaces, - and _.", reply("colony rename a!"))
        assertEquals("The name \"Beta\" is already taken.", reply("colony rename BETA"))
        assertTrue(reply("colony info").startsWith("Colony \"Alpha\"\n"))
        restart { assertEquals(listOf("Alpha", "Beta"), names().sorted()) }
    }

    @Test
    fun `a name that cannot be stored is not used`() {
        found()
        whileLocked { assertEquals("The name could not be saved. Please try again later.", reply("colony rename Beta")) }
        assertTrue(reply("colony info").startsWith("Colony \"Alpha\"\n"))
        damageOwnerIndex(file, player.uniqueId)
        repeat(2) { assertEquals(SWITCHED_OFF, reply("colony rename Beta")) }
        assertTrue(reply("colony info").startsWith("Colony \"Alpha\"\n"))
    }

    @Test
    fun `the console is told that a player is needed`() {
        for (command in listOf("info", "rename Beta")) {
            server.executeConsole("colony", *command.split(" ").toTypedArray())
            assertEquals("Only a player can have a colony.", next(server.consoleSender))
        }
    }

    @Test
    fun `create, info and rename need their permissions`() {
        for (name in listOf("create", "info", "rename")) {
            val node = "graycolonycraft.command.$name"
            assertTrue(player.hasPermission(node))
            player.addAttachment(plugin, node, false)
            assertEquals("You do not have permission to use /colony $name ($node).", reply("colony $name Alpha"))
        }
    }

    @Test
    fun `with an unusable database the plugin runs, colony commands say so and the file stays`() {
        restart { file.writeText("this is not a database ".repeat(100)) }
        val before = file.readBytes()

        assertTrue(plugin.isEnabled)
        for (command in listOf("create Alpha", "info", "rename Alpha")) assertEquals(SWITCHED_OFF, reply("colony $command", player))
        assertEquals("Hello from GrayColonyCraft ${plugin.pluginMeta.version}", reply("colony hello"))
        server.pluginManager.disablePlugin(plugin)
        assertArrayEquals(before, file.readBytes())
    }
}
