package graycolonycraft.lumber

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.building.Person
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.skill.Act
import graycolonycraft.skill.Learnt
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID

/** What a lumberjack learns by. His hut has its chest at -1, 70, 0; his body is at once where it is sent. */
internal class FellingTeachesTest {
    private class FakeBody(override var location: Location?) : Body {
        override val walking = false
        override fun walkTo(place: Location, slowly: Boolean) = putAt(place)
        override fun putAt(place: Location) {
            location = place.clone()
        }
        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit
        override fun remove() {
            location = null
        }
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var service: ColonyService
    private lateinit var learnt: Learnt
    private lateinit var logs: List<Block>
    private var refuses: (Block) -> Boolean = { false }
    private var felled = 0

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        val plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        server.scheduler.cancelTasks(plugin)
        world = object : WorldMock(Material.GRASS_BLOCK, GROUND) {
            override fun save() = Unit
        }
        server.addWorld(world)
        for (x in -5..5) for (z in -5..5) world.loadChunk(x, z)
        val player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, -20.5)
        val corner = BlockPosition(world.key.toString(), 0, 70, 0)
        val colony = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", corner, 1, Instant.EPOCH)
        val hut = Building(UUID.randomUUID(), colony.id, Blueprints.LUMBERJACKS_HUT.name, 1, corner, Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
        val who = Colonist(UUID.randomUUID(), colony.id, "Name", Instant.EPOCH)
        val storage = MemoryStorage(colony)
        storage.buildings += hut
        storage.colonists += who
        storage.lives[who.id] = Life("lumberjack", hut.id)
        world.getBlockAt(-1, 70, 0).type = Material.CHEST
        server.pluginManager.registerEvents(object : Listener {
            @EventHandler
            fun on(event: BlockBreakEvent) {
                if (refuses(event.block)) event.isCancelled = true else felled++
            }
        }, plugin)
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        learnt = Learnt(service, who)
        val person = Person { FakeBody(it) }
        logs = world.growTree(12, 3)
        Lumberjacks(plugin, service) { person }.start()
    }

    @AfterEach
    fun stop() {
        try {
            service.close()
        } finally {
            MockBukkit.unmock()
        }
    }

    private fun until(what: String, done: () -> Boolean) {
        repeat(1200) { if (done()) return else server.scheduler.performTicks(2) }
        assertTrue(done(), what)
    }

    private fun standing() = logs.count { it.type == Material.OAK_LOG }

    @Test
    fun `it learns by each log that it fells, and by nothing else on the way`() {
        until("the first log is gone") { standing() == logs.size - 1 }
        learnt.assertIs(Act.LOG_FELLED.points)
        until("a sapling stands there") { logs.first().type == Material.OAK_SAPLING }
        server.scheduler.performTicks(600)
        assertEquals(logs.size, felled)
        learnt.assertIs(logs.size * Act.LOG_FELLED.points)
    }

    @Test
    fun `it learns nothing by a log that is refused or that somebody else has taken`() {
        val refused = logs[2]
        refuses = { it == refused }
        until("the first log is gone") { standing() == logs.size - 1 }
        logs.last().type = Material.AIR
        server.scheduler.performTicks(1200)
        assertEquals(Material.OAK_LOG, refused.type)
        assertTrue(felled in 1 until logs.size - 1, "$felled")
        learnt.assertIs(felled * Act.LOG_FELLED.points)
    }
}
