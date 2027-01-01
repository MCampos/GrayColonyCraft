package graycolonycraft.building

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.designs.SHEPHERDS_HUT_LEVELS
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.herd.Pen
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import com.destroystokyo.paper.entity.Pathfinder
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.WorldCreator
import org.bukkit.entity.Boat
import org.bukkit.entity.Sheep
import org.bukkit.entity.Villager
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.metadata.FixedMetadataValue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PathfinderMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.entity.SheepMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord

private const val STEP = 40L

/** Longer than any request can take, with the 40 ticks before it. */
private const val LONG = 420L

/** A whole job with the walking builder; only the body is a fake. The hut is x = -2 to 2, z = 2 to 6, from y = 70 up. */
class WalkingBuilderTest {
    /** Walks a fifth of a block each tick, straight on. */
    private inner class FakeBody(start: Location) : Body {
        var at: Location? = start.clone()
        var target: Location? = null
        val walks = mutableListOf<Location>()
        val puts = mutableListOf<Location>()

        /** Those of [puts] that were not only to make it stand still. */
        val jumps = mutableListOf<Location>()
        val worked = mutableListOf<Location>()
        var removed = 0

        /** So far it is above the ground. */
        var height = 0.0

        init {
            registry.add("the builder")
        }

        override val location get() = at?.clone()
        override val walking get() = target != null
        override val onGround get() = height <= 0

        override fun walkTo(place: Location, slowly: Boolean) {
            assertFalse(slowly)
            walks += place.clone()
            if (walksAtAll && onGround) target = place.clone().add(endsBeside, endsAbove, 0.0)
        }

        override fun putAt(place: Location) {
            puts += place.clone()
            if (place != at) jumps += place.clone()
            target = null
            height = 0.0
            if (canBePut && at != null) at = place.clone()
        }

        override fun workAt(block: Location) {
            worked += block.clone()
        }

        override fun rename(name: String) = error("nobody has asked for it")

        private var kept: Location? = null
        override fun attend(face: Location) {
            kept = target ?: kept
            target = null
        }

        override fun goOn() {
            target = kept
            kept = null
        }

        override fun remove() {
            registry.remove("the builder")
            removed++
            at = null
            target = null
        }

        fun tick() {
            val here = at ?: return
            if (height > 0) {
                val step = minOf(sinks, height)
                height -= step
                here.subtract(0.0, step, 0.0)
            }
            val to = target ?: return
            val way = to.toVector().subtract(here.toVector())
            // Like the real one, it stops a little before the middle of the block.
            if (way.length() < margin) {
                target = null
                height = here.y - (to.y - endsAbove)
            } else {
                here.add(way.normalize().multiply(minOf(speed, way.length())))
            }
        }
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var builds: Builds
    private lateinit var colony: Colony
    private val registry = BodyRegistry()
    private val bodies = mutableListOf<FakeBody>()
    private val log = mutableListOf<LogRecord>()
    private val body get() = bodies.last()

    private var walksAtAll = true
    private var canBePut = true
    private var speed = 0.2
    private var margin = 0.5

    /** Each walk leads up and ends so far above its place, as over the first row of the building, and then the body comes down by [sinks] each tick. */
    private var endsAbove = 0.0
    private var endsBeside = 0.0
    private var sinks = 0.078
    private val person = Person { makeBody(it) }
    private var makeBody: (Location) -> Body? = { place -> FakeBody(place).also { bodies += it } }

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        plugin.logger.addHandler(object : Handler() {
            override fun publish(record: LogRecord) {
                log += record
            }
            override fun flush() = Unit
            override fun close() = Unit
        })
        world = server.addSimpleWorld("world")
        for (x in -2..2) for (z in -2..2) world.loadChunk(x, z)
        for (x in -8..8) for (z in -8..12) world.getBlockAt(x, 69, z).type = Material.STONE
        player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 0.5, 0f, 0f)
        colony = Colony(
            UUID.randomUUID(), player.uniqueId, "Alpha", BlockPosition(world.key.toString(), 0, 70, 0), 1, Instant.EPOCH,
        )
        service = ColonyService(MemoryStorage(colony), { server.scheduler.runTask(plugin, it) }, plugin.logger)
        builds = Builds(plugin, service, { 6000 }) { world, site, blueprint ->
            WalkingBuilder(plugin, world.uid, site, blueprint, person)
        }
        server.scheduler.runTaskTimer(plugin, Runnable { bodies.forEach { it.tick() } }, 1, 1)
        builds.order(server, player, colony)
    }

    @AfterEach
    fun stop() {
        service.close()
        MockBukkit.unmock()
        registry.assertNoError()
    }

    @Test
    fun `another builder who stands in the place is put beside it, and nobody else is`() {
        val site = builds.inTurn(colony).single().site
        val inside = site.at(Cell(2, 0, 2)).let { Location(world, it.x + 0.5, it.y.toDouble(), it.z + 0.5) }
        val (being, other) = world.spawn(inside, Villager::class.java) to FakeBody(inside)
        val builder = WalkingBuilder(plugin, world.uid, site, Blueprints.HUT, person, builders = { if (it == being) other else null })
        assertFalse(builder.putsAside(player))
        assertTrue(builder.putsAside(being))
        assertTrue(other.location!!.let { site.isBeside(Blueprints.HUT, it.x, it.z, 0.3) }, "${other.location}")
        other.remove()
    }

    @Test
    fun `it walks to each block, works at it and the block goes up, until the hut is finished`() {
        var placed = 0
        onPlace { event ->
            placed++
            val here = body.location!!
            val block = event.block.location.add(0.5, 0.5, 0.5)
            assertEquals(placed, body.worked.size)
            assertEquals(block, body.worked.last())
            // Its body, 0.6 wide, is outside the box, and the block within reach of its eyes.
            assertTrue(here.x + 0.3 <= -2 || here.x - 0.3 >= 3 || here.z + 0.3 <= 2 || here.z - 0.3 >= 7, "$here")
            assertTrue(here.add(0.0, 1.62, 0.0).distance(block) <= 4.7, "$here $block")
        }
        tick(STEP)
        assertEquals(0, bodies.size)
        tick(3)
        assertEquals(1, bodies.size)
        assertEquals(0, placed)
        tick(200)
        assertTrue(placed in 1..4, "$placed")
        tick(74 * 150)

        assertEquals("Your hut is finished.", said())
        assertEquals(74, placed)
        assertEquals(1, bodies.size)
        assertEquals(0, body.removed)
        assertTrue(person.isFree())
        assertTrue(body.walks.size in 20..74, "${body.walks.size} walks")
        assertEquals(0, log.count { "in numbers" in it.message })
        tick(LONG)
        assertEquals(1, bodies.size)
    }

    @ParameterizedTest
    @ValueSource(strings = ["cancel", "plugin", "world"])
    fun `every end sets it free, also on its way`(end: String) {
        tick(STEP + 20)
        assertTrue(body.walking)
        assertFalse(person.isFree())
        when (end) {
            "cancel" -> builds.cancel(colony)
            "plugin" -> builds.close()
            else -> {
                player.location = Location(server.createWorld(WorldCreator(NamespacedKey("test", "refuge")))!!, 0.0, 70.0, 0.0)
                server.removeWorld(world)
                tick(STEP)
            }
        }
        assertTrue(person.isFree())
        tick(LONG)
        assertEquals(listOf(0), bodies.map { it.removed })
        val worked = body.worked.size
        tick(LONG)
        assertEquals(1, bodies.size)
        assertEquals(worked, body.worked.size)
    }

    @ParameterizedTest
    @ValueSource(strings = ["refused", "in the way", "error"])
    fun `while something is in the way the same builder stays, and goes on afterwards`(what: String) {
        tick(STEP + 20)
        val chest = world.getBlockAt(0, 70, 2)
        var refuses = true
        when (what) {
            "refused" -> onPlace { it.isCancelled = refuses }
            "error" -> onPlace { if (refuses) error("planted") }
            else -> chest.type = Material.CHEST
        }
        tick(5000)
        assertEquals(1, generateSequence { said() }.count())
        refuses = false
        if (what == "in the way") chest.type = Material.AIR
        tick(600 + LONG)
        assertTrue(built() > 0)
        assertEquals(listOf(0), bodies.map { it.removed })
    }

    @Test
    fun `while somebody has its attention nothing goes on, and no patience runs out`() {
        tick(STEP + 20)
        assertTrue(body.walking)
        val here = body.location
        val walks = body.walks.size
        person.attend(player.eyeLocation)
        tick(1300)
        assertEquals(here, body.location)
        assertEquals(listOf(0, walks, 0), listOf(built(), body.walks.size, body.jumps.size))
        assertNull(said())
        person.goOn()
        tick(STEP * 5)
        assertTrue(built() > 0)
        // And in the middle of a block.
        val before = built()
        person.attend(player.eyeLocation)
        tick(1300)
        assertEquals(before, built())
        person.goOn()
        tick(74 * 150)
        assertEquals("Your hut is finished.", said())
        assertEquals(1, bodies.size)
        assertEquals(0, log.count { "in numbers" in it.message })
    }

    @Test
    fun `without a way it is moved soon, and that is logged once for the job`() {
        walksAtAll = false
        tick(STEP + 20)
        assertEquals(0, body.puts.size)
        tick(160)
        assertEquals(1, built())
        assertTrue(body.walks.size in 3..13, "${body.walks.size}")
        assertEquals(1, body.puts.size)
        tick(LONG * 4)
        val moves = body.puts.size
        assertTrue(moves > 3)
        assertEquals(0, log.count { "in numbers" in it.message })
        builds.cancel(colony)
        assertEquals(
            listOf(
                "The builder of the hut at 2, 70, 2 in ${world.key} in numbers: moved because it did not get there on " +
                    "foot: $moves",
            ),
            log.filter { "in numbers" in it.message }.map { it.message },
        )
    }

    @Test
    fun `whose way ends a block above its place comes down on its own, and is not moved`() {
        endsAbove = 1.0
        tick(LONG * 3)
        assertTrue(built() > 2, "${built()}")
        builds.cancel(colony)
        assertEquals(0, log.count { "in numbers" in it.message })
    }

    @Test
    fun `who stays in the air is moved after a second, and nothing hangs`() {
        endsAbove = 1.0
        sinks = 0.0
        tick(STEP + LONG)
        assertTrue(built() >= 1)
        assertTrue(body.puts.isNotEmpty())
        builds.cancel(colony)
        assertEquals(1, log.count { "moved because it did not get there on foot" in it.message })
    }

    @Test
    fun `who hardly moves is moved after a while, and is not asked again before`() {
        speed = 0.001
        tick(STEP + 598)
        assertEquals(0, built())
        assertEquals(0, body.puts.size)
        tick(300)
        assertEquals(1, built())
        assertEquals(1, body.puts.size)
    }

    @Test
    fun `when it can neither walk nor be moved the hut goes on without it, and nobody is left`() {
        walksAtAll = false
        canBePut = false
        tick(STEP + 370)
        assertTrue(built() >= 1)
        assertEquals(1, body.removed)
        tick(STEP * 73)
        assertEquals("Your hut is finished.", said())
        assertEquals(1, bodies.size)
        assertEquals(1, warnings("goes up without it: it neither walked nor could be moved to"))
    }

    @Test
    fun `when it cannot be moved the last bit the hut goes on without it`() {
        endsBeside = 0.5
        canBePut = false
        tick(STEP + 370)
        assertTrue(built() >= 1)
        assertEquals(1, body.removed)
        tick(STEP * 73)
        assertEquals("Your hut is finished.", said())
        assertEquals(1, warnings("goes up without it: it could not be moved the last bit to"))
    }

    @Test
    fun `when it dies a new one comes after 2 seconds, and the old one is struck off first`() {
        tick(LONG)
        val before = built()
        val dead = body
        dead.at = null
        tick(38)
        assertEquals(1, bodies.size)
        onPlace { assertEquals(1, dead.removed) }
        tick(STEP + 10)
        assertEquals(2, bodies.size)
        assertEquals(1, dead.removed)
        tick(LONG)
        assertTrue(built() > before)
        builds.close()
        assertEquals(0, body.removed)
        assertEquals(1, log.count { "replaced because it was gone: 1" in it.message })
    }

    @Test
    fun `when another plugin lets no body appear the hut goes on without one`() {
        makeBody = { place -> FakeBody(place).also { it.at = null; bodies += it } }
        tick(STEP + 370)
        assertEquals(1, built())
        assertTrue(bodies.size in 2..10, "${bodies.size}")
        assertTrue(bodies.all { it.removed == 1 })
        tick(STEP)
        assertEquals(2, built())
        assertEquals(1, warnings("goes up without it"))
    }

    @Test
    fun `when Citizens stops during the job the hut goes on without it`() {
        tick(LONG)
        val before = built()
        body.at = null
        makeBody = { null }
        tick(STEP * 2 + 10)
        // One or two, as it was between two steps or on its way.
        assertTrue(built() in before + 1..before + 2, "$before ${built()}")
        assertEquals(1, body.removed)
        assertEquals(1, warnings("goes up without it: Citizens does not run any more"))
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `an error of Citizens does not stop the hut`(atOnce: Boolean) {
        makeBody = {
            if (atOnce) throw NoSuchMethodError("planted")
            object : Body by FakeBody(it) {
                override fun walkTo(place: Location, slowly: Boolean) = error("planted")
            }
        }
        tick(STEP * 5)
        assertTrue(built() >= 3)
        assertEquals(1, log.count { it.level == Level.WARNING && it.thrown?.message == "planted" })
        assertNull(said())
    }

    @Test
    fun `while its place is not loaded it waits without its time running, loads nothing and goes on`() {
        tick(STEP + 10)
        assertTrue(body.walking)
        body.at = null
        world.unloadChunk(0, 0)
        tick(STEP * 200)
        assertFalse(world.isChunkLoaded(0, 0))
        assertEquals(1, bodies.size)
        assertEquals(0, built())
        assertTrue("the place is not loaded" in said()!!)

        world.loadChunk(0, 0)
        tick(LONG)
        assertEquals(2, bodies.size)
        assertEquals(1, bodies[0].removed)
        assertTrue(built() > 0)
        assertEquals(0, body.puts.count { it.distance(body.walks[0]) > 0.01 && built() == 0 })
    }

    @Test
    fun `the owner reads why nothing happens, not that the builder does not arrive`() {
        tick(STEP + 10)
        world.unloadChunk(0, 0)
        tick(STEP * 301)
        assertEquals(
            "The hut waits: nobody is near and the place is not loaded. Work goes on by itself as soon as possible.", said(),
        )
        assertNull(said())
    }

    @Test
    fun `while the owner is away it waits, and then the same one goes on`() {
        tick(LONG)
        player.disconnect()
        val before = built()
        tick(STEP * 100)
        assertEquals(before, built())
        assertEquals(0, body.removed)
        player.reconnect()
        tick(LONG)
        assertTrue(built() > before)
        assertEquals(0, body.removed)
        assertEquals(1, bodies.size)
    }

    @Test
    fun `without a free place the block goes up from afar, and that is counted`() {
        tick(LONG)
        // On its way through the site it would be taken away.
        while (body.walking) tick(1)
        val before = built()
        val here = body.location
        for (x in -4..4) for (z in 0..8) for (y in 70..74) {
            if (x !in -2..2 || z !in 2..6) world.getBlockAt(x, y, z).type = Material.WATER
        }
        tick(STEP * 5)
        assertTrue(built() >= before + 4)
        assertTrue(body.location!!.distance(here!!) < 8)
        builds.close()
        assertEquals(1, log.count { "blocks placed from afar because no place beside them was free: " in it.message })
    }

    @Test
    fun `beside what hurts the builder is not put, and the block goes up from afar`() {
        walksAtAll = false
        magmaBesideTheFirstBlocks()
        tick(LONG)
        assertTrue(built() > 0)
        assertTrue(body.walks.isNotEmpty())
        assertEquals(emptyList<Location>(), body.jumps.filter { it.harmBeside() != null })
        builds.close()
        assertEquals(1, log.count { "blocks placed from afar" in it.message })
    }

    @Test
    fun `beside what hurts the builder is not put for the last bit either`() {
        // Too far from the middle to be there, and out of the site.
        margin = 0.2
        magmaBesideTheFirstBlocks()
        tick(LONG)
        assertTrue(built() > 0)
        assertTrue(body.walks.isNotEmpty())
        assertEquals(emptyList<Location>(), body.jumps.filter { it.harmBeside() != null })
        // It works as at any other place, from where it has come to.
        builds.close()
        assertEquals(0, log.count { "blocks placed from afar" in it.message })
        assertEquals(1, bodies.size)
    }

    /** Every other block, so that there are places, and each is beside magma. On the other side of the building there is none: a builder can appear there. */
    private fun magmaBesideTheFirstBlocks() {
        for (x in -8..2) for (z in -8..12) if ((x !in -2..2 || z !in 2..6) && (x + z) % 2 == 0) world.getBlockAt(x, 69, z).type = Material.MAGMA_BLOCK
    }

    @Test
    fun `a builder that is gone does not come back beside what hurts, also when its time is over`() {
        magmaBesideTheFirstBlocks()
        val starts = mutableListOf<Location>()
        makeBody = { place -> FakeBody(place).also { starts += place.clone(); it.at = null; bodies += it } }
        tick(LONG * 2)
        assertTrue(starts.size > 5)
        assertEquals(emptyList<Location>(), starts.filter { it.harmBeside() != null })
        // To the end it is tried at a place where nothing hurts. Only then the building goes up without it.
        assertEquals(1, warnings("goes up without it: it neither walked nor could be moved"))
        builds.close()
        assertEquals(0, log.count { "blocks placed from afar" in it.message })
    }

    @Test
    fun `without any place where nothing hurts the building goes up from afar`() {
        for (x in -20..20) for (z in -20..20) if ((x !in -2..2 || z !in 2..6) && (x + z) % 2 == 0) world.getBlockAt(x, 69, z).type = Material.MAGMA_BLOCK
        tick(LONG)
        assertTrue(built() > 0)
        assertEquals(0, bodies.size)
    }

    /** A new builder appears as far from its first place as it still works. With harm there it is the next place, and not none. */
    @Test
    fun `with harm at the farthest place beside the site the builder appears at another one, and works beside the blocks`() {
        val starts = mutableListOf<Location>()
        makeBody = { place -> FakeBody(place).also { starts += place.clone(); bodies += it } }
        for (x in listOf(-4, 4)) world.getBlockAt(x, 69, 8).type = Material.MAGMA_BLOCK
        tick(LONG)
        assertTrue(built() > 0)
        assertEquals(1, starts.size)
        assertEquals(null, starts.single().harmBeside())
        builds.close()
        assertEquals(0, log.count { "blocks placed from afar" in it.message })
    }

    @Test
    fun `the builder is not put again when something that hurts has come beside its place`() {
        walksAtAll = false
        canBePut = false
        var ticks = 0
        while (bodies.lastOrNull()?.jumps.isNullOrEmpty() && ticks++ < LONG) tick(1)
        assertEquals(1, body.jumps.size)
        val place = body.jumps.single().block
        world.getBlockAt(place.x + 1, place.y - 1, place.z).type = Material.MAGMA_BLOCK
        tick(20)
        assertEquals(1, body.jumps.size)
    }

    @Test
    fun `when its place is lost on the way it goes to another one, and is never put into a block or over a hole`() {
        for (lost in listOf<(Location) -> Unit>(
            { it.block.type = Material.STONE },
            { it.clone().add(0.0, 1.0, 0.0).block.type = Material.GLASS },
            { it.clone().subtract(0.0, 1.0, 0.0).block.type = Material.AIR },
        )) {
            var waited = 0
            while (bodies.isEmpty() || !body.walking) {
                assertTrue(waited++ < LONG, "it does not set off")
                tick(1)
            }
            val before = built()
            val place = body.walks.last()
            lost(place)
            tick(LONG)
            assertTrue(built() > before)
            assertTrue(body.walks.last() != place)
            assertTrue(body.puts.none { it == place })
        }
        assertEquals(1, bodies.size)
    }

    @Test
    fun `it never answers while it is still walking, even if it is at the place`() {
        speed = 1.0
        margin = 0.01
        var placed = 0
        onPlace {
            placed++
            assertFalse(body.walking)
        }
        tick(74 * 60)
        assertEquals("Your hut is finished.", said())
        assertEquals(74, placed)
    }

    @Test
    fun `when every place is lost on the way the block goes up from afar`() {
        tick(STEP + 10)
        assertTrue(body.walking)
        for (x in -4..4) for (z in 0..8) for (y in 70..74) {
            if (x !in -2..2 || z !in 2..6) world.getBlockAt(x, y, z).type = Material.WATER
        }
        tick(4)
        assertEquals(1, built())
        // It stops where it is: its way could lead through the site.
        assertFalse(body.walking)
        val stands = body.location
        assertTrue(body.puts.all { it.distance(stands!!) < 0.01 })
        tick(STEP - 5)
        assertEquals(stands, body.location)
    }

    @Test
    fun `who stands in the site without a place beside it is not built in`() {
        for (x in -4..4) for (z in 0..8) for (y in 70..74) {
            if (x !in -2..2 || z !in 2..6) world.getBlockAt(x, y, z).type = Material.WATER
        }
        world.getBlockAt(0, 70, 1).type = Material.AIR
        world.getBlockAt(0, 71, 1).type = Material.AIR
        tick(STEP + 5)
        body.at = Location(world, 0.5, 70.0, 4.5)
        world.getBlockAt(0, 70, 1).type = Material.WATER
        // The open request still has its place; the next step has none.
        tick(LONG)
        assertTrue(built() >= 2)
        val stands = body.location
        assertTrue(stands == null || stands.z < 2, "$stands")
    }

    @Test
    fun `who stands in the hollow that it fills, without a place beside it, goes out of the way`() {
        builds.close()
        for (x in -4..4) for (z in 0..8) for (y in 70..74) {
            if (x !in -2..2 || z !in 2..6) world.getBlockAt(x, y, z).type = Material.WATER
        }
        for (y in 70..71) world.getBlockAt(-3, y, 4).type = Material.AIR
        val site = Site.inFrontOf(BlockPosition(world.key.toString(), 0, 70, 0), Look.SOUTH, Blueprints.HUT)
        assertTrue(person.appear(Location(world, -2.5, 70.0, 4.5)))
        var answers = 0
        WalkingBuilder(plugin, world.uid, site, Blueprints.HUT, person).goTo(BlockPosition(world.key.toString(), -3, 70, 4)) { answers++ }
        assertEquals(1, answers)
        assertNull(person.body)
    }

    /** The mock finds a way to everywhere and never walks. This one finds none. */
    private inner class PennedSheep : SheepMock(server, UUID.randomUUID()) {
        override fun getPathfinder() = object : PathfinderMock(this) {
            override fun findPath(place: Location, distance: Int) = null
        }
    }

    /** Its way out leads past [at] first. */
    private inner class SheepWithWay(private val at: Location, private val tall: Double = 1.3) : SheepMock(server, UUID.randomUUID()) {
        override fun getHeight() = tall
        private val way = object : PathfinderMock(this) {
            override fun findPath(place: Location, distance: Int) = object : Pathfinder.PathResult {
                override fun getPoints() = listOf(at, place)
                override fun getNextPointIndex() = 0
                override fun getNextPoint() = at
                override fun getFinalPoint() = place
                override fun canReachFinalPoint() = true
            }
        }
        override fun getPathfinder() = way
    }

    /** The first block of the hut goes to 0, 70, 2. */
    private fun sheep(x: Double = 0.5, z: Double = 2.5): Sheep = world.spawn(Location(world, x, 70.0, z), Sheep::class.java)

    private fun isOutside(being: Sheep) = being.boundingBox.run { maxX <= -2 || minX >= 3 || maxZ <= 2 || minZ >= 7 }

    @Test
    fun `an animal where the block comes is led out to free ground, and may walk there`() {
        val sheep = sheep()
        // The nearest ground is no good: water, lava, a hole, something hot, roofs, and somebody stands there.
        listOf(Material.WATER, Material.LAVA).forEachIndexed { i, type -> world.getBlockAt(i, 70, 1).type = type }
        world.getBlockAt(-1, 69, 1).type = Material.AIR
        world.getBlockAt(2, 69, 1).type = Material.MAGMA_BLOCK
        for ((x, z) in listOf(-1 to 0, 0 to 0, 1 to 0, -2 to 1)) world.getBlockAt(x, 73, z).type = Material.GLASS
        val other = sheep(-1.5, 0.5)
        until { sheep.pathfinder.hasPath() }
        val goal = sheep.pathfinder.currentPath!!.finalPoint!!
        assertEquals(0, built())
        assertEquals(2.5, sheep.location.z)
        assertEquals(-3 to 2, goal.blockX to goal.blockZ)
        // It walks there, and stays where it has walked to.
        val end = goal.clone().add(0.5, 0.0, 0.5)
        sheep.teleport(end)
        assertTrue(isOutside(sheep))
        until { built() > 0 }
        assertEquals(end.toVector(), sheep.location.toVector())
        assertEquals(-1.5, other.location.x)
        assertNull(said())
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `who does not walk or finds no way is put there unharmed, each to its own place`(way: Boolean) {
        val herd = List(3) { if (way) sheep() else PennedSheep().also { it.location = Location(world, 0.5, 70.0, 2.5); world.addEntity(it) } }
        val health = herd.first().health
        // The builder is there by now, and the time for walking out is not over. Without a way it does not wait for that.
        tick(STEP + 60)
        assertEquals(way, built() == 0)
        assertEquals(way, herd.none(::isOutside))
        until { built() > 0 }
        assertTrue(herd.all(::isOutside))
        assertEquals(3, herd.map { it.location.toVector() }.toSet().size)
        assertEquals(setOf(health), herd.map { it.health }.toSet())
        assertNull(said())
    }

    @ParameterizedTest
    @ValueSource(strings = ["GRASS_BLOCK", "MAGMA_BLOCK", "AIR", "FIRE", "SWEET_BERRY_BUSH", "WATER"])
    fun `an animal whose way leads over something that hurts it is put there and does not walk`(what: String) {
        val type = Material.valueOf(what)
        val way = Location(world, 0.5, 70.0, 8.5)
        // In the way itself, or as the ground of it.
        world.getBlockAt(0, if (type.isOccluding || type.isAir) 69 else 70, 8).type = type
        val sheep = SheepWithWay(way).also { it.location = Location(world, 0.5, 70.0, 2.5); world.addEntity(it) }
        tick(STEP + 60)
        val walks = what == "GRASS_BLOCK"
        assertEquals(walks to !walks, sheep.pathfinder.hasPath() to isOutside(sheep))
    }

    @ParameterizedTest
    @ValueSource(doubles = [1.3, 2.4])
    fun `fire over the way hurts only an animal that is so tall`(tall: Double) {
        world.getBlockAt(1, 73, 8).type = Material.FIRE
        val sheep = SheepWithWay(Location(world, 0.5, 70.0, 8.5), tall).also { it.location = Location(world, 0.5, 70.0, 2.5); world.addEntity(it) }
        tick(STEP + 60)
        assertEquals((tall < 2) to (tall > 2), sheep.pathfinder.hasPath() to isOutside(sheep))
    }

    @ParameterizedTest
    @ValueSource(strings = ["lead", "boat", "a colonist", "behind a fence", "no free ground"])
    fun `an animal that belongs where it is stays, and the owner reads what is in the way`(why: String) {
        val sheep = when (why) {
            // It stands beside the box, and only leans in.
            "behind a fence" -> PennedSheep().also { it.location = Location(world, 0.5, 70.0, 1.7); world.addEntity(it) }
            else -> sheep()
        }
        when (why) {
            "lead" -> sheep.setLeashHolder(player)
            // Citizens marks its own so, and a colonist is one of them.
            "a colonist" -> sheep.setMetadata("NPC", FixedMetadataValue(plugin, true))
            "boat" -> world.spawn(sheep.location, Boat::class.java).addPassenger(sheep)
            "no free ground" -> for (x in -4..4) for (z in 0..8) if (x !in -2..2 || z !in 2..6) world.getBlockAt(x, 80, z).type = Material.STONE
        }
        val before = sheep.location.toVector()
        tick(LONG)
        assertEquals(0, built())
        assertEquals(before, sheep.location.toVector())
        assertTrue("something alive (sheep) is in the way" in said()!!)
        sheep.remove()
        tick(LONG)
        assertTrue(built() > 0)
    }

    @Test
    fun `an animal that leans in from beside the box is pushed to the middle of its own block`() {
        val sheep = sheep(z = 1.7)
        until { built() > 0 }
        assertEquals(1.5, sheep.location.z)
        assertEquals(0.5, sheep.location.x)
    }

    /** A piece of the fence is put back while a sheep stands in the gap. [isInUse] is what the plugin asks of the building: a repair has the level 1 too. */
    @ParameterizedTest
    @ValueSource(strings = ["in use", "new", "in use and full", "in use, beside the hut"])
    fun `in an animal hut that is in use the animals are led into the pen, and out of a new one`(what: String) {
        service.close()
        val design = SHEPHERDS_HUT_LEVELS.first()
        val site = Site(BlockPosition(world.key.toString(), 6, 70, 0), Look.SOUTH)
        for (x in -20..16) for (z in -8..16) world.getBlockAt(x, 69, z).type = Material.STONE
        val pen = Pen.of(design)!!
        val gap = site.at(pen.gate + Cell(2, 0, 0))
        val z = if (what == "in use, beside the hut") gap.z - 0.3 else gap.z + 0.4
        val sheep = sheep(gap.x + 0.5, z)
        if (what == "in use and full") for (cell in pen.placesAt(site)) world.getBlockAt(cell.x, 80, cell.z).type = Material.STONE
        val before = sheep.location.toVector()
        var answer = false
        val builder = WalkingBuilder(plugin, world.uid, site, design, person, isInUse = what != "new")
        builder.goTo(gap) { answer = true }
        tick(200)
        val isIn = pen.holds(site, sheep.location)
        val isOut = site.isBeside(design, sheep.location.x, sheep.location.z, sheep.width / 2)
        when (what) {
            "in use" -> assertTrue(isIn && !isOut, "${sheep.location}")
            "in use and full" -> assertEquals(before, sheep.location.toVector())
            else -> assertTrue(isOut && !isIn, "${sheep.location}")
        }
    }

    private fun until(done: () -> Boolean) {
        repeat(LONG.toInt()) { if (!done()) tick(1) }
        assertTrue(done())
    }

    private fun onPlace(work: (BlockPlaceEvent) -> Unit) = server.pluginManager.registerEvents(
        object : Listener {
            @EventHandler
            fun on(event: BlockPlaceEvent) = work(event)
        },
        plugin,
    )

    private fun warnings(text: String) = log.count { it.level == Level.WARNING && text in it.message }

    private fun built() = Blueprints.HUT.cells.count {
        world.getBlockAt(it.x - 2, it.y + 70, it.z + 2).type != Material.AIR
    }

    private fun tick(count: Long) = server.scheduler.performTicks(count)

    private fun said(): String? =
        player.nextComponentMessage()?.let(PlainTextComponentSerializer.plainText()::serialize)
}
