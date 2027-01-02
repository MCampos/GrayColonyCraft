package graycolonycraft.command

import graycolonycraft.GrayColonyCraftPlugin
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.metadata.FixedMetadataValue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock

private const val HELLO_PERMISSION = "graycolonycraft.command.hello"

class ColonyCommandTest {
    private lateinit var server: ServerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var player: PlayerMock

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        player = server.addPlayer()
    }

    @AfterEach
    fun stop() {
        MockBukkit.unmock()
    }

    @Test
    fun `hello answers with the plugin name and version`() {
        assertEquals("Hello from GrayColonyCraft ${plugin.pluginMeta.version}", replyTo("colony hello"))
    }

    @Test
    fun `the subcommand may be typed in capitals`() {
        assertEquals("Hello from GrayColonyCraft ${plugin.pluginMeta.version}", replyTo("colony HELLO"))
    }

    @Test
    fun `hello works from the console`() {
        assertTrue(server.executeConsole("colony", "hello").hasSucceeded())
        val message = server.consoleSender.nextComponentMessage()!!
        assertEquals(
            "Hello from GrayColonyCraft ${plugin.pluginMeta.version}",
            PlainTextComponentSerializer.plainText().serialize(message),
        )
    }

    @Test
    fun `an NPC, which is a player to the server, cannot use any subcommand`() {
        player.setMetadata("NPC", FixedMetadataValue(plugin, true))
        assertEquals("An NPC cannot use /colony.", replyTo("colony create Alpha"))
        assertEquals("An NPC cannot use /colony.", replyTo("colony hello"))
    }

    @Test
    fun `an unknown subcommand is named and the known ones are listed`() {
        assertEquals("Unknown subcommand \"fly\". Usage: /colony <border|build|create|friends|hello|info|rename>", replyTo("colony fly"))
    }

    @Test
    fun `no subcommand shows the usage`() {
        assertEquals("Usage: /colony <border|build|create|friends|hello|info|rename>", replyTo("colony"))
    }

    @Test
    fun `without the permission hello says which one is missing`() {
        player.addAttachment(plugin, HELLO_PERMISSION, false)

        assertEquals("You do not have permission to use /colony hello ($HELLO_PERMISSION).", replyTo("colony hello"))
    }

    @Test
    fun `without any permission no subcommand is offered`() {
        listOf("border", "build", "create", "friends", "hello", "info", "rename").forEach {
            player.addAttachment(plugin, "graycolonycraft.command.$it", false)
        }

        assertEquals("You do not have permission to use any /colony subcommand.", replyTo("colony"))
        assertEquals(emptyList<String>(), server.getCommandTabComplete(player, "colony "))
    }

    @Test
    fun `tab completion offers matching subcommands only`() {
        assertEquals(listOf("hello"), server.getCommandTabComplete(player, "colony he"))
        assertEquals(emptyList<String>(), server.getCommandTabComplete(player, "colony x"))
        assertEquals(emptyList<String>(), server.getCommandTabComplete(player, "colony hello "))
    }

    /** Runs [command] as the player and returns the one message that came back. */
    private fun replyTo(command: String): String {
        assertTrue(player.performCommand(command))
        val message = checkNotNull(player.nextComponentMessage()) { "no answer to /$command" }
        assertNull(player.nextComponentMessage(), "more than one answer to /$command")
        return PlainTextComponentSerializer.plainText().serialize(message)
    }
}
