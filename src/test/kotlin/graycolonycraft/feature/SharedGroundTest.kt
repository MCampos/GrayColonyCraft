package graycolonycraft.feature

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.BodyRegistry
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.Hands
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Stores
import graycolonycraft.building.Tool
import graycolonycraft.building.blockAt
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.untilStored
import graycolonycraft.farm.FarmFeature
import graycolonycraft.farm.fieldOf
import graycolonycraft.life.Restraint
import graycolonycraft.life.Shelter
import graycolonycraft.life.isFoe
import graycolonycraft.npc.Population
import graycolonycraft.skill.NoLuck
import net.kyori.adventure.text.Component.text
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Container
import org.bukkit.block.data.type.Door
import org.bukkit.damage.DamageType
import org.bukkit.entity.AbstractArrow
import org.bukkit.entity.Arrow
import org.bukkit.entity.Cow
import org.bukkit.entity.Entity
import org.bukkit.entity.Item
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.entity.Villager
import org.bukkit.entity.Wolf
import org.bukkit.entity.Zombie
import org.bukkit.event.entity.EntityCombustByEntityEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent.DamageCause
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import org.bukkit.util.Vector
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.damage.DamageSourceMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import java.util.function.Consumer
import kotlin.math.roundToInt

private const val RESIDENCE = "residence"

/**
 * What several features build on: a fight, the alarm, and goods that are carried, with bodies that are fakes. The worker of the [Pump]
 * is a guard here. Its chest is at 0, 70, 0. The fakes stop at a wall and at a closed door.
 */
internal class SharedGroundTest {
    private inner class FakeBody(val who: Colonist, start: Location) : Body {
        var at: Location? = start.clone()
        var target: Location? = null
        var held: ItemStack? = null
        var worn: Map<EquipmentSlot, ItemStack> = emptyMap()

        val entity = object : PlayerMock(server, "Body${bodies.size}") {
            override fun hasLineOfSight(other: Entity) = sees

            override fun attack(target: Entity) {
                struck += target to (held?.type ?: Material.AIR)
            }

            override fun <T : Projectile> launchProjectile(projectile: Class<out T>, velocity: Vector?, function: Consumer<in T>?): T {
                shots += velocity!!.clone()
                return super.launchProjectile(projectile, velocity, function).also { arrows += it as Arrow }
            }
        }.also { it.location = start }

        init {
            registry.add(who.id)
        }

        override val being: LivingEntity? get() = at?.let { entity.apply { location = it.clone() } }
        override val location get() = at?.clone()
        override val walking get() = target != null

        override fun walkTo(place: Location, slowly: Boolean) {
            target = place.clone()
        }

        override fun putAt(place: Location) {
            target = null
            at = place.clone()
            puts++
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
            val to = target ?: return
            val here = at ?: return
            val way = to.toVector().subtract(here.toVector())
            val next = here.clone().add(way.clone().multiply(minOf(0.25, way.length()) / way.length().coerceAtLeast(0.001)))
            if (way.length() < 0.01 || isWall(next)) target = null else at = next
        }
    }

    /** It fetches arrows for its bow, and fights [foe]. */
    private inner class Guard(at: Workshop) : Labourer(at) {
        init {
            this@SharedGroundTest.carried = at.hands
        }

        override val doing = "the guard fights"
        override val tool get() = weapon
        override val armour get() = chest().contents.filterNotNull().find { it.type == Material.IRON_HELMET }?.let { mapOf(EquipmentSlot.HEAD to it) }.orEmpty()

        override fun work(world: World, owner: Player) {
            val store = store(world)
            if (hands.contents.isEmpty() && store.count("arrow") > 0) {
                fetch(world, store, "arrow", 2)
                return
            }
            if (foe?.let { fight(it) } != true) throw Waits("there is no foe")
        }
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var people: Population
    private lateinit var shared: Shared
    private lateinit var home: Colony
    private lateinit var pump: Building
    private var running: List<Running> = emptyList()
    private val storage = MemoryStorage()
    private val registry = BodyRegistry()
    private val bodies = mutableListOf<FakeBody>()
    private val struck = mutableListOf<Pair<Entity, Material>>()
    private val shots = mutableListOf<Vector>()
    private val arrows = mutableListOf<Arrow>()
    private var carried = Hands()
    private var weapon: Tool? = Tool.SWORD
    private var foe: Mob? = null
    private var sees = true
    private var onDuty = false
    private var puts = 0
    private var asked: List<Request> = emptyList()

    @BeforeEach
    fun start() {
        Features.use(Features.standard + Pump)
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        // Its own crews know nothing of the buildings here, and would take them for gone.
        server.scheduler.cancelTasks(plugin)
        world = object : WorldMock(Material.GRASS_BLOCK, 69) {
            // The mock cannot save.
            override fun save() = Unit
        }
        server.addWorld(world)
        for (x in -4..4) for (z in -4..4) world.loadChunk(x, z)
        player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 5.5)
        home = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", at(0, 70, 8), 1, Instant.EPOCH)
        pump = building("pump", 0, 0)
        storage.stored += home
        world.getBlockAt(0, 70, 0).type = Material.CHEST
    }

    private fun begin() {
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger).also { it.skills.chance = NoLuck }
        people = Population(plugin, service, { running.flatMap { it.activities } }) { who, _, place -> FakeBody(who, place).also { bodies += it } }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }) { _, _, _ -> InstantBuilder }, Stores(service), people, { running }) { _, _ -> }
        val crew = Crew(shared, "pump") { Guard(it) }
        val guards = object : Running by crew {
            override fun onDuty(who: Colonist) = onDuty && who.id == guard.id
            override fun keeps(building: Building, item: Material) = if (building.id == pump.id && item == Material.STRING) 4 else 0
            override fun requests(colony: Colony) = asked
        }
        running = listOf(guards, Shelter(shared), FarmFeature.start(shared))
        server.pluginManager.registerEvents(Restraint(people, shared.leaves), plugin)
        server.scheduler.runTaskTimer(plugin, Runnable { bodies.forEach { it.tick() } }, 1, 1)
        people.start()
    }

    @AfterEach
    fun stop() {
        try {
            if (::service.isInitialized) service.close()
        } finally {
            MockBukkit.unmock()
            Features.use(Features.standard)
        }
        registry.assertNoError()
    }

    private fun at(x: Int, y: Int, z: Int) = BlockPosition(world.key.toString(), x, y, z)

    private fun building(type: String, x: Int, z: Int, state: BuildingState = BuildingState.FINISHED) =
        Building(UUID.randomUUID(), home.id, type, 1, at(x, 70, z), Look.SOUTH, state, Instant.EPOCH).also { storage.buildings += it }

    /** With all its blocks. */
    private fun residence(x: Int, z: Int) = building(RESIDENCE, x, z).also { house ->
        for ((cell, part) in house.blueprint!!.parts) {
            val block = world.blockAt(house.site.at(cell))
            // The mock does not know the states of every block.
            if (part.block.endsWith("_door")) block.setBlockData(Bukkit.createBlockData(house.site.blockString(part)), false) else block.type = Material.matchMaterial(part.block)!!
        }
    }

    private fun isWall(place: Location): Boolean = listOf(0, 1).any {
        val block = world.getBlockAt(place.blockX, place.y.roundToInt() + it, place.blockZ)
        block.type.isSolid && (block.blockData as? Door)?.isOpen != true
    }

    private fun inventoryOf(building: Building): Inventory = (world.blockAt(Stores(service).chestOf(building)!!).state as Container).inventory
    private fun chest(): Inventory = (world.getBlockAt(0, 70, 0).state as org.bukkit.block.Chest).blockInventory
    private fun Inventory.count(type: Material) = contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private val guard get() = service.workerOf(pump)!!
    private fun bodyOf(who: Colonist) = people.personOf(who)?.body as FakeBody?
    private fun seconds(count: Int) = server.scheduler.performTicks(count * 20L)

    private fun until(what: String, most: Int = 120, done: () -> Boolean) {
        repeat(most * 10) {
            if (done()) return
            server.scheduler.performTicks(2)
        }
        assertTrue(done(), "$what: ${running.firstNotNullOfOrNull { it.stateOf(pump) }}")
    }

    private fun zombie(x: Double, z: Double) = world.spawn(Location(world, x, 70.0, z), Zombie::class.java)
    private fun lying() = world.entities.filterIsInstance<Item>().sumOf { it.itemStack.amount }

    // ---- Fighting

    @Test
    fun `it goes after its foe, strikes it with its sword, and the sword wears`() {
        chest().addItem(ItemStack.of(Material.IRON_SWORD))
        begin()
        val zombie = zombie(12.5, 0.5).also { foe = it }
        until("it strikes") { struck.size == 1 }
        val here = bodyOf(guard)!!.at!!
        assertTrue(here.distance(zombie.location) <= 2.8, "$here")
        zombie.teleport(Location(world, 0.5, 70.0, 14.5))
        until("it strikes again") { struck.size == 4 }
        assertTrue(bodyOf(guard)!!.at!!.distance(zombie.location) <= 2.8)
        assertEquals(setOf(zombie to Material.IRON_SWORD), struck.toSet())
        assertEquals(4, (carried.tool!!.itemMeta as Damageable).damage)
        assertEquals(0, puts)
        zombie.remove()
        seconds(5)
        assertEquals(4, struck.size)
        assertEquals("the pumper waits: there is no foe", running[0].stateOf(pump))
    }

    @Test
    fun `it shoots from afar as long as it has arrows, and none of them can be had again`() {
        weapon = Tool.BOW
        chest().addItem(ItemStack.of(Material.BOW), ItemStack.of(Material.ARROW, 2))
        begin()
        foe = zombie(12.5, 0.5)
        until("it has shot twice") { shots.size == 2 }
        assertEquals(0, struck.size)
        assertEquals(0, carried.count(Material.ARROW))
        assertEquals(0, chest().count(Material.ARROW))
        assertEquals(2, (carried.tool!!.itemMeta as Damageable).damage)
        for (arrow in arrows) {
            assertEquals(AbstractArrow.PickupStatus.DISALLOWED, arrow.pickupStatus)
            assertTrue(isShotByColonist(arrow))
        }
        until("it goes on with its hand") { struck.size > 0 }
        assertEquals(2, shots.size)
        assertEquals(0, lying())
    }

    @Test
    fun `it neither strikes nor shoots what it does not see`() {
        weapon = Tool.BOW
        chest().addItem(ItemStack.of(Material.BOW), ItemStack.of(Material.ARROW, 2))
        sees = false
        begin()
        foe = zombie(0.5, 5.5)
        seconds(30)
        assertEquals(0 to 0, struck.size to shots.size)
    }

    @Test
    fun `an arrow comes to where it is aimed at`() {
        for (to in listOf(Vector(16.0, 0.0, 0.0), Vector(6.0, -4.0, 6.0), Vector(-9.0, 5.0, 9.0))) {
            val place = Vector(0, 0, 0)
            val speed = aim(place, to)
            assertEquals(3.0, speed.length(), 1e-6)
            // As the game moves it.
            var nearest = Double.MAX_VALUE
            repeat(12) {
                for (part in 1..10) nearest = minOf(nearest, place.clone().add(speed.clone().multiply(part / 10.0)).distance(to))
                place.add(speed)
                speed.multiply(0.99).setY(speed.y - 0.05)
            }
            assertTrue(nearest < 0.4, "$to: $nearest")
        }
    }

    @Test
    fun `foes are monsters that belong to nobody`() {
        begin()
        fun zombie(change: Zombie.() -> Unit = {}) = zombie(5.5, 5.5).apply(change)
        assertTrue(isFoe(zombie()))
        assertFalse(isFoe(zombie { customName(text("Bob")) }))
        assertFalse(isFoe(zombie { addPassenger(player) }))
        assertFalse(isFoe(zombie { setLeashHolder(player) }))
        val others = listOf(Cow::class.java, Villager::class.java, Wolf::class.java).map { world.spawn(Location(world, 5.5, 70.0, 5.5), it) }
        for (other in others + player) assertFalse(isFoe(other), "$other")
        seconds(3)
        val body = bodyOf(guard)!!.entity
        assertFalse(isFoe(body))
    }

    @Test
    fun `a colonist and its arrow harm foes only, and others harm whom they like`() {
        begin()
        seconds(3)
        val body = bodyOf(guard)!!.entity
        val zombie = zombie(5.5, 5.5)
        val pet = world.spawn(Location(world, 5.5, 70.0, 5.5), Wolf::class.java)
        val other = bodyOf(service.colonistsOf(home).first { it.id != guard.id })!!.entity
        body.shoot(zombie, ItemStack.of(Material.BOW))
        val shot = arrows.single()
        val foreign = world.spawn(Location(world, 5.5, 75.0, 5.5), Arrow::class.java)
        fun hurts(by: Entity, whom: Entity): Boolean {
            val source = DamageSourceMock(DamageType.PLAYER_ATTACK, by, by, null)
            return !EntityDamageByEntityEvent(by, whom, DamageCause.ENTITY_ATTACK, source, 1.0).also(server.pluginManager::callEvent).isCancelled
        }
        fun burns(by: Entity, whom: Entity) = !EntityCombustByEntityEvent(by, whom, 5f).also(server.pluginManager::callEvent).isCancelled
        // Also when the one who shot it is not there any more.
        shot.shooter = null
        for (by in listOf(body, shot)) {
            assertTrue(hurts(by, zombie) && burns(by, zombie))
            for (whom in listOf(player, pet, other)) assertFalse(hurts(by, whom) || burns(by, whom), "$by, $whom")
        }
        for (by in listOf(player, zombie, foreign)) assertTrue(hurts(by, pet) && burns(by, pet), "$by")
    }

    @Test
    fun `with leave a colonist strikes one animal in one tick, and nothing else is let off`() {
        begin()
        seconds(3)
        val body = bodyOf(guard)!!.entity
        val mate = service.colonistsOf(home).first { it.id != guard.id }
        val (cow, other) = List(2) { world.spawn(Location(world, 5.5, 70.0, 5.5), Cow::class.java) }
        fun hurts(by: Entity, whom: Entity, how: DamageCause = DamageCause.ENTITY_ATTACK): Boolean {
            val source = DamageSourceMock(DamageType.PLAYER_ATTACK, body, by, null)
            return !EntityDamageByEntityEvent(by, whom, how, source, 1.0).also(server.pluginManager::callEvent).isCancelled
        }
        assertFalse(hurts(body, cow))
        body.shoot(zombie(5.5, 5.5), ItemStack.of(Material.BOW))
        shared.leaves.give(guard, cow)
        assertTrue(hurts(body, cow))
        assertFalse(hurts(body, other))
        assertFalse(hurts(body, player))
        assertFalse(hurts(body, cow, DamageCause.ENTITY_SWEEP_ATTACK))
        assertFalse(hurts(arrows.single(), cow), "an arrow")
        assertFalse(hurts(bodyOf(mate)!!.entity, cow), "another colonist")
        assertTrue(EntityCombustByEntityEvent(body, cow, 5f).also(server.pluginManager::callEvent).isCancelled)
        server.scheduler.performTicks(1)
        assertFalse(hurts(body, cow))
    }

    @Test
    fun `the armour that is seen is a copy, which neither a death nor a stop nor a new body leaves behind`() {
        chest().addItem(ItemStack.of(Material.IRON_SWORD), ItemStack.of(Material.IRON_HELMET))
        begin()
        foe = zombie(6.5, 0.5)
        until("it strikes") { struck.isNotEmpty() }
        val first = guard
        val body = bodyOf(first)!!
        assertEquals(setOf(EquipmentSlot.HEAD), body.worn.keys)
        // The game wears down what it has on. That does not come into the chest.
        body.worn.getValue(EquipmentSlot.HEAD).editMeta(Damageable::class.java) { it.damage = 100 }
        fun assertOneHelmet() {
            val helmet = chest().contents.filterNotNull().single { it.type == Material.IRON_HELMET }
            assertEquals(1 to 0, helmet.amount to (helmet.itemMeta as Damageable).damage)
            assertEquals(0, world.entities.filterIsInstance<Item>().count { it.itemStack.type == Material.IRON_HELMET })
            assertTrue(world.persistentDataContainer.keys.none { "helmet" in it.key || it.key.startsWith("hands_") })
        }
        assertOneHelmet()

        // Another body wears it anew.
        people.personOf(first)!!.vanish()
        until("it strikes in another body") { bodyOf(first).let { it != null && it !== body && it.worn.isNotEmpty() } }
        assertOneHelmet()

        // Its hands come out at a death: only the sword is in them.
        val left = running[0].lost(first)!!
        assertEquals(Material.IRON_SWORD, left.tool!!.type)
        assertTrue(left.isEmpty)
        assertEquals(emptyMap<EquipmentSlot, ItemStack>(), bodyOf(first)!!.worn)
        assertOneHelmet()
        running.forEach { it.close() }
        assertOneHelmet()
    }

    // ---- The alarm

    private fun inside(house: Building, who: Colonist): Boolean = bodyOf(who)?.at?.let { it.x in house.corner.x - 6.0..house.corner.x + 1.0 && it.z in house.corner.z + 1.0..house.corner.z + 7.0 } == true

    private fun isOpen(house: Building): Boolean {
        val (cell, _) = house.blueprint!!.parts.entries.first { (_, part) -> part.block.endsWith("_door") }
        return (world.blockAt(house.site.at(cell)).blockData as Door).isOpen
    }

    @Test
    fun `at an alarm everybody goes into its home or the nearest house and shuts the door, and comes out when it is over`() {
        val near = residence(6, 16)
        val far = residence(-14, 16)
        begin()
        seconds(3)
        val all = service.colonistsOf(home)
        val lives = all.first { it.id != guard.id }
        service.change(lives) { it.copy(home = far.id) }
        assertFalse(all.any { inside(near, it) || inside(far, it) })
        // All are nearer to the near one.
        for (who in all) bodyOf(who)!!.putAt(Location(world, 0.5, 70.0, 5.5))
        var wasOpen = false
        repeat(400) {
            if (it % 10 == 0) shared.alarm.raise(home)
            server.scheduler.performTicks(2)
            wasOpen = wasOpen || isOpen(near)
        }
        assertTrue(wasOpen)
        assertTrue(inside(far, lives), "${bodyOf(lives)!!.at}")
        for (who in all - lives) assertTrue(inside(near, who), "${bodyOf(who)!!.at}")
        assertFalse(isOpen(near) || isOpen(far))
        assertTrue(all.all { people.personOf(it)!!.calledAway == "is hiding, because there is an alarm" })
        // It ends by itself after 10 seconds, and some are out within the next 2.
        var opens = false
        repeat(240) {
            server.scheduler.performTicks(1)
            opens = opens || isOpen(near)
        }
        assertFalse(shared.alarm.isOn(home))
        until("all are out", 300) {
            opens = opens || isOpen(near)
            all.none { inside(near, it) || inside(far, it) }
        }
        assertTrue(opens)
        // The door stays open for who stands beside it. The guard waits there for a foe, and a FakeBody can get stuck in the step before the door.
        all.forEach { bodyOf(it)!!.putAt(Location(world, 0.5, 70.0, 0.5)) }
        until("nobody is at the doors, and they are shut", 120) { !isOpen(near) && !isOpen(far) }
    }

    @Test
    fun `who is on duty fights on during the alarm, and hides like all others when it is not`() {
        val house = residence(6, 16)
        chest().addItem(ItemStack.of(Material.IRON_SWORD))
        onDuty = true
        begin()
        foe = zombie(8.5, 0.5)
        repeat(30) {
            shared.alarm.raise(home)
            seconds(1)
        }
        assertTrue(struck.size > 10, "${struck.size}")
        assertFalse(inside(house, guard))
        onDuty = false
        repeat(30) {
            shared.alarm.raise(home)
            seconds(1)
        }
        assertTrue(inside(house, guard))
    }

    @Test
    fun `the alarm of a colony is not heard in another one`() {
        begin()
        seconds(3)
        val other = home.copy(id = UUID.randomUUID())
        shared.alarm.raise(other)
        assertFalse(shared.alarm.isOn(home))
        shared.alarm.raise(home, 400)
        seconds(10)
        assertTrue(shared.alarm.isOn(home))
        assertTrue(service.colonistsOf(home).all { bodyOf(it)?.at != null })
    }

    // ---- Goods

    @Test
    fun `goods go out and in to the last item, also while a player has the chest open`() {
        begin()
        chest().addItem(ItemStack.of(Material.STRING, 10), ItemStack.of(Material.COAL, 40), ItemStack.of(Material.IRON_PICKAXE))
        chest().addItem(ItemStack.of(Material.COAL, 5).apply { editMeta { it.itemName(text("Mine")) } })
        player.openInventory(chest())
        val goods = shared.goods
        // A pickaxe is a tool, the coal with a name is the player's, and the worker keeps some string.
        assertEquals(mapOf(Material.STRING to 6, Material.COAL to 40), goods.spare(world, pump))
        val hands = Hands()
        assertEquals(6, goods.fetch(world, pump, hands, Material.STRING, 100))
        assertEquals(30, goods.fetch(world, pump, hands, Material.COAL, 30))
        assertEquals(0, goods.fetch(world, pump, hands, Material.IRON_PICKAXE, 1))
        assertEquals(mapOf(Material.STRING to 6, Material.COAL to 30), hands.contents)
        assertEquals(listOf(4, 15, 1), listOf(Material.STRING, Material.COAL, Material.IRON_PICKAXE).map { chest().count(it) })
        assertEquals(12, goods.bring(world, pump, hands, Material.COAL, 12))
        assertEquals(18, goods.bring(world, pump, hands, Material.COAL))
        assertEquals(0, goods.bring(world, pump, hands, Material.COAL))
        assertEquals(45, chest().count(Material.COAL))
        assertEquals(mapOf(Material.STRING to 6), hands.contents)
        assertEquals(0, lying())
    }

    @Test
    fun `what does not fit stays where it is`() {
        begin()
        val goods = shared.goods
        for (slot in 0..25) chest().setItem(slot, ItemStack.of(Material.STONE, 64))
        chest().setItem(26, ItemStack.of(Material.COAL, 60))
        val hands = Hands().apply { add(Material.COAL, 10) }
        assertEquals(4, goods.bring(world, pump, hands, Material.COAL))
        assertEquals(0, goods.bring(world, pump, hands, Material.COAL))
        assertEquals(6 to 64, hands.count(Material.COAL) to chest().count(Material.COAL))
        // 36 stacks are in the hands at most: 34 of them, one of coal and one of stone with 10.
        hands.add(Material.DIRT, 34 * 64)
        hands.add(Material.STONE, 10)
        assertEquals(54, goods.fetch(world, pump, hands, Material.STONE, 1000))
        assertEquals(26 * 64, hands.count(Material.STONE) + chest().count(Material.STONE) - 10)
    }

    @Test
    fun `when somebody empties the chest, or it is gone or not loaded, nothing moves and nothing is loaded`() {
        begin()
        val goods = shared.goods
        val hands = Hands().apply { add(Material.COAL, 8) }
        chest().addItem(ItemStack.of(Material.STONE, 20))
        assertEquals(20, goods.spare(world, pump)[Material.STONE])
        // In the same tick, after the look.
        chest().clear()
        assertEquals(0, goods.fetch(world, pump, hands, Material.STONE, 20))
        world.getBlockAt(0, 70, 0).type = Material.FURNACE
        assertEquals(0, goods.bring(world, pump, hands, Material.COAL))
        world.getBlockAt(0, 70, 0).type = Material.AIR
        assertEquals(0, goods.bring(world, pump, hands, Material.COAL))
        world.getBlockAt(0, 70, 0).type = Material.CHEST
        chest().addItem(ItemStack.of(Material.STONE, 20))
        world.unloadChunk(0, 0)
        assertEquals(0, goods.fetch(world, pump, hands, Material.STONE, 20))
        assertEquals(0, goods.bring(world, pump, hands, Material.COAL))
        assertFalse(world.isChunkLoaded(0, 0))
        assertEquals(mapOf(Material.COAL to 8), hands.contents)
        world.loadChunk(0, 0)
        assertEquals(20, chest().count(Material.STONE))
    }

    @Test
    fun `the farmer keeps seed for its field twice, and only huts where somebody works have goods`() {
        val farm = building("farm", 0, -30)
        val hut = building(Blueprints.BUILDERS_HUT.name, 30, 0)
        building(RESIDENCE, 30, 20)
        begin()
        assertEquals(listOf(pump.id, farm.id), shared.goods.huts(home).map { it.id })
        assertTrue(shared.goods.huts(home).none { it.id == hut.id })
        world.blockAt(Stores(service).chestOf(farm)!!).type = Material.BARREL
        val field = fieldOf(farm.blueprint!!).size
        assertTrue(field > 0)
        inventoryOf(farm).addItem(ItemStack.of(Material.WHEAT_SEEDS, 2 * field + 7), ItemStack.of(Material.WHEAT, 9))
        assertEquals(mapOf(Material.WHEAT_SEEDS to 7, Material.WHEAT to 9), shared.goods.spare(world, farm))
    }

    @Test
    fun `nobody fetches from the Builder's Hut what any order still needs, and a cancelled order needs nothing`() {
        val hut = building(Blueprints.BUILDERS_HUT.name, 0, 30)
        val now = building(RESIDENCE, 30, 20, BuildingState.UNDER_CONSTRUCTION)
        val waits = building("farm", 0, -30, BuildingState.UNDER_CONSTRUCTION)
        begin()
        world.blockAt(Stores(service).chestOf(hut)!!).type = Material.CHEST
        assertEquals(now.id, shared.builds.current(home)!!.id)
        fun needOf(order: Building) = order.blueprint!!.run { steps.filter { it !== core } }.groupingBy { it.item }.eachCount()
        val (item, both) = needOf(now).mapNotNull { (item, count) -> needOf(waits)[item]?.let { item to count + it } }.maxBy { it.second }
        val type = Material.matchMaterial(item)!!
        assertTrue(both >= 4, "$item $both")
        val goods = shared.goods
        inventoryOf(hut).addItem(ItemStack.of(type, both + 10), ItemStack.of(Material.COAL, 3))
        assertEquals(mapOf(type to 10, Material.COAL to 3), goods.spare(world, hut))
        // The builder takes half of it.
        val load = shared.builds.handsAt(world, hut.site)!!
        assertTrue(load.takeOutOf(Stores(service).containersOf(world, hut).first(), item, both / 2))
        assertEquals(10, goods.spare(world, hut)[type])
        // One of the blocks stands, and what stands needs nothing.
        val step = now.blueprint!!.run { steps.first { it !== core && it.item == item && it.parts.size == 1 } }
        val (cell, part) = step.parts.entries.single().toPair()
        world.blockAt(now.site.at(cell)).blockData = Bukkit.createBlockData(now.site.blockString(part))
        val hands = Hands()
        assertEquals(11, goods.fetch(world, hut, hands, type, 1000))
        assertEquals(0, goods.fetch(world, hut, hands, type, 1))
        assertEquals(null, goods.spare(world, hut)[type])
        assertEquals(null, shared.builds.cancel(home))
        service.untilStored(storage)
        until("only the other order is there") { shared.builds.current(home)?.id == waits.id }
        val left = inventoryOf(hut).count(type)
        val more = left - maxOf(0, needOf(waits)[item]!! - both / 2)
        assertTrue(more > 0)
        assertEquals(more, goods.fetch(world, hut, hands, type, 1000))
        assertEquals(both + 10, hands.count(type) + load.count(type) + inventoryOf(hut).count(type))
    }

    @Test
    fun `what the builder needs is to be brought to the chest of its hut, and other requests to where they say`() {
        val hut = building(Blueprints.BUILDERS_HUT.name, 0, 30)
        storage.buildings.remove(pump)
        pump = building("pump", 0, 0, BuildingState.UNDER_CONSTRUCTION)
        val farm = building("farm", 0, -30)
        begin()
        world.blockAt(Stores(service).chestOf(hut)!!).type = Material.CHEST
        shared.builds.resume()
        assertNotNull(shared.builds.current(home))
        inventoryOf(hut).addItem(ItemStack.of(Material.OAK_PLANKS, 1))
        asked = listOf(Request("bread", 3, "all"), Request("wheat_seeds", 2, "the Farm", farm), Request("wheat_seeds", 0, "the Farm", farm))
        val expected = listOf(Triple("oak_planks", 1, hut.id), Triple("spruce_planks", 1, hut.id), Triple("wheat_seeds", 2, farm.id))
        assertEquals(expected.toSet(), shared.goods.lacking(world, home).map { Triple(it.item, it.count, it.to!!.id) }.toSet())
    }
}
