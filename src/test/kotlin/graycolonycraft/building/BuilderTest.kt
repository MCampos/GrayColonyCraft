package graycolonycraft.building

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.skill.Act
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.WorldCreator
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockPlaceEvent
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord

private const val STEP = 40L

/** One free block between somebody at [player] and the building, whose middle is straight ahead. */
fun Site.Companion.inFrontOf(player: BlockPosition, look: Look, blueprint: Blueprint) =
    Site(Site(player, look).at(Cell(-(blueprint.width / 2), 0, 2)), look)

fun Site.Companion.inFrontOf(player: PlayerMock, blueprint: Blueprint): Site = player.location.run {
    inFrontOf(BlockPosition(player.world.key.toString(), blockX, blockY, blockZ), Look.ofYaw(yaw), blueprint)
}

/** Orders a hut in front of [player] and lets the server tick until it is stored and the job begins. */
fun Builds.order(server: ServerMock, player: PlayerMock, colony: Colony): BuildJob {
    var job: BuildJob? = null
    start(player, colony, Blueprints.HUT, Site.inFrontOf(player, Blueprints.HUT), refused = { error(it) }) { job = it }
    val deadline = System.nanoTime() + 20_000_000_000
    while (true) {
        job?.let { return it }
        check(System.nanoTime() < deadline) { "the job does not begin" }
        server.scheduler.performOneTick()
        Thread.onSpinWait()
    }
}

/** A job with a builder that needs time, fails or never comes. */
class BuilderTest {
    private class SlowBuilder : Builder {
        val asked = mutableListOf<BlockPosition>()
        val answers = mutableListOf<(Boolean) -> Unit>()
        var released = 0
        var onAsk: () -> Unit = {}
        override val ticksOnTheWay = 0
        override val remark = ""

        override fun goTo(place: BlockPosition, answer: (Boolean) -> Unit) {
            asked += place
            answers += answer
            onAsk()
        }

        override fun release() {
            released++
        }

        val learnt = mutableListOf<Act>()
        override fun learns(act: Act) {
            learnt += act
        }
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var builds: Builds
    private lateinit var service: ColonyService
    private lateinit var plugin: GrayColonyCraftPlugin
    private val builder = SlowBuilder()
    private val severe = mutableListOf<LogRecord>()
    private val first get() = world.getBlockAt(0, 70, 2)

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        plugin.logger.addHandler(object : Handler() {
            override fun publish(record: LogRecord) {
                if (record.level == Level.SEVERE) severe += record
            }
            override fun flush() = Unit
            override fun close() = Unit
        })
        world = server.addSimpleWorld("world")
        for (x in -2..2) for (z in -2..2) world.loadChunk(x, z)
        for (x in -8..8) for (z in -8..8) world.getBlockAt(x, 69, z).type = Material.STONE
        player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 0.5, 0f, 0f)
        val centre = BlockPosition(world.key.toString(), 0, 70, 0)
        val colony = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", centre, 1, Instant.EPOCH)
        service = ColonyService(MemoryStorage(colony), { server.scheduler.runTask(plugin, it) }, plugin.logger)
        builds = Builds(plugin, service, { 6000 }) { _, _, _ -> builder }
        builds.order(server, player, colony)
    }

    @AfterEach
    fun stop() {
        service.close()
        MockBukkit.unmock()
    }

    @Test
    fun `the block goes up when the builder is there, and the next step comes 40 ticks later`() {
        tick(STEP * 5)
        assertEquals(listOf(BlockPosition(world.key.toString(), 0, 70, 2)), builder.asked)
        assertEquals(Material.AIR, first.type)

        tick(STEP - 1)
        builder.answers[0](true)
        assertEquals(Material.COBBLESTONE_STAIRS, first.type)
        tick(STEP - 1)
        assertEquals(1, builder.asked.size)
        tick(1)
        assertEquals(2, builder.asked.size)
    }

    @Test
    fun `an answer that comes twice counts once`() {
        tick(STEP)
        builder.answers[0](true)
        builder.answers[0](true)
        tick(STEP)
        builder.answers[0](true)
        assertEquals(Material.AIR, world.getBlockAt(2, 70, 3).type)
        builder.answers[1](true)
        assertEquals(Material.COBBLESTONE, world.getBlockAt(2, 70, 3).type)
    }

    @Test
    fun `a builder that cannot get there is asked again`() {
        tick(STEP)
        builder.answers[0](false)
        assertWaits("the builder cannot get to 0, 70, 2")
        tick(STEP)
        assertEquals(2, builder.asked.size)
        builder.answers[1](true)
        assertEquals(Material.COBBLESTONE_STAIRS, first.type)
    }

    @Test
    fun `a builder that does not answer for a minute is asked again, and its late answer does nothing`() {
        tick(STEP * 30)
        assertNull(said())
        assertEquals(1, builder.asked.size)
        tick(STEP)
        assertWaits("the builder does not arrive")
        builder.answers[0](true)
        assertEquals(Material.AIR, first.type)
        tick(STEP)
        assertEquals(2, builder.asked.size)
        tick(STEP * 100)
        assertNull(said())
        builder.answers.last()(true)
        assertEquals(Material.COBBLESTONE_STAIRS, first.type)
    }

    @Test
    fun `everything is checked again when the builder arrives`() {
        tick(STEP)
        first.type = Material.CHEST
        builder.answers[0](true)
        assertEquals(Material.CHEST, first.type)
        assertWaits("chest at 0, 70, 2 is in the way")
    }

    @Test
    fun `when the place was unloaded on the way the builder is asked again`() {
        tick(STEP)
        world.unloadChunk(0, 0)
        builder.answers[0](true)
        assertEquals(Material.AIR, first.type)
        world.loadChunk(0, 0)
        tick(STEP)
        assertEquals(2, builder.asked.size)
        builder.answers[1](true)
        assertEquals(Material.COBBLESTONE_STAIRS, first.type)
    }

    @Test
    fun `an error is logged once, and tried again after 30 seconds`() {
        builder.onAsk = { error("planted") }
        tick(STEP)
        assertWaits(ERROR)
        tick(599)
        assertEquals(1, builder.asked.size)
        tick(1 + 600 * 5)
        assertEquals(7, builder.asked.size)
        assertEquals(listOf("planted"), severe.map { it.thrown.message })
        assertNull(said())
        builder.onAsk = {}
        tick(600)
        builder.answers.last()(true)
        assertEquals(Material.COBBLESTONE_STAIRS, first.type)
    }

    @Test
    fun `when somebody else has put the block there on the way it is not placed again`() {
        tick(STEP)
        first.type = Material.COBBLESTONE_STAIRS
        var events = 0
        server.pluginManager.registerEvents(
            object : Listener {
                @EventHandler
                fun on(@Suppress("unused") event: BlockPlaceEvent) {
                    events++
                }
            },
            plugin,
        )
        builder.answers[0](true)
        assertEquals(0, events)
        tick(STEP)
        assertNull(said())
        assertEquals(BlockPosition(world.key.toString(), 2, 70, 3), builder.asked.last())
    }

    @Test
    fun `while the world is gone the builder is released, and a new one is asked when it is back`() {
        tick(STEP)
        player.location = Location(server.createWorld(WorldCreator(NamespacedKey("test", "refuge")))!!, 0.0, 70.0, 0.0)
        server.removeWorld(world)
        tick(STEP * 3)
        assertEquals(1, builder.released)
        assertWaits("its world is not loaded")
        server.addWorld(world)
        tick(STEP)
        assertEquals(2, builder.asked.size)
        builder.answers[1](true)
        assertEquals(Material.COBBLESTONE_STAIRS, first.type)
    }

    /** Paper itself catches what a listener throws; MockBukkit passes it on, which stands for any error in a step. */
    @Test
    fun `an error in the middle of a step takes the block back`() {
        server.pluginManager.registerEvents(
            object : Listener {
                @EventHandler
                fun on(event: BlockPlaceEvent): Unit = error("planted in ${event.block.type}")
            },
            plugin,
        )
        tick(STEP)
        builder.answers[0](true)
        assertEquals(Material.AIR, first.type)
        assertWaits(ERROR)
        assertEquals(1, severe.size)
    }

    private fun assertWaits(reason: String) {
        assertEquals("The hut waits: $reason. Work goes on by itself as soon as possible.", said())
        assertNull(said())
    }

    private companion object {
        const val ERROR = "there was an error, please tell an administrator"
    }

    private fun tick(count: Long) = server.scheduler.performTicks(count)

    private fun said(): String? =
        player.nextComponentMessage()?.let(PlainTextComponentSerializer.plainText()::serialize)

    @Test
    fun `it learns by each block that stays, once, however often somebody breaks it`() {
        tick(STEP)
        builder.answers[0](true)
        assertEquals(listOf(Act.BLOCK_PLACED), builder.learnt)
        first.type = Material.AIR
        tick(STEP)
        val asked = builder.asked.size
        builder.answers.last()(true)
        tick(STEP)
        if (builder.asked.size > asked) builder.answers.last()(true)
        val up = world.getBlockAt(2, 70, 3)
        assertEquals(listOf(Material.COBBLESTONE_STAIRS, Material.COBBLESTONE), listOf(first.type, up.type))
        assertEquals(List(2) { Act.BLOCK_PLACED }, builder.learnt)
    }

    @Test
    fun `it learns nothing by a block that is refused`() {
        server.pluginManager.registerEvents(
            object : Listener {
                @EventHandler
                fun on(event: BlockPlaceEvent) {
                    event.isCancelled = true
                }
            },
            plugin,
        )
        tick(STEP)
        builder.answers[0](true)
        assertEquals(Material.AIR, first.type)
        assertEquals(emptyList<Act>(), builder.learnt)
    }
}
