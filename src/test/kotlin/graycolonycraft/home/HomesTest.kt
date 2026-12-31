package graycolonycraft.home

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.BELOW
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.BodyRegistry
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.building.Part
import graycolonycraft.building.Piece
import graycolonycraft.building.Side
import graycolonycraft.building.blockAt
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.StoreResult
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Features
import graycolonycraft.npc.Population
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.data.type.Bed
import org.bukkit.block.data.type.Door
import org.bukkit.entity.Pose
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import kotlin.math.roundToInt

private const val COTTAGE = "cottage"
private const val NIGHT = 13000L
private const val DAY = 1000L

/** One room with 2 beds behind a door; at level 2 two more beds on a floor that nobody can walk to. Its door is at x = 3, z = 1. */
private object Cottage : Feature {
    private val legend = mapOf(
        'c' to Piece(Part("cobblestone")),
        'w' to Piece(Part("oak_planks")),
        's' to Piece(Part("cobblestone_stairs", mapOf("half" to "bottom", "shape" to "straight"), Side.AWAY)),
        'C' to Piece(Part("chest", mapOf("type" to "single"), Side.TOWARDS)),
        'D' to Piece(
            mapOf(
                Cell(0, 0, 0) to Part("oak_door", mapOf("half" to "lower", "hinge" to "left"), Side.AWAY),
                Cell(0, 1, 0) to Part("oak_door", mapOf("half" to "upper", "hinge" to "left"), Side.AWAY),
            ),
            heldBy = BELOW,
        ),
        'b' to Piece(
            mapOf(
                Cell(0, 0, 0) to Part("white_bed", mapOf("part" to "foot"), Side.AWAY),
                Cell(0, 0, 1) to Part("white_bed", mapOf("part" to "head"), Side.AWAY),
            ),
        ),
    )
    private val low = listOf(
        listOf(".C.s...", "ccccccc", "ccccccc", "ccccccc", "ccccccc", "ccccccc", "ccccccc"),
        listOf(".......", "wwwDwww", "w.....w", "wb...bw", "w.....w", "w.....w", "wwwwwww"),
        listOf(".......", "www.www", "w.....w", "w.....w", "w.....w", "w.....w", "wwwwwww"),
        listOf(".......", "wwwwwww", "wwwwwww", "wwwwwww", "wwwwwww", "wwwwwww", "wwwwwww"),
    )
    private val high = listOf(
        listOf(".......", "wwwwwww", "w.....w", "wb...bw", "w.....w", "w.....w", "wwwwwww"),
        listOf(".......", "wwwwwww", "w.....w", "w.....w", "w.....w", "w.....w", "wwwwwww"),
        listOf(".......", "wwwwwww", "wwwwwww", "wwwwwww", "wwwwwww", "wwwwwww", "wwwwwww"),
    )
    override val designs = listOf(Blueprint(COTTAGE, low, legend, "Cottage", 'C'), Blueprint(COTTAGE, low + high, legend, "Cottage", 'C', level = 2))
    override val most = mapOf(COTTAGE to 8)
}

/** Colonists and their homes, with bodies that are fakes: they stop at a wall and at a closed door. The centre is 6 blocks before the doors. */
internal class HomesTest {
    private inner class FakeBody(val who: Colonist, start: Location) : Body {
        var at: Location? = start.clone()
        var target: Location? = null
        var bed: Location? = null

        init {
            registry.add(who.id)
        }

        override val location get() = at?.clone()
        override val walking get() = target != null

        override fun walkTo(place: Location, slowly: Boolean) {
            check(bed == null) { "it walks in its sleep" }
            target = place.clone()
        }

        override fun putAt(place: Location) {
            check(bed == null) { "it is moved in its sleep" }
            assertFalse(isWall(place), "$place is in a wall")
            target = null
            at = place.clone()
            puts++
        }

        override fun sleepIn(bed: Location) {
            target = null
            this.bed = bed.clone()
            at = bed.clone().add(0.0, 0.5, 0.0)
            mark(bed, true)
        }

        /** As the game may do it after a crash, the mark stays. */
        override fun getUp() {
            bed = null
        }

        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit

        override fun remove() {
            registry.remove(who.id)
            at = null
            target = null
        }

        fun tick() {
            val to = target ?: return
            val here = at ?: return
            val way = to.toVector().subtract(here.toVector())
            val next = here.clone().add(way.clone().multiply(minOf(0.25, way.length()) / way.length().coerceAtLeast(0.001)))
            if (way.length() < 0.01 || isWall(next)) target = null else at = next
        }
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var homes: Homes
    private lateinit var people: Population
    private val storage = MemoryStorage()
    private val registry = BodyRegistry()
    private val bodies = mutableListOf<FakeBody>()
    private var puts = 0
    private val colony by lazy { Colony(UUID.randomUUID(), player.uniqueId, "Alpha", at(3, 70, -6), 1, Instant.EPOCH) }

    @BeforeEach
    fun start() {
        Features.use(Features.standard + Cottage)
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        world = WorldMock(Material.GRASS_BLOCK, 69)
        server.addWorld(world)
        for (x in -3..3) for (z in -3..3) world.loadChunk(x, z)
        player = server.addPlayer()
        player.location = Location(world, 3.5, 70.0, -12.5)
        world.time = DAY
        storage.stored += colony
    }

    @AfterEach
    fun stop() {
        try {
            service.close()
        } finally {
            MockBukkit.unmock()
            Features.use(Features.standard)
        }
        registry.assertNoError()
    }

    private fun begin() {
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        startHomes()
    }

    private fun startHomes() {
        homes = Homes(plugin, service, COTTAGE)
        people = Population(plugin, service, { homes.activities }) { who, _, place -> FakeBody(who, place).also { bodies += it } }
        people.start()
        server.scheduler.runTaskTimer(plugin, Runnable { bodies.forEach { it.tick() } }, 1, 1)
    }

    /** Of the plugin; the world stays. */
    private fun stopAll() {
        homes.close()
        people.close()
        server.scheduler.cancelTasks(plugin)
        server.scheduler.performTicks(5)
    }

    private fun at(x: Int, y: Int, z: Int) = BlockPosition(world.key.toString(), x, y, z)

    /** Stands from [x] on to the east. Who looks south has the left of a design in the east, so the first bed is at x + 5 and the second at x + 1. */
    private fun cottage(x: Int = 0, level: Int = 1, state: BuildingState = BuildingState.FINISHED) =
        stands(COTTAGE, x, level, state).also { storage.buildings += it }

    private fun stands(type: String, x: Int, level: Int, state: BuildingState): Building {
        val building = Building(UUID.randomUUID(), colony.id, type, level, at(x + 6, 70, 0), Look.SOUTH, state, Instant.EPOCH)
        for ((cell, part) in Blueprints.of(type, level)!!.parts) {
            val block = world.blockAt(building.site.at(cell))
            // The mock does not know the states of every block.
            if (part.block.endsWith("_bed") || part.block.endsWith("_door")) {
                block.setBlockData(Bukkit.createBlockData(building.site.blockString(part)), false)
            } else {
                block.type = Material.matchMaterial(part.block)!!
            }
        }
        return building
    }

    private fun isWall(place: Location): Boolean = listOf(0, 1).any {
        val block = world.getBlockAt(place.blockX, place.y.roundToInt() + it, place.blockZ)
        block.type.isSolid && (block.blockData as? Door)?.isOpen != true
    }

    private fun mark(place: Location, occupied: Boolean) {
        val block = place.block
        val data = block.blockData as? Bed ?: return
        block.setBlockData(data.apply { isOccupied = occupied }, false)
    }

    private fun isMarked(x: Int, y: Int = 71) = (world.getBlockAt(x, y, 4).blockData as Bed).isOccupied
    private fun isOpen(x: Int = 3) = listOf(71, 72).map { (world.getBlockAt(x, it, 1).blockData as Door).isOpen }.distinct().single()
    private val folk get() = service.colonistsOf(colony)
    private fun homeOf(who: Colonist) = service.lifeOf(who).home
    private fun bodyOf(who: Colonist) = bodies.last { it.who.id == who.id }
    private fun beds() = folk.map { who -> bodyOf(who).bed?.let { Triple(it.blockX, it.blockY, it.blockZ) } }
    private fun seconds(count: Int) = server.scheduler.performTicks(count * 20L)

    private fun until(what: String, most: Int = 90, done: () -> Boolean) {
        repeat(most) {
            if (done()) return
            seconds(1)
        }
        assertTrue(done(), "$what: ${folk.map { homes.about(it) }}")
    }

    private fun toBed(count: Int = 2) {
        seconds(5)
        world.time = NIGHT
        until("$count sleep") { beds().filterNotNull().size == count }
    }

    @Test
    fun `the oldest get the beds, it is stored, and the owner reads how many are missing`() {
        val home = cottage()
        begin()
        seconds(2)
        assertEquals(listOf(home.id, home.id, null, null), folk.map(::homeOf))
        assertEquals("2 of 2 beds taken", homes.stateOf(home))
        assertEquals(Beds(all = 2, free = 0), service.bedsOf(colony, COTTAGE))
        assertEquals(
            listOf("Beds: 2 for 4 colonists, 2 missing. Craft a Residence, a chest with eight wool around it, and use it in your claim."),
            homes.info(colony),
        )
        assertEquals(listOf("Has no bed"), homes.about(folk[2]))
        service.close()
        assertEquals(listOf(home.id, home.id, null, null), folk.map { storage.lives[it.id]?.home })
    }

    @Test
    fun `a home under construction has no beds, and while it is upgraded those of the lower level count`() {
        cottage(state = BuildingState.UNDER_CONSTRUCTION)
        begin()
        seconds(2)
        assertEquals(Beds(0, 0), service.bedsOf(colony, COTTAGE))
        assertEquals(List(4) { null }, folk.map(::homeOf))
        stopAll()
        service.close()
        storage.buildings.clear()
        val home = cottage(level = 2, state = BuildingState.UNDER_CONSTRUCTION)
        begin()
        seconds(2)
        assertEquals(Beds(2, 0), service.bedsOf(colony, COTTAGE))
        service.finish(home)
        seconds(2)
        assertEquals(List(4) { home.id }, folk.map(::homeOf))
        assertEquals(listOf("Beds: 4 for 4 colonists"), homes.info(colony))
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 2, 3, 4, 5])
    fun `in the real residence there is a place before and behind the door and beside every bed`(level: Int) {
        begin()
        val building = stands(HomeFeature.RESIDENCE, 0, level, BuildingState.FINISHED)
        val house = House(building, building.blueprint!!)
        assertEquals(level, house.beds.size)
        val before = house.beforeDoor(world)!!
        val behind = house.behindDoor(world)!!
        assertFalse(house.holds(before) && house.holds(behind) && before == behind)
        for (bed in house.beds) {
            assertTrue(house.isFree(world, bed))
            val beside = house.beside(world, bed)!!
            assertTrue(house.holds(beside))
            assertEquals(bed.foot.y, beside.blockY, "$bed")
        }
    }

    @Test
    fun `free beds are those that are left when everybody has one`() {
        cottage(level = 2)
        cottage(x = 10)
        begin()
        assertEquals(Beds(all = 6, free = 2), service.bedsOf(colony, COTTAGE))
        seconds(2)
        assertEquals(Beds(all = 6, free = 2), service.bedsOf(colony, COTTAGE))
    }

    @Test
    fun `a home that goes frees its beds, and who lived there gets another one`() {
        val first = cottage()
        val second = cottage(x = 10)
        begin()
        seconds(2)
        assertEquals(listOf(first.id, first.id, second.id, second.id), folk.map(::homeOf))
        var result: StoreResult? = null
        service.remove(second) { result = it }
        repeat(200) { if (result == null) { Thread.sleep(5); seconds(1) } }
        assertEquals(StoreResult.STORED, result)
        seconds(2)
        assertEquals(listOf(first.id, first.id, null, null), folk.map(::homeOf))
    }

    @Test
    fun `in the evening they walk through the door and lie down, each in its bed, and the door is closed behind them`() {
        cottage()
        begin()
        toBed()
        assertEquals(listOf(Triple(5, 71, 4), Triple(1, 71, 4), null, null), beds())
        seconds(3)
        assertFalse(isOpen())
        assertEquals("Sleeps in its bed", homes.about(folk[0]).last())
        seconds(120)
        assertEquals(listOf(Triple(5, 71, 4), Triple(1, 71, 4), null, null), beds())
        assertEquals(4, bodies.size)
    }

    @Test
    fun `in the morning they get up, come out through the door, and it is closed again`() {
        cottage()
        begin()
        toBed()
        world.time = DAY
        seconds(2)
        assertEquals(List(4) { null }, beds())
        assertFalse(isMarked(1) || isMarked(5))
        assertTrue(isOpen())
        until("they are out", 400) { folk.all { bodyOf(it).at!!.z < 0.5 } }
        until("the door is closed", 60) { !isOpen() }
    }

    @Test
    fun `a door that somebody has closed is opened again, and one of iron only means that they are put inside`() {
        cottage()
        begin()
        for ((y, half) in listOf(71 to "lower", 72 to "upper")) {
            world.getBlockAt(3, y, 1).setBlockData(Bukkit.createBlockData("minecraft:iron_door[half=$half,facing=south]"), false)
        }
        toBed()
        assertFalse(isOpen())
        world.time = DAY
        until("they are out", 400) { folk.all { bodyOf(it).at!!.z < 0.5 } }
    }

    @Test
    fun `who sleeps upstairs is put there, and stands behind the door in the morning`() {
        cottage(level = 2)
        begin()
        toBed(4)
        assertEquals(listOf(71, 71, 74, 74), beds().map { it!!.second })
        world.time = DAY
        until("they are awake", 3) { beds().all { it == null } }
        assertTrue(folk.all { bodyOf(it).at!!.y < 72 })
    }

    @Test
    fun `without its bed it sleeps on the floor beside it, also when the bed breaks under it`() {
        cottage()
        begin()
        listOf(3, 4).forEach { world.getBlockAt(5, 71, it).type = Material.AIR }
        toBed()
        assertEquals(Triple(1, 71, 4), beds()[1])
        val floor = beds()[0]!!
        assertEquals("Sleeps on the floor: its bed is broken, or somebody else lies in it", homes.about(folk[0]).last())
        assertTrue(world.getBlockAt(floor.first, floor.second, floor.third).isEmpty)
        listOf(3, 4).forEach { world.getBlockAt(1, 71, it).type = Material.AIR }
        until("it lies beside it") { beds()[1].let { it != null && it != Triple(1, 71, 4) } }
        world.time = DAY
        seconds(2)
        assertEquals(List(4) { null }, beds())
    }

    @Test
    fun `it leaves its bed to a player who lies in it, and his mark stays`() {
        cottage()
        begin()
        player.location = Location(world, 1.5, 71.6, 4.5)
        player.pose = Pose.SLEEPING
        mark(player.location, true)
        toBed()
        assertFalse(Triple(1, 71, 4) in beds())
        seconds(5)
        assertTrue(isMarked(1))
    }

    @Test
    fun `the door is not closed on a player who stands in it`() {
        cottage()
        begin()
        toBed()
        player.location = Location(world, 3.5, 71.0, 1.5)
        world.time = DAY
        val out = mutableSetOf<UUID>()
        until("each has been out", 400) { folk.filter { bodyOf(it).at!!.z < -3 }.mapTo(out) { it.id }.size == folk.size }
        seconds(3)
        assertTrue(isOpen())
        player.location = Location(world, 3.5, 70.0, -12.5)
        seconds(2)
        assertFalse(isOpen())
    }

    @Test
    fun `who gets a home that is not loaded does not stay in the bed of the one before`() {
        cottage()
        val far = cottage(x = 100)
        for (x in 5..7) for (z in -1..1) world.unloadChunk(x, z)
        begin()
        toBed()
        val first = folk[0]
        assertNotNull(bodyOf(first).bed)
        service.change(first) { it.copy(home = far.id) }
        seconds(2)
        assertEquals(far.id, homeOf(first))
        assertNull(bodyOf(first).bed)
        assertFalse(world.isChunkLoaded(6, 0))
    }

    @Test
    fun `a bed that is still marked after a crash can be used again`() {
        cottage()
        mark(Location(world, 1.5, 71.0, 4.5), true)
        begin()
        seconds(2)
        assertFalse(isMarked(1))
    }

    @Test
    fun `at a stop at night nobody stays in a bed, and after the start they go to bed again`() {
        cottage()
        begin()
        toBed()
        homes.close()
        assertEquals(List(4) { null }, beds())
        assertFalse(isMarked(1) || isMarked(5))
        stopAll()
        startHomes()
        until("they sleep again") { beds().filterNotNull().size == 2 }
        assertEquals(8, bodies.size)
    }

    internal enum class Turn { MORNING, HOME_GONE, HOME_UNFINISHED }

    @ParameterizedTest
    @EnumSource(Turn::class)
    fun `whatever ends the night, on the way or in bed, nobody is stuck`(turn: Turn) {
        val home = cottage()
        begin()
        seconds(5)
        world.time = NIGHT
        until("one lies, or is nearly there") { bodies.any { it.bed != null } }
        when (turn) {
            Turn.MORNING -> world.time = DAY
            Turn.HOME_GONE -> {
                var gone = false
                service.remove(home) { gone = true }
                repeat(200) { if (!gone) { Thread.sleep(5); server.scheduler.performTicks(1) } }
            }
            Turn.HOME_UNFINISHED -> {
                var done = false
                service.replace(home.copy(state = BuildingState.UNDER_CONSTRUCTION)) { done = true }
                repeat(200) { if (!done) { Thread.sleep(5); server.scheduler.performTicks(1) } }
            }
        }
        seconds(2)
        assertEquals(List(4) { null }, beds())
        until("they are out", 400) { folk.all { bodyOf(it).at!!.z < 0.5 } }
    }

    @Test
    fun `who loses its body in bed gets another one and lies down again`() {
        cottage()
        begin()
        toBed()
        val first = folk[0]
        people.personOf(first)!!.vanish()
        until("it sleeps again") { bodies.size == 5 && bodyOf(first).bed != null }
        assertNull(beds()[2])
    }
}
