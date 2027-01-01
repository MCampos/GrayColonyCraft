package graycolonycraft.life

import graycolonycraft.GrayColonyCraftPlugin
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
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.PassingStorageException
import graycolonycraft.colony.untilStored
import graycolonycraft.feature.Activity
import graycolonycraft.feature.Features
import graycolonycraft.feature.LeftBehind
import graycolonycraft.feature.Pump
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.npc.Population
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Chest
import org.bukkit.damage.DamageSource
import org.bukkit.damage.DamageType
import org.bukkit.entity.Creeper
import org.bukkit.entity.Entity
import org.bukkit.entity.Item
import org.bukkit.entity.LivingEntity
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityDamageEvent.DamageCause
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.block.BlockMock
import org.mockbukkit.mockbukkit.damage.DamageSourceMock
import org.mockbukkit.mockbukkit.entity.ItemEntityMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

private const val DIRT = 8

/**
 * The worker of the [Pump] is hurt and dies, with bodies that are fakes. The chest is at 0, 70, 0 and the dirt to the east of it. What
 * was dirt is always in the chest, in the hands or on the ground, once.
 */
internal class DeathTest {
    private inner class FakeBody(private val who: UUID, start: Location) : Body {
        private var at: Location? = start.clone()
        private var target: Location? = null
        private var since = server.currentTick
        private val entity = PlayerMock(server, "Body${bodies.size}").also { it.location = start }
        var hurtable = false

        init {
            registry.add(who)
        }

        /** As with Citizens, a dead one has neither a [being] nor a [location], and the game still names [entity] in its event. */
        var killed = false
        private val isThere get() = !killed && entity.health > 0

        override val being: LivingEntity? get() = at?.takeIf { isThere }?.let { entity.apply { location = it.clone() } }
        override fun isSeenAs(entity: Entity) = this.entity == entity
        override val settledFor get() = server.currentTick - since
        override val location get() = at?.takeIf { isThere }?.clone()
        override val walking get() = target != null

        override fun mayBeHurt(yes: Boolean) {
            hurtable = yes
        }

        override fun walkTo(place: Location, slowly: Boolean) {
            target = place.clone()
        }

        override fun putAt(place: Location) {
            target = null
            since = server.currentTick
            at = place.clone()
        }

        override fun lookAhead() {
            if (releaseFails) error("planted")
        }

        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit

        /** So often. */
        var removeFails = 0

        override fun remove() {
            if (removeFails-- > 0) error("planted")
            registry.remove(who)
            at = null
            target = null
        }

        fun tick() {
            val to = target ?: return
            val here = at ?: return
            val way = to.toVector().subtract(here.toVector())
            if (way.length() < 0.01) target = null else here.add(way.multiply(minOf(0.25, way.length()) / way.length()))
        }
    }

    /** The removal of a colonist waits at the [gate] and throws [failure], once. */
    private class SlowStorage : MemoryStorage() {
        @Volatile
        var gate = CountDownLatch(0)

        @Volatile
        var failure: Exception? = null

        override fun remove(colonist: Colonist) {
            check(gate.await(20, TimeUnit.SECONDS)) { "the gate stayed shut" }
            failure?.let {
                failure = null
                throw it
            }
            super.remove(colonist)
        }
    }

    /** An activity that is on for everybody while [on]. */
    private object Rest : Activity {
        var on = false
        var ends = mutableListOf<Colonist>()
        override val what = "rests"
        override val priority = Activity.EAT
        override fun wants(who: Colonist, colony: Colony, world: World) = on
        override fun look(who: Colonist, body: Body?, world: World) = true
        override fun end(who: Colonist, body: Body?) {
            ends += who
        }
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var people: Population
    private lateinit var crew: Running
    private lateinit var mortals: Mortals
    private lateinit var pump: Building
    private lateinit var home: Colony
    private val storage = SlowStorage()
    private var dropsNot: Material? = null
    private var failsAfter: Material? = null
    private var cancelled: Material? = null
    private var cancels = 0
    private var saveFails = false

    /** Each save: how many colonists there are, the tools in the data of the world and those on the ground. */
    private val onDisk = mutableListOf<Triple<Int, Int, Int>>()
    private var releaseFails = false
    private val registry = BodyRegistry()
    private val bodies = mutableListOf<FakeBody>()
    private val worker get() = service.workerOf(pump)!!
    private val body get() = people.personOf(worker)!!.body as FakeBody

    @BeforeEach
    fun start() {
        Features.use(Features.standard + Pump)
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        // Its own crews know nothing of the buildings here, and would take them for gone.
        server.scheduler.cancelTasks(plugin)
        // The mock cannot save.
        world = object : WorldMock(Material.GRASS_BLOCK, 69) {
            override fun save() {
                if (saveFails) error("planted")
                onDisk += Triple(service.colonistsOf(home).size, copiesOfTools(), lying(Material.STONE_SHOVEL))
            }
            override fun dropItemNaturally(place: Location, item: ItemStack, shown: Consumer<in Item>?): Item {
                if (item.type == dropsNot) error("planted")
                if (item.type == cancelled) {
                    // As the game does it when a plugin cancels the event: it is shown, and is never in the world.
                    cancels++
                    return object : ItemEntityMock(server, UUID.randomUUID(), item) {
                        override fun isInWorld() = false
                    }.also { shown?.accept(it) }
                }
                return super.dropItemNaturally(place, item, shown).also { if (item.type == failsAfter) error("planted") }
            }
        }
        server.addWorld(world)
        for (x in -2..2) for (z in -2..2) world.loadChunk(x, z)
        player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 5.5)
        home = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", BlockPosition(world.key.toString(), 0, 70, 0), 1, Instant.EPOCH)
        pump = Building(UUID.randomUUID(), home.id, "pump", 1, home.centre, Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
        storage.stored += home
        storage.buildings += pump
        world.getBlockAt(0, 70, 0).type = Material.CHEST
        for (i in 0 until DIRT) {
            Pump.dirt += home.centre.copy(x = 3 + i)
            (world.getBlockAt(3 + i, 70, 0).apply { type = Material.DIRT } as BlockMock).setDrops(listOf(ItemStack.of(Material.DIRT)))
        }
        Pump.tool = Tool.SHOVEL
        Pump.activities = listOf(Rest)
        chestInventory().setItem(9, ItemStack.of(Material.STONE_SHOVEL))
        begin()
    }

    private fun begin() {
        server.scheduler.runTaskTimer(plugin, Runnable { bodies.forEach { it.tick() } }, 1, 1)
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        people = Population(plugin, service, { crew.activities + mortals.activities }) { who, _, place -> FakeBody(who.id, place).also { bodies += it } }
        val builds = Builds(plugin, service, { 6000 }) { _, _, _ -> InstantBuilder }
        val shared = Shared(plugin, service, builds, Stores(service), people, { listOf(crew, mortals) }) { _, _ -> }
        crew = Pump.start(shared)
        mortals = Mortals(shared)
        people.start()
    }

    /** A clean stop in this moment, as the plugin does it, and the next start. [meanwhile] is before the storage is closed. */
    private fun restart(meanwhile: () -> Unit = {}) {
        crew.close()
        mortals.close()
        people.close()
        org.bukkit.event.HandlerList.unregisterAll(mortals)
        server.scheduler.cancelTasks(plugin)
        meanwhile()
        service.close()
        begin()
    }

    @AfterEach
    fun stop() {
        storage.gate.countDown()
        Pump.dirt.clear()
        Pump.activities = emptyList()
        Pump.tool = null
        Rest.on = false
        Rest.ends.clear()
        try {
            service.close()
        } finally {
            MockBukkit.unmock()
            Features.use(Features.standard)
        }
        registry.assertNoError()
    }

    private fun chestInventory() = (world.getBlockAt(0, 70, 0).state as Chest).blockInventory
    private fun stacksIn(type: Material) = chestInventory().contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private fun lying(type: Material) = world.entities.filterIsInstance<Item>().map { it.itemStack }.filter { it.type == type }.sumOf { it.amount }
    private fun gone() = DIRT - Pump.dirt.size
    private fun seconds(count: Int) = server.scheduler.performTicks(count * 20L)

    /** Lets the storage's thread keep up. */
    private fun until(what: String, most: Int = 240, done: () -> Boolean) {
        repeat(most * 10) {
            if (done()) return
            server.scheduler.performTicks(2)
            Thread.sleep(1)
        }
        assertTrue(done(), "$what: ${crew.stateOf(pump)}")
    }

    /**
     * After the blow that kills [who]. Until that is stored it works on, and how much it digs or delivers meanwhile would be chance. So no tick passes
     * until then.
     */
    private fun untilGone(who: Colonist) {
        service.untilStored(storage)
        until("${who.name} is gone") { who !in service.colonistsOf(home) }
    }

    private fun messages() =
        generateSequence { player.nextComponentMessage() }.map { PlainTextComponentSerializer.plainText().serialize(it) }.toList()

    private fun untilTheStorageHasAnswered() {
        service.untilStored(storage)
        server.scheduler.performOneTick()
    }

    /** With one in its hands, and its tool. */
    private fun untilItCarries() = until("one is in its hands") { gone() == 3 && stacksIn(Material.DIRT) == 2 && body.settledFor > 80 && body.hurtable }

    private fun source(type: DamageType, by: Entity? = null): DamageSource = DamageSourceMock(type, by, by, null)

    /** As the game does it. True: it has counted. */
    private fun hurt(being: LivingEntity, amount: Double, cause: DamageCause = DamageCause.FALL, by: Entity? = null): Boolean {
        val event = if (by == null) {
            EntityDamageEvent(being, cause, source(DamageType.FALL), amount)
        } else {
            EntityDamageByEntityEvent(by, being, cause, source(DamageType.MOB_ATTACK, by), amount)
        }
        server.pluginManager.callEvent(event)
        if (event.isCancelled) return false
        assertTrue(being.health > amount, "the game would have killed it")
        being.health -= amount
        return true
    }

    private fun assertAllIsThereOnce() {
        until("the rest is home") { gone() == DIRT && stacksIn(Material.DIRT) + lying(Material.DIRT) == DIRT }
        seconds(30)
        assertEquals(DIRT, stacksIn(Material.DIRT) + lying(Material.DIRT))
        assertNothingIsLeftBehind()
        assertEquals(1, stacksIn(Material.STONE_SHOVEL) + lying(Material.STONE_SHOVEL) + copiesOfTools())
    }

    /** The data of the world has at most the copy of the tool that the worker has in its hands. */
    private fun assertNothingIsLeftBehind() =
        assertEquals(emptySet<String>(), world.persistentDataContainer.keys.map { it.key }.toSet() - setOf("tool_${pump.id}", "place_${pump.id}"))

    private fun copiesOfTools() = world.persistentDataContainer.keys.count { it.key.startsWith("tool_") }

    @Test
    fun `a blow hurts, it runs away and works on, and heals`() {
        untilItCarries()
        val who = worker
        val from = body.location!!
        val creeper = world.spawn(from.clone().add(1.0, 0.0, 0.0), Creeper::class.java)
        assertTrue(hurt(body.being!!, 6.0, DamageCause.ENTITY_ATTACK, creeper))
        until("it runs") { crew.stateOf(pump)!!.startsWith("the pumper waits: the pumper runs from danger") }
        until("it is away") { body.location!!.distance(creeper.location) > 4 }
        assertEquals(listOf("Health: 14 of 20"), mortals.about(who).map { it.replace("15", "14") })
        until("it is well") { mortals.about(who).isEmpty() }
        assertAllIsThereOnce()
        assertEquals(who, worker)
        assertEquals(0, lying(Material.DIRT))
    }

    @Test
    fun `who has eaten fish heals twice as fast and feels less of a blow`() {
        untilItCarries()
        val being = body.being!!
        fun blow(meal: String): Double {
            service.change(worker) { it.copy(meals = mapOf(meal to it.lived)) }
            val event = EntityDamageEvent(being, DamageCause.FALL, source(DamageType.FALL), 10.0)
            server.pluginManager.callEvent(event)
            assertFalse(event.isCancelled)
            return event.finalDamage
        }
        assertEquals(listOf(10.0, 8.0), listOf(blow("bread"), blow("cooked_cod")))
        fun healed(meal: String): Double {
            service.change(worker) { it.copy(meals = mapOf(meal to it.lived)) }
            being.health = 5.0
            seconds(12)
            return being.health - 5
        }
        assertEquals(listOf(3.0, 6.0), listOf(healed("bread"), healed("cooked_cod")))
    }

    @Test
    fun `a new body is as hurt as the old one was`() {
        untilItCarries()
        assertTrue(hurt(body.being!!, 12.0))
        people.personOf(worker)!!.vanish()
        until("there is another") { people.personOf(worker)!!.body?.being != null }
        seconds(2)
        assertTrue(body.being!!.health in 8.0..12.0, "${body.being!!.health}")
    }

    @Test
    fun `who dies is gone, what it carried and its tool lie there once, and the next one works on`() {
        untilItCarries()
        val who = worker
        messages()
        assertFalse(hurt(body.being!!, 50.0))
        untilGone(who)
        assertEquals(1 to 1, lying(Material.DIRT) to lying(Material.STONE_SHOVEL))
        assertEquals(3 to 2, gone() to stacksIn(Material.DIRT))
        val lost = messages().single { "died in a fall" in it }
        assertTrue(lost.startsWith("Your pumper ${who.name} died in a fall at "), lost)
        assertTrue(lost.endsWith("Everything ${who.name} was carrying is there."), lost)
        assertEquals(3, storage.colonists.size)
        assertFalse(storage.lives.containsKey(who.id))
        assertNotEquals(who, worker)
        assertNull(people.personOf(who))
        assertAllIsThereOnce()
        assertEquals(1, lying(Material.DIRT))
        assertEquals(1, lying(Material.STONE_SHOVEL))
        assertEquals(0, stacksIn(Material.STONE_SHOVEL))
        // The next one has no second one in his hands: he would leave it here.
        kill(worker)
        assertEquals(1, lying(Material.STONE_SHOVEL))
    }

    @Test
    fun `its tool is on the disk once after a crash too, from the moment of its death on`() {
        untilItCarries()
        assertEquals(Triple(4, 1, 0), onDisk.last())
        onDisk.clear()
        kill(worker)
        // It is still counted in the moment in which its things drop.
        assertEquals(Triple(4, 0, 1), onDisk.first())
        seconds(5)
        assertTrue(onDisk.all { it.second + it.third == 1 }, "$onDisk")
    }

    @Test
    fun `when the world cannot be saved at a death it is saved later`() {
        untilItCarries()
        onDisk.clear()
        saveFails = true
        kill(worker)
        seconds(3)
        saveFails = false
        seconds(2)
        assertEquals(Triple(3, 0, 1), onDisk.last())
    }

    @Test
    fun `blows and deaths while the storage is slow count once, and until then it is there`() {
        untilItCarries()
        val who = worker
        val being = body.being!!
        storage.gate = CountDownLatch(1)
        assertFalse(hurt(being, 50.0))
        assertFalse(hurt(being, 50.0))
        server.pluginManager.callEvent(EntityDeathEvent(being, source(DamageType.GENERIC_KILL), mutableListOf(ItemStack.of(Material.DIAMOND))).also {
            seconds(1)
        })
        assertFalse(hurt(being, 50.0))
        assertTrue(who in service.colonistsOf(home))
        assertEquals(0, lying(Material.STONE_SHOVEL))
        storage.gate.countDown()
        untilGone(who)
        seconds(5)
        assertEquals(3, service.colonistsOf(home).size)
        assertEquals(1, messages().count { "Your pumper ${who.name}" in it })
        assertEquals(1, lying(Material.STONE_SHOVEL))
        assertAllIsThereOnce()
    }

    @Test
    fun `until its death is stored it digs and delivers, and only what it has at the end lies there`() {
        untilItCarries()
        val first = worker
        storage.gate = CountDownLatch(1)
        assertFalse(hurt(body.being!!, 50.0))
        until("it has dug one more") { gone() == 4 }
        assertEquals(0 to 2, lying(Material.DIRT) to stacksIn(Material.DIRT))
        storage.gate.countDown()
        untilGone(first)
        assertEquals(2 to 2, lying(Material.DIRT) to stacksIn(Material.DIRT))
        until("the next one has one in its hands") { gone() == 5 }
        val second = worker
        until("it can be hurt") { body.hurtable && gone() - lying(Material.DIRT) > stacksIn(Material.DIRT) }
        storage.gate = CountDownLatch(1)
        assertFalse(hurt(body.being!!, 50.0))
        until("it has delivered") { gone() - lying(Material.DIRT) == stacksIn(Material.DIRT) }
        storage.gate.countDown()
        untilGone(second)
        assertEquals(2 to 1, lying(Material.DIRT) to lying(Material.STONE_SHOVEL))
        assertAllIsThereOnce()
    }

    @Test
    fun `a body that is killed without a blow dies too, without the drops of the game`() {
        untilItCarries()
        val who = worker
        val event = EntityDeathEvent(body.being!!, source(DamageType.GENERIC_KILL), mutableListOf(ItemStack.of(Material.DIAMOND)))
        body.killed = true
        server.pluginManager.callEvent(event)
        assertTrue(event.drops.isEmpty())
        untilGone(who)
        assertEquals(1 to 1, lying(Material.DIRT) to lying(Material.STONE_SHOVEL))
        assertAllIsThereOnce()
    }

    @Test
    fun `when its death cannot be stored it lives on with everything, and can die later`() {
        untilItCarries()
        val who = worker
        storage.failure = PassingStorageException(java.io.IOException("full"))
        assertFalse(hurt(body.being!!, 50.0))
        untilTheStorageHasAnswered()
        assertNull(storage.failure)
        seconds(3)
        assertEquals(who, worker)
        assertTrue(who in storage.colonists)
        assertEquals(0 to 0, lying(Material.DIRT) to lying(Material.STONE_SHOVEL))
        assertFalse(hurt(body.being!!, 1.0), "it is spared for a moment")
        until("it can be hurt again") { body.hurtable }
        assertFalse(hurt(body.being!!, 50.0))
        untilGone(who)
        assertEquals(1, lying(Material.STONE_SHOVEL))
        assertAllIsThereOnce()
    }

    @Test
    fun `when something of it cannot drop the rest does, and nobody is left of it`() {
        untilItCarries()
        val who = worker
        val dead = body
        dropsNot = Material.DIRT
        kill(who)
        assertEquals(0 to 1, lying(Material.DIRT) to lying(Material.STONE_SHOVEL))
        assertNull(people.personOf(who))
        assertNotEquals(who, worker)
        assertFalse(storage.lives.containsKey(who.id))
        assertEquals(1, messages().count { "died in a fall" in it })
        assertNull(dead.location)
        dropsNot = null
        seconds(61)
        assertEquals(1 to 1, lying(Material.DIRT) to lying(Material.STONE_SHOVEL))
        assertAllIsThereOnce()
    }

    @Test
    fun `what another plugin does not let appear waits, and drops when it may`() {
        untilItCarries()
        cancelled = Material.STONE_SHOVEL
        kill(worker)
        seconds(3)
        assertEquals(1 to 0, lying(Material.DIRT) to lying(Material.STONE_SHOVEL))
        cancelled = null
        seconds(61)
        assertEquals(1 to 1, lying(Material.DIRT) to lying(Material.STONE_SHOVEL))
        assertAllIsThereOnce()
    }

    @Test
    fun `what may never appear is tried four times until the next start, and is not lost`() {
        untilItCarries()
        val who = worker
        cancelled = Material.STONE_SHOVEL
        kill(who)
        seconds(600)
        assertEquals(4, cancels)
        cancelled = null
        seconds(61)
        assertEquals(0, lying(Material.STONE_SHOVEL))
        assertEquals(setOf("tool_${who.id}", "place_${who.id}"), world.persistentDataContainer.keys.map { it.key }.toSet())
    }

    @Test
    fun `what lies there although the drop has failed does not drop again`() {
        untilItCarries()
        failsAfter = Material.DIRT
        kill(worker)
        seconds(5)
        assertEquals(1 to 1, lying(Material.DIRT) to lying(Material.STONE_SHOVEL))
        assertAllIsThereOnce()
    }

    @Test
    fun `a body that cannot be removed at the death goes later`() {
        untilItCarries()
        val dead = body
        dead.removeFails = 3
        kill(worker)
        assertNotNull(dead.location)
        seconds(5)
        assertNull(dead.location)
        assertAllIsThereOnce()
    }

    @Test
    fun `when its things cannot be written into the data of the world they drop, though nothing is loaded there`() {
        val hands = Hands().apply {
            add(Material.COBBLESTONE, 70)
            tool = object : ItemStack(Material.STONE_AXE) {
                override fun serializeAsBytes(): ByteArray = error("planted")
            }
        }
        val place = Location(world, 1000.5, 70.0, 0.5)
        assertFalse(world.isChunkLoaded(62, 0))
        assertTrue(LeftBehind.dropOrLeave(plugin, place, UUID.randomUUID(), hands))
        assertTrue(hands.isEmpty && hands.tool == null)
        seconds(3)
        assertEquals(70 to 1, lying(Material.COBBLESTONE) to lying(Material.STONE_AXE))
        assertNothingIsLeftBehind()
    }

    @Test
    fun `whose body is dead already gets another one when its death cannot be stored`() {
        untilItCarries()
        val who = worker
        val dead = body.being!!
        storage.failure = PassingStorageException(java.io.IOException("full"))
        dead.health = 0.0
        assertTrue(dead.isDead)
        untilTheStorageHasAnswered()
        assertNull(storage.failure)
        until("it has another body") { people.personOf(who)!!.body?.being?.let { it !== dead && !it.isDead } == true }
        assertTrue(who in service.colonistsOf(home))
        assertEquals(0 to 0, lying(Material.DIRT) to lying(Material.STONE_SHOVEL))
        kill(who)
        assertEquals(1, lying(Material.STONE_SHOVEL))
        assertAllIsThereOnce()
    }

    @Test
    fun `when the world is unloaded before the death is known everything is still there once`() {
        untilItCarries()
        val who = worker
        storage.gate = CountDownLatch(1)
        assertFalse(hurt(body.being!!, 50.0))
        server.pluginManager.callEvent(org.bukkit.event.world.WorldUnloadEvent(world))
        // The game saves the world after the event. Only this comes back; what is written later is lost.
        val saved = world.persistentDataContainer.run { adapterContext.newPersistentDataContainer().also { copyTo(it, true) } }
        server.removeWorld(world)
        storage.gate.countDown()
        untilGone(who)
        seconds(5)
        // Nothing lies there, and all that it had waits in the data of the world.
        assertEquals(0 to 0, lying(Material.DIRT) to lying(Material.STONE_SHOVEL))
        world.persistentDataContainer.run { keys.toList().forEach(::remove) }
        saved.copyTo(world.persistentDataContainer, true)
        assertEquals(setOf("hands", "tool", "place"), world.persistentDataContainer.keys.map { it.key.substringBefore('_') }.toSet())
        server.addWorld(world)
        assertAllIsThereOnce()
        assertEquals(DIRT, stacksIn(Material.DIRT))
        // The next one has the tool: it drops when he dies, and is nowhere else.
        assertEquals(0, lying(Material.STONE_SHOVEL) + stacksIn(Material.STONE_SHOVEL))
        kill(worker)
        assertEquals(1, lying(Material.STONE_SHOVEL) + stacksIn(Material.STONE_SHOVEL))
    }

    @Test
    fun `a stop before the death is known loses and doubles nothing, and the next start has no dead one`() {
        untilItCarries()
        val who = worker
        storage.gate = CountDownLatch(1)
        assertFalse(hurt(body.being!!, 50.0))
        restart { storage.gate.countDown() }
        assertFalse(who in storage.colonists)
        assertFalse(who in service.colonistsOf(home))
        assertNotEquals(who, worker)
        // The next one has the hands of the dead one.
        assertAllIsThereOnce()
        assertEquals(DIRT, stacksIn(Material.DIRT))
        assertEquals(0, lying(Material.STONE_SHOVEL) + stacksIn(Material.STONE_SHOVEL))
        val next = worker
        until("it can be hurt") { body.hurtable }
        assertFalse(hurt(body.being!!, 50.0))
        untilGone(next)
        assertEquals(1, lying(Material.STONE_SHOVEL))
    }

    @Test
    fun `where nothing is loaded any more it lies as soon as the place is there again, also after a stop, once`() {
        untilItCarries()
        val who = worker
        val place = body.location!!
        storage.gate = CountDownLatch(1)
        assertFalse(hurt(body.being!!, 50.0))
        world.unloadChunk(place.blockX shr 4, place.blockZ shr 4)
        storage.gate.countDown()
        untilGone(who)
        assertEquals(0, lying(Material.STONE_SHOVEL))
        assertFalse(world.isChunkLoaded(place.blockX shr 4, place.blockZ shr 4))
        restart()
        seconds(3)
        assertEquals(0, lying(Material.STONE_SHOVEL))
        world.loadChunk(place.blockX shr 4, place.blockZ shr 4)
        seconds(2)
        assertEquals(1 to 1, lying(Material.DIRT) to lying(Material.STONE_SHOVEL))
        restart()
        seconds(2)
        assertEquals(1, lying(Material.STONE_SHOVEL))
        assertAllIsThereOnce()
    }

    @Test
    fun `when something of it cannot drop later, at a place that was not loaded, the rest does, once`() {
        untilItCarries()
        val who = worker
        val place = body.location!!
        storage.gate = CountDownLatch(1)
        assertFalse(hurt(body.being!!, 50.0))
        world.unloadChunk(place.blockX shr 4, place.blockZ shr 4)
        storage.gate.countDown()
        untilGone(who)
        dropsNot = Material.DIRT
        saveFails = true
        world.loadChunk(place.blockX shr 4, place.blockZ shr 4)
        seconds(3)
        assertEquals(0 to 1, lying(Material.DIRT) to lying(Material.STONE_SHOVEL))
        dropsNot = null
        seconds(61)
        assertEquals(1 to 1, lying(Material.DIRT) to lying(Material.STONE_SHOVEL))
        assertAllIsThereOnce()
    }

    @Test
    fun `an entry in the data of the world that cannot be read holds up nothing, and stays`() {
        val bad = listOf("place_nobody", "place_${UUID.randomUUID()}").map { org.bukkit.NamespacedKey("graycolonycraft", it) }
        bad.forEach { world.persistentDataContainer.set(it, org.bukkit.persistence.PersistentDataType.STRING, "here") }
        untilItCarries()
        val who = worker
        assertTrue(hurt(body.being!!, 2.0))
        until("it is well") { mortals.about(who).isEmpty() && body.being!!.health == 20.0 }
        kill(who)
        assertEquals(1, lying(Material.STONE_SHOVEL))
        assertTrue(world.persistentDataContainer.keys.containsAll(bad))
        bad.forEach(world.persistentDataContainer::remove)
        assertAllIsThereOnce()
    }

    @Test
    fun `when some of what waits cannot be read all of it stays, and drops when it can be read`() {
        untilItCarries()
        val who = worker
        cancelled = Material.STONE_SHOVEL
        dropsNot = Material.DIRT
        kill(who)
        cancelled = null
        dropsNot = null
        val data = world.persistentDataContainer
        val hands = org.bukkit.NamespacedKey("graycolonycraft", "hands_${who.id}")
        val text = data.get(hands, org.bukkit.persistence.PersistentDataType.STRING)!!
        data.set(hands, org.bukkit.persistence.PersistentDataType.STRING, "NO_SUCH_THING=1")
        seconds(61)
        assertEquals(0 to 0, lying(Material.DIRT) to lying(Material.STONE_SHOVEL))
        assertEquals(setOf("hands_${who.id}", "tool_${who.id}", "place_${who.id}"), data.keys.map { it.key }.toSet())
        data.set(hands, org.bukkit.persistence.PersistentDataType.STRING, text)
        seconds(61)
        assertEquals(1 to 1, lying(Material.DIRT) to lying(Material.STONE_SHOVEL))
        assertAllIsThereOnce()
    }

    @Test
    fun `when a worker cannot be released its things lie there all the same, and are stored at a stop`() {
        untilItCarries()
        releaseFails = true
        kill(worker)
        assertEquals(1 to 1, lying(Material.DIRT) to lying(Material.STONE_SHOVEL))
        releaseFails = false
        until("the next one carries") { gone() > stacksIn(Material.DIRT) + lying(Material.DIRT) }
        releaseFails = true
        restart { releaseFails = false }
        assertAllIsThereOnce()
    }

    @Test
    fun `what it did besides its work ends with it`() {
        untilItCarries()
        Rest.on = true
        seconds(5)
        val who = worker
        assertFalse(hurt(body.being!!, 50.0))
        untilGone(who)
        assertEquals(listOf(who), Rest.ends)
        Rest.on = false
        assertAllIsThereOnce()
    }

    /** Until [who] can be hurt, and then to death. */
    private fun kill(who: Colonist) {
        fun bodyOf() = people.personOf(who)?.body as FakeBody?
        until("${who.name} can be hurt") { bodyOf()?.run { hurtable && settledFor > 80 } == true }
        assertFalse(hurt(bodyOf()!!.being!!, 50.0))
        untilGone(who)
    }

    @Test
    fun `a child dies like the others, and children who are left alone wait until one has grown up`() {
        val children = mutableListOf<Colonist>()
        repeat(2) { service.settle(home, child = true) { children += it!! } }
        service.untilStored(storage)
        until("they are there") { children.size == 2 }
        val (dead, left) = children
        messages()
        kill(dead)
        val lost = messages().single { dead.name in it }
        assertTrue(lost.startsWith("Your child ${dead.name} died in a fall at "), lost)
        assertFalse("carried" in lost, lost)
        assertEquals(5, service.colonistsOf(home).size)

        untilItCarries()
        (service.colonistsOf(home) - left).forEach(::kill)
        assertEquals(listOf(left), service.colonistsOf(home))
        assertNull(service.workerOf(pump))
        assertNull(service.lifeOf(left).job)
        val before = gone()
        seconds(20)
        assertEquals(before, gone())
        assertEquals(DIRT - Pump.dirt.size, stacksIn(Material.DIRT) + lying(Material.DIRT))

        service.change(left) { it.copy(childSince = null) }
        seconds(1)
        // The first job is that of the builder, as in a new colony.
        assertEquals(graycolonycraft.building.Job.BUILDER.id, service.lifeOf(left).job)
    }

    @Test
    fun `a wall, a player, an arrow of his and an explosion of nobody do nothing`() {
        untilItCarries()
        val being = body.being!!
        assertFalse(hurt(being, 50.0, DamageCause.SUFFOCATION))
        assertFalse(hurt(being, 50.0, DamageCause.BLOCK_EXPLOSION))
        assertFalse(hurt(being, 50.0, DamageCause.ENTITY_ATTACK, player))
        assertFalse(hurt(being, 50.0, DamageCause.PROJECTILE, player.launchProjectile(org.bukkit.entity.Arrow::class.java)))
        seconds(2)
        assertEquals(4, service.colonistsOf(home).size)
        assertEquals(20.0, body.being!!.health)
    }

    @Test
    fun `nothing hurts it in the first moments after it was put somewhere, nor while the owner is away`() {
        untilItCarries()
        body.putAt(body.location!!)
        assertFalse(hurt(body.being!!, 50.0))
        assertTrue(hurtsAfter(4))
        player.disconnect()
        assertFalse(hurt(body.being!!, 50.0))
        seconds(2)
        assertFalse(body.hurtable)
        assertEquals(4, service.colonistsOf(home).size)
    }

    private fun hurtsAfter(seconds: Int): Boolean {
        until("it stays where it is") { body.settledFor > seconds * 20 }
        return hurt(body.being!!, 1.0)
    }
}
