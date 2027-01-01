package graycolonycraft.feature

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
import graycolonycraft.building.blockAt
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.StoreResult
import graycolonycraft.npc.Population
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.block.Chest
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Item
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import org.bukkit.persistence.PersistentDataType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.block.BlockMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID

private const val DIRT = 8

/** The worker of the [Pump] and what a colonist does besides, with bodies that are fakes. The chest is at 0, 70, 0 and the dirt to the east of it. */
internal class DayTest {
    private inner class FakeBody(private val who: UUID, start: Location) : Body {
        var at: Location? = start.clone()
        var target: Location? = null

        /** So far it is above the ground. */
        var height = 0.0
        var puts = 0

        init {
            registry.add(who)
        }

        override val location get() = at?.clone()
        override val walking get() = target != null
        override val onGround get() = height <= 0

        override fun walkTo(place: Location, slowly: Boolean) {
            if (onGround) target = place.clone()
        }

        override fun putAt(place: Location) {
            target = null
            height = 0.0
            puts++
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
            val here = at ?: return
            if (height > 0) {
                val step = minOf(sinks, height)
                height -= step
                here.subtract(0.0, step, 0.0)
            }
            val to = target ?: return
            val way = to.toVector().subtract(here.toVector())
            if (way.length() < 0.01) {
                target = null
                height = endsAbove
                here.add(0.0, endsAbove, 0.0)
            } else {
                here.add(way.multiply(minOf(0.25, way.length()) / way.length()))
            }
        }
    }

    /** What the worker does instead of work while [on]. It looks whether the work has let go. */
    private inner class Pause(override val what: String, override val priority: Int) : Activity {
        var on = false
        var fails = false
        var looks = 0
        var ends = 0

        override fun wants(who: Colonist, colony: Colony, world: World) = on && who.id == worker.id

        override fun look(who: Colonist, body: Body?, world: World): Boolean {
            if (fails) error("planted")
            assertFalse(people.personOf(who)!!.atWork)
            looks++
            return true
        }

        override fun end(who: Colonist, body: Body?) {
            ends++
        }
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var people: Population
    private lateinit var shared: Shared
    private lateinit var running: Running
    private lateinit var pump: Building
    private val storage = MemoryStorage()
    private val registry = BodyRegistry()
    private val bodies = mutableListOf<FakeBody>()
    private var saves = 0
    private var savesFail = false

    /** The chest and the data of the world as the last save has them. */
    private var onDisk: Pair<List<ItemStack?>, Map<NamespacedKey, Any>> = emptyList<ItemStack?>() to emptyMap()

    /** Each walk ends so far above its place, and then the body comes down by [sinks] each tick. */
    private var endsAbove = 0.0
    private var sinks = 0.078
    private var heard: HeardBlock? = null
    private val worker get() = service.workerOf(pump)!!
    private val low = Pause("eats", Activity.EAT)
    private val high = Pause("sleeps", Activity.SLEEP)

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
                if (savesFail) error("planted")
                saves++
                onDisk = contents() to data()
            }

            override fun getBlockAt(x: Int, y: Int, z: Int): BlockMock = heard?.takeIf { it.x == x && it.y == y && it.z == z } ?: super.getBlockAt(x, y, z)
        }
        server.addWorld(world)
        for (x in -2..2) for (z in -2..2) world.loadChunk(x, z)
        player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 5.5)
        server.scheduler.runTaskTimer(plugin, Runnable { bodies.forEach { it.tick() } }, 1, 1)

        val home = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", BlockPosition(world.key.toString(), 0, 70, 0), 1, Instant.EPOCH)
        pump = Building(UUID.randomUUID(), home.id, "pump", 1, home.centre, Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
        storage.stored += home
        storage.buildings += pump
        world.getBlockAt(0, 70, 0).type = Material.CHEST
        for (i in 0 until DIRT) {
            Pump.dirt += home.centre.copy(x = 3 + i)
            (world.getBlockAt(3 + i, 70, 0).apply { type = Material.DIRT } as BlockMock).setDrops(listOf(ItemStack.of(Material.DIRT)))
        }
        Pump.activities = listOf(low, high)
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        people = Population(plugin, service, { running.activities }) { who, _, place -> FakeBody(who.id, place).also { bodies += it } }
        shared = newShared()
        running = Pump.start(shared)
        people.start()
    }

    @AfterEach
    fun stop() {
        Pump.dirt.clear()
        Pump.activities = emptyList()
        Pump.tool = null
        Pump.deep = 0
        try {
            service.close()
        } finally {
            MockBukkit.unmock()
            Features.use(Features.standard)
        }
        registry.assertNoError()
    }

    private fun newShared() =
        Shared(plugin, service, Builds(plugin, service, { 6000 }) { _, _, _ -> InstantBuilder }, Stores(service), people, { listOf(running) }) { _, _ -> }

    private val state get() = running.stateOf(pump)
    private fun contents() = (world.getBlockAt(0, 70, 0).state as Chest).blockInventory.contents.map { it?.clone() }
    private fun data() = world.persistentDataContainer.run {
        keys.associateWith { key -> if (has(key, PersistentDataType.STRING)) get(key, PersistentDataType.STRING)!! else get(key, PersistentDataType.BYTE_ARRAY)!! }
    }
    private fun chest() = (world.getBlockAt(0, 70, 0).state as Chest).blockInventory.contents.filterNotNull().sumOf { it.amount }
    private fun gone() = DIRT - Pump.dirt.size
    private fun seconds(count: Int) = server.scheduler.performTicks(count * 20L)

    private fun until(what: String, most: Int = 120, done: () -> Boolean) {
        repeat(most * 10) {
            if (done()) return
            server.scheduler.performTicks(2)
        }
        assertTrue(done(), "$what: $state")
    }

    @Test
    fun `the worker brings everything home, exactly once`() {
        until("all is home") { chest() == DIRT }
        seconds(30)
        assertEquals(DIRT, chest())
        assertEquals("the pumper waits: there is no dirt", state)
        assertEquals("pumper", service.lifeOf(worker).job)
    }

    @Test
    fun `whose way ends a block above its place comes down on its own, and is not moved`() {
        endsAbove = 1.0
        until("all is home", 300) { chest() == DIRT }
        assertEquals(0, bodies.sumOf { it.puts })
    }

    @Test
    fun `who stays in the air is moved, and the work goes on`() {
        endsAbove = 1.0
        sinks = 0.0
        until("all is home", 300) { chest() == DIRT }
        assertTrue(bodies.sumOf { it.puts } > 0)
    }

    @Test
    fun `an activity interrupts the work after a step, and the work goes on with what is in the hands`() {
        until("one is in its hands") { gone() == 3 && chest() == 2 }
        low.on = true
        seconds(30)
        assertTrue(low.looks > 20)
        assertEquals("the pumper waits: the pumper eats. Carrying 1 item", state)
        assertEquals(3, gone())
        low.on = false
        until("all is home") { chest() == DIRT }
        assertEquals(1, low.ends)
        assertEquals(0, high.looks)
    }

    @Test
    fun `the higher activity goes first, and the other one comes back after it`() {
        low.on = true
        until("it eats") { low.looks > 3 }
        high.on = true
        seconds(5)
        val looks = low.looks
        assertEquals(1, low.ends)
        assertTrue(high.looks > 2)
        seconds(20)
        assertEquals(looks, low.looks)
        assertTrue(state!!.startsWith("the pumper waits: the pumper sleeps"), state)
        high.on = false
        until("it eats again") { low.looks > looks }
        assertEquals(1, high.ends)
        low.on = false
        until("all is home") { chest() == DIRT }
    }

    @Test
    fun `an activity that fails is left out for a while, and the work goes on`() {
        low.on = true
        low.fails = true
        until("all is home", 600) { chest() == DIRT }
        low.fails = false
        until("it is tried again") { low.looks > 0 }
    }

    @Test
    fun `without a player near the activity goes on without a body, and nobody is stuck after it`() {
        until("it works") { gone() == 1 }
        high.on = true
        seconds(3)
        player.location = Location(world, 0.5, 70.0, 90.5)
        bodies.forEach { it.at = null }
        val looks = high.looks
        seconds(20)
        assertTrue(high.looks >= looks + 19)
        player.location = Location(world, 0.5, 70.0, 5.5)
        high.on = false
        until("all is home") { chest() == DIRT }
    }

    /** Of a higher level, or while it goes up to it: there are other walls, and it stands in none of them. */
    @ParameterizedTest
    @EnumSource(BuildingState::class)
    fun `it works at a building of a higher level too`(state: BuildingState) {
        var answer: StoreResult? = null
        val higher = pump.copy(level = 2, state = state)
        assertEquals(Pump.level2, higher.design)
        service.replace(higher) { answer = it }
        val deadline = System.nanoTime() + 20_000_000_000
        while (answer == null) {
            check(System.nanoTime() < deadline) { "no answer" }
            server.scheduler.performTicks(1)
            Thread.sleep(2)
        }
        assertEquals(StoreResult.STORED, answer)
        Pump.level2.parts.filterKeys { it != Pump.level2.core!!.cell }.forEach { (cell, part) ->
            world.blockAt(higher.site.at(cell)).type = Material.matchMaterial(part.block)!!
        }
        until("all is home") {
            // The fakes walk through walls, but it must not want to stand in one.
            bodies.filterNot { it.walking }.mapNotNull { it.at?.clone() }.forEach { assertTrue(it.block.isEmpty, "$it") }
            chest() == DIRT
        }
    }

    @Test
    fun `a stop saves what is in the hands, and the next start has it once`() {
        until("one is in its hands") { gone() == 3 && chest() == 2 }
        restart()
        until("all is home") { chest() == DIRT }
        seconds(30)
        assertEquals(DIRT, chest())
        assertEquals(1, saves)
        assertTrue(world.persistentDataContainer.isEmpty)
    }

    @Test
    fun `a stop while the neighbours hear that a block has gone loses and doubles nothing`() {
        var stopped = false
        heard = HeardBlock(Location(world, 4.0, 70.0, 0.0)) {
            running.close()
            stopped = true
        }.apply {
            type = Material.DIRT
            setDrops(listOf(ItemStack.of(Material.DIRT)))
        }
        until("it has happened") { stopped }
        assertEquals(2 to 0, gone() to chest())
        assertFalse(world.persistentDataContainer.isEmpty)
        restart()
        until("all is home") { chest() == DIRT }
        seconds(30)
        assertEquals(DIRT, chest())
        assertTrue(world.persistentDataContainer.isEmpty)
    }

    @Test
    fun `when its building goes, the worker is free and what is in its hands lies there with its tool, once`() {
        Pump.tool = Tool.SHOVEL
        (world.getBlockAt(0, 70, 0).state as Chest).blockInventory.setItem(9, ItemStack.of(Material.STONE_SHOVEL))
        until("one is in its hands") { gone() == 3 && chest() == 2 }
        val who = worker
        until("it walks") { bodies.any { it.walking } && people.personOf(who)!!.atWork }
        removePump()
        seconds(30)
        assertFalse(people.personOf(who)!!.atWork)
        assertEquals(null, service.lifeOf(who).job)
        assertEquals(gone() + 1, chest() + lying())
        assertEquals(gone(), shovel().damage)
        assertTrue(world.persistentDataContainer.isEmpty)
    }

    @Test
    fun `a tool alone is kept over a stop, and lies there with its wear and enchantment when its building goes, once`() {
        Pump.tool = Tool.SHOVEL
        val mine = ItemStack.of(Material.STONE_SHOVEL).apply { editMeta { it.addEnchant(Enchantment.SILK_TOUCH, 1, true) } }
        (world.getBlockAt(0, 70, 0).state as Chest).blockInventory.setItem(9, mine)
        until("all is home") { chest() == DIRT && gone() == DIRT }
        restart()
        seconds(5)
        // When it was taken, and at the start.
        assertEquals(2, saves)
        assertEquals(setOf("tool_${pump.id}", "place_${pump.id}"), data().keys.map { it.key }.toSet())
        assertEquals(DIRT to 0, chest() to lying())
        world.unloadChunk(0, 0)
        removePump()
        seconds(5)
        assertEquals(0, lying())
        world.loadChunk(0, 0)
        seconds(5)
        assertEquals(1, lying())
        assertEquals(DIRT, shovel().damage)
        assertTrue(shovel().hasEnchant(Enchantment.SILK_TOUCH))
        assertTrue(world.persistentDataContainer.isEmpty)
    }

    // ---- A crash

    private fun shovelInChest(change: Damageable.() -> Unit = {}) {
        Pump.tool = Tool.SHOVEL
        val mine = ItemStack.of(Material.STONE_SHOVEL).apply {
            editMeta(Damageable::class.java) {
                it.addEnchant(Enchantment.SILK_TOUCH, 1, true)
                it.change()
            }
        }
        (world.getBlockAt(0, 70, 0).state as Chest).blockInventory.setItem(9, mine)
    }

    private fun shovelsInChest() = contents().filterNotNull().filter { it.type == Material.STONE_SHOVEL }

    /** The server is gone without a stop: chest and data are as the last save has them. [meanwhile] happens before the next start. */
    private fun crash(meanwhile: () -> Unit = {}) {
        server.scheduler.cancelTasks(plugin)
        people.personOf(worker)!!.run {
            rest()
            leaveWork()
        }
        val (chest, data) = onDisk
        (world.getBlockAt(0, 70, 0).state as Chest).blockInventory.contents = chest.map { it?.clone() }.toTypedArray()
        world.persistentDataContainer.run {
            keys.toList().forEach(::remove)
            data.forEach { (key, value) ->
                if (value is String) set(key, PersistentDataType.STRING, value) else set(key, PersistentDataType.BYTE_ARRAY, value as ByteArray)
            }
        }
        meanwhile()
        server.scheduler.runTaskTimer(plugin, Runnable { bodies.forEach { it.tick() } }, 1, 1)
        people.start()
        shared = newShared()
        running = Pump.start(shared)
    }

    @Test
    fun `after a crash it has its tool again, once, also after a second one before anything has moved`() {
        shovelInChest()
        until("it has it") { shovelsInChest().isEmpty() }
        seconds(1)
        assertEquals(1, saves)
        crash()
        server.scheduler.performTicks(4)
        crash()
        assertEquals(0, shovelsInChest().size)
        until("it works") { gone() > 1 }
        assertEquals(0, shovelsInChest().size)
        removePump()
        seconds(5)
        assertTrue(shovel().hasEnchant(Enchantment.SILK_TOUCH))
        assertEquals(0, shovelsInChest().size)
        assertTrue(world.persistentDataContainer.isEmpty)
    }

    @Test
    fun `after a crash its tool is as worn as the last save has it`() {
        shovelInChest()
        until("two are gone") { gone() == 2 }
        server.scheduler.performTicks(2)
        assertEquals(1, saves)
        world.save()
        until("three are gone") { gone() == 3 }
        crash()
        val before = gone()
        removePump()
        seconds(5)
        assertEquals(2 + gone() - before, shovel().damage)
    }

    @Test
    fun `a crash after it has brought its tool back does not double it`() {
        shovelInChest { damage = Material.STONE_SHOVEL.maxDurability - 2 }
        until("it is back") { shovelsInChest().any { (it.itemMeta as Damageable).damage == it.type.maxDurability - 1 } }
        server.scheduler.performTicks(2)
        assertEquals(2, saves)
        crash()
        seconds(5)
        assertEquals(1, shovelsInChest().size)
        removePump()
        seconds(5)
        assertEquals(1, shovelsInChest().size)
        assertEquals(0, world.entities.filterIsInstance<Item>().count { it.itemStack.type == Material.STONE_SHOVEL })
    }

    @Test
    fun `a tool that breaks is out of the data without a save`() {
        Pump.tool = Tool.SHOVEL
        val last = ItemStack.of(Material.STONE_SHOVEL).apply { editMeta(Damageable::class.java) { it.damage = type.maxDurability - 1 } }
        (world.getBlockAt(0, 70, 0).state as Chest).blockInventory.setItem(9, last)
        until("it has it") { shovelsInChest().isEmpty() }
        server.scheduler.performTicks(2)
        assertTrue(data().keys.any { it.key == "tool_${pump.id}" })
        until("one is gone") { gone() == 1 }
        server.scheduler.performTicks(2)
        assertEquals(1, saves)
        assertTrue(world.persistentDataContainer.isEmpty)
    }

    @Test
    fun `a save that fails is made up for, and holds up no work`() {
        shovelInChest()
        savesFail = true
        until("two are gone") { gone() == 2 }
        assertTrue(onDisk.second.isEmpty())
        savesFail = false
        seconds(2)
        assertEquals(1, saves)
        assertEquals(0, onDisk.first.filterNotNull().count { it.type == Material.STONE_SHOVEL })
        assertTrue(onDisk.second.keys.any { it.key == "tool_${pump.id}" })
    }

    @Test
    fun `a tool that cannot be written holds up no other, and is tried again`() {
        var fails = true
        val broken = Hands().apply {
            tool = object : ItemStack(Material.STONE_AXE) {
                override fun serializeAsBytes(): ByteArray = if (fails) error("planted") else super.serializeAsBytes()
            }
        }
        val good = Hands().apply { tool = ItemStack.of(Material.STONE_SHOVEL) }
        val ids = listOf(broken, good).associateWith { UUID.randomUUID() }
        val copies = ToolCopies(plugin)
        fun keep() = copies.keep(ids.map { (hands, id) -> ToolCopies.Copy(hands, world) { hands.keepTool(world, id) } })
        keep()
        assertEquals(listOf("tool_${ids[good]}"), world.persistentDataContainer.keys.map { it.key })
        assertEquals(listOf(true, false), listOf(broken, good).map { it.toolChanged })
        fails = false
        seconds(1)
        keep()
        assertEquals(2, world.persistentDataContainer.keys.size)
        assertEquals(2, saves)
        assertFalse(broken.toolChanged)
    }

    @Test
    fun `a tool is tried again after a second, however often others fail in between`() {
        val tries = mutableListOf<Int>()
        val copies = ToolCopies(plugin)
        fun failing() = Hands().apply { tool = ItemStack.of(Material.STONE_AXE) }
        val first = ToolCopies.Copy(failing(), world) {
            tries += server.currentTick
            error("planted")
        }
        repeat(6) {
            copies.keep(listOf(first, ToolCopies.Copy(failing(), world) { error("planted") }))
            server.scheduler.performTicks(10)
        }
        assertEquals(listOf(0, 20, 40), tries.map { it - tries.first() })
    }

    @Test
    fun `when its building is gone after a crash its tool lies there, once`() {
        shovelInChest()
        until("it has it") { shovelsInChest().isEmpty() }
        server.scheduler.performTicks(2)
        crash(::removePump)
        seconds(5)
        assertTrue(shovel().hasEnchant(Enchantment.SILK_TOUCH))
        assertTrue(world.persistentDataContainer.isEmpty)
        restart()
        seconds(5)
        assertEquals(1, world.entities.filterIsInstance<Item>().count { it.itemStack.type == Material.STONE_SHOVEL })
    }

    @Test
    fun `another crew that sees first that the building is gone does not lay the tool down too`() {
        val other = Crew(shared, "nothing") { error("nobody works there") }
        shovelInChest()
        until("it has it") { shovelsInChest().isEmpty() }
        server.scheduler.performTicks(2)
        removePump { repeat(20) { other.look() } }
        seconds(5)
        assertEquals(1, world.entities.filterIsInstance<Item>().count { it.itemStack.type == Material.STONE_SHOVEL })
        assertTrue(world.persistentDataContainer.isEmpty)
    }

    @Test
    fun `hands that are empty at a stop leave no older copy of the tool behind`() {
        val whose = UUID.randomUUID()
        val hands = Hands()
        hands.tool = ItemStack.of(Material.STONE_SHOVEL)
        assertTrue(hands.keepTool(world, whose))
        hands.tool = null
        hands.saveTo(world, whose)
        assertEquals(null, Hands.takeFrom(world, whose))
        assertTrue(world.persistentDataContainer.isEmpty)
    }

    @Test
    fun `a stop right after the tool has left the hands leaves no older copy of it behind`() {
        shovelInChest()
        until("it has it") { shovelsInChest().isEmpty() }
        server.scheduler.performTicks(2)
        assertTrue(data().keys.any { it.key == "tool_${pump.id}" })
        assertEquals(Material.STONE_SHOVEL, running.lost(worker)!!.tool!!.type)
        running.close()
        assertTrue(world.persistentDataContainer.isEmpty)
    }

    @Test
    fun `it comes out of a deep place step by step before it walks to its chest for a tool`() {
        Pump.tool = Tool.SHOVEL
        Pump.deep = 40
        (world.getBlockAt(0, 70, 0).state as Chest).blockInventory.setItem(9, ItemStack.of(Material.STONE_SHOVEL))
        seconds(2)
        assertTrue(Pump.deep in 1..39, "deep: ${Pump.deep}")
        assertEquals(1, chest())
        assertEquals(0, gone())
        assertFalse(people.personOf(worker)!!.atWork)
        until("it has the shovel") { Pump.deep == 0 && chest() == 0 }
        until("all is home") { chest() == DIRT }
    }

    /** The one that lies on the ground. */
    private fun shovel() = world.entities.filterIsInstance<Item>().map { it.itemStack }.single { it.type == Material.STONE_SHOVEL }.itemMeta as Damageable

    @Test
    fun `when its building goes while the place is not loaded, what was in the hands lies there after a stop and a start, once`() {
        until("one is in its hands") { gone() == 3 && chest() == 2 }
        val who = worker
        world.unloadChunk(0, 0)
        seconds(2)
        removePump()
        seconds(5)
        assertFalse(people.personOf(who)!!.atWork)
        restart()
        seconds(5)
        assertFalse(world.isChunkLoaded(0, 0))
        assertEquals(0, lying())
        assertFalse(world.persistentDataContainer.isEmpty)

        world.loadChunk(0, 0)
        seconds(5)
        assertEquals(1, lying())
        assertEquals(1, saves)
        assertTrue(world.persistentDataContainer.isEmpty)
        restart()
        seconds(5)
        assertEquals(1, lying())
        assertEquals(3, gone())
        assertEquals(2, chest())
    }

    private fun lying() = world.entities.filterIsInstance<Item>().sumOf { it.itemStack.amount }

    /** [atOnce] runs as soon as the building is gone, before anybody has looked. */
    private fun removePump(atOnce: () -> Unit = {}) {
        var answer: StoreResult? = null
        service.remove(pump) {
            answer = it
            atOnce()
        }
        val deadline = System.nanoTime() + 20_000_000_000
        while (answer == null) {
            check(System.nanoTime() < deadline) { "no answer" }
            server.scheduler.performTicks(1)
            Thread.sleep(2)
        }
        assertEquals(StoreResult.STORED, answer)
    }

    /** A clean stop and the next start, for the workers. */
    private fun restart() {
        running.close()
        server.scheduler.cancelTasks(plugin)
        server.scheduler.runTaskTimer(plugin, Runnable { bodies.forEach { it.tick() } }, 1, 1)
        people.start()
        running = Pump.start(shared)
    }

    @Test
    fun `who works faster is done sooner`() {
        // It takes two at a time. Between them it only rests for a moment, which begins when the first one is gone.
        fun ticksBetween(first: Int, speed: Double): Int {
            until("it is on its way") { gone() == first - 1 }
            people.personOf(worker)!!.speed = speed
            until("the first is gone") { gone() == first }
            val before = server.currentTick
            until("the second is gone") { gone() == first + 1 }
            return server.currentTick - before
        }
        val usual = ticksBetween(3, 1.0)
        val fast = ticksBetween(5, 4.0)
        assertTrue(fast < usual, "$fast and $usual")
    }
}
