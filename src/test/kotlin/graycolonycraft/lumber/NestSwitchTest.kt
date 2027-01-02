package graycolonycraft.lumber

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Stores
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.PassingStorageException
import graycolonycraft.colony.Settings
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.npc.Population
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Material
import org.bukkit.entity.Player
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID

/** The button on the page of a Lumberjack's Hut. */
class NestSwitchTest {
    private lateinit var server: ServerMock
    private lateinit var player: PlayerMock
    private lateinit var service: ColonyService
    private lateinit var running: Running
    private lateinit var hut: Building
    private var fails = false
    private val storage = object : MemoryStorage() {
        override fun setInBuilding(building: UUID, name: String, value: Int?) {
            if (fails) throw PassingStorageException(RuntimeException("planned"))
            super.setInBuilding(building, name, value)
        }
    }

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        val plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        server.scheduler.cancelTasks(plugin)
        val world = WorldMock(Material.GRASS_BLOCK, 69)
        server.addWorld(world)
        player = server.addPlayer()
        val place = BlockPosition(world.key.toString(), 0, 70, 0)
        val colony = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", place, 1, Instant.EPOCH)
        hut = Building(UUID.randomUUID(), colony.id, Blueprints.LUMBERJACKS_HUT.name, 1, place, Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
        storage.stored += colony
        storage.buildings += hut
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        val people = Population(plugin, service, { emptyList() }) { _, _, _ -> null }
        val stores = Stores(service)
        val shared = Shared(plugin, service, Builds(plugin, service, { 6000 }) { _, _, _ -> InstantBuilder }, stores, people, { listOf(running) }) { _, _ -> }
        running = LumberFeature.start(shared)
    }

    @AfterEach
    fun stop() {
        try {
            service.close()
        } finally {
            MockBukkit.unmock()
        }
    }

    private val value get() = service.settingIn(hut, Settings.CUT_BEE_NESTS)
    private val words get() = running.menuOf(hut).single().picture.lore()!!.joinToString(" ") { PlainTextComponentSerializer.plainText().serialize(it) }

    private fun click(who: Player = player) = running.menuOf(hut).single().click!!(who)

    private fun eventually(what: String, done: () -> Boolean) {
        val until = System.nanoTime() + 10_000_000_000
        while (!done() && System.nanoTime() < until) {
            Thread.sleep(1)
            server.scheduler.performOneTick()
        }
        assertTrue(done(), what)
    }

    @Test
    fun `it is off at first, a click switches it on at once, and the next one off`() {
        assertNull(value)
        assertTrue(words.startsWith("OFF. Click to switch it on."), words)
        click()
        assertEquals(1, value)
        assertTrue(words.startsWith("ON. Click to switch it off."), words)
        click()
        assertEquals(0, value)
    }

    @Test
    fun `a stranger switches nothing`() {
        val stranger = server.addPlayer()
        click(stranger)
        assertNull(value)
        assertEquals("This is no longer your colony.", PlainTextComponentSerializer.plainText().serialize(stranger.nextComponentMessage()!!))
    }

    @Test
    fun `what could not be saved is taken back, and the owner reads it`() {
        fails = true
        player.openInventory(server.createInventory(null, 9))
        click()
        eventually("it is taken back") { value == null }
        assertTrue("could not be saved" in PlainTextComponentSerializer.plainText().serialize(player.nextComponentMessage()!!))
    }

    @Test
    fun `only a Lumberjack's Hut has it`() {
        assertTrue(running.menuOf(hut.copy(type = Blueprints.BUILDERS_HUT.name)).isEmpty())
    }
}
