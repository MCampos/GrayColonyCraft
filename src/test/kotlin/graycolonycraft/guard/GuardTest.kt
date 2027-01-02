package graycolonycraft.guard

import com.destroystokyo.paper.entity.Pathfinder
import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Body
import graycolonycraft.building.BodyRegistry
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Stores
import graycolonycraft.building.Tool
import graycolonycraft.building.blockAt
import graycolonycraft.building.designs.GUARD_TOWER_LEVELS
import graycolonycraft.building.hurts
import graycolonycraft.building.isBeside
import graycolonycraft.building.safePlace
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.LandChunk
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.WonLand
import graycolonycraft.colony.untilStored
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.npc.Population
import graycolonycraft.placing.ClickMenu
import graycolonycraft.skill.Act
import graycolonycraft.skill.Learnt
import graycolonycraft.skill.Skill
import graycolonycraft.skill.Skills
import graycolonycraft.skill.isArmour
import graycolonycraft.skill.neededNowBy
import graycolonycraft.skill.pointsAt
import net.kyori.adventure.text.Component.text
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.Chest
import org.bukkit.block.data.type.Door
import org.bukkit.entity.Entity
import org.bukkit.entity.Item
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Projectile
import org.bukkit.event.Event
import org.bukkit.event.block.Action
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerToggleSneakEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import org.bukkit.util.Vector
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.CreeperMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.entity.ZombieMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.lang.reflect.Proxy
import java.time.Instant
import java.util.UUID
import java.util.function.Consumer
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random
import org.bukkit.enchantments.Enchantment

private const val UNARMED = "No weapon, so the guard can only raise the alarm"

/** A Guard Tower at 0, 70, 0 with all its blocks, and its guards with bodies that are fakes. These stop at a wall and at a closed door. */
internal class GuardTest {
    private inner class FakeBody(val who: Colonist, start: Location) : Body {
        var at: Location? = start.clone()
        var target: Location? = null
        var held: ItemStack? = null

        /** Where a pathfinder leads it instead that does not go straight on to the target. */
        var leads: ((Location) -> Location)? = null

        /** Where it was to go or was put. */
        val sent = mutableListOf<Location>()
        var worn: Map<EquipmentSlot, ItemStack> = emptyMap()

        val entity = object : PlayerMock(server, "Body${bodies.size}") {
            override fun hasLineOfSight(other: Entity) = other !in hidden

            override fun attack(target: Entity) {
                struck += target
                target as LivingEntity
                target.health = (target.health - strength).coerceAtLeast(1.0)
            }

            override fun <T : Projectile> launchProjectile(projectile: Class<out T>, velocity: Vector?, function: Consumer<in T>?): T {
                shots++
                world.entities.filterIsInstance<Foe>().forEach { it.health -= 0.1 }
                return super.launchProjectile(projectile, velocity, function)
            }
        }.also { it.location = start }

        init {
            registry.add(who.id)
        }

        override val being: LivingEntity? get() = at?.let { entity.apply { location = it.clone() } }
        override fun isSeenAs(entity: Entity) = this.entity == entity
        override val location get() = at?.clone()
        override val walking get() = target != null

        override fun walkTo(place: Location, slowly: Boolean) {
            sent += place.clone()
            target = place.clone()
        }

        override fun putAt(place: Location) {
            sent += place.clone()
            target = null
            at = place.clone()
        }

        override fun hold(item: ItemStack?) {
            held = item?.clone()
        }

        override fun wear(armour: Map<EquipmentSlot, ItemStack>) {
            worn = armour
        }

        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit

        override fun remove() {
            registry.remove(who.id)
            at = null
            target = null
        }

        fun tick() {
            val here = at ?: return
            track += who to here.clone()
            // As in the game: on a ladder it sinks, unless it stands on something.
            if (world.getBlockAt(here).type == Material.LADDER) here.y = maxOf(here.y - 0.15, 70.0 + if (world.getBlockAt(here.blockX, 70, here.blockZ).type.isSolid) 1 else 0)
            val to = target?.let { leads?.invoke(it) ?: it } ?: return
            val way = to.toVector().subtract(here.toVector())
            val next = here.clone().add(way.clone().multiply(minOf(0.25, way.length()) / way.length().coerceAtLeast(0.001)))
            if (way.length() < 0.01 || isWall(next)) target = null else at = next
        }
    }

    /** It stands still. */
    private inner class Foe(x: Double, z: Double, y: Double = 70.0) : ZombieMock(server, UUID.randomUUID()) {
        /** Whether it can walk to the guard. */
        var isFree = true

        init {
            location = Location(this@GuardTest.world, x, y, z)
            this@GuardTest.world.addEntity(this)
        }

        override fun getPathfinder() = pathfinder { isFree }
    }

    /** It stands still too, and swells only when it is told to. */
    private inner class Creeper(x: Double, z: Double) : CreeperMock(server, UUID.randomUUID()) {
        init {
            location = Location(this@GuardTest.world, x, 70.0, z)
            this@GuardTest.world.addEntity(this)
        }

        override fun getPathfinder() = pathfinder { true }
        val away get() = location.distance(bodyOf().at!!)
    }

    private fun pathfinder(isFree: () -> Boolean): Pathfinder = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Pathfinder::class.java)) { _, _, _ ->
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Pathfinder.PathResult::class.java)) { _, method, _ ->
            if (method.name == "canReachFinalPoint") isFree() else null
        }
    } as Pathfinder

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var people: Population
    private lateinit var shared: Shared
    private lateinit var guards: Running
    private lateinit var home: Colony
    private lateinit var tower: Building
    private var storesHolds = true
    private val storage = object : MemoryStorage() {
        override fun hold(building: UUID, at: BlockPosition?) {
            check(storesHolds)
            super.hold(building, at)
        }
    }
    private val registry = BodyRegistry()
    private val bodies = mutableListOf<FakeBody>()
    private val hidden = mutableSetOf<Entity>()
    private val struck = mutableListOf<Entity>()
    private val track = mutableListOf<Pair<Colonist, Location>>()
    private var strength = 0.0
    private var shots = 0
    private var opened: ClickMenu? = null

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        // Its own crews know nothing of the buildings here, and would take them for gone.
        server.scheduler.cancelTasks(plugin)
        world = object : WorldMock(Material.GRASS_BLOCK, 69) {
            // The mock cannot save.
            override fun save() = Unit
        }
        server.addWorld(world)
        world.time = 6000
        for (x in -7..7) for (z in -7..7) world.loadChunk(x, z)
        player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, -8.5)
        home = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", at(0, -8), 1, Instant.EPOCH)
        storage.stored += home
    }

    private fun begin(level: Int = 1) {
        tower = standing("guard_tower", level, 0, 0)
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        people = Population(plugin, service) { who, _, place -> FakeBody(who, place).also { bodies += it } }
        lateinit var running: List<Running>
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }) { _, _, _ -> InstantBuilder }, Stores(service), people, { running }) { _, menu -> opened = menu as ClickMenu }
        guards = GuardFeature.start(shared)
        running = listOf(guards)
        server.scheduler.runTaskTimer(plugin, Runnable { shared.doors.look() }, 10, 10)
        server.scheduler.runTaskTimer(plugin, Runnable { bodies.forEach { it.tick() } }, 1, 1)
        people.start()
        until("all are there") { service.colonistsOf(home).size == 4 && service.colonistsOf(home).all { people.personOf(it)?.body?.location != null } }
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

    private fun building(type: String, level: Int, x: Int, z: Int) =
        Building(UUID.randomUUID(), home.id, type, level, at(x, z), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH).also { storage.buildings += it }

    /** With all its blocks. */
    private fun standing(type: String, level: Int, x: Int, z: Int) = building(type, level, x, z).also { built ->
        for ((cell, part) in built.blueprint!!.parts) {
            val block = world.blockAt(built.site.at(cell))
            // The mock does not know the states of every block.
            if (part.block.endsWith("_door")) block.setBlockData(Bukkit.createBlockData(built.site.blockString(part)), false) else block.type = Material.matchMaterial(part.block)!!
        }
    }

    private fun isWall(place: Location): Boolean = listOf(0, 1).any {
        val block = world.getBlockAt(place.blockX, place.y.roundToInt() + it, place.blockZ)
        block.type.isSolid && (block.blockData as? Door)?.isOpen != true
    }

    private fun chest(): Inventory = (world.blockAt(Stores(service).chestOf(tower)!!).state as Chest).blockInventory
    private fun Inventory.count(type: Material) = contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private fun put(vararg items: ItemStack) = assertTrue(chest().addItem(*items).isEmpty())
    private val guard get() = service.workersOf(tower).first()
    private fun bodyOf(who: Colonist = guard) = people.personOf(who)!!.body as FakeBody
    private val state get() = guards.stateOf(tower)!!
    private val walls get() = Tower(tower, tower.blueprint!!)
    private fun seconds(count: Int) = server.scheduler.performTicks(count * 20L)
    private fun isAlarm() = shared.alarm.isOn(home)
    private fun messages() = generateSequence { player.nextMessage() }.toList()

    private fun until(what: String, most: Int = 120, done: () -> Boolean) {
        repeat(most * 10) {
            if (done()) return
            server.scheduler.performTicks(2)
            // What is stored comes from another thread.
            Thread.sleep(0, 100_000)
        }
        assertTrue(done(), "$what: $state, ${bodies.map { it.at }}")
    }

    private fun damageOf(item: ItemStack) = (item.itemMeta as Damageable).damage

    /** Without the armour, which has its own tests. */
    private fun asksFor() = guards.requests(home).filter { it.kind?.isArmour != true }
    private fun asksForArmour() = guards.requests(home).filter { it.kind?.isArmour == true }
    private fun setLevel(level: Int, who: Colonist = guard) = service.skills.set(who, Skills(mapOf(Skill.STRENGTH to pointsAt(level)), Skill.FOCUS, Skill.MANA))

    // ---- The tower

    @Test
    fun `the ladder of every design leads from the door to the platform`() {
        begin()
        assertEquals(15, GUARD_TOWER_LEVELS.size)
        for ((number, design) in GUARD_TOWER_LEVELS.withIndex()) {
            val built = building("guard_tower", design.level, 40, number * 8 - 50)
            for ((cell, part) in design.parts) world.blockAt(built.site.at(cell)).type = Material.matchMaterial(part.block)!!
            val tower = Tower(built, design)
            val name = "${design.style} ${design.level}"
            assertTrue(tower.hasWayUp(world), name)
            val foot = tower.footOfLadder(world)
            assertTrue(tower.isInRoom(foot) && tower.isInside(foot) && !tower.isUp(foot), name)
            assertTrue(tower.isInRoom(tower.house.behindDoor(world)!!), name)
            assertFalse(tower.isInside(tower.house.beforeDoor(world)!!), name)
            assertFalse(tower.isUp(tower.house.behindDoor(world)!!.add(0.0, 1.2, 0.0)), name)
            val steps = generateSequence(tower.climb(world, foot.y, up = true)) { tower.climb(world, it.y, up = true) }.toList()
            assertTrue(steps.all { world.getBlockAt(it).type == Material.LADDER }, name)
            val top = tower.platform(world)
            assertTrue(top.y - steps.last().y <= 0.35 && tower.isOnPlatform(top) && !tower.isOnPlatform(steps.last()), name)
            // Nothing but the roof is above it, and a fence is around it.
            assertEquals(design.parts.filterValues { it.block == "ladder" }.keys.maxOf { it.y } + 1 + built.site.at(design.parts.keys.first()).y - design.parts.keys.first().y, top.blockY, name)
            world.blockAt(built.site.at(design.parts.entries.first { it.value.block == "ladder" }.key)).type = Material.AIR
            assertFalse(tower.hasWayUp(world), name)
        }
    }

    @Test
    fun `its range grows by ten with each level, and from level 3 on it has two guards`() {
        assertEquals(listOf(40.0, 50.0, 60.0, 70.0, 80.0), (1..5).map(::rangeOf))
        assertEquals(listOf(1, 1, 2, 2, 2), (1..5).map(GuardFeature.workplaces.single().workers))
        assertEquals(mapOf("guard_tower" to 6), GuardFeature.most)
        assertEquals(setOf(Blueprint.STYLE, "medieval", "nordic"), GuardFeature.designs.map { it.style }.toSet())
    }

    // ---- The patrol

    @Test
    fun `it walks from building to building within its range, and stands on the platform after each round`() {
        val near = listOf(building("farm", 1, 25, 10), building("residence", 1, -20, -25))
        val far = building("farm", 1, 60, 10)
        begin()
        fun wasAt(building: Building) = track.any { (who, place) -> who == guard && place.distance(Location(world, building.corner.x + 0.5, 70.0, building.corner.z + 0.5)) < 7 }
        until("it keeps watch", 300) { state.startsWith("the guard keeps watch on the platform") && walls.isOnPlatform(bodyOf().at!!) }
        assertTrue(near.all(::wasAt))
        assertFalse(wasAt(far))
        seconds(20)
        assertTrue(walls.isOnPlatform(bodyOf().at!!))
        track.clear()
        until("it goes on") { near.any(::wasAt) }
        assertFalse(walls.isInside(bodyOf().at!!))
        assertFalse(world.blockAt(walls.building.site.at(tower.blueprint!!.parts.entries.first { it.value.block.endsWith("_door") }.key)).let { (it.blockData as Door).isOpen })
        assertFalse(isAlarm())
    }

    @Test
    fun `two guards begin their rounds at different ends`() {
        val near = listOf(building("residence", 1, 25, 10), building("residence", 1, -20, -25))
        begin(level = 3)
        fun first(who: Colonist) = track.filter { it.first == who }.firstNotNullOfOrNull { (_, place) ->
            near.find { place.distance(Location(world, it.corner.x + 0.5, 70.0, it.corner.z + 0.5)) < 7 }
        }
        until("both were at one") { service.workersOf(tower).run { size == 2 && all { first(it) != null } } }
        assertEquals(near.toSet(), service.workersOf(tower).map(::first).toSet())
    }

    @Test
    fun `when its owner leaves it does not stay on the ladder or the platform`() {
        begin()
        until("it is up", 300) { walls.isOnPlatform(bodyOf().at!!) }
        player.disconnect()
        seconds(1)
        assertEquals("the guard waits: you are not on the server", state)
        assertTrue(walls.isInRoom(bodyOf().at!!) || !walls.isInside(bodyOf().at!!), "${bodyOf().at}")
        assertFalse(guards.onDuty(guard))
    }

    @Test
    fun `out of a pit it is not put beside what hurts before the door`() {
        for ((x, z) in listOf(25 to 10, -20 to -25, -25 to 15, 5 to 28, -10 to -32)) building("residence", 1, x, z)
        begin()
        val before = walls.house.beforeDoor(world)!!
        world.getBlockAt(before.clone().add(1.0, -1.0, 0.0)).type = Material.MAGMA_BLOCK
        val body = bodyOf()
        val pit = Location(world, 20.5, 70.0, -20.5)
        for (x in -1..1) for (z in -1..1) for (y in 0..1) if (x != 0 || z != 0) world.getBlockAt(pit.blockX + x, 70 + y, pit.blockZ + z).type = Material.STONE
        body.putAt(pit)
        body.sent.clear()
        until("it is out") { body.at!!.distance(pit) > 3 }
        assertTrue(before.safePlace()!! in body.sent, "${body.sent}")
        assertFalse(before in body.sent)
    }

    @Test
    fun `on a path or a slab it does not go down into the block`() {
        begin()
        put(ItemStack.of(Material.IRON_SWORD))
        until("it has its sword") { bodyOf().held != null }
        val stands = Location(world, 8.5, 70.9375, -8.5)
        world.getBlockAt(8, 70, -9).type = Material.DIRT_PATH
        repeat(30) {
            bodyOf().at = stands.clone()
            bodyOf().target = null
            server.scheduler.performTicks(2)
        }
        assertEquals(emptyList<Location>(), bodyOf().sent.filter { it.blockX == 8 && it.blockZ == -9 && it.y < 70.5 })
    }

    // ---- Foes

    @Test
    fun `it goes for a foe with its sword and raises the alarm, which ends by itself, and then it goes on`() {
        building("farm", 1, 25, 10)
        begin()
        put(ItemStack.of(Material.IRON_SWORD))
        until("it has its sword") { bodyOf().held?.type == Material.IRON_SWORD }
        assertFalse(isAlarm() || guards.isAlert(guard))
        val foe = Foe(20.5, -20.5)
        until("it strikes") { struck.isNotEmpty() }
        assertTrue(guards.isAlert(guard))
        assertEquals(setOf<Entity>(foe), struck.toSet())
        assertEquals("the guard fights a zombie", state)
        assertTrue(isAlarm())
        assertTrue(guards.onDuty(guard))
        foe.remove()
        seconds(8)
        assertTrue(isAlarm())
        seconds(5)
        assertFalse(isAlarm())
        until("it goes on") { state.startsWith("the guard patrols") }
    }

    @Test
    fun `what is not a foe, is out of range, in a cave, unseen or cannot come is left alone, and there is no alarm`() {
        begin(level = 2)
        put(ItemStack.of(Material.IRON_SWORD))
        until("it has its sword") { bodyOf().held != null }
        Foe(10.5, -10.5).customName(text("Bob"))
        Foe(10.5, -14.5).isFree = false
        Foe(40.5, 43.5)
        hidden += Foe(12.5, -10.5)
        Foe(14.5, -10.5, y = 40.0).also { world.getBlockAt(it.location).setLightFromSky(0) }
        repeat(60) {
            seconds(1)
            assertFalse(isAlarm(), state)
        }
        assertTrue(struck.isEmpty())
        // The same one, and now it can come.
        (world.entities.filterIsInstance<Foe>().single { !it.isFree }).isFree = true
        until("it strikes") { struck.isNotEmpty() }
    }

    @Test
    fun `one beyond the claim is left alone`() {
        home = home.copy(centre = at(0, -60))
        storage.stored[0] = home
        begin()
        put(ItemStack.of(Material.IRON_SWORD))
        until("it has its sword") { bodyOf().held != null }
        val foe = Foe(0.5, 34.5)
        assertFalse(home.claim.containsBlock(world.key.toString(), 0, 34))
        repeat(20) {
            seconds(1)
            assertFalse(isAlarm(), state)
        }
        foe.teleport(Location(world, 0.5, 70.0, 29.5))
        until("alarm", 5) {
            // Outside of its tower, so that its next step would be one towards the foe.
            bodyOf().at = Location(world, 0.5, 70.0, 20.5)
            isAlarm()
        }
        // It was seen a moment ago, and leaves before the guard has made a step.
        foe.teleport(Location(world, 0.5, 70.0, 34.5))
        val before = bodyOf().sent.size
        seconds(1)
        assertEquals(emptyList<Location>(), bodyOf().sent.drop(before).filter { it.z > 29 })
        // Nor is one followed that leaves it. The looks for foes come once a second, so this is at several times between two of them.
        for (ticks in listOf(1, 4, 7, 10, 13)) {
            foe.teleport(Location(world, 0.5, 70.0, 29.5))
            // Behind its tower: a fake goes straight on.
            bodyOf().at = Location(world, 0.5, 70.0, 20.5)
            until("it goes for it", 20) { bodyOf().target?.let { it.z > 29 && it.z < 30 } == true }
            server.scheduler.performTicks(ticks.toLong())
            foe.teleport(Location(world, 0.5, 70.0, 34.5))
            server.scheduler.performTicks(2)
            // It has stopped, also when it was in the pause of a chase.
            repeat(12) {
                assertFalse(bodyOf().target?.let { it.z > 29 } == true, "$ticks, ${bodyOf().target}")
                server.scheduler.performTicks(1)
            }
        }
    }

    @Test
    fun `a guard that rests strikes nobody who has just left the claim`() {
        // The claim ends in the middle of the tower, and the land of others begins there.
        home = home.copy(centre = at(-88, -8))
        storage.stored[0] = home
        storage.stored += Colony(UUID.randomUUID(), UUID.randomUUID(), "Beta", at(88, -8), 1, Instant.EPOCH)
        player.location = Location(world, -44.5, 70.0, -8.5)
        begin()
        put(ItemStack.of(Material.IRON_SWORD))
        until("it has its sword") { bodyOf().held != null }
        bodyOf().entity.health = 6.0
        until("it is inside") { walls.isInRoom(bodyOf().at!!) && bodyOf().target == null }
        val here = bodyOf().at!!
        val outside = here.clone().apply { x = 0.2 }
        assertTrue(home.claim.containsBlock(world.key.toString(), -1, here.blockZ) && !home.claim.containsBlock(world.key.toString(), 0, here.blockZ))
        assertTrue(outside.distance(here) < 3, "$here")
        val foe = Foe(-1.0, here.z, here.y)
        until("alarm", 5) { isAlarm() }
        assertTrue(struck.isEmpty())
        foe.teleport(outside)
        seconds(1)
        assertTrue(struck.isEmpty())
        foe.teleport(outside.clone().apply { x = -1.0 })
        until("it strikes", 5) { struck.isNotEmpty() }
    }

    @Test
    fun `one at the door of a building comes first, also when nobody sees it`() {
        val hut = standing("residence", 1, 28, -8)
        begin()
        put(ItemStack.of(Material.IRON_SWORD))
        until("it has its sword") { bodyOf().held != null }
        Foe(4.5, -12.5)
        val before = graycolonycraft.home.House(hut, hut.blueprint!!).beforeDoor(world)!!
        val atDoor = Foe(before.x + 1, before.z - 1).also { hidden += it }
        until("it is there") { bodyOf().at!!.distance(atDoor.location) < 3 }
        assertTrue(struck.isEmpty(), "$struck")
        hidden.clear()
        until("it strikes") { struck.isNotEmpty() }
        assertSame(atDoor, struck.first())
    }

    @Test
    fun `one that it does not hurt is given up after a while, and counts again when it has moved`() {
        begin()
        put(ItemStack.of(Material.IRON_SWORD))
        until("it has its sword") { bodyOf().held != null }
        val foe = Foe(20.5, -20.5)
        until("alarm") { isAlarm() }
        // It is behind a fence: the guard cannot get near, however often it tries.
        val stays = Location(world, 8.5, 70.0, -8.5)
        repeat(420) {
            bodyOf().at = stays.clone()
            server.scheduler.performTicks(2)
        }
        assertFalse(isAlarm(), state)
        seconds(70)
        assertFalse(isAlarm(), state)
        foe.teleport(Location(world, 12.5, 70.0, -12.5))
        // Not behind a wall, wherever its round has led it: a fake goes straight on.
        bodyOf().at = stays.clone()
        until("alarm again", 10) { isAlarm() }
        strength = 0.1
        until("it strikes") { struck.size > 3 }
        seconds(40)
        assertTrue(isAlarm())
    }

    @Test
    fun `one that is near and cannot be hurt is given up too, until it hurts the guard`() {
        begin()
        put(ItemStack.of(Material.IRON_SWORD))
        until("it has its sword") { bodyOf().held != null }
        val foe = Foe(10.0, -10.0)
        val stays = Location(world, 8.5, 70.0, -8.5)
        fun stand(seconds: Int) = repeat(seconds * 10) {
            bodyOf().at = stays.clone()
            server.scheduler.performTicks(2)
        }
        stand(20)
        assertTrue(isAlarm())
        stand(40)
        assertFalse(isAlarm(), state)
        stand(120)
        assertFalse(isAlarm(), state)
        @Suppress("UnstableApiUsage", "DEPRECATION")
        val source = org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.MOB_ATTACK).withCausingEntity(foe).withDirectEntity(foe).build()
        @Suppress("DEPRECATION")
        server.pluginManager.callEvent(EntityDamageEvent(bodyOf().entity, EntityDamageEvent.DamageCause.ENTITY_ATTACK, source, 1.0))
        stand(3)
        assertTrue(isAlarm())
    }

    @Test
    fun `the guard of a tower that goes up has the range of the new level at once`() {
        begin()
        val who = guard
        Foe(45.5, 0.5)
        seconds(20)
        assertFalse(isAlarm(), state)
        service.replace(tower.copy(level = 2)) { }
        service.untilStored(storage)
        until("alarm", 10) { isAlarm() }
        assertEquals(listOf(who), service.workersOf(tower))
    }

    @Test
    fun `without a weapon it goes on patrol, raises the alarm and hides, and its owner reads once what it lacks`() {
        building("farm", 1, 25, 10)
        begin()
        until("it patrols") { state.startsWith("the guard patrols") }
        assertTrue(UNARMED in state, state)
        seconds(120)
        assertEquals(listOf(true), messages().filter { "guard" in it.lowercase() }.map { "Your guard has no weapon" in it })
        assertTrue(guards.onDuty(guard))
        val foe = Foe(20.5, -20.5)
        until("alarm", 5) { isAlarm() }
        foe.teleport(bodyOf().at!!.add(5.0, 0.0, 0.0))
        until("it is not on duty", 3) { !guards.onDuty(guard) }
        assertTrue(struck.isEmpty())
        foe.remove()
        seconds(12)
        assertTrue(guards.onDuty(guard))
        assertEquals(listOf("iron_sword" to 1), asksFor().map { it.item to it.count })
        // So that somebody can make it, and it finds its way here.
        assertEquals(listOf(tower.id to Tool.SWORD), asksFor().map { it.to?.id to it.kind })
        assertEquals(listOf("SWORD", "HELMET", "CHESTPLATE", "LEGGINGS", "BOOTS"), shared.wanted.toMake(home).map { it.what })
        put(ItemStack.of(Material.STONE_SWORD))
        assertEquals(emptyList<Any>(), asksFor(), "it lies there, and only has to be taken")
        until("it has it") { bodyOf().held?.type == Material.STONE_SWORD }
        assertFalse(UNARMED in state, state)
        assertEquals(emptyList<Any>(), asksFor())
    }

    @Test
    fun `it takes only a sword that its level allows, and asks for one`() {
        begin()
        setLevel(4)
        put(ItemStack.of(Material.DIAMOND_SWORD))
        seconds(20)
        assertNull(bodyOf().held)
        val request = asksFor().single()
        assertEquals(listOf("stone_sword", 1, 1), listOf(request.item, request.count, request.level))
        assertTrue(request.who.endsWith("There is a diamond sword, but ${guard.name} needs Strength 20 for it and has 4"), request.who)
        put(ItemStack.of(Material.STONE_SWORD))
        assertEquals(emptyList<Any>(), asksFor())
        until("it has it") { bodyOf().held?.type == Material.STONE_SWORD }
        setLevel(20)
        until("it has the better one") { bodyOf().held?.type == Material.DIAMOND_SWORD }
        setLevel(4)
        seconds(60)
        assertEquals(Material.DIAMOND_SWORD, bodyOf().held?.type)
        assertEquals(1, chest().count(Material.STONE_SWORD))
    }

    @Test
    fun `when its owner has chosen the bow it asks for one, which everybody may use`() {
        begin()
        service.skills.set(guard, Skills(emptyMap(), Skill.FOCUS, Skill.MANA))
        repeat(2) {
            guards.menu(home).single().click!!(player)
            opened!!.at(0)!!(player)
        }
        assertEquals(Tool.BOW, Weapons.of(world, tower))
        // No sword besides, or both would be made for it.
        assertEquals(listOf("bow" to 1, "arrow" to 128), asksFor().map { it.item to it.count })
        assertEquals(Tool.BOW, asksFor().first().kind)
        put(ItemStack.of(Material.BOW), ItemStack.of(Material.ARROW, 64))
        assertFalse(asksFor().any { it.item == "bow" })
        until("it has it") { bodyOf().held?.type == Material.BOW }
        assertFalse(asksFor().any { it.item == "bow" })
    }

    @Test
    fun `without a weapon that it can use it is judged by what its owner has chosen`() {
        begin()
        fun needs() = shared.neededNowBy(guard)?.main
        assertEquals(Skill.STRENGTH, needs())
        // A bow without arrows is no weapon, so nobody reads of a skill for bows.
        put(ItemStack.of(Material.BOW))
        seconds(30)
        assertEquals(Skill.STRENGTH, needs())
        Weapons.choose(world, tower, Tool.BOW)
        assertEquals(Skill.AGILITY, needs())
        Weapons.choose(world, tower, Tool.SWORD)
        assertEquals(Skill.STRENGTH, needs())
    }

    @Test
    fun `where two may work the owner reads who does what, and that a post is free`() {
        begin(level = 3)
        val (ada, ben) = service.workersOf(tower).also { assertEquals(2, it.size) }
        until("both patrol") { "${ada.name} patrols" in state && "${ben.name} patrols" in state }
        assertFalse("the guard patrols" in state || "free" in state, state)
        // Nobody is left to take the post.
        for (who in service.colonistsOf(home).filter { service.lifeOf(it).job == null } + ben) service.lose(who) {}
        until("one has gone") { service.workersOf(tower).size == 1 }
        seconds(5)
        assertTrue(state.startsWith("${ada.name} ") && state.endsWith("; one post is free"), state)
        assertFalse(ben.name in state || "nobody works" in state, state)
    }

    @Test
    fun `of two towers each asks under its own title`() {
        building("guard_tower", 1, 40, 0)
        begin()
        assertTrue(asksFor().isNotEmpty())
        assertTrue(asksFor().filter { it.to?.id == tower.id }.all { it.who.startsWith("the ${shared.builds.title(tower)}.") }, "${asksFor().map { it.who }}")
        assertTrue('#' in shared.builds.title(tower))
    }

    /** How often its [weapon] was used in a fight, and how many of these uses it has felt, when it is at level 99 in [good] only. */
    private fun fights(weapon: Material, good: Skill): Pair<Int, Int> {
        begin()
        service.skills.set(guard, Skills(mapOf(good to pointsAt(99)), Skill.FOCUS, Skill.MANA))
        service.skills.chance = Random(7)
        put(ItemStack.of(weapon), ItemStack.of(Material.ARROW, 64))
        fun used() = struck.size + shots
        until("it has its weapon") { bodyOf().held?.type == weapon }
        strength = 0.1
        Foe(10.5, -10.5)
        until("it has fought for a while") { used() >= 25 }
        return used() to damageOf(guards.workOf(guard)!!.tool!!)
    }

    @ParameterizedTest
    @CsvSource("STONE_SWORD, AGILITY", "BOW, STRENGTH")
    fun `the skill of the other weapon does not save the one in its hand`(weapon: Material, good: Skill) {
        val (used, felt) = fights(weapon, good)
        assertEquals(used, felt)
    }

    @ParameterizedTest
    @CsvSource("STONE_SWORD, STRENGTH", "BOW, AGILITY")
    fun `a guard who is good with its weapon wears it less`(weapon: Material, good: Skill) {
        val (used, felt) = fights(weapon, good)
        assertTrue(felt in 1..<used, "$felt of $used")
    }

    @Test
    fun `a sword with a name stays in its hand when another one of iron comes`() {
        begin()
        val named = ItemStack.of(Material.IRON_SWORD).apply { editMeta { it.displayName(net.kyori.adventure.text.Component.text("Old friend")) } }
        put(named)
        until("it has it") { bodyOf().held?.type == Material.IRON_SWORD }
        put(ItemStack.of(Material.IRON_SWORD))
        seconds(60)
        assertEquals(named.itemMeta, bodyOf().held?.itemMeta)
        assertEquals(emptyList<Any>(), asksFor())
    }

    // ---- Creepers

    /** With its weapon, on open ground north of the tower. */
    private fun standsReady(vararg weapon: ItemStack) {
        begin()
        put(*weapon)
        until("it has its weapon") { bodyOf().held?.type == weapon.first().type }
        bodyOf().putAt(Location(world, 0.5, 70.0, -22.5))
        strength = 1.0
    }

    @Test
    fun `it steps back from a creeper that swells after its blow, and strikes again when that is calm`() {
        standsReady(ItemStack.of(Material.IRON_SWORD))
        val creeper = Creeper(0.5, -27.5)
        until("it strikes") { struck.isNotEmpty() }
        creeper.fuseTicks = 2
        server.scheduler.performTicks(36)
        assertTrue(creeper.away > 6, "${creeper.away}, ${bodyOf().at}, ${bodyOf().sent.takeLast(4)}")
        assertEquals(1, struck.size)
        // It waits for it, and does not come near before it is calm.
        creeper.fuseTicks = 1
        repeat(60) {
            server.scheduler.performTicks(2)
            assertTrue(creeper.away > 6, "${creeper.away}")
        }
        assertEquals(1, struck.size)
        assertTrue(isAlarm())
        creeper.fuseTicks = 0
        until("it strikes again", 10) { struck.size == 2 }
    }

    @Test
    fun `one that has just begun to swell gets its blow first, and one that swells for longer does not`() {
        standsReady(ItemStack.of(Material.IRON_SWORD))
        val creeper = Creeper(0.5, -27.5).apply { fuseTicks = 3 }
        until("it strikes", 10) { struck.isNotEmpty() }
        creeper.remove()
        seconds(8)
        struck.clear()
        bodyOf().putAt(Location(world, 0.5, 70.0, -22.5))
        // The blow before is forgotten by now.
        val late = Creeper(0.5, -27.5).apply { fuseTicks = 20 }
        seconds(8)
        assertTrue(struck.isEmpty())
        assertTrue(late.away > 6, "${late.away}")
    }

    @Test
    fun `each blow at a creeper that lands counts, from as far as it reaches, and no other`() {
        standsReady(ItemStack.of(Material.IRON_SWORD))
        val body = bodyOf()
        val here = Location(world, 0.5, 70.0, -22.5)
        /** Whether it steps back as soon as a creeper so far [away] swells that it has gone for with this [force]. It does not get nearer to that. */
        fun stepsBack(away: Double, force: Double, strikes: Boolean): Boolean {
            strength = force
            struck.clear()
            body.leads = { body.at!! }
            val creeper = Creeper(here.x, here.z - away)
            var looks = 0
            until("it strikes from $away: $strikes", 10) {
                // Whoever does not get on is put on its way.
                if (struck.isEmpty()) body.putAt(here)
                struck.isNotEmpty() || (!strikes && ++looks > 50)
            }
            assertEquals(strikes, struck.isNotEmpty(), "$away")
            assertEquals(away, creeper.away, 0.01)
            val before = body.sent.size
            creeper.fuseTicks = 3
            server.scheduler.performTicks(4)
            val hasGone = body.sent.drop(before).any { it.distance(creeper.location) >= 6 }
            creeper.remove()
            body.leads = null
            // Until the blow is forgotten.
            seconds(8)
            return hasGone
        }
        assertFalse(stepsBack(2.75, 0.0, strikes = true), "one that is refused")
        assertFalse(stepsBack(2.85, 1.0, strikes = false), "out of reach")
        assertTrue(stepsBack(2.75, 1.0, strikes = true), "at the end of its reach")
        assertTrue(stepsBack(2.0, 1.0, strikes = true), "near")
    }

    @Test
    fun `a blow at another does not count as one at a creeper, there is one blow each`() {
        standsReady(ItemStack.of(Material.IRON_SWORD))
        val foe = Foe(0.5, -27.5)
        until("it strikes", 10) { struck.isNotEmpty() }
        foe.remove()
        val creeper = Creeper(bodyOf().at!!.x, bodyOf().at!!.z - 2).apply { fuseTicks = 3 }
        until("it strikes the creeper", 10) { creeper in struck }
    }

    @Test
    fun `it steps back at once from a creeper that it does not go for, in a fight with another`() {
        standsReady(ItemStack.of(Material.IRON_SWORD))
        Foe(0.5, -30.5)
        until("it fights", 10) { struck.isNotEmpty() }
        val beside = Creeper(bodyOf().at!!.x + 2, bodyOf().at!!.z).apply { fuseTicks = 1 }
        seconds(2)
        assertTrue(beside.away > 6, "${beside.away}")
    }

    @Test
    fun `it steps back at once from a creeper on its way home, although it would go for it if it were well`() {
        standsReady(ItemStack.of(Material.IRON_SWORD))
        bodyOf().putAt(Location(world, 0.5, 70.0, -36.5))
        bodyOf().entity.health = 8.0
        // So far off that its lookout names it before it is there.
        val onTheWay = Creeper(0.5, -24.5)
        until("it is near", 10) { onTheWay.away < 3 }
        onTheWay.fuseTicks = 1
        // Back, and not past it.
        server.scheduler.performTicks(12)
        assertTrue(onTheWay.away > 4 && bodyOf().at!!.z < onTheWay.location.z, "${bodyOf().at}")
        seconds(1)
        assertTrue(onTheWay.away > 6, "${onTheWay.away}")
    }

    @Test
    fun `with a bow it lets no creeper come near, and shoots from beyond its blast`() {
        standsReady(ItemStack.of(Material.BOW), ItemStack.of(Material.ARROW, 64))
        val creeper = Creeper(bodyOf().at!!.x, bodyOf().at!!.z - 3.5)
        until("it shoots", 10) { shots > 0 }
        assertTrue(creeper.away > 6, "${creeper.away}")
    }

    @Test
    fun `it steps back to where nobody is and no building`() {
        building("residence", 1, 0, -12)
        standsReady(ItemStack.of(Material.IRON_SWORD))
        // The straight way back leads to the residence, and that to the right to a villager.
        world.spawn(Location(world, 10.5, 70.0, -26.5), org.bukkit.entity.Villager::class.java)
        bodyOf().putAt(Location(world, 0.5, 70.0, -24.5))
        val creeper = Creeper(0.5, -26.5).apply { fuseTicks = 20 }
        val before = bodyOf().sent.size
        seconds(2)
        // Until the look it was on its round.
        val way = bodyOf().sent.drop(before).dropWhile { it.z > -20 }
        assertTrue(way.isNotEmpty() && way.all { it.x < -3 }, "$way")
        assertTrue(creeper.away > 6)
    }

    @Test
    fun `it does not step back out of the claim`() {
        standsReady(ItemStack.of(Material.IRON_SWORD))
        // The claim ends at z -96, behind the guard.
        assertFalse(home.claim.containsBlock(world.key.toString(), 0, -97))
        bodyOf().putAt(Location(world, 0.5, 70.0, -92.5))
        val creeper = Creeper(0.5, -90.5).apply { fuseTicks = 20 }
        val before = bodyOf().sent.size
        seconds(2)
        assertTrue(creeper.away > 6, "${creeper.away}")
        assertTrue(bodyOf().sent.drop(before).all { it.blockZ >= -96 }, "${bodyOf().sent.drop(before)}")
    }

    @Test
    fun `a gap between two corners is no way out`() {
        begin()
        val here = Location(world, 0.5, 70.0, -30.5)
        val creeper = Creeper(0.5, -32.5)
        fun wayOut() = Blast().wayOut(here, listOf(creeper), { true }, { true })
        assertTrue(wayOut() != null)
        // Only the four blocks at its corners are free.
        for ((x, z) in listOf(-1 to -31, 1 to -31, 0 to -32, 0 to -30)) for (y in 70..72) world.getBlockAt(x, y, z).type = Material.STONE
        assertEquals(null, wayOut())
    }

    /** Straight back from a creeper that is south of it; [mayBe] is the claim. */
    private fun wayNorth(mayBe: (Location) -> Boolean = { true }): Location? {
        val here = Location(world, 0.5, 70.0, -30.5)
        return Blast().wayOut(here, listOf(Creeper(0.5, -28.5)), mayBe) { true }
    }

    @Test
    fun `a way back needs two blocks of the claim to each side`() {
        begin()
        val straight = Location(world, 0.5, 70.0, -39.5)
        assertEquals(straight, wayNorth())
        assertEquals(straight, wayNorth { it.blockX < 3 })
        assertEquals(straight, wayNorth { it.blockX > -3 })
        for (beside in 1..2) {
            assertTrue(wayNorth { it.blockX < beside }!!.x < -5, "$beside")
            assertTrue(wayNorth { it.blockX > -beside }!!.x > 5, "$beside")
        }
    }

    @Test
    fun `a way back has nothing that hurts within two blocks to each side`() {
        begin()
        val straight = Location(world, 0.5, 70.0, -39.5)
        /** A row beside the straight way, from [top] down to [bottom]. */
        fun row(x: Int, type: Material, top: Int, bottom: Int) {
            for (z in -41..-32) for (y in bottom..top) world.getBlockAt(x, y, z).type = type
        }
        fun clear(x: Int) {
            row(x, Material.AIR, 71, 70)
            row(x, Material.DIRT, 69, 65)
        }
        for (x in listOf(1, 2, -1, -2)) for ((type, y) in listOf(Material.LAVA to 69, Material.LAVA to 70, Material.MAGMA_BLOCK to 69, Material.FIRE to 70, Material.CACTUS to 70)) {
            row(x, type, y, y)
            val way = wayNorth()
            assertTrue(way == null || way != straight && way.x * x < 0, "$type $y at $x: $way")
            clear(x)
        }
        // A fall of four blocks hurts, one of three does not.
        row(1, Material.AIR, 69, 66)
        assertTrue(wayNorth()!!.x < 0)
        world.getBlockAt(1, 66, -35).type = Material.DIRT
        row(1, Material.DIRT, 66, 66)
        assertEquals(straight, wayNorth())
        clear(1)
        // A wall is no harm, and neither is water.
        row(1, Material.STONE, 71, 70)
        assertEquals(straight, wayNorth())
        clear(1)
        row(1, Material.WATER, 69, 65)
        assertEquals(straight, wayNorth())
        clear(1)
        for (x in listOf(3, -3)) {
            row(x, Material.LAVA, 69, 69)
            assertEquals(straight, wayNorth(), "$x")
            clear(x)
        }
    }

    @Test
    fun `led another way than straight back it chooses anew`() {
        standsReady(ItemStack.of(Material.IRON_SWORD))
        val body = bodyOf()
        body.putAt(Location(world, 0.5, 70.0, -40.5))
        val creeper = Creeper(0.5, -38.5).apply { fuseTicks = 20 }
        until("it steps back", 5) { body.target?.let { it.z < -45 } == true }
        val first = body.target!!
        val start = body.at!!
        // Only on the way to this one.
        body.leads = { if (it == first) Location(world, 30.5, 70.0, start.z) else it }
        until("it chooses anew", 5) { body.target != first }
        assertTrue(body.at!!.x - start.x < 3, "${body.at}")
        seconds(3)
        assertTrue(creeper.away > 6, "${creeper.away}")
        assertTrue(body.at!!.x < 15, "${body.at}")
    }

    @Test
    fun `a place to which it was led another way is not chosen again until all is calm`() {
        begin()
        val here = Location(world, 0.5, 70.0, -30.5)
        val creeper = Creeper(0.5, -28.5).apply { fuseTicks = 1 }
        val blast = Blast()
        fun wayOut() = blast.wayOut(here, listOf(creeper), { true }) { true }!!
        fun dangers() = blast.dangers(here, listOf(creeper), null, null, 100)
        val first = wayOut()
        blast.goes(here, first)
        assertFalse(blast.strays(here.clone().add(1.5, 0.0, -1.0)) { true })
        assertEquals(first, wayOut())
        assertTrue(blast.strays(here.clone().add(1.7, 0.0, -1.0)) { true })
        assertEquals(1, dangers().size)
        assertTrue(wayOut() != first)
        creeper.fuseTicks = 0
        assertEquals(emptyList<CreeperMock>(), dangers())
        assertEquals(first, wayOut())
    }

    @Test
    fun `a sudden turn at the edge of the strip does not get it out of that before the next look`() {
        begin()
        // The strip ends at x 2, which is where the claim ends, or lava begins.
        val here = Location(world, -0.01, 70.0, -30.5)
        val creeper = Creeper(-0.01, -28.5).apply { fuseTicks = 1 }

        /** Led along the line, so far [beside] it in the end, and then straight away from it. At each look it is 0.4 blocks further. */
        fun endsAt(beside: Double, mayBe: (Location) -> Boolean): Location {
            val blast = Blast()
            val end = blast.wayOut(here, listOf(creeper), mayBe) { true }!!
            assertEquals(Location(world, -0.5, 70.0, -39.5), end)
            blast.goes(here, end)
            val at = here.clone()
            repeat(12) { look ->
                val off = here.x + (end.x - here.x) * (here.z - at.z) / 9 + beside
                val aside = if (look == 11) 0.4 else (0.25 * (off - at.x)).coerceIn(-0.3, 0.3)
                at.add(aside, 0.0, -sqrt(0.16 - aside * aside))
                if (blast.strays(at.clone(), mayBe)) return at
            }
            return at
        }
        for (beside in listOf(1.55, 1.95)) endsAt(beside) { it.blockX < 2 }.let { assertTrue(it.blockX < 2, "the border, $beside: $it") }
        for (z in -45..-25) world.getBlockAt(2, 69, z).type = Material.LAVA
        for (beside in listOf(1.55, 1.95)) endsAt(beside) { true }.let { assertTrue(it.blockX < 2, "lava, $beside: $it") }
    }

    @Test
    fun `led to the border of the claim or into what hurts it stops before it`() {
        standsReady(ItemStack.of(Material.IRON_SWORD))
        val body = bodyOf()
        // The claim ends at z -96, right behind the creeper.
        body.putAt(Location(world, 0.5, 70.0, -94.5))
        val creeper = Creeper(0.5, -96.5 + 1).apply { fuseTicks = 20 }
        until("it steps back", 5) { body.target?.let { it.z > -90 && it.z < -80 } == true }
        // Each way back that it chooses, but not the way to a foe or on its round.
        body.leads = { if (it.distance(creeper.location) in 5.0..12.0) Location(world, 0.5, 70.0, -110.5) else it }
        track.clear()
        seconds(3)
        assertTrue(track.filter { it.first == guard }.all { it.second.blockZ >= -96 }, "${body.at}")
        creeper.remove()
        body.leads = null
        // Lava that has come only after it has set off.
        seconds(8)
        body.putAt(Location(world, 0.5, 70.0, -40.5))
        val other = Creeper(0.5, -38.5).apply { fuseTicks = 20 }
        until("it steps back again", 5) { body.target?.let { it.z < -45 } == true }
        for (x in -1..1) world.getBlockAt(x, 69, -44).type = Material.LAVA
        track.clear()
        seconds(3)
        assertTrue(track.filter { it.first == guard }.none { it.second.hurts() }, "${body.at}")
        assertTrue(other.away > 6, "${other.away}")
    }

    @Test
    fun `stepping back on its way home it does not forget that it is hurt`() {
        standsReady(ItemStack.of(Material.IRON_SWORD))
        bodyOf().putAt(Location(world, 0.5, 70.0, -36.5))
        bodyOf().entity.health = 8.0
        val creeper = Creeper(0.5, -24.5)
        until("it is near", 10) { creeper.away < 3 }
        creeper.fuseTicks = 1
        repeat(20) {
            server.scheduler.performTicks(1)
            assertTrue(state.startsWith("the guard is badly hurt"), "$it: $state")
        }
        assertTrue(creeper.away > 5, "${creeper.away}")
        assertTrue(struck.isEmpty())
    }

    @Test
    fun `in its tower it cannot step back and strikes the one in the doorway`() {
        standsReady(ItemStack.of(Material.IRON_SWORD))
        val door = walls.house.beforeDoor(world)!!
        val creeper = Creeper(door.x, door.z)
        until("it sees it from inside", 10) {
            bodyOf().putAt(walls.house.behindDoor(world)!!)
            isAlarm()
        }
        creeper.fuseTicks = 20
        struck.clear()
        until("it strikes and strikes", 10) { struck.size > 2 }
        assertTrue(walls.isInside(bodyOf().at!!))
    }

    @Test
    fun `where there is no way out it goes on fighting`() {
        standsReady(ItemStack.of(Material.IRON_SWORD))
        for (x in -2..2) for (z in -25..-20) for (y in 70..72) if (x == -2 || x == 2 || z == -25 || z == -20) world.getBlockAt(x, y, z).type = Material.STONE
        val creeper = Creeper(0.5, -23.5).apply { fuseTicks = 20 }
        until("it strikes and strikes", 10) { struck.size > 2 }
        assertTrue(creeper.away < 3)
    }

    @Test
    fun `a creeper that it never hurts does not keep the alarm on`() {
        standsReady(ItemStack.of(Material.IRON_SWORD))
        strength = 0.0
        val creeper = Creeper(0.5, -27.5).apply { fuseTicks = 20 }
        until("alarm", 5) { isAlarm() }
        until("the alarm ends", 60) { !isAlarm() }
        seconds(20)
        assertFalse(isAlarm(), state)
        assertTrue(creeper.isValid)
    }

    // ---- Its weapon

    @Test
    fun `the better weapon counts unless its owner has chosen one, and nothing is lost when it changes`() {
        begin()
        put(ItemStack.of(Material.STONE_SWORD), ItemStack.of(Material.BOW), ItemStack.of(Material.ARROW, 64))
        fun arrows() = chest().count(Material.ARROW)
        until("it has the bow and arrows") { bodyOf().held?.type == Material.BOW && arrows() == 32 }
        val foe = Foe(10.5, -10.5)
        until("it shoots") { shots == 3 }
        assertTrue(struck.isEmpty())
        foe.remove()
        put(ItemStack.of(Material.IRON_SWORD))
        until("it has the iron one") { bodyOf().held?.type == Material.IRON_SWORD && arrows() == 61 }
        assertEquals(1, chest().count(Material.BOW))
        fun click() {
            guards.menu(home).single().click!!(player)
            opened!!.at(0)!!(player)
        }
        click()
        assertEquals(Tool.SWORD, Weapons.of(world, tower))
        click()
        assertEquals(Tool.BOW, Weapons.of(world, tower))
        until("it has the bow again") { bodyOf().held?.type == Material.BOW && arrows() == 29 }
        assertEquals(1, chest().count(Material.IRON_SWORD))
        assertEquals(listOf("arrow" to 128 - 29), asksFor().map { it.item to it.count })
        assertEquals(128, guards.keeps(tower, Material.ARROW))
        click()
        assertNull(Weapons.of(world, tower))
        // Without arrows a bow is no weapon.
        chest().remove(Material.IRON_SWORD)
        chest().remove(Material.ARROW)
        Foe(10.5, -10.5)
        until("it takes the sword") { bodyOf().held?.type == Material.STONE_SWORD }
        assertEquals(3 + 32, shots + chest().count(Material.ARROW))
        assertEquals(1, chest().count(Material.BOW))
        assertTrue(world.entities.none { it is Item })
    }

    @Test
    fun `with a full chest its weapons change places, and the quiver is filled up when few arrows are left`() {
        begin()
        put(ItemStack.of(Material.STONE_SWORD))
        until("it has the sword") { bodyOf().held?.type == Material.STONE_SWORD }
        put(ItemStack.of(Material.BOW), ItemStack.of(Material.ARROW, 64))
        while (chest().firstEmpty() >= 0) chest().setItem(chest().firstEmpty(), ItemStack.of(Material.COBBLESTONE, 64))
        until("it has the bow and arrows") { bodyOf().held?.type == Material.BOW && chest().count(Material.ARROW) == 32 }
        assertEquals(listOf(1, 0), listOf(Material.STONE_SWORD, Material.BOW).map { chest().count(it) })
        val foe = Foe(10.5, -10.5)
        until("it has shot most of them") { shots == 26 }
        foe.remove()
        until("its quiver is full again") { chest().count(Material.ARROW) == 64 - 32 - shots }
        assertTrue(world.entities.none { it is Item })
    }

    // ---- Its armour

    @Test
    fun `the first guard has the best armour and the second the next, and it is worn down in the chest`() {
        begin(level = 3)
        val precious = ItemStack.of(Material.DIAMOND_BOOTS).apply {
            editMeta {
                it.displayName(text("Mine"))
                (it as Damageable).damage = type.maxDurability - 2
            }
        }
        put(
            ItemStack.of(Material.IRON_SWORD), ItemStack.of(Material.IRON_SWORD), ItemStack.of(Material.LEATHER_HELMET), ItemStack.of(Material.DIAMOND_HELMET),
            ItemStack.of(Material.IRON_HELMET), ItemStack.of(Material.IRON_CHESTPLATE), precious,
        )
        val (first, second) = service.workersOf(tower)
        until("both are dressed") { bodyOf(first).worn.size == 3 && bodyOf(second).worn.size == 1 }
        assertEquals(setOf(Material.DIAMOND_HELMET, Material.IRON_CHESTPLATE, Material.DIAMOND_BOOTS), bodyOf(first).worn.values.map { it.type }.toSet())
        assertEquals(Material.IRON_HELMET, bodyOf(second).worn.getValue(EquipmentSlot.HEAD).type)
        @Suppress("UnstableApiUsage", "DEPRECATION")
        fun hit(who: Colonist, cause: EntityDamageEvent.DamageCause, damage: Double) =
            server.pluginManager.callEvent(EntityDamageEvent(bodyOf(who).entity, cause, org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.MOB_ATTACK).build(), damage))
        fun inChest(type: Material) = chest().contents.filterNotNull().single { it.type == type }
        hit(first, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 9.0)
        assertEquals(listOf(2, 0, 2), listOf(Material.DIAMOND_HELMET, Material.IRON_HELMET, Material.IRON_CHESTPLATE).map { damageOf(inChest(it)) })
        // One use was left, and that it keeps.
        assertEquals(precious.type.maxDurability - 1, damageOf(inChest(Material.DIAMOND_BOOTS)))
        hit(first, EntityDamageEvent.DamageCause.DROWNING, 9.0)
        assertEquals(2, damageOf(inChest(Material.DIAMOND_HELMET)))
        hit(second, EntityDamageEvent.DamageCause.PROJECTILE, 1.0)
        assertEquals(1, damageOf(inChest(Material.IRON_HELMET)))
        until("the boots are off") { EquipmentSlot.FEET !in bodyOf(first).worn }
        // A plain one breaks in the end, and the next one is worn.
        repeat(200) { hit(first, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 20.0) }
        assertEquals(0, chest().count(Material.DIAMOND_HELMET) + chest().count(Material.IRON_CHESTPLATE))
        assertEquals(1, chest().count(Material.DIAMOND_BOOTS))
    }

    @Test
    fun `fire, lava, hot floor and cactus wear its armour too, and what is named or enchanted keeps its last use`() {
        begin()
        put(ItemStack.of(Material.IRON_SWORD))
        fun with(type: Material, left: Int, change: (ItemStack) -> Unit = {}) = ItemStack.of(type).apply {
            editMeta { (it as Damageable).damage = type.maxDurability - left }
            change(this)
        }
        val causes = listOf(
            EntityDamageEvent.DamageCause.FIRE, EntityDamageEvent.DamageCause.LAVA, EntityDamageEvent.DamageCause.HOT_FLOOR, EntityDamageEvent.DamageCause.CONTACT,
        )
        for (cause in causes) {
            val named = with(Material.DIAMOND_BOOTS, 3) { item -> item.editMeta { it.displayName(text("Mine")) } }
            val enchanted = with(Material.DIAMOND_HELMET, 3) { it.addUnsafeEnchantment(Enchantment.PROTECTION, 1) }
            put(named, enchanted, with(Material.IRON_CHESTPLATE, 3))
            until("it is dressed, $cause") { bodyOf().worn.size == 3 }
            repeat(3) {
                @Suppress("UnstableApiUsage", "DEPRECATION")
                server.pluginManager.callEvent(
                    EntityDamageEvent(bodyOf().entity, cause, org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.LAVA).build(), 8.0),
                )
            }
            assertEquals(0, chest().count(Material.IRON_CHESTPLATE), "$cause")
            for (item in listOf(named, enchanted)) {
                assertEquals(item.type.maxDurability - 1, damageOf(chest().contents.filterNotNull().single { it.type == item.type }), "$cause ${item.type}")
            }
            until("all is off, $cause") { bodyOf().worn.isEmpty() }
            chest().remove(Material.DIAMOND_BOOTS)
            chest().remove(Material.DIAMOND_HELMET)
        }
    }

    @Test
    fun `the menu says when there is too little armour for a full set, and nobody reads it in the chat`() {
        begin()
        put(ItemStack.of(Material.IRON_SWORD), ItemStack.of(Material.IRON_HELMET), ItemStack.of(Material.IRON_CHESTPLATE), ItemStack.of(Material.IRON_LEGGINGS))
        until("it is dressed") { bodyOf().worn.size == 3 }
        fun lines(): String {
            guards.menu(home).single().click!!(player)
            return opened!!.inventory.contents.filterNotNull().flatMap { it.lore().orEmpty() }
                .joinToString(" ") { net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(it) }
        }
        assertTrue("Boots: none" in lines(), lines())
        put(ItemStack.of(Material.IRON_BOOTS))
        until("it wears all") { bodyOf().worn.size == 4 }
        assertFalse("Boots: none" in lines(), lines())
        assertTrue(messages().none { "armor" in it })
    }

    @Test
    fun `it wears only what its level allows and asks for the rest, and what it wears it keeps when its skill falls`() {
        begin()
        setLevel(4)
        seconds(3)
        put(ItemStack.of(Material.DIAMOND_HELMET), ItemStack.of(Material.LEATHER_BOOTS))
        until("it has the boots on") { bodyOf().worn.keys == setOf(EquipmentSlot.FEET) }
        assertEquals(listOf("leather_helmet", "leather_chestplate", "leather_leggings"), asksForArmour().map { it.item })
        assertTrue(asksForArmour().all { it.count == 1 && it.level == 1 })
        val who = asksForArmour().first().who
        assertTrue(who.endsWith("There is a diamond helmet, but ${guard.name} needs Strength 20 for it and has 4"), who)
        val page = (guards as ShowsArmour).armourOf(guard)!!.picture.lore()!!.joinToString(" ") { net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(it) }
        for (words in listOf("may wear armor of leather, gold, copper or chain.", "Can wear iron from Strength 8 on (now 4).", "Boots: leather boots", "Helmet: none", "needs Strength 20 for it and has 4."))
            assertTrue(words in page, page)
        assertNull((guards as ShowsArmour).armourOf(service.colonistsOf(home).first { it.id != guard.id }))
        setLevel(20)
        until("it has the helmet on") { bodyOf().worn[EquipmentSlot.HEAD]?.type == Material.DIAMOND_HELMET }
        assertEquals(listOf("iron_chestplate" to 20, "iron_leggings" to 20), asksForArmour().map { it.item to it.level })
        seconds(3)
        setLevel(4)
        seconds(30)
        assertEquals(Material.DIAMOND_HELMET, bodyOf().worn[EquipmentSlot.HEAD]?.type)
        // Taken out and put back it is one like any other.
        chest().remove(Material.DIAMOND_HELMET)
        until("it is off") { EquipmentSlot.HEAD !in bodyOf().worn }
        seconds(3)
        put(ItemStack.of(Material.DIAMOND_HELMET))
        seconds(30)
        assertNull(bodyOf().worn[EquipmentSlot.HEAD])
        assertEquals(1, chest().count(Material.DIAMOND_HELMET))
    }

    @Test
    fun `of two guards the one who may use less gets what it can wear, and only the other one waits for iron`() {
        begin(level = 3)
        val (first, second) = service.workersOf(tower)
        setLevel(30, first)
        setLevel(3, second)
        seconds(3)
        put(ItemStack.of(Material.CHAINMAIL_HELMET))
        until("the second has it") { bodyOf(second).worn[EquipmentSlot.HEAD]?.type == Material.CHAINMAIL_HELMET }
        assertEquals(listOf("iron_helmet" to 20), asksForArmour().filter { it.kind == Tool.HELMET }.map { it.item to it.level })
        assertNull(bodyOf(first).worn[EquipmentSlot.HEAD])
        put(ItemStack.of(Material.IRON_HELMET))
        until("the first has that") { bodyOf(first).worn[EquipmentSlot.HEAD]?.type == Material.IRON_HELMET }
        assertEquals(Material.CHAINMAIL_HELMET, bodyOf(second).worn[EquipmentSlot.HEAD]?.type)
        assertTrue(asksForArmour().none { it.kind == Tool.HELMET })
    }

    @Test
    fun `just what nobody wears is spare, also of two alike, and what is too good for all stays`() {
        begin(level = 3)
        service.workersOf(tower).forEach { setLevel(8, it) }
        seconds(3)
        val named = ItemStack.of(Material.IRON_HELMET).apply { editMeta { it.displayName(text("Mine")) } }
        put(ItemStack.of(Material.IRON_HELMET), ItemStack.of(Material.IRON_HELMET), ItemStack.of(Material.IRON_HELMET), ItemStack.of(Material.DIAMOND_HELMET))
        fun spare() = shared.goods.toolsIn(tower, shared.stores.containersOf(world, tower)).flatMap { it.second }
        assertEquals(listOf(Material.IRON_HELMET), spare().map { it.type })
        assertTrue(shared.goods.isForWarehouse(tower, spare().single()))
        chest().removeItem(ItemStack.of(Material.IRON_HELMET))
        assertEquals(emptyList<Any>(), spare())
        // One with a name does not leave by itself, as with tools.
        put(named)
        assertTrue(spare().none { it.isSimilar(named) && shared.goods.isForWarehouse(tower, it) })
    }

    // ---- Hurt, and at night

    @Test
    fun `badly hurt it withdraws behind the door of its tower until it is better`() {
        begin()
        put(ItemStack.of(Material.IRON_SWORD))
        until("it has its sword") { bodyOf().held != null }
        strength = 0.1
        val foe = Foe(20.5, -20.5)
        until("it strikes") { struck.isNotEmpty() }
        bodyOf().entity.health = 10.5
        seconds(3)
        assertEquals("the guard fights a zombie", state)
        bodyOf().entity.health = 9.5
        until("it is inside") { walls.isInRoom(bodyOf().at!!) }
        val strikes = struck.size
        seconds(5)
        assertEquals("the guard is badly hurt and recovers in the tower", state)
        val door = world.blockAt(tower.site.at(tower.blueprint!!.parts.entries.first { it.value.block.endsWith("_door") }.key))
        assertFalse((door.blockData as Door).isOpen)
        bodyOf().entity.health = 19.0
        seconds(5)
        assertTrue(walls.isInRoom(bodyOf().at!!))
        assertEquals(strikes, struck.size)
        // In there it defends itself.
        foe.teleport(bodyOf().at!!.add(1.0, 0.0, 0.0))
        until("it strikes in there", 5) { struck.size > strikes }
        foe.teleport(Location(world, 20.5, 70.0, -20.5))
        bodyOf().entity.health = 20.0
        val now = struck.size
        until("it is back at the foe") { struck.size > now }
        assertFalse(walls.isInside(bodyOf().at!!))
    }

    /** It has its sword and is inside with [health]. */
    private fun restsWith(health: Double) {
        begin()
        put(ItemStack.of(Material.IRON_SWORD))
        until("it has its sword") { bodyOf().held != null }
        bodyOf().entity.health = health
        until("it is inside") { walls.isInRoom(bodyOf().at!!) }
    }

    @Test
    fun `on its way home it strikes what is beside it and does not stop for that, but no creeper`() {
        standsReady(ItemStack.of(Material.IRON_SWORD))
        bodyOf().putAt(Location(world, 0.5, 70.0, -36.5))
        bodyOf().entity.health = 9.0
        val creeper = Creeper(1.5, -31.5)
        val foe = Foe(1.5, -26.5)
        until("it is inside", 20) { walls.isInRoom(bodyOf().at!!) }
        assertEquals(setOf<Entity>(foe), struck.toSet())
        assertTrue(creeper.isValid)
        // Nowhere on the way was it for longer than a moment.
        val way = track.filter { it.first == guard && it.second.z in -35.0..-14.0 }.map { it.second.z }
        assertTrue(way.size < 21 / 0.25 + 20, "${way.size}")
    }

    @Test
    fun `it goes on home at once when a blow has ended its walk, also just after one of its own`() {
        standsReady(ItemStack.of(Material.IRON_SWORD))
        bodyOf().putAt(Location(world, 0.5, 70.0, -36.5))
        bodyOf().entity.health = 9.0
        Foe(1.5, -26.5)
        until("it strikes", 10) { struck.isNotEmpty() }
        repeat(6) {
            bodyOf().target = null
            server.scheduler.performTicks(2)
            assertTrue(bodyOf().walking, "$it")
        }
    }

    @Test
    fun `well again it stays inside while a foe is at the door, but not for ever`() {
        restsWith(9.0)
        val foe = Foe(0.0, 0.0).also { hidden += it }
        foe.teleport(walls.house.beforeDoor(world)!!)
        seconds(2)
        bodyOf().entity.health = 20.0
        seconds(20)
        assertTrue(walls.isInRoom(bodyOf().at!!), "$state, ${foe.location}, ${walls.house.beforeDoor(world)}")
        assertTrue(struck.isEmpty())
        until("it comes out", 60) { !walls.isInside(bodyOf().at!!) }
    }

    @Test
    fun `it does not come out to a foe at the door that its lookout has given up`() {
        restsWith(9.0)
        Foe(0.0, 0.0).also { hidden += it }.teleport(walls.house.beforeDoor(world)!!)
        until("alarm", 5) { isAlarm() }
        until("the alarm ends", 45) { !isAlarm() }
        assertTrue(walls.isInRoom(bodyOf().at!!))
        bodyOf().entity.health = 20.0
        seconds(5)
        assertTrue(walls.isInRoom(bodyOf().at!!), state)
    }

    @Test
    fun `one that came out hurt goes in again after each further blow, also when it has healed a little`() {
        restsWith(6.0)
        until("it comes out", 80) { !walls.isInside(bodyOf().at!!) }
        bodyOf().entity.health = 8.0
        seconds(5)
        assertFalse(state.startsWith("the guard is badly hurt"), state)
        val being = bodyOf().entity
        being.health = 7.0
        server.pluginManager.callEvent(EntityDamageEvent(being, EntityDamageEvent.DamageCause.ENTITY_ATTACK, org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.MOB_ATTACK).build(), 1.0))
        until("it rests", 10) { state.startsWith("the guard is badly hurt") }
    }

    @Test
    fun `one that does not heal comes out after a while, and goes in again only after a further blow`() {
        restsWith(6.0)
        seconds(50)
        assertTrue(walls.isInRoom(bodyOf().at!!))
        until("it comes out", 30) { !walls.isInside(bodyOf().at!!) }
        val before = track.size
        seconds(60)
        assertTrue(state.startsWith("the guard patrols") || state.startsWith("the guard keeps watch"), state)
        assertTrue(track.drop(before).any { !walls.isInside(it.second) })
        bodyOf().entity.health = 5.0
        until("it rests") { state == "the guard is badly hurt and recovers in the tower" }
    }

    @Test
    fun `one that heals slowly stays inside until two thirds are back`() {
        restsWith(4.0)
        for (health in 5..13) {
            bodyOf().entity.health = health.toDouble()
            seconds(8)
            assertTrue(walls.isInRoom(bodyOf().at!!), "$health")
        }
        bodyOf().entity.health = 14.0
        until("it comes out", 10) { !walls.isInside(bodyOf().at!!) }
    }

    @Test
    fun `of two guards one has the watch until midnight and the other after it, and one alone has it all night`() {
        begin(level = 3)
        seconds(3)
        fun onDuty() = service.workersOf(tower).map(guards::onDuty)
        assertEquals(listOf(true, true), onDuty())
        world.time = 14000
        assertEquals(listOf(true, false), onDuty())
        world.time = 19000
        assertEquals(listOf(false, true), onDuty())
        world.time = 1000
        assertEquals(listOf(true, true), onDuty())
        // Nobody else is ever on duty.
        assertTrue(service.colonistsOf(home).filter { it !in service.workersOf(tower) }.none(guards::onDuty))
        service.replace(tower.copy(level = 1)) { }
        until("one is left") { service.workersOf(tower).size == 1 }
        world.time = 14000
        assertEquals(listOf(true), onDuty())
        world.time = 19000
        assertEquals(listOf(true), onDuty())
        assertNotEquals(0, service.colonistsOf(home).size)
    }

    @Test
    fun `it learns by a blow that hurts, up to a limit in each minute, and not by one that does not`() {
        standsReady(ItemStack.of(Material.IRON_SWORD))
        strength = 0.0
        val learnt = Learnt(service, guard)
        val foe = Foe(0.5, -25.5)
        until("it strikes") { struck.size >= 3 }
        learnt.assertIs(0.0)
        strength = 0.01
        val before = struck.size
        until("it has hurt it") { struck.size == before + 3 }
        learnt.assertIs(3 * Act.BLOW.points)
        until("it has struck often", 60) { struck.size == before + 20 }
        learnt.assertIs(Act.BLOW.most!!)
        assertTrue(foe.isValid)
    }

    @Test
    fun `it learns by an arrow that hurts a foe, and not by one that hits somebody else or is refused`() {
        standsReady(ItemStack.of(Material.BOW), ItemStack.of(Material.ARROW, 64))
        val learnt = Learnt(service, guard, bow = true)
        val foe = Foe(0.5, -35.5)
        until("it shoots") { shots > 0 }
        learnt.assertIs(0.0)
        val arrow = world.entities.filterIsInstance<org.bukkit.entity.AbstractArrow>().first()
        arrow.shooter = bodyOf().entity
        foe.remove()
        val other = Foe(40.5, 40.5)
        @Suppress("UnstableApiUsage", "DEPRECATION")
        fun hits(whom: Entity, damage: Double = 3.0, isRefused: Boolean = false) {
            val source = org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.ARROW).withCausingEntity(bodyOf().entity).withDirectEntity(arrow).build()
            val event = org.bukkit.event.entity.EntityDamageByEntityEvent(arrow, whom, EntityDamageEvent.DamageCause.PROJECTILE, source, damage)
            event.isCancelled = isRefused
            server.pluginManager.callEvent(event)
        }
        hits(player)
        hits(other, damage = 0.0)
        hits(other, isRefused = true)
        learnt.assertIs(0.0)
        hits(other)
        learnt.assertIs(Act.ARROW_HIT.points)
        repeat(20) { hits(other) }
        learnt.assertIs(Act.ARROW_HIT.most!!)
    }

    // ---- Its orders

    private fun nameOf(item: ItemStack) = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(item.itemMeta.itemName())
    private fun buttons() = guards.menuOf(tower).map { nameOf(it.picture) }.filter { name -> listOf("Patrol", "Hold", "Follow me").any(name::startsWith) }
    private fun press(button: String, by: PlayerMock = player) {
        by.openInventory(server.createInventory(null, 9))
        guards.menuOf(tower).single { nameOf(it.picture).startsWith(button) }.click!!(by)
    }

    /** False: the click is none for the guards. */
    private fun click(block: Block, action: Action = Action.RIGHT_CLICK_BLOCK): Boolean =
        PlayerInteractEvent(player, action, null, block, BlockFace.UP, EquipmentSlot.HAND).also(server.pluginManager::callEvent).useInteractedBlock() == Event.Result.DENY

    private fun ground(x: Int, z: Int) = world.getBlockAt(x, 69, z)

    private fun hold(x: Int, z: Int) {
        press("Hold")
        assertTrue(click(ground(x, z)))
        until("the order counts") { service.holdOf(tower) == at(x, z) }
    }

    private fun isAt(x: Int, z: Int, who: Colonist = guard) = bodyOf(who).at!!.distance(Location(world, x + 0.5, 70.0, z + 0.5)) < 1

    private fun refusal(block: Block): String {
        messages()
        assertTrue(click(block))
        seconds(5)
        assertNull(service.holdOf(tower))
        return messages().single()
    }

    @Test
    fun `it holds the block that its owner clicks, and patrols again when he says so`() {
        building("farm", 1, 25, 10)
        begin()
        assertEquals(listOf("Patrol (now)", "Hold", "Follow me"), buttons())
        hold(15, -20)
        assertEquals(listOf("Patrol", "Hold (now)", "Follow me"), buttons())
        // Later clicks are his own again.
        assertFalse(click(ground(3, -20)))
        until("it is there") { state.startsWith("the guard holds its place") && isAt(15, -20) }
        track.clear()
        bodyOf().sent.clear()
        seconds(120)
        assertTrue(track.filter { it.first == guard }.all { (_, place) -> place.distance(Location(world, 15.5, 70.0, -19.5)) < 1 })
        assertTrue(bodyOf().sent.isEmpty(), "${bodyOf().sent}")
        press("Patrol")
        until("it patrols") { state.startsWith("the guard patrols") && !isAt(15, -20) && service.holdOf(tower) == null }
        assertEquals(listOf("Patrol (now)", "Hold", "Follow me"), buttons())
    }

    @Test
    fun `it comes down from the platform for its order`() {
        begin()
        until("it keeps watch", 300) { walls.isOnPlatform(bodyOf().at!!) }
        hold(15, -20)
        until("it is there") { isAt(15, -20) }
    }

    @Test
    fun `of two guards one stands beside the other`() {
        begin(level = 3)
        hold(15, -20)
        val both = service.workersOf(tower)
        until("both are there") { both.all { bodyOf(it).at!!.distance(Location(world, 15.5, 70.0, -19.5)) < 1.3 } && state.split("holds its place").size == 3 }
        val (one, other) = both.map { bodyOf(it).at!!.block }
        assertNotEquals(one, other)
    }

    @Test
    fun `a block where they cannot stand is refused in plain words, and the next click counts`() {
        building("residence", 1, 25, 10)
        home = home.copy(centre = at(0, -60))
        storage.stored[0] = home
        begin()
        press("Hold")
        assertTrue("outside your land" in refusal(ground(3, 33)))
        assertTrue("too far" in refusal(ground(60, -60)))
        world.getBlockAt(20, 71, -20).type = Material.STONE
        assertTrue("no room" in refusal(ground(20, -20)))
        world.getBlockAt(20, 70, -25).type = Material.OAK_FENCE
        assertTrue("no room" in refusal(world.getBlockAt(20, 70, -25)))
        ground(11, -25).type = Material.MAGMA_BLOCK
        assertTrue("hurts" in refusal(ground(10, -25)))
        assertTrue("inside a building" in refusal(world.getBlockAt(walls.house.behindDoor(world)!!).getRelative(0, -1, 0)))
        for (x in 9..11) for (z in -21..-19) if (x != 10 || z != -20) for (y in 70..72) world.getBlockAt(x, y, z).type = Material.STONE
        assertTrue("on foot" in refusal(ground(10, -20)))
        assertTrue(click(ground(15, -20)))
        until("the order counts") { service.holdOf(tower) == at(15, -20) }
    }

    @Test
    fun `he can think better of it, and has half a minute`() {
        begin()
        for (stop in listOf<() -> Unit>(
            { assertTrue(click(ground(15, -20), Action.LEFT_CLICK_BLOCK)) },
            { server.pluginManager.callEvent(PlayerToggleSneakEvent(player, true)) },
            { seconds(31) },
        )) {
            press("Hold")
            messages()
            stop()
            assertTrue("has not changed" in messages().single())
            assertFalse(click(ground(15, -20)))
        }
        seconds(2)
        assertNull(service.holdOf(tower))
    }

    @Test
    fun `when the block is gone or built over they patrol again, and he reads it once`() {
        begin()
        for (spoil in listOf<() -> Unit>({ ground(15, -20).type = Material.AIR }, { world.getBlockAt(15, 70, -20).type = Material.STONE })) {
            hold(15, -20)
            until("it is there") { isAt(15, -20) }
            messages()
            spoil()
            until("it has its old order", 20) { service.holdOf(tower) == null && " its place" !in state }
            seconds(20)
            assertEquals(1, messages().count { "can no longer stand at 15, 70, -20" in it })
            ground(15, -20).type = Material.GRASS_BLOCK
            world.getBlockAt(15, 70, -20).type = Material.AIR
        }
    }

    @Test
    fun `where a building goes up nobody holds a place, for the builder would wait`() {
        begin()
        hold(15, -20)
        until("it is there") { isAt(15, -20) }
        val site = Building(UUID.randomUUID(), home.id, "farm", 1, at(18, -22), Look.SOUTH, BuildingState.UNDER_CONSTRUCTION, Instant.now())
        assertTrue(!site.site.isBeside(site.design!!, 15.5, -19.5, 0.3))
        service.add(site) { }
        until("it has its old order", 20) { service.holdOf(tower) == null && " its place" !in state }
    }

    @Test
    fun `without a way to its place it is not put there, and gives up in the end`() {
        begin()
        hold(15, -20)
        for (x in 13..17) for (z in -22..-18) if (x in listOf(13, 17) || z in listOf(-22, -18)) for (y in 70..72) world.getBlockAt(x, y, z).type = Material.STONE
        messages()
        until("it patrols", 600) { service.holdOf(tower) == null }
        assertTrue(track.none { (who, place) -> who == guard && place.distance(Location(world, 15.5, 70.0, -19.5)) < 1 })
        assertEquals(1, messages().count { "they find no way there" in it })
    }

    @Test
    fun `when only one of two guards finds a way, that one holds the place and the order stays`() {
        begin(level = 3)
        hold(15, -20)
        until("one is there") { service.workersOf(tower).any { isAt(15, -20, it) } }
        val there = service.workersOf(tower).first { isAt(15, -20, it) }
        val other = service.workersOf(tower).first { it != there }
        bodyOf(other).at = walls.house.beforeDoor(world)!!
        // The first one is inside of these walls, and the other one cannot get in.
        for (x in 13..17) for (z in -22..-18) if (x in listOf(13, 17) || z in listOf(-22, -18)) for (y in 70..72) world.getBlockAt(x, y, z).type = Material.STONE
        messages()
        seconds(600)
        assertEquals(at(15, -20), service.holdOf(tower))
        assertTrue(isAt(15, -20, there), state)
        assertTrue(messages().none { "can no longer stand" in it })
        press("Patrol")
        until("nobody holds it") { service.holdOf(tower) == null }
    }

    @Test
    fun `an order that cannot be stored is told, and the one before goes on`() {
        begin()
        press("Hold")
        messages()
        storesHolds = false
        assertTrue(click(ground(15, -20)))
        until("he reads it") { messages().any { "could not be saved" in it } }
        storesHolds = true
        assertNull(service.holdOf(tower))
        assertEquals("Patrol (now)", buttons().first())
    }

    @Test
    fun `holding its place it fights what is near, leaves alone what is far, and comes back`() {
        begin()
        put(ItemStack.of(Material.IRON_SWORD))
        until("it has its sword") { bodyOf().held?.type == Material.IRON_SWORD }
        hold(15, -20)
        until("it is there") { isAt(15, -20) }
        val far = Foe(-15.5, -20.5)
        seconds(20)
        assertTrue(struck.isEmpty() && isAt(15, -20))
        far.remove()
        val near = Foe(25.5, -20.5)
        until("it strikes") { struck.isNotEmpty() }
        near.remove()
        until("it is back") { state.startsWith("the guard holds its place") && isAt(15, -20) }
    }

    private fun awayFromPlayer(who: Colonist = guard) = bodyOf(who).at!!.distance(player.location)

    /** As fast as a player walks. */
    private fun walk(toX: Double, toZ: Double) {
        while (true) {
            val here = player.location
            val way = Location(world, toX, 70.0, toZ, here.yaw, 0f).toVector().subtract(here.toVector())
            if (way.length() < 0.3) return
            player.location = here.add(way.normalize().multiply(0.4)).apply { direction = way.clone().setY(0) }
            server.scheduler.performTicks(2)
        }
    }

    @Test
    fun `they come along 2 to 5 blocks behind, on foot, and stand when he stands`() {
        begin(level = 3)
        val both = service.workersOf(tower)
        press("Follow me")
        assertEquals(listOf("Patrol", "Hold", "Follow me (now)"), buttons())
        until("they are there") { both.all { awayFromPlayer(it) in 1.9..5.1 } }
        assertTrue("follows ${player.name}" in state, state)
        both.forEach { bodyOf(it).sent.clear() }
        seconds(30)
        assertTrue(both.all { bodyOf(it).sent.size <= 2 }, "${both.map { bodyOf(it).sent }}")
        both.forEach { bodyOf(it).sent.clear() }
        track.clear()
        val before = server.currentTick
        walk(30.5, -40.5)
        // Not a new way in each look.
        assertTrue(both.all { bodyOf(it).sent.size <= (server.currentTick - before) / 10 + 3 }, "${both.map { bodyOf(it).sent.size }} in ${server.currentTick - before}")
        seconds(10)
        assertTrue(both.all { awayFromPlayer(it) in 1.9..5.1 }, "${both.map { awayFromPlayer(it) }}")
        assertNotEquals(bodyOf(both[0]).at!!.block, bodyOf(both[1]).at!!.block)
        // Nobody was put anywhere.
        for (who in both) track.filter { it.first == who }.zipWithNext().forEach { (one, next) -> assertTrue(one.second.distance(next.second) < 1) }
    }

    @Test
    fun `who stands right before his eyes steps behind him`() {
        begin()
        press("Follow me")
        until("it is there") { awayFromPlayer() in 1.9..5.1 }
        bodyOf().at = player.location.add(player.location.direction.setY(0).normalize().multiply(2))
        seconds(8)
        val to = bodyOf().at!!.toVector().subtract(player.location.toVector())
        assertTrue(to.dot(player.location.direction) < 0.1, "$to")
    }

    @Test
    fun `to follow ends when he leaves his land, logs off, dies or goes to another world, and then the last order goes on`() {
        home = home.copy(centre = at(0, -60))
        storage.stored[0] = home
        begin()
        hold(15, -20)
        val start = player.location
        val other = WorldMock(Material.GRASS_BLOCK, 69).also(server::addWorld)
        for (end in listOf<() -> Unit>(
            { player.location = Location(world, 0.5, 70.0, 34.5) },
            { player.health = 0.0 },
            { server.pluginManager.callEvent(PlayerChangedWorldEvent(player, other)) },
            { player.disconnect() },
        )) {
            press("Follow me")
            assertEquals("Follow me (now)", buttons().last())
            until("it follows") { awayFromPlayer() < 5.1 }
            end()
            seconds(2)
            if (player.isOnline && player.isDead) player.respawn()
            if (player.isOnline) player.location = start
            assertEquals(listOf("Patrol", "Hold (now)", "Follow me"), buttons())
            if (player.isOnline) until("it is back") { isAt(15, -20) }
        }
    }

    @Test
    fun `nobody follows over the border, and not one who is beyond it`() {
        home = home.copy(centre = at(0, -60))
        storage.stored[0] = home
        begin()
        player.location = Location(world, 0.5, 70.0, 34.5)
        press("Follow me")
        assertEquals("Patrol (now)", buttons().first())
        // He looks into his land: behind him is the border.
        player.location = Location(world, 20.5, 70.0, 31.2, 180f, 0f)
        press("Follow me")
        until("it is there") { awayFromPlayer() in 1.0..5.1 }
        seconds(20)
        assertTrue(track.filter { it.first == guard }.all { (_, place) -> home.claim.containsBlock(world.key.toString(), place.blockX, place.blockZ) })
    }

    @Test
    fun `who follows is awake all night, fights what is near and rests when it is badly hurt`() {
        begin(level = 3)
        put(ItemStack.of(Material.IRON_SWORD), ItemStack.of(Material.IRON_SWORD))
        val both = service.workersOf(tower)
        until("they have swords") { both.all { bodyOf(it).held != null } }
        press("Follow me")
        world.time = 14000
        assertTrue(both.all(guards::onDuty))
        walk(30.5, -40.5)
        until("they are there") { both.all { awayFromPlayer(it) < 5.1 } }
        val foe = Foe(38.5, -40.5)
        until("they strike") { struck.isNotEmpty() }
        foe.remove()
        until("they are back") { both.all { awayFromPlayer(it) < 5.1 } && state.split("follows").size == 3 }
        bodyOf(both[0]).entity.health = 5.0
        until("it rests") { walls.isInRoom(bodyOf(both[0]).at!!) }
        bodyOf(both[0]).entity.health = 20.0
        until("it is back") { both.all { awayFromPlayer(it) < 5.1 } }
        press("Patrol")
        assertEquals(1, both.count(guards::onDuty))
    }

    @Test
    fun `nobody else gives orders`() {
        begin()
        val other = server.addPlayer()
        press("Hold", other)
        press("Follow me", other)
        assertEquals("Patrol (now)", buttons().first())
        assertNull(other.nextMessage())
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `nobody goes after a foe through a gap in the land`(isGap: Boolean) {
        // The square and what the tower has won end at z 31, and there is more land from 48 on.
        val won = listOfNotNull(LandChunk(0, 2).takeUnless { isGap }, LandChunk(0, 3))
        home = home.copy(centre = at(0, -60), won = WonLand(won))
        storage.stored[0] = home
        begin(level = 2)
        put(ItemStack.of(Material.IRON_SWORD))
        until("it has its sword") { bodyOf().held != null }
        Foe(0.5, 49.5)
        val before = bodyOf().sent.size
        if (isGap) repeat(20) {
            seconds(1)
            assertFalse(isAlarm(), state)
        } else until("alarm") { isAlarm() }
        if (isGap) assertEquals(emptyList<Location>(), bodyOf().sent.drop(before).filter { it.z > 32 })
    }
}
