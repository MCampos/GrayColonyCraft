package graycolonycraft.npc

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.BodyRegistry
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.Job
import graycolonycraft.building.Look
import graycolonycraft.building.Site
import graycolonycraft.building.WalkingBuilder
import graycolonycraft.building.blockAt
import graycolonycraft.building.harmBeside
import graycolonycraft.building.hurts
import graycolonycraft.building.inFrontOf
import graycolonycraft.building.order
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.feature.Activity
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Chest
import org.bukkit.entity.Entity
import org.bukkit.entity.Sheep
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.metadata.FixedMetadataValue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import kotlin.math.abs

private const val LOOK = 20L

/** The colonists as the server would see them; only the bodies are fakes. The centre is at 0, 70, 0 on a plain of stone. */
class PopulationTest {
    private inner class FakeBody(val colonist: Colonist, var name: String, start: Location) : Body {
        init {
            registry.add(colonist.id)
        }

        val start = start.clone()
        var at: Location? = if (appears) start.clone() else null
        var target: Location? = null
        val walks = mutableListOf<Pair<Location, Boolean>>()
        val puts = mutableListOf<Location>()
        var removed = 0
        var renamed = 0

        /** Where it was sent while something hurt it. */
        val refuges = mutableListOf<Location>()
        var flees = false

        /** Neither walks nor can be put. */
        var stuck = false

        /** Something alive in its place, for whoever looks at the world. */
        var shadow: Entity? = null

        override val location get() = at?.clone()
        override val walking get() = target != null

        override fun walkTo(place: Location, slowly: Boolean) {
            if (broken == name) error("planted")
            walks += place.clone() to slowly
            if (at?.hurts() == true) refuges += place.clone()
            if (walksAtAll && !stuck) target = place.clone()
        }

        /** Those of [walks] that may lead over what hurts. */
        val ways = mutableListOf<Location>()

        override fun leaveTo(place: Location) {
            ways += place.clone()
            walkTo(place)
        }

        override fun putAt(place: Location) {
            puts += place.clone()
            if (at?.hurts() == true) refuges += place.clone()
            target = null
            if (canBePut && !stuck) at = place.clone()
        }

        override fun flees(yes: Boolean) {
            flees = yes
        }

        override fun workAt(block: Location) = Unit

        override fun rename(name: String) {
            this.name = name
            renamed++
            target = null
        }

        override fun remove() {
            registry.remove(colonist.id)
            removed++
            shadow?.remove()
            at = null
            target = null
            if (broken == name) error("planted too")
        }

        fun tick() {
            val to = target ?: return
            val here = at ?: return
            val way = to.toVector().subtract(here.toVector())
            val length = way.length()
            if (length <= short) target = null else here.add(way.multiply(minOf(0.2, length) / length))
        }
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var population: Population
    private lateinit var builds: Builds
    private val storage = MemoryStorage()
    private val home by lazy { colony() }
    private val registry = BodyRegistry()
    private val bodies = mutableListOf<FakeBody>()
    private val log = mutableListOf<LogRecord>()

    private var appears = true
    private var walksAtAll = true

    /** So far from its goal a walk ends. */
    private var short = 0.01
    private var canBePut = true
    private var broken: String? = null
    private var citizens = true
    private var activities = emptyList<Activity>()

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
        load()
        for (x in -20..20) for (z in -20..20) world.getBlockAt(x, 69, z).type = Material.STONE
        player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 0.5, 0f, 0f)
        server.scheduler.runTaskTimer(plugin, Runnable { bodies.forEach { it.tick() } }, 1, 1)
    }

    @AfterEach
    fun stop() {
        try {
            service.close()
        } finally {
            MockBukkit.unmock()
        }
        registry.assertNoError()
    }

    private fun load() {
        for (x in -2..2) for (z in -2..2) world.loadChunk(x, z)
    }

    private fun begin(vararg colonies: Colony = arrayOf(home)) {
        storage.stored += colonies
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        population = Population(plugin, service, { activities }) { colonist, name, place ->
            if (citizens) FakeBody(colonist, name, place).also { bodies += it } else null
        }
        builds = Builds(plugin, service, { 6000 }) { world, site, blueprint ->
            WalkingBuilder(plugin, world.uid, site, blueprint, population.builderFor(site)!!)
        }
        population.start()
    }

    private fun colony(x: Int = 0, y: Int = 70, owner: UUID = player.uniqueId, name: String = "Alpha") =
        Colony(UUID.randomUUID(), owner, name, BlockPosition(world.key.toString(), x, y, 0), 1, Instant.EPOCH)

    private val present get() = bodies.filter { it.removed == 0 }

    private fun looks(count: Int) = server.scheduler.performTicks(count * LOOK)

    private fun assertFour() {
        assertEquals(4, present.size)
        assertEquals(service.all().flatMap(service::colonistsOf).toSet(), present.map { it.colonist }.toSet())
    }

    /** The hut reaches 4 blocks to the west and to the south of its corner. */
    private fun goesUpAt(x: Int, z: Int, state: BuildingState = BuildingState.UNDER_CONSTRUCTION, type: String = "hut") {
        storage.buildings += Building(
            UUID.randomUUID(), home.id, type, 1, BlockPosition(world.key.toString(), x, 70, z), Look.SOUTH, state, Instant.EPOCH,
        )
    }

    /** Leaves no place in the whole neighbourhood; also not on the grass far below. */
    private fun flood(except: (Int, Int) -> Boolean = { _, _ -> false }) {
        for (x in -20..20) for (z in -20..20) if (!except(x, z)) {
            world.getBlockAt(x, 69, z).type = Material.WATER
        }
    }

    @Test
    fun `four appear near the centre, with their names, the first one as the builder, and no fifth ever`() {
        begin()
        looks(1)
        assertFour()
        val stored = service.colonistsOf(service.all()[0]).map { it.name }
        assertEquals(listOf("Builder ${stored[0]}") + stored.drop(1), bodies.map { it.name })
        for (body in bodies) {
            assertTrue(abs(body.start.blockX) <= 8 && abs(body.start.blockZ) <= 8, "${body.start}")
            assertEquals(70.0, body.start.y)
            assertTrue(body.name.length <= 16)
        }
        looks(600)
        assertEquals(4, bodies.size)
        assertFour()
    }

    @Test
    fun `when the hut of the lumberjack is finished the second one has another name, once, and the same body`() {
        goesUpAt(-10, -10, type = "lumberjacks_hut")
        begin()
        looks(3)
        val (builder, second) = service.colonistsOf(home).map { it.name }
        assertNull(population.withJob(home, Job.LUMBERJACK))
        service.finish(service.buildingsOf(home).single())
        val person = population.withJob(home, Job.LUMBERJACK)!!
        // Also while it works, and nobody else has it then.
        assertTrue(person.work())
        looks(1)
        assertEquals("Woodman $second", bodies[1].name)
        assertSame(bodies[1], person.body)
        assertSame(population.withJob(home, Job.BUILDER), population.builderFor(Site(home.centre, Look.SOUTH)))
        assertEquals("Builder $builder", bodies[0].name)
        looks(50)
        assertEquals(listOf(0, 1, 0, 0), bodies.map { it.renamed })
        assertEquals(0, bodies.sumOf { it.removed })
        assertTrue(Colonist.NAMES.all { ("Woodman $it").length <= 16 })
    }

    @ParameterizedTest
    @ValueSource(strings = ["on a walk", "in the way", "nobody near", "gone", "gone for good"])
    fun `the new name comes whatever the colonist does just then`(what: String) {
        goesUpAt(-10, -10, type = "lumberjacks_hut")
        begin()
        looks(3)
        val second = service.colonistsOf(home)[1].name
        val body = bodies[1]
        val site = service.buildingsOf(home).single()
        when (what) {
            "on a walk" -> body.walkTo(Location(world, 8.5, 70.0, 8.5), slowly = true)
            "in the way" -> {
                body.stuck = true
                body.at = Location(world, 0.5, 70.0, 4.5)
                service.add(site.copy(id = UUID.randomUUID(), type = "hut", corner = site.corner.copy(x = 2, z = 2))) {}
            }
            "nobody near" -> player.location = Location(world, 0.5, 70.0, 90.5)
            else -> body.at = null
        }
        service.finish(site)
        if (what == "gone") {
            looks(1)
            body.at = Location(world, 0.5, 70.0, 0.5)
        }
        looks(20)
        assertEquals("Woodman $second", present.single { it.colonist == body.colonist }.name)
        assertEquals(if (what == "in the way" || what == "gone for good") 5 else 4, bodies.size)
        assertFour()
    }

    @Test
    fun `they walk about slowly, with pauses, and stay near the centre`() {
        begin()
        looks(1)
        var before = bodies.map { it.walks.size }
        var walking = 0
        repeat(600) {
            looks(1)
            walking += bodies.count { it.walking }
            bodies.forEach { assertTrue(abs(it.at!!.x) <= 9 && abs(it.at!!.z) <= 9, "${it.at}") }
            val now = bodies.map { it.walks.size }
            assertTrue(now.zip(before).all { (a, b) -> a - b <= 1 })
            before = now
        }
        assertTrue(bodies.all { it.walks.size in 15..55 }, "${bodies.map { it.walks.size }}")
        assertTrue(bodies.all { body -> body.walks.all { it.second } && body.puts.isEmpty() })
        assertTrue(bodies.flatMap { it.walks }.distinct().size > 40)
        assertTrue(walking < 600 * 4 / 2, "$walking")
    }

    @Test
    fun `without a player near nobody appears, and who is there stands still`() {
        player.location = Location(world, 66.5, 70.0, 0.5)
        begin()
        looks(100)
        assertEquals(0, bodies.size)
        player.location = Location(world, 64.5, 70.0, 0.5)
        looks(1)
        assertFour()
        player.location = Location(world, 0.5, 70.0, 80.5)
        looks(3)
        val walks = bodies.sumOf { it.walks.size }
        bodies[1].at = null
        looks(200)
        assertEquals(walks, bodies.sumOf { it.walks.size })
        assertEquals(4, bodies.size)
    }

    @Test
    fun `an NPC is not a player who looks`() {
        player.setMetadata("NPC", FixedMetadataValue(plugin, true))
        begin()
        looks(100)
        assertEquals(0, bodies.size)
    }

    @Test
    fun `who is killed or removed comes back, and the old one is struck off first`() {
        begin()
        looks(5)
        val dead = bodies[2]
        dead.at = null
        looks(1)
        assertEquals(4, bodies.size)
        looks(1)
        assertEquals(4, bodies.size)
        assertEquals(1, dead.removed)
        looks(1)
        assertEquals(5, bodies.size)
        assertEquals(dead.colonist, bodies[4].colonist)
        assertEquals(dead.name, bodies[4].name)
        assertFour()
    }

    @Test
    fun `one that Citizens brings back with its chunk is not replaced`() {
        begin()
        looks(5)
        val here = bodies.map { it.at }
        bodies.forEach { it.at = null }
        looks(1)
        bodies.forEachIndexed { i, body -> body.at = here[i] }
        looks(50)
        assertEquals(4, bodies.size)
    }

    @Test
    fun `when nobody may appear it is tried less and less often`() {
        appears = false
        begin()
        looks(1 + 5 + 9 + 17 + 33)
        assertEquals(5 * 4, bodies.size)
        looks(65 * 3)
        assertEquals(8 * 4, bodies.size)
        assertEquals(4, present.size)
        appears = true
        looks(65)
        assertFour()
        assertTrue(present.all { it.at != null })
    }

    @Test
    fun `without Citizens nobody is there, and when it runs again they come`() {
        citizens = false
        begin()
        looks(50)
        assertEquals(0, bodies.size)
        citizens = true
        looks(64)
        assertFour()
    }

    @Test
    fun `no chunk is loaded for them`() {
        for (chunk in world.loadedChunks) world.unloadChunk(chunk)
        begin()
        looks(100)
        assertEquals(0, bodies.size)
        assertEquals(0, world.loadedChunks.size)
        load()
        looks(11)
        assertFour()
    }

    @Test
    fun `when the world goes they are struck off, and come with the world`() {
        begin()
        looks(5)
        server.removeWorld(world)
        looks(1)
        assertEquals(listOf(1, 1, 1, 1), bodies.map { it.removed })
        looks(50)
        assertEquals(4, bodies.size)
        server.addWorld(world)
        player.location = Location(world, 0.5, 70.0, 0.5)
        looks(2)
        assertEquals(8, bodies.size)
        assertFour()
    }

    @Test
    fun `they go to free ground only, never into a building`() {
        goesUpAt(2, 2)
        goesUpAt(5, -4, BuildingState.FINISHED)
        val bad = listOf(Material.WATER, Material.LAVA, Material.FIRE, Material.OAK_FENCE)
        for (x in -8..8) for (z in -8..8) when (Math.floorMod(x + 3 * z, 9)) {
            in 0..3 -> world.getBlockAt(x, 70, z).type = bad[Math.floorMod(x + 3 * z, 9)]
            // A deep hole with solid ground.
            4 -> world.getBlockAt(x, 69, z).type = Material.AIR
            // A step up.
            5 -> world.getBlockAt(x, 70, z).type = Material.STONE
        }
        walksAtAll = true
        begin()
        looks(900)
        // These bodies walk straight on, also through fire, and the nearest way out may be in a building.
        val goals = bodies.flatMap { body -> body.walks.map { it.first } + body.start + body.puts - body.refuges.toSet() }
        assertTrue(goals.size > 80)
        for (goal in goals) {
            assertEquals(Material.AIR, goal.block.type, "$goal")
            assertEquals(Material.STONE, goal.clone().subtract(0.0, 1.0, 0.0).block.type, "$goal")
            assertFalse(goal.blockX in -2..2 && goal.blockZ in 2..6, "$goal")
            assertFalse(goal.blockX in 1..5 && goal.blockZ in -4..0, "$goal")
        }
        assertTrue(goals.any { it.y == 71.0 })
    }

    @ParameterizedTest
    @ValueSource(ints = [100, 74, 66, 50])
    fun `a centre in the air or under the ground does not matter`(y: Int) {
        begin(colony(y = y))
        looks(1)
        assertFour()
        assertTrue(bodies.all { it.start.y == 70.0 }, "${bodies.map { it.start.y }}")
    }

    @Test
    fun `under a roof they are on the floor, not on the roof`() {
        for (x in -8..8) for (z in -8..8) world.getBlockAt(x, 73, z).type = Material.STONE
        begin()
        looks(1)
        assertTrue(bodies.all { it.start.y == 70.0 })
        assertFour()
    }

    @Test
    fun `without a free place nobody appears and who is there stands still, until there is one`() {
        flood()
        begin()
        looks(50)
        assertEquals(0, bodies.size)
        flood { _, _ -> true }
        for (x in -20..20) for (z in -20..20) world.getBlockAt(x, 69, z).type = Material.STONE
        looks(11)
        assertFour()
        looks(1)
        flood()
        looks(100)
        val walks = bodies.sumOf { it.walks.size }
        looks(300)
        assertEquals(walks, bodies.sumOf { it.walks.size })
        assertEquals(0, bodies.sumOf { it.puts.size })
        assertFour()
    }

    @Test
    fun `who stands where a building goes up walks out of it`() {
        goesUpAt(2, 2)
        begin()
        looks(2)
        val body = bodies[1]
        body.target = null
        body.at = Location(world, 0.5, 70.0, 4.5)
        // Also when nobody is near.
        player.location = Location(world, 0.5, 70.0, 90.5)
        looks(1)
        assertEquals(false, body.walks.last().second)
        looks(10)
        assertFalse(isInHut(body.at!!), "${body.at}")
        assertEquals(0, body.puts.size)
        assertEquals(4, bodies.size)
    }

    @Test
    fun `whose way out ends too early walks again`() {
        goesUpAt(2, 2)
        begin()
        looks(2)
        val body = bodies[1]
        player.location = Location(world, 0.5, 70.0, 90.5)
        // Stops at once.
        short = 50.0
        body.target = null
        body.at = Location(world, 0.5, 70.0, 4.5)
        looks(3)
        assertEquals(3, body.walks.count { !it.second })
        short = 0.01
        looks(4)
        assertFalse(isInHut(body.at!!))
        assertEquals(0, body.puts.size)
    }

    @Test
    fun `who does not get out is put out, and who cannot be put is taken away`() {
        walksAtAll = false
        goesUpAt(2, 2)
        begin()
        looks(2)
        val body = bodies[1]
        body.at = Location(world, 0.5, 70.0, 4.5)
        looks(5)
        assertEquals(0, body.puts.size)
        looks(1)
        assertEquals(1, body.puts.size)
        assertFalse(isInHut(body.at!!))

        looks(1)
        canBePut = false
        body.at = Location(world, 2.9, 70.0, 6.9)
        looks(8)
        assertEquals(0, body.removed)
        looks(1)
        assertEquals(1, body.removed)
        looks(1)
        assertFour()
        assertTrue(present.none { isInHut(it.at!!) })
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `who stands on what hurts leaves it at once, also at work`(atWork: Boolean) {
        begin()
        looks(2)
        val body = bodies[1]
        if (atWork) assertTrue(population.personOf(body.colonist)!!.work())
        body.target = null
        body.at = Location(world, 0.5, 70.0, 0.5)
        for (x in -1..1) for (z in -1..1) world.getBlockAt(x, 69, z).type = Material.MAGMA_BLOCK
        val walks = body.walks.size
        server.scheduler.performTicks(5)
        assertTrue(body.walks.size > walks)
        assertEquals(false, body.walks.last().second)
        server.scheduler.performTicks(15)
        assertFalse(body.at!!.hurts(), "${body.at}")
        assertEquals(0, body.puts.size)
        // Once it is out it gets a new way, to where nothing beside it hurts, and then nobody sends it any more.
        assertEquals(body.refuges.size + 1, body.walks.size - walks)
        assertNull(body.walks.last().first.harmBeside())
        assertEquals(body.refuges, body.ways)
        val last = body.walks.size
        server.scheduler.performTicks(5)
        assertEquals(last, body.walks.size)
    }

    @Test
    fun `out of what hurts it goes only to the next place without, and not on through more of it`() {
        begin()
        looks(2)
        val body = bodies[1]
        body.target = null
        body.at = Location(world, 0.1, 70.0, 0.5)
        // Two fields of it with a gap of one block, and behind them nothing hurts.
        for (x in -7..3) for (z in -7..7) if (x != 1) world.getBlockAt(x, 69, z).type = Material.MAGMA_BLOCK
        server.scheduler.performTicks(5)
        assertEquals(1, body.refuges.last().blockX)
        assertFalse(body.refuges.last().hurts())
    }

    @Test
    fun `nobody appears or is put beside what hurts, also when there is no other place`() {
        for (x in -20..20) for (z in -20..20) if (x % 2 == 0) world.getBlockAt(x, 69, z).type = Material.MAGMA_BLOCK
        begin()
        looks(60)
        assertEquals(0, bodies.size)
    }

    @Test
    fun `who does not get out on foot is put out after a second, and out of lava at once`() {
        begin()
        looks(2)
        walksAtAll = false
        val (_, slow, burns) = bodies
        listOf(slow, burns).forEach { it.target = null }
        slow.at = Location(world, 0.5, 70.0, 0.5)
        burns.at = Location(world, 8.5, 70.0, 8.5)
        world.getBlockAt(0, 69, 0).type = Material.MAGMA_BLOCK
        world.getBlockAt(8, 70, 8).type = Material.LAVA
        server.scheduler.performTicks(5)
        assertEquals(0 to 1, slow.puts.size to burns.puts.size)
        server.scheduler.performTicks(20)
        assertEquals(1 to 1, slow.puts.size to burns.puts.size)
        assertFalse(slow.at!!.hurts() || burns.at!!.hurts())
    }

    @Test
    fun `nobody strolls to a place beside what hurts, or appears there`() {
        for (x in -20..20) for (z in -20..20) if (x < 1 && x % 2 == 0) world.getBlockAt(x, 69, z).type = Material.MAGMA_BLOCK
        begin()
        looks(300)
        assertFour()
        assertTrue(bodies.all { body -> body.start.x > 2 && body.walks.all { it.first.x > 2 } })
    }

    @Test
    fun `a body knows when it flees`() {
        var priority: Int? = null
        activities = listOf(Activity.FLEE, Activity.SLEEP).map {
            object : Activity {
                override val what = "is away"
                override val priority = it
                override fun wants(who: Colonist, colony: Colony, world: World) = priority == it
                override fun look(who: Colonist, body: Body?, world: World) = true
            }
        }
        begin()
        looks(2)
        for ((now, flees) in listOf(null to false, Activity.FLEE to true, Activity.SLEEP to false, null to false)) {
            priority = now
            looks(1)
            assertEquals(List(4) { flees }, bodies.map { it.flees })
        }
    }

    @Test
    fun `a finished building sends nobody away`() {
        goesUpAt(2, 2, BuildingState.FINISHED)
        walksAtAll = false
        begin()
        looks(2)
        bodies[1].at = Location(world, 0.5, 70.0, 4.5)
        looks(9)
        assertEquals(0, bodies[1].removed + bodies[1].puts.size)
    }

    @Test
    fun `who gets nowhere five times is put at a free place`() {
        walksAtAll = false
        begin()
        looks(1)
        val body = bodies[3]
        // No place is near it.
        flood { x, _ -> x < 0 }
        body.at = Location(world, 8.5, 70.0, 0.5)
        while (body.puts.isEmpty()) {
            looks(1)
            assertTrue(body.walks.size <= 5)
        }
        assertEquals(5, body.walks.size)
        looks(5)
        assertEquals(1, body.puts.size)
    }

    @Test
    fun `whose strolls end too early, but somewhere else, goes on strolling`() {
        short = 2.9
        begin()
        looks(1500)
        assertTrue(bodies.sumOf { it.walks.size } > 60)
        val far = bodies.flatMap { it.puts }
        assertTrue(far.size <= 2, "$far")
    }

    @Test
    fun `who is far away walks back, and is put there when there is no way`() {
        begin()
        looks(1)
        bodies[0].at = Location(world, 30.5, 70.0, 0.5)
        bodies[0].target = null
        looks(80)
        assertTrue(abs(bodies[0].at!!.x) < 10, "${bodies[0].at}")
        assertEquals(0, bodies[0].puts.size)
        assertEquals(false, bodies[0].walks[0].second)

        walksAtAll = false
        bodies[1].at = Location(world, 30.5, 70.0, 0.5)
        bodies[1].target = null
        looks(45)
        assertTrue(abs(bodies[1].at!!.x) < 10, "${bodies[1].at}")
        assertEquals(1, bodies[1].puts.size)
    }

    @Test
    fun `an error with one of them is logged once, the others go on, and it is tried again`() {
        begin()
        looks(1)
        broken = bodies[1].name
        looks(200)
        assertEquals(1, log.count { it.level == Level.WARNING && "A colonist cannot be shown" in it.message })
        assertTrue(bodies.count { it.name == broken } in 2..4)
        assertTrue(bodies.filter { it.name != broken }.all { it.walks.isNotEmpty() && it.removed == 0 })
        broken = null
        looks(61)
        assertFour()
    }

    @Test
    fun `at the end all are removed, also when one of them fails`() {
        begin()
        looks(1)
        broken = bodies[0].name
        population.close()
        assertEquals(listOf(1, 1, 1, 1), bodies.map { it.removed })
    }

    @Test
    fun `who is at work is left alone, then rests, and after the job goes at once`() {
        begin()
        looks(1)
        val hut = Blueprints.HUT
        val person = population.builderFor(Site.inFrontOf(player, hut))!!
        assertSame(bodies[0], person.body)
        person.work()
        bodies[0].at = Location(world, 30.5, 70.0, 0.5)
        looks(100)
        person.rest()
        looks(9)
        assertEquals(0, bodies[0].walks.size)
        looks(1)
        assertEquals(1, bodies[0].walks.size)

        person.work()
        person.leaveWork()
        looks(50)
        assertEquals(1, bodies[0].walks.size)
        person.rest()
        person.leaveWork()
        looks(1)
        assertEquals(2, bodies[0].walks.size)
    }

    @Test
    fun `each colony has its own builder`() {
        val other = colony(x = 1000, owner = UUID.randomUUID(), name = "Beta")
        begin(colony(), other)
        val here = Site.inFrontOf(player, Blueprints.HUT)
        player.location = Location(world, 1000.5, 70.0, 0.5)
        val there = Site.inFrontOf(player, Blueprints.HUT)
        assertNotSame(population.builderFor(here), population.builderFor(there))
        assertSame(population.builderFor(here), population.builderFor(here))
        player.location = Location(world, 5000.5, 70.0, 0.5)
        assertNull(population.builderFor(Site.inFrontOf(player, Blueprints.HUT)))
    }

    @Test
    fun `the builder builds the hut, no fifth body comes, and nobody is built in or in the way for good`() {
        begin()
        looks(3)
        // Everybody stands where the hut goes up.
        bodies.forEach {
            it.target = null
            it.at = Location(world, 0.5, 70.0, 4.5)
        }
        var placed = 0
        onPlace {
            placed++
            assertFalse(isInHut(bodies[0].at!!))
        }
        builds.order(server, player, service.all()[0])
        server.scheduler.performTicks(74 * 120)
        assertEquals("Your hut is finished.", said())
        assertEquals(74, placed)
        assertEquals(4, bodies.size)
        assertTrue(bodies[0].walks.count { !it.second } > 20)
        looks(60)
        assertTrue(abs(bodies[0].at!!.x) <= 10 && abs(bodies[0].at!!.z) <= 10)
        assertTrue(bodies[0].walks.last().second)
        assertFour()
    }

    @Test
    fun `a job breaks a stroll off at once`() {
        begin()
        looks(1)
        builds.order(server, player, service.all()[0])
        bodies[0].walkTo(Location(world, -19.5, 70.0, -19.5), slowly = true)
        server.scheduler.performTicks(45)
        assertFalse(bodies[0].walks.last().second)
    }

    @Test
    fun `two jobs one after the other, the first one cancelled, have the same builder`() {
        begin()
        val colony = service.all()[0]
        // At once: before anybody has appeared.
        builds.order(server, player, colony)
        server.scheduler.performTicks(300)
        builds.cancel(colony)
        val deadline = System.nanoTime() + 20_000_000_000
        while (service.buildingsOf(colony).isNotEmpty()) {
            check(System.nanoTime() < deadline) { "the hut is not cancelled" }
            server.scheduler.performOneTick()
            Thread.onSpinWait()
        }
        said()
        player.location = Location(world, 0.5, 70.0, 0.5, 180f, 0f)
        server.scheduler.performTicks(30)
        builds.order(server, player, colony)
        server.scheduler.performTicks(74 * 120)
        assertEquals("Your hut is finished.", generateSequence { said() }.last())
        assertFour()
        assertEquals(4, bodies.size)
    }

    @Test
    fun `while the job waits the builder walks about, and goes on when it can`() {
        begin()
        looks(1)
        builds.order(server, player, service.all()[0])
        server.scheduler.performTicks(300)
        var refuses = true
        var placed = 0
        onPlace {
            it.isCancelled = refuses
            if (!refuses) placed++
        }
        server.scheduler.performTicks(2400)
        assertTrue(bodies[0].walks.any { it.second })
        refuses = false
        server.scheduler.performTicks(1500)
        assertTrue(placed > 3, "$placed")
        assertEquals(4, bodies.size)
    }

    @Test
    fun `two jobs at once, as after a crash, go up one after the other with the same builder`() {
        goesUpAt(2, 2)
        goesUpAt(-6, 2)
        begin()
        looks(1)
        builds.resume()
        server.scheduler.performTicks(74 * 150)
        assertEquals(
            listOf(
                "The hut #2 waits: the builder is building the hut #1 first. Work goes on by itself as soon as possible.",
                "Your hut #1 is finished.",
                "Your hut #2 is finished.",
            ),
            generateSequence { said() }.toList(),
        )
        assertEquals(4, bodies.size)
        assertEquals(0, bodies.sumOf { it.removed })
        assertEquals(0, log.count { it.level == Level.WARNING })
    }

    @Test
    fun `colonists in the place of a paid step only hold it up, and each step takes one item in the end`() {
        val hut = Blueprints.BUILDERS_HUT
        goesUpAt(2, 2, type = hut.name)
        val site = storage.buildings.single().site
        val place = world.blockAt(site.at(hut.core!!.cell)).apply { type = Material.CHEST }
        val chest = { (place.getState(false) as Chest).blockInventory }
        val cost = hut.steps.filter { it !== hut.core }.groupingBy { it.item }.eachCount()
        for ((item, count) in cost) chest().addItem(ItemStack.of(Material.matchMaterial(item)!!, count + 2))
        fun contents() = chest().contents.filterNotNull().groupBy { it.type.key.key }.mapValues { (_, all) -> all.sumOf { it.amount } }
        val full = contents()

        begin()
        looks(2)
        // All but the builder, in the first place that is paid.
        val first = world.blockAt(site.at(hut.steps.first { it !== hut.core }.cell))
        for (body in bodies.drop(1)) {
            body.stuck = true
            body.target = null
            body.at = first.location.add(0.5, 0.0, 0.5)
            body.shadow = world.spawn(body.at!!, Sheep::class.java).apply { setMetadata("NPC", FixedMetadataValue(plugin, true)) }
        }
        builds.resume()
        looks(7)
        assertTrue("in the way at ${first.x}, ${first.y}, ${first.z}" in said()!!)
        assertEquals(Material.AIR, first.type)
        assertEquals(full, contents())

        server.scheduler.performTicks(75 * 120)
        assertEquals("Your Builder's Hut is finished.", generateSequence { said() }.last())
        assertEquals(cost.mapValues { 2 }, contents())
        assertEquals(0, bodies[0].removed)
        assertFour()
    }

    @Test
    fun `while the chest is empty the builder walks about, and it comes when there is something`() {
        val hut = Blueprints.BUILDERS_HUT
        goesUpAt(2, 2, type = hut.name)
        val site = storage.buildings.single().site
        val place = world.blockAt(site.at(hut.core!!.cell)).apply { type = Material.CHEST }
        begin()
        looks(1)
        builds.resume()
        looks(120)
        assertTrue(bodies[0].walks.any { it.second })
        val step = hut.steps.first { it !== hut.core }
        (place.getState(false) as Chest).blockInventory.addItem(ItemStack.of(Material.matchMaterial(step.item)!!))
        looks(20)
        assertFalse(world.blockAt(site.at(step.cell)).type.isAir)
        assertTrue((place.getState(false) as Chest).blockInventory.isEmpty)
        assertEquals(4, bodies.size)
    }

    private fun isInHut(at: Location) = at.x > -2.3 && at.x < 3.3 && at.z > 1.7 && at.z < 7.3

    private fun onPlace(work: (BlockPlaceEvent) -> Unit) = server.pluginManager.registerEvents(
        object : Listener {
            @EventHandler
            fun on(event: BlockPlaceEvent) = work(event)
        },
        plugin,
    )

    private fun said(): String? =
        player.nextComponentMessage()?.let(PlainTextComponentSerializer.plainText()::serialize)
}
