package graycolonycraft.life

import com.destroystokyo.paper.entity.Pathfinder
import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.BodyRegistry
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Stores
import graycolonycraft.building.blockAt
import graycolonycraft.building.isBeside
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.farm.FarmFeature
import graycolonycraft.farm.fieldOf
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.food.FoodFeature
import graycolonycraft.home.HomeFeature
import graycolonycraft.home.Homes
import graycolonycraft.home.House
import graycolonycraft.home.bedsOf
import graycolonycraft.mine.MineFeature
import graycolonycraft.mine.Shaft
import graycolonycraft.npc.Population
import org.bukkit.Bukkit
import org.bukkit.GameRules
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Container
import org.bukkit.block.data.type.Door
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.boat.OakBoat
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.entity.ZombieMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.lang.reflect.Proxy
import java.time.Instant
import java.util.UUID
import kotlin.math.roundToInt

private const val WET = "is not working, because it is raining or snowing"
private const val DARK = "is not working, because it is night"
private const val MONSTER = "is hiding, because there is a monster nearby"

/** Four colonists around 0, 70, 8, who go behind a door from the weather, the night and monsters. Their bodies are fakes that stop at a wall and at a closed door. */
internal class ShelterTest {
    private inner class FakeBody(private val who: UUID, start: Location) : Body {
        var at: Location? = start.clone()
        private var target: Location? = null
        private var steps = ArrayDeque<Location>()
        var puts = 0
        private val entity = PlayerMock(server, "Body${bodies.size}")

        init {
            registry.add(who)
        }

        override val being: LivingEntity? get() = at?.let { entity.apply { location = it.clone() } }
        override val location get() = at?.clone()
        override val walking get() = target != null

        override fun walkTo(place: Location, slowly: Boolean) {
            steps = if (findsWays) ArrayDeque(pathTo(at ?: return, place)) else ArrayDeque()
            target = if (findsWays) steps.removeFirstOrNull() else place.clone()
        }

        override fun putAt(place: Location) {
            // A step on a ladder is shorter.
            if (at?.let { it.distance(place) < 1.5 } != true) puts++
            steps.clear()
            target = null
            at = place.clone()
        }

        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit

        override fun remove() {
            registry.remove(who)
            at = null
            target = null
        }

        fun tick() {
            val to = target ?: return
            val here = at ?: return
            val way = to.toVector().subtract(here.toVector())
            val next = here.clone().add(way.clone().multiply(minOf(0.25, way.length()) / way.length().coerceAtLeast(0.001)))
            if (isWall(next)) steps.clear()
            if (way.length() < 0.01 || isWall(next)) target = steps.removeFirstOrNull() else at = next
        }
    }

    /** It stands still, and sees everybody or nobody. */
    private inner class Foe(x: Double, z: Double, y: Double = 70.0) : ZombieMock(server, UUID.randomUUID()) {
        var sees = true
        var boat: Entity? = null

        init {
            location = Location(this@ShelterTest.world, x, y, z)
            this@ShelterTest.world.addEntity(this)
        }

        /** Whether it can walk anywhere, and where it has looked for a way to. */
        var isFree = false
        var reaches: (Location) -> Boolean = { isFree }
        val asked = mutableListOf<Location>()

        override fun hasLineOfSight(other: Entity) = sees
        override fun getVehicle(): Entity? = boat

        override fun getPathfinder(): Pathfinder = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Pathfinder::class.java)) { _, method, args ->
            check(method.name == "findPath") { method.name }
            asked += args[0] as Location
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Pathfinder.PathResult::class.java)) { _, _, _ -> reaches(asked.last()) }
        } as Pathfinder
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var people: Population
    private lateinit var shared: Shared
    private lateinit var home: Colony
    private lateinit var shelter: Running
    private var running: List<Running> = emptyList()
    private val storage = MemoryStorage()
    private val registry = BodyRegistry()
    private val bodies = mutableListOf<FakeBody>()
    private var humidity = 0.4
    private var onDuty: Colonist? = null

    /** They find their way from block to block, and doors and ladders are led to, as in the game. */
    private var findsWays = false

    private fun pathTo(from: Location, to: Location): List<Location> {
        fun Location.key() = Triple(blockX, y.roundToInt(), blockZ)
        fun place(at: Triple<Int, Int, Int>) = Location(world, at.first + 0.5, at.second.toDouble(), at.third + 0.5)
        val before = HashMap<Triple<Int, Int, Int>, Triple<Int, Int, Int>?>().apply { put(from.key(), null) }
        val next = ArrayDeque(listOf(from.key()))
        while (next.isNotEmpty() && before.size < 4000) {
            val at = next.removeFirst()
            if (at == to.key()) break
            for ((x, z) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) for (y in -1..1) {
                val there = Triple(at.first + x, at.second + y, at.third + z)
                if (there !in before && !isWall(place(there)) && world.getBlockAt(there.first, there.second - 1, there.third).type.isSolid) {
                    before[there] = at
                    next += there
                }
            }
        }
        return generateSequence(before.keys.minBy { place(it).distanceSquared(to) }) { before[it] }.toList().asReversed().drop(1).map(::place)
    }

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        // Its own crews know nothing of the buildings here, and would take them for gone.
        server.scheduler.cancelTasks(plugin)
        world = object : WorldMock(Material.GRASS_BLOCK, 69) {
            override fun save() = Unit
            override fun getHumidity(x: Int, y: Int, z: Int) = humidity
        }
        server.addWorld(world)
        for (x in -4..7) for (z in -4..4) world.loadChunk(x, z)
        player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 5.5)
        home = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", at(0, 8), 1, Instant.EPOCH)
        storage.stored += home
    }

    private fun begin(more: (Shared) -> List<Running> = { emptyList() }) {
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        people = Population(plugin, service, { running.flatMap { it.activities } }) { who, _, place ->
            FakeBody(who.id, place).also { bodies += it }.let { if (findsWays) shared.entrances.guided(it).also { guide -> guided[guide] = it } else it }
        }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }) { _, _, _ -> InstantBuilder }, Stores(service), people, { running }) { _, _ -> }
        shelter = Shelter(shared)
        val guards = object : Running {
            override fun onDuty(who: Colonist) = who.id == onDuty?.id
        }
        running = listOf(guards, shelter) + more(shared)
        server.scheduler.runTaskTimer(plugin, Runnable { bodies.forEach { it.tick() } }, 1, 1)
        people.start()
        seconds(4)
        assertTrue(all.all { bodyOf(it)?.at != null })
    }

    @AfterEach
    fun stop() {
        try {
            if (::service.isInitialized) service.close()
        } finally {
            MockBukkit.unmock()
        }
        registry.assertNoError()
    }

    private fun at(x: Int, z: Int) = BlockPosition(world.key.toString(), x, 70, z)

    private fun building(type: String, x: Int, z: Int, state: BuildingState = BuildingState.FINISHED) =
        Building(UUID.randomUUID(), home.id, type, 1, at(x, z), Look.SOUTH, state, Instant.EPOCH).also { storage.buildings += it }

    /** With all its blocks. */
    private fun standing(type: String, x: Int, z: Int) = building(type, x, z).also { building ->
        for ((cell, part) in building.blueprint!!.parts) {
            val block = world.blockAt(building.site.at(cell))
            // The mock does not know the states of every block.
            if (part.block.endsWith("_door")) block.setBlockData(Bukkit.createBlockData(building.site.blockString(part)), false)
            else block.type = Material.matchMaterial(part.block)!!
        }
    }

    private fun residence(x: Int = 6, z: Int = 16) = standing(HomeFeature.RESIDENCE, x, z)
    private fun homes(shared: Shared) = Homes(plugin, service, doors = shared.doors)

    /** Its chest is there, and nothing else. */
    private fun hut() = building(Blueprints.BUILDERS_HUT.name, 30, 0)

    private fun isWall(place: Location): Boolean = listOf(0, 1).any {
        val block = world.getBlockAt(place.blockX, place.y.roundToInt() + it, place.blockZ)
        block.type.isSolid && (block.blockData as? Door)?.isOpen != true
    }

    private fun inventoryOf(building: Building): Inventory = (world.blockAt(Stores(service).chestOf(building)!!).state as Container).inventory
    private fun Inventory.count(type: Material) = contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private val all get() = service.colonistsOf(home)
    private val guided = HashMap<Body, FakeBody>()
    private fun bodyOf(who: Colonist) = people.personOf(who)?.body.let { guided[it] ?: it as FakeBody? }
    private fun whyOf(who: Colonist) = people.personOf(who)!!.calledAway
    private fun seconds(count: Int) = server.scheduler.performTicks(count * 20L)
    private fun inside(building: Building, who: Colonist) = bodyOf(who)?.at?.let(House(building, building.blueprint!!)::holds) == true

    /** Behind the door: the step before it belongs to the house too, and who stands there still opens the door. */
    private fun isFull(building: Building) = all.all { bodyOf(it)?.at?.let(House(building, building.blueprint!!)::isPastDoor) == true }
    private fun isEmpty(building: Building) = all.none { inside(building, it) }

    private fun isOpen(building: Building): Boolean {
        val (cell, _) = building.blueprint!!.parts.entries.first { (_, part) -> part.block.endsWith("_door") }
        return (world.blockAt(building.site.at(cell)).blockData as Door).isOpen
    }

    private fun until(what: String, most: Int = 60, done: () -> Boolean) {
        repeat(most * 10) {
            if (done()) return
            server.scheduler.performTicks(2)
        }
        assertTrue(done(), "$what: ${all.map { "${whyOf(it)} ${bodyOf(it)?.at?.toVector()}" }}")
    }

    /** Everybody stays in [house] for so many [ticks], and nobody opens its door. */
    private fun assertStaysIn(house: Building, ticks: Int) = repeat(ticks) {
        server.scheduler.performTicks(1)
        assertFalse(isOpen(house), "the door is open at ${world.time}, tick $it")
        assertTrue(isFull(house), "somebody is out at ${world.time}, tick $it")
    }

    private fun weather(rain: Boolean, thunder: Boolean = false) {
        world.setStorm(rain)
        world.isThundering = thunder
    }

    // ---- The weather

    @Test
    fun `in rain and in a thunderstorm everybody goes inside, the owner reads why, and an alarm meanwhile changes nothing`() {
        val house = residence()
        begin()
        weather(rain = true)
        until("all are inside") { isFull(house) && !isOpen(house) }
        assertEquals(listOf("4 of 4 colonists are not working, because it is raining or snowing"), shelter.info(home))
        assertEquals(listOf("Is not working, because it is raining or snowing"), shelter.about(all[0]))
        weather(rain = true, thunder = true)
        assertStaysIn(house, 60)
        assertEquals(listOf("4 of 4 colonists are not working, because there is a thunderstorm"), shelter.info(home))
        shared.alarm.raise(home, 100)
        assertStaysIn(house, 60)
        assertEquals(listOf("4 of 4 colonists are hiding, because there is an alarm"), shelter.info(home))
        weather(rain = true)
        assertStaysIn(house, 100)
        assertEquals(WET, whyOf(all[0]))
        weather(rain = false)
        until("all are out", 300) { isEmpty(house) }
        // It stays open for who stands beside it, and a FakeBody can get stuck in the step before the door.
        all.forEach { bodyOf(it)!!.putAt(Location(world, 0.5, 70.0, 0.5)) }
        until("the door is shut", 120) { !isOpen(house) }
        assertEquals(emptyList<String>(), shelter.info(home) + shelter.about(all[0]))
    }

    @Test
    fun `where it never rains only a thunderstorm counts, and never the clock of the thunder alone`() {
        val house = residence()
        humidity = 0.0
        begin()
        weather(rain = true)
        seconds(20)
        assertTrue(all.all { whyOf(it) == null })
        weather(rain = false, thunder = true)
        seconds(20)
        assertTrue(all.all { whyOf(it) == null })
        weather(rain = true, thunder = true)
        until("all are inside") { isFull(house) }
    }

    @Test
    fun `nobody runs out and in when the rain ends at dusk or begins at dawn`() {
        val house = residence()
        begin { listOf(homes(it)) }
        world.time = 10800
        weather(rain = true)
        until("all are inside", 40) { isFull(house) && !isOpen(house) }
        world.time = 11800
        weather(rain = false)
        assertStaysIn(house, 1200)
        assertTrue(all.any { whyOf(it) == "sleeps" })
        world.time = 23400
        world.weatherDuration = 500
        assertStaysIn(house, 500)
        assertTrue(all.all { whyOf(it) == WET })
        weather(rain = true)
        assertStaysIn(house, 200)
        weather(rain = false)
        world.weatherDuration = 50_000
        until("all are out", 300) { isEmpty(house) }
    }

    @Test
    fun `nobody stays inside for ever when the clock or the weather stands still, or somebody orders clear weather`() {
        val house = residence()
        begin()
        fun goIn(at: Long) {
            world.time = at
            weather(rain = true)
            until("all are inside", 40) { isFull(house) }
            weather(rain = false)
        }
        // The mock's clock goes on all the same.
        world.setGameRule(GameRules.ADVANCE_TIME, false)
        goIn(at = 11000)
        until("all are out", 300) {
            world.time = 12000
            isEmpty(house)
        }
        // Rain in a moment, as the counters say.
        world.setGameRule(GameRules.ADVANCE_WEATHER, false)
        goIn(at = 1000)
        until("all are out", 300) {
            world.weatherDuration = 1
            isEmpty(house)
        }
        world.setGameRule(GameRules.ADVANCE_WEATHER, true)
        goIn(at = 1000)
        until("all are out", 300) {
            world.weatherDuration = 1
            world.clearWeatherDuration = 6000
            isEmpty(house)
        }
    }

    @Test
    fun `who is hungry goes out to eat in the rain and comes back`() {
        val house = residence()
        val hut = hut()
        begin { listOf(FoodFeature.start(it)!!) }
        world.blockAt(Stores(service).chestOf(hut)!!).type = Material.CHEST
        inventoryOf(hut).addItem(ItemStack.of(Material.BREAD, 5))
        val who = all.first { service.lifeOf(it).job == null }
        weather(rain = true)
        until("it is inside") { inside(house, who) }
        service.change(who) { it.copy(food = 5.0) }
        until("it has eaten") { service.lifeOf(who).food > 10 }
        assertFalse(inside(house, who))
        // The hut is the nearest building now.
        assertEquals(4, inventoryOf(hut).count(Material.BREAD))
        until("it is inside again") { whyOf(who) == WET && inside(hut, who) }
    }

    @Test
    fun `in ten days of rain a colony with little bread neither starves nor is fed for nothing`() {
        residence()
        building("farm", 0, -30)
        val hut = hut()
        begin { listOf(homes(it), FoodFeature.start(it)!!) }
        world.blockAt(Stores(service).chestOf(hut)!!).type = Material.CHEST
        inventoryOf(hut).addItem(ItemStack.of(Material.BREAD, 2))
        all.forEach { who -> service.change(who) { it.copy(food = 12.0) } }
        weather(rain = true)
        seconds(70)
        val before = all.map(service::lifeOf)
        assertTrue(before.all { it.food in 11.0..12.0 }, "$before")
        repeat(10) {
            seconds(1200)
            assertEquals(before, all.map(service::lifeOf))
            assertTrue(all.all { whyOf(it) in setOf(WET, "sleeps") })
        }
        assertEquals(2, inventoryOf(hut).count(Material.BREAD))
        // Afterwards they get as hungry as ever.
        weather(rain = false)
        world.weatherDuration = 50_000
        seconds(1200)
        assertEquals(0, inventoryOf(hut).count(Material.BREAD))
        assertTrue(all.any { service.lifeOf(it).food < 3 }, "${all.map(service::lifeOf)}")
    }

    @Test
    fun `only who has let go of its work is kept in by the weather`() {
        residence()
        begin()
        val who = all[0]
        val person = people.personOf(who)!!
        assertTrue(person.work())
        weather(rain = true)
        seconds(3)
        assertEquals(WET, whyOf(who))
        assertFalse(shared.isKeptInByWeather(who, home, world))
        person.rest()
        assertTrue(shared.isKeptInByWeather(who, home, world))
        weather(rain = false)
        assertFalse(shared.isKeptInByWeather(who, home, world))
    }

    @Test
    fun `the farmer stops in the rain and sows the rest of its field afterwards, with no seed lost`() {
        val farm = standing("farm", 0, -30)
        begin { listOf(FarmFeature.start(it)) }
        inventoryOf(farm).addItem(ItemStack.of(Material.WHEAT_SEEDS, 20))
        fun sown() = fieldOf(farm.blueprint!!).count { world.blockAt(farm.site.at(it)).type == Material.WHEAT }
        until("it has begun", 200) { sown() >= 5 }
        weather(rain = true)
        until("it has stopped", 20) { running.last().stateOf(farm)!!.startsWith("the farmer waits: the farmer $WET") }
        val before = sown()
        assertTrue(before < 20)
        seconds(60)
        assertEquals(before, sown())
        weather(rain = false)
        until("it has sown all", 300) { sown() == 20 }
        assertEquals(0, inventoryOf(farm).count(Material.WHEAT_SEEDS))
    }

    // ---- The night

    @Test
    fun `at night whoever has no bed goes inside too, and nobody works`() {
        val house = residence()
        begin { listOf(homes(it)) }
        val homes = running.last()
        val beds = bedsOf(house.blueprint!!).size
        assertTrue(beds in 1..3)
        world.time = 13000
        until("they sleep") { all.count { homes.about(it).last() == "Asleep in bed" } == beds }
        until("the others are inside") { isFull(house) && !isOpen(house) }
        assertEquals(all.size - beds, all.count { whyOf(it) == DARK })
        assertTrue(homes.info(home).single().contains(", ${all.size - beds} missing."))
        assertStaysIn(house, 200)
        // The owner has slept.
        world.time = 0
        until("all are out", 300) { isEmpty(house) }
        assertTrue(all.all { whyOf(it) == null })
    }

    @Test
    fun `without a door anywhere they stand still at night, near the Town Hall that goes up`() {
        val hall = building(Blueprints.TOWN_HALL.name, 32, 8, BuildingState.UNDER_CONSTRUCTION)
        begin()
        world.time = 13000
        seconds(60)
        val there = all.map { bodyOf(it)!!.at!! }
        assertTrue(there.none { hall.site.isBeside(hall.design!!, it.x, it.z, 7.0) }, "$there")
        seconds(40)
        assertEquals(there, all.map { bodyOf(it)!!.at!! })
        world.time = 0
        until("they walk about again") { all.map { bodyOf(it)!!.at!! } != there }
    }

    @Test
    fun `without any building they stand still where they are`() {
        begin()
        seconds(30)
        world.time = 13000
        seconds(5)
        val there = all.map { bodyOf(it)!!.at!! }
        seconds(40)
        assertEquals(there, all.map { bodyOf(it)!!.at!! })
    }

    @Test
    fun `who is on duty goes on in the rain, at night and beside a monster`() {
        residence()
        begin()
        onDuty = all[1]
        weather(rain = true, thunder = true)
        seconds(5)
        assertEquals(listOf(false, true, false, false), all.map { whyOf(it) == null })
        weather(rain = false)
        world.time = 13000
        val here = bodyOf(all[1])!!.at!!
        Foe(here.x + 2, here.z)
        seconds(5)
        assertEquals(listOf(false, true, false, false), all.map { whyOf(it) == null })
    }

    // ---- Monsters

    /** One of them is at 0, 8, and all others are far away from there. */
    private fun runner(): Colonist {
        all.drop(1).forEachIndexed { i, who -> bodyOf(who)!!.putAt(Location(world, -8.5 - i, 70.0, 0.5)) }
        return all[0].also { bodyOf(it)!!.putAt(Location(world, 0.5, 70.0, 8.5)) }
    }

    @Test
    fun `who sees a monster near runs into a house away from it, alone, and comes out when it has been gone for a while`() {
        val east = residence(20, 16)
        val west = residence(-14, 16)
        begin()
        val who = runner()
        val foe = Foe(9.5, 10.5)
        seconds(2)
        assertEquals(listOf(MONSTER, null, null, null), all.map(::whyOf))
        until("it is inside", 20) { inside(west, who) && !isOpen(west) }
        assertFalse(inside(east, who))
        foe.sees = false
        foe.teleport(Location(world, 60.5, 70.0, 0.5))
        seconds(5)
        assertTrue(inside(west, who))
        until("it is out", 300) { !inside(west, who) }
        assertEquals(null, whyOf(who))
    }

    @Test
    fun `who runs from a monster shuts the door as soon as it is through`() {
        val house = residence(-14, 16)
        begin()
        val who = runner()
        Foe(9.5, 10.5)
        until("it is behind the door", 20) { bodyOf(who)!!.at!!.let(House(house, house.blueprint!!)::isBehindDoor) }
        server.scheduler.performTicks(8)
        assertFalse(isOpen(house))
    }

    @Test
    fun `a door that stood open is shut too, and once more when somebody opens it to the monster`() {
        val house = residence(-14, 16)
        begin()
        val inside = House(house, house.blueprint!!)
        inside.turnDoor(world, open = true)
        val who = runner()
        Foe(9.5, 10.5)
        until("it is behind the door", 20) { bodyOf(who)!!.at!!.let(inside::isBehindDoor) }
        server.scheduler.performTicks(8)
        assertFalse(isOpen(house))
        seconds(2)
        inside.turnDoor(world, open = true)
        seconds(2)
        assertFalse(isOpen(house))
    }

    @Test
    fun `the door is shut behind somebody who stops right behind it, and not on somebody who stands in it`() {
        val house = residence()
        begin()
        val inside = House(house, house.blueprint!!)
        val (before, behind) = inside.beforeDoor(world)!! to inside.behindDoor(world)!!
        // The two are 2 blocks apart, with the door in the middle between them.
        fun isUsedFrom(depth: Double): Boolean {
            player.location = before.clone().add(behind.toVector().subtract(before.toVector()).setY(0).multiply((1 + depth) / 2)).apply { y = behind.y }
            return inside.isDoorwayUsed(world)
        }
        assertEquals(listOf(false, true, true, false), listOf(-0.9, -0.7, 0.0, 0.7).map(::isUsedFrom))
    }

    @Test
    fun `it does not run to a door where a faster monster would be right behind it`() {
        val house = residence(-14, 16)
        begin()
        val who = runner()
        val (door, behind) = House(house, house.blueprint!!).let { it.beforeDoor(world)!! to it.behindDoor(world)!! }
        val outward = if (behind.z > door.z) -1.0 else 1.0
        // To the door it is 7 blocks for him, and 9.2 for the other.
        bodyOf(who)!!.putAt(door.clone().add(7.0, 0.0, 0.0))
        Foe(door.x + 7, door.z + 6 * outward)
        until("he runs") { whyOf(who) == MONSTER && bodyOf(who)!!.walking }
        server.scheduler.performTicks(8)
        // Not along the front of the house to its door, but straight away.
        assertTrue((bodyOf(who)!!.at!!.z - door.z) * outward < -0.5, "${bodyOf(who)!!.at} $door")
    }

    @Test
    fun `it does not run into the house that the monster stands before, but away`() {
        val house = residence()
        begin()
        val who = runner()
        val door = House(house, house.blueprint!!).beforeDoor(world)!!
        bodyOf(who)!!.putAt(door.clone().add(0.0, 0.0, -6.0))
        Foe(door.x, door.z)
        repeat(100) {
            server.scheduler.performTicks(2)
            assertFalse(inside(house, who))
        }
        assertEquals(MONSTER, whyOf(who))
        assertTrue(bodyOf(who)!!.at!!.distance(door) > 10, "${bodyOf(who)!!.at}")
    }

    @Test
    fun `without a house it runs away, and never out of the claim`() {
        begin()
        val who = runner()
        // The claim ends at 96.
        bodyOf(who)!!.putAt(Location(world, 90.5, 70.0, 0.5))
        val foe = Foe(87.5, 0.5)
        var farthest = 0.0
        repeat(200) {
            server.scheduler.performTicks(2)
            val at = bodyOf(who)!!.at!!
            farthest = maxOf(farthest, at.distance(foe.location))
            assertTrue(at.x < 96, "$at")
        }
        assertTrue(farthest > 6, "$farthest")
    }

    /** Somebody at a chest upstairs in a Sawmill, where a ladder leads. */
    private fun upstairs(): Triple<Building, Colonist, Location> {
        val mill = building("sawmill", -14, 16).let { old ->
            storage.buildings -= old
            old.copy(level = 3).also { storage.buildings += it }
        }
        for ((cell, part) in mill.blueprint!!.parts) {
            val block = world.blockAt(mill.site.at(cell))
            if (part.block.endsWith("_door")) block.setBlockData(Bukkit.createBlockData(mill.site.blockString(part)), false)
            else block.type = Material.matchMaterial(part.block)!!
        }
        findsWays = true
        begin()
        val who = runner()
        val chest = mill.site.at(mill.blueprint!!.parts.filter { (cell, part) -> part.block in setOf("chest", "barrel") && cell.y > 3 }.keys.minBy { it.y })
        val place = shared.entrances.standFor(world, chest, mill, null, null)!!.place
        val up = Location(world, place.x + 0.5, place.y.toDouble(), place.z + 0.5)
        bodyOf(who)!!.putAt(up)
        return Triple(mill, who, up)
    }

    /** Out by the ladder and the door, without being put anywhere. */
    private fun assertComesDown(house: Building, who: Colonist) {
        val puts = bodyOf(who)!!.puts
        val out = Location(world, 0.5, 70.0, 8.5)
        // It is not to stroll about meanwhile.
        assertTrue(people.personOf(who)!!.work())
        people.personOf(who)!!.body!!.walkTo(out)
        until("he is down and out") { bodyOf(who)!!.at!!.distance(out) < 1.0 }
        assertEquals(puts, bodyOf(who)!!.puts)
        seconds(3)
        assertFalse(isOpen(house))
    }

    @Test
    fun `who is upstairs when it begins to rain is not put anywhere, and comes down by the ladder afterwards`() {
        val (house, who, up) = upstairs()
        weather(rain = true)
        until("he stays inside because of the rain") { whyOf(who) == WET }
        val puts = bodyOf(who)!!.puts
        repeat(20) {
            seconds(1)
            assertTrue(inside(house, who))
        }
        assertEquals(puts, bodyOf(who)!!.puts)
        assertFalse(isOpen(house))
        weather(rain = false)
        until("it is over", 300) { whyOf(who) == null }
        seconds(40)
        assertFalse(isOpen(house), "nobody goes out, and the door stands open")
        bodyOf(who)!!.putAt(up)
        assertComesDown(house, who)
    }

    @Test
    fun `who is upstairs when a monster comes stays in the house, is not put anywhere, and comes down by the ladder afterwards`() {
        val (house, who, up) = upstairs()
        val door = House(house, house.blueprint!!).beforeDoor(world)!!
        val foe = Foe(door.x, door.z - 2)
        val puts = bodyOf(who)!!.puts
        repeat(30) {
            seconds(1)
            assertTrue(inside(house, who), "${bodyOf(who)!!.at}")
            assertFalse(isOpen(house))
        }
        assertEquals(puts, bodyOf(who)!!.puts)
        foe.remove()
        until("it is over", 300) { whyOf(who) == null }
        bodyOf(who)!!.putAt(up)
        assertComesDown(house, who)
    }

    @Test
    fun `a monster counts only when it could come`() {
        residence(-14, 16)
        begin()
        val who = runner()
        val foe = Foe(6.5, 8.5).apply { sees = false }
        fun look(): String? {
            bodyOf(who)!!.putAt(Location(world, 0.5, 70.0, 8.5))
            seconds(2)
            return whyOf(who)
        }
        assertEquals(null, look())
        foe.boat = world.spawn(foe.location, OakBoat::class.java)
        foe.sees = true
        assertEquals(null, look())
        foe.boat = null
        foe.sees = false
        foe.target = bodyOf(who)!!.being
        assertEquals(MONSTER, look())
    }

    @Test
    fun `a monster in a cage keeps nobody inside for ever, and counts again when it is out`() {
        val house = residence(-14, 16)
        begin()
        val who = runner()
        val behind = House(house, house.blueprint!!).behindDoor(world)!!
        bodyOf(who)!!.putAt(behind)
        // It sees him all the time, as through a window.
        val foe = Foe(behind.x + 8, behind.z)
        seconds(20)
        assertEquals(MONSTER, whyOf(who))
        assertTrue(inside(house, who))
        until("it comes out", 40) { whyOf(who) == null }
        bodyOf(who)!!.putAt(behind)
        seconds(3)
        assertEquals(null, whyOf(who))
        // Once for each door, and once for those who have none.
        assertTrue(foe.asked.isNotEmpty())
        assertEquals(foe.asked.distinct(), foe.asked)
        foe.teleport(foe.location.add(-4.0, 0.0, 0.0))
        seconds(2)
        assertEquals(MONSTER, whyOf(who))
    }

    @Test
    fun `a monster that waits before the door keeps him inside, and the owner reads it`() {
        val house = residence(-14, 16)
        begin()
        val who = runner()
        val behind = House(house, house.blueprint!!).behindDoor(world)!!
        bodyOf(who)!!.putAt(behind)
        val foe = Foe(behind.x + 4, behind.z - 3).apply { isFree = true }
        seconds(120)
        assertEquals(MONSTER, whyOf(who))
        assertTrue(inside(house, who))
        assertTrue(shelter.info(home).single().endsWith("of 4 colonists are hiding, because there is a monster nearby"))
        // Asked once, for the way to the door.
        assertEquals(1, foe.asked.count { it == House(house, house.blueprint!!).beforeDoor(world) })
        foe.remove()
        until("it comes out", 20) { whyOf(who) == null }
    }

    @Test
    fun `nobody opens the door to a monster that he does not see, while it is after somebody else or near the door`() {
        val house = residence(-14, 16)
        begin()
        val inside = House(house, house.blueprint!!)
        val who = runner()
        val other = all.first { it.id != who.id }
        for (one in listOf(who, other)) bodyOf(one)!!.putAt(inside.behindDoor(world)!!)
        val door = inside.beforeDoor(world)!!
        val foe = Foe(door.x + 8, door.z).apply { isFree = true }
        seconds(2)
        foe.sees = false
        foe.target = bodyOf(who)!!.being
        fun assertBothStay() = repeat(40) {
            seconds(1)
            assertEquals(listOf(MONSTER, MONSTER), listOf(who, other).map(::whyOf))
            assertFalse(isOpen(house))
        }
        assertBothStay()
        foe.target = null
        foe.teleport(door.clone().add(3.0, 0.0, 0.0))
        assertBothStay()
        // In a cave below.
        foe.teleport(door.clone().add(3.0, -4.0, 0.0))
        until("they come out", 20) { listOf(who, other).all { whyOf(it) == null } }
    }

    @Test
    fun `who is right behind the shut door stays there while the monster is on the other side`() {
        val house = residence(-14, 16)
        begin()
        val who = runner()
        val (before, behind) = House(house, house.blueprint!!).let { it.beforeDoor(world)!! to it.behindDoor(world)!! }
        val doorway = before.clone().add(behind).multiply(0.5).apply { y = behind.y }
        val foe = Foe(before.x, before.z, before.y)
        bodyOf(who)!!.putAt(doorway)
        repeat(70) {
            seconds(1)
            assertTrue(inside(house, who), "$it: ${bodyOf(who)!!.at}")
            assertTrue(it < 2 || whyOf(who) == MONSTER && !isOpen(house), "$it: ${whyOf(who)}")
            assertTrue(it < 5 || bodyOf(who)!!.at!!.distance(behind) < 1, "$it: ${bodyOf(who)!!.at}")
        }
        foe.remove()
        until("it comes out", 300) { whyOf(who) == null && !inside(house, who) }
    }

    @Test
    fun `who sleeps goes on sleeping while a monster is before the house`() {
        val house = residence()
        begin { listOf(homes(it)) }
        world.time = 13000
        val homes = running.last()
        until("they sleep") { all.count { homes.about(it).last() == "Asleep in bed" } == bedsOf(house.blueprint!!).size }
        until("all are inside") { isFull(house) && !isOpen(house) }
        val sleepers = all.filter { whyOf(it) == "sleeps" }
        val door = House(house, house.blueprint!!).beforeDoor(world)!!
        Foe(door.x, door.z)
        repeat(10) {
            seconds(1)
            assertTrue(sleepers.all { whyOf(it) == "sleeps" })
            assertTrue(isFull(house))
        }
        assertTrue((all - sleepers.toSet()).all { whyOf(it) == MONSTER })
    }

    @Test
    fun `at dawn nobody opens the door to a monster that has waited before it, also unseen`() {
        val house = residence()
        begin { listOf(homes(it)) }
        world.time = 13000
        val homes = running.last()
        until("they sleep") { all.count { homes.about(it).last() == "Asleep in bed" } == bedsOf(house.blueprint!!).size }
        until("all are inside") { isFull(house) && !isOpen(house) }
        val sleepers = all.filter { whyOf(it) == "sleeps" }
        val door = House(house, house.blueprint!!).beforeDoor(world)!!
        val foe = Foe(door.x, door.z).apply { sees = false }
        seconds(5)
        assertTrue(sleepers.all { whyOf(it) == "sleeps" })
        world.time = 23450
        repeat(600) {
            server.scheduler.performTicks(1)
            assertFalse(isOpen(house), "$it")
        }
        assertTrue(all.all { whyOf(it) == MONSTER })
        foe.remove()
        until("all are out", 300) { isEmpty(house) }
    }

    @Test
    fun `a monster that cannot get to one colonist without a house still counts for another one`() {
        begin()
        val (first, second) = all
        val places = listOf(first to -5.5, second to 5.5).associate { (who, x) -> who.id to Location(world, x, 70.0, 0.5) }
        val foe = Foe(0.5, 0.5).apply { reaches = { it.x > 0 } }
        // They are held where they are.
        fun hold(seconds: Int) = repeat(seconds * 20) {
            for (who in listOf(first, second)) bodyOf(who)!!.putAt(places.getValue(who.id))
            server.scheduler.performTicks(1)
        }
        hold(50)
        assertEquals(listOf(null, MONSTER), listOf(first, second).map(::whyOf))
        assertTrue(foe.asked.any { it.x < 0 } && foe.asked.any { it.x > 0 })
    }

    @Test
    fun `who walks on beside a monster that stands still is looked at anew, and nobody while nothing moves`() {
        begin()
        val who = all[0]
        val places = all.mapIndexed { i, one -> one.id to Location(world, -5.5, 70.0, 3.0 + i) }.toMap()
        val place = places.getValue(who.id)
        val foe = Foe(0.5, 0.5).apply { reaches = { it.x > 0 } }
        // They are held where they are, and [who] goes on by [step] in each tick.
        fun hold(ticks: Int, step: Double = 0.0) = repeat(ticks) {
            place.x += step
            for (one in all) bodyOf(one)!!.putAt(places.getValue(one.id))
            server.scheduler.performTicks(1)
        }
        hold(1000)
        assertTrue(all.all { whyOf(it) == null })
        assertEquals(4, foe.asked.size)
        hold(400)
        assertEquals(4, foe.asked.size)
        // 11 blocks, and he is looked at after each 3 of them.
        hold(110, step = 0.1)
        hold(40)
        assertEquals(MONSTER, whyOf(who))
        assertTrue(foe.asked.size in 5..8, "${foe.asked}")
        val there = foe.asked.size
        hold(400)
        assertEquals(MONSTER, whyOf(who))
        assertEquals(there, foe.asked.size)
        hold(110, step = -0.1)
        hold(300)
        assertTrue(all.all { whyOf(it) == null })
        assertTrue(foe.asked.size in there + 1..there + 4, "${foe.asked}")
    }

    @Test
    fun `a monster that has a way to one door only keeps those inside who are behind that one`() {
        val west = residence(-14, 16)
        val east = residence(0, 16)
        begin()
        val (first, second) = all
        val doors = listOf(west, east).map { House(it, it.blueprint!!) }
        bodyOf(first)!!.putAt(doors[0].behindDoor(world)!!)
        bodyOf(second)!!.putAt(doors[1].behindDoor(world)!!)
        val (away, near) = doors.map { it.beforeDoor(world)!! }
        val foe = Foe((away.x + near.x) / 2, away.z).apply { reaches = { it.distance(near) < 1 } }
        until("both hide") { listOf(first, second).all { whyOf(it) == MONSTER } }
        until("the first one comes out", 80) { whyOf(first) == null }
        assertEquals(MONSTER, whyOf(second))
        assertEquals(setOf(away, near), foe.asked.filter { it == away || it == near }.toSet())
    }

    @Test
    fun `a miner stays in the shaft while the monster is at its rim, and comes up from one below`() {
        val mine = standing(MineFeature.TYPE, 30, 0)
        begin()
        val who = service.workerOf(mine)!!
        val shaft = Shaft(world, mine.site).apply { opened = 11 }
        val rim = shaft.onRim()
        val foe = Foe(rim.x, rim.z)
        fun look(): String? {
            bodyOf(who)!!.putAt(shaft.onLadder(6.0))
            seconds(2)
            return whyOf(who)
        }
        assertEquals(null, look())
        foe.teleport(shaft.onLadder(10.0))
        assertEquals(MONSTER, look())
        // He hides from it for ten seconds: they have to be over, or the next look would show the last one.
        foe.teleport(rim)
        until("he is calm again") { look() == null }
        // Nearer to the rim than he is, but in the mine itself: down there he is not safe from it.
        foe.teleport(shaft.onLadder(4.0))
        assertEquals(MONSTER, look())
    }
}
