package graycolonycraft.fisher

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.BodyRegistry
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Stock
import graycolonycraft.building.Store
import graycolonycraft.building.Stores
import graycolonycraft.building.Styles
import graycolonycraft.building.blockAt
import graycolonycraft.building.holdsLiquid
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Claim
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.feature.Activity
import graycolonycraft.feature.Crew
import graycolonycraft.feature.Features
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.npc.Population
import graycolonycraft.skill.Act
import graycolonycraft.skill.Learnt
import graycolonycraft.skill.NoLuck
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.Container
import org.bukkit.block.data.Levelled
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.FishHook
import org.bukkit.event.HandlerList
import org.bukkit.event.entity.ProjectileHitEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import org.bukkit.metadata.FixedMetadataValue
import org.bukkit.persistence.PersistentDataType
import org.bukkit.util.Vector
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.FishHookMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sign
import kotlin.random.Random

/**
 * The hut is at 0, 70, 0 and reaches to x = -6 and z = 6, its barrel is at x = -1. The ground is at 69, and water is in it. Bodies are fakes: they
 * walk straight on, and whoever does that over water gets wet.
 */
internal class FisherTest {
    private inner class FakeBody(private val who: UUID, start: Location) : Body {
        var at: Location? = start.clone()
        var target: Location? = null

        init {
            registry.add(who)
        }

        /** Only when there are [floats]. */
        override val being: PlayerMock? by lazy { if (throwing) server.addPlayer().also { it.setMetadata("NPC", FixedMetadataValue(plugin, true)) } else null }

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

        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit

        override fun remove() {
            registry.remove(who)
            at = null
            target = null
        }

        fun tick() {
            if (held) return
            val to = target ?: return
            val here = at ?: return
            val way = to.toVector().subtract(here.toVector())
            if (way.length() < 0.01) target = null else here.add(way.multiply(minOf(0.25, way.length()) / way.length()))
            // In its free time it walks about as everybody does.
            val works = storage.buildings.any { hut -> people.workerOf(hut)?.run { atWork && body === this@FakeBody } == true }
            if (works && here.clone().subtract(0.0, 1.0, 0.0).block.holdsLiquid()) wet += "$here"
        }
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var people: Population
    private lateinit var shared: Shared
    private lateinit var stores: Stores
    private lateinit var running: Running
    private lateinit var colony: Colony
    private val storage = MemoryStorage()
    private val registry = BodyRegistry()
    private val bodies = mutableListOf<FakeBody>()
    private val stands = HashMap<UUID, BlockPosition>()
    private val wet = mutableListOf<String>()
    private var others = emptyList<Activity>()
    private var instead: ((Building, Store) -> Store)? = null
    private var raining = false
    private var puts = 0

    /** No body moves. */
    private var held = false

    /** The bodies can throw floats. These are all that were thrown, and where to. */
    private var throwing = false
    private var inWater = true
    private val floats = mutableListOf<Pair<FishHookMock, Location>>()
    private val flying get() = floats.map { it.first }.filter { it.isValid }
    private lateinit var lines: Floats

    private fun throwFloat(to: Location): FishHook = object : FishHookMock(server, UUID.randomUUID()) {
        override fun getState() = if (inWater) FishHook.HookState.BOBBING else FishHook.HookState.UNHOOKED
    }.also {
        it.location = to
        floats += it to to
    }

    /** What comes out of the water, and how often something did. */
    private var catches: (ItemStack) -> List<ItemStack> = { listOf(ItemStack.of(Material.COD)) }
    private var pulls = 0

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        world = object : WorldMock(Material.GRASS_BLOCK, 69) {
            override fun save() = Unit
            override fun getHumidity(x: Int, y: Int, z: Int) = 0.4
            override fun hasStorm() = raining
        }
        server.addWorld(world)
        for (x in -4..4) for (z in -4..4) world.loadChunk(x, z)
        world.time = 1000
        player = server.addPlayer()
        player.location = Location(world, 5.5, 70.0, -8.5)
        colony = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", at(5, 70, -12), 1, Instant.EPOCH)
        storage.stored += colony
    }

    @AfterEach
    fun stop() {
        try {
            if (::service.isInitialized) service.close()
        } finally {
            MockBukkit.unmock()
        }
        registry.assertNoError()
        assertEquals(emptyList<String>(), wet)
    }

    private fun at(x: Int, y: Int, z: Int) = BlockPosition(world.key.toString(), x, y, z)

    private fun hut(z: Int = 0, level: Int = 1): Building {
        val hut = Building(UUID.randomUUID(), colony.id, FisherFeature.TYPE, level, at(0, 70, z), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
        storage.buildings += hut
        for ((cell, part) in hut.design!!.parts) world.blockAt(hut.site.at(cell)).type = Material.matchMaterial(part.block)!!
        return hut
    }

    private fun begin(vararg rods: ItemStack = arrayOf(ItemStack.of(Material.FISHING_ROD))) {
        storage.buildings.zip(rods).forEach { (hut, rod) -> barrel(hut).addItem(rod) }
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger).also { it.skills.chance = NoLuck }
        startWork()
    }

    /** What does the work. Null: a crew with [catches]. */
    private var work: ((Shared) -> Running)? = null

    /** Does not break. */
    private fun strong() = ItemStack.of(Material.FISHING_ROD).apply { addUnsafeEnchantment(Enchantment.UNBREAKING, 200) }

    private fun startWork(speed: Double = 4.0) {
        server.scheduler.runTaskTimer(plugin, Runnable { bodies.forEach { it.tick() } }, 1, 1)
        people = Population(plugin, service, { others }) { who, _, place -> FakeBody(who.id, place).also { bodies += it } }
        stores = Stores(service)
        instead?.let { stores.instead = it }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }) { _, _, _ -> InstantBuilder }, stores, people, { listOf(running) }) { _, _ -> }
        lines = Floats(server) { _, to -> throwFloat(to) }
        server.pluginManager.registerEvents(lines, plugin)
        server.scheduler.runTaskTimer(plugin, Runnable(lines::look), 2, 2)
        running = work?.invoke(shared) ?: Crew(shared, FisherFeature.TYPE) { place ->
            Fisher(place, stands, lines, Random(5)) { _, owner, rod ->
                assertEquals(player, owner)
                pulls++
                catches(rod)
            }
        }
        people.start()
        server.scheduler.performTicks(2)
        storage.buildings.forEach { people.workerOf(it)!!.speed = speed }
    }

    private fun barrel(hut: Building) = (world.blockAt(hut.site.at(hut.design!!.core!!.cell)).getState(false) as Container).inventory
    private fun inBarrel(hut: Building, type: Material = Material.COD) = barrel(hut).contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private fun state(hut: Building) = running.stateOf(hut)!!
    private fun body(hut: Building) = people.workerOf(hut)?.body as FakeBody?

    private fun until(what: String, seconds: Int = 1200, done: () -> Boolean) {
        repeat(seconds * 10) {
            if (done()) return
            server.scheduler.performTicks(2)
        }
        assertTrue(done(), "$what: ${storage.buildings.map { hut -> state(hut) to body(hut)?.run { "$at to $target" } }}, places $stands, tick ${server.currentTick}, pulls $pulls, puts $puts")
    }

    private fun seconds(count: Int) = server.scheduler.performTicks(count * 20L)

    private fun messages(): List<String> =
        generateSequence { player.nextComponentMessage() }.map { PlainTextComponentSerializer.plainText().serialize(it) }.toList()

    private fun fill(xs: IntRange, zs: IntRange, type: Material = Material.WATER, y: Int = 69) {
        for (x in xs) for (z in zs) world.getBlockAt(x, y, z).type = type
    }

    private fun lake() = fill(8..13, 0..5)

    /** Something that calls everybody away while [on], and lets them stand where they are. */
    private fun calls(on: () -> Boolean) = object : Activity {
        override val what = "is called"
        override val priority = Activity.EAT
        override fun wants(who: Colonist, colony: Colony, world: World) = on()
        override fun look(who: Colonist, body: Body?, world: World) = true
    }

    /** Stops the work and starts it again. What was in the hands meanwhile. */
    private fun restart(): Int {
        running.close()
        people.close()
        server.scheduler.cancelTasks(plugin)
        val data = world.persistentDataContainer
        val saved = data.keys.filter { it.key.startsWith("hands_") }.sumOf { key -> data.get(key, PersistentDataType.STRING)!!.split(' ').sumOf { it.substringAfter('=').toInt() } }
        server.scheduler.performTicks(5)
        startWork()
        return saved
    }

    @Test
    fun `it fishes from the bank, brings 32 at a time to its barrel, and nothing is lost or doubled`() {
        lake()
        val hut = hut()
        begin(strong())
        until("it fishes") { state(hut) == "the fisher fishes" }
        val stand = stands.values.single()
        assertEquals(stand, body(hut)!!.at!!.run { at(blockX, blockY, blockZ) })
        assertEquals(70, stand.y)
        assertTrue(Look.entries.any { world.getBlockAt(stand.x + it.dx, 69, stand.z + it.dz).type == Material.WATER })
        until("it has caught enough") { pulls == 32 }
        assertEquals(0, inBarrel(hut))
        until("it has brought it") { inBarrel(hut) == 32 }
        until("it fishes again") { pulls == 40 }
        assertEquals(8, restart())
        assertEquals(32, inBarrel(hut))
        until("it has brought more") { inBarrel(hut) >= 40 }
        assertEquals(pulls, inBarrel(hut))
        assertEquals(0, puts)
        assertEquals(emptyList<String>(), messages())
    }

    @Test
    fun `who is near sees one float for each cast, and it is gone with the catch`() {
        lake()
        throwing = true
        val hut = hut()
        begin(strong())
        var most = 0
        until("it has caught some") { most = maxOf(most, flying.size); pulls == 5 }
        assertEquals(1, most)
        assertTrue(floats.size in 5..6, "${floats.size}")
        assertTrue(floats.all { (_, to) -> to.clone().subtract(0.0, 0.9, 0.0).block.type == Material.WATER })
        // It has dipped before each catch.
        assertTrue(floats.take(5).all { it.first.velocity.y < 0 })
        until("it brings them") { pulls == 32 }
        until("it is on its way") { state(hut).startsWith("the fisher brings") }
        assertEquals(0, flying.size)
    }

    @Test
    fun `nobody near sees no float, and the catch is the same`() {
        fun catchesIn(away: Double): Pair<Int, Int> {
            player.location = Location(world, 5.5 + away, 70.0, -8.5)
            val before = pulls
            floats.clear()
            seconds(120)
            return pulls - before to floats.size
        }
        lake()
        throwing = true
        hut()
        begin(strong())
        catches = { emptyList() }
        until("it fishes") { pulls > 0 }
        val (near, seen) = catchesIn(0.0)
        val (far, unseen) = catchesIn(-70.0)
        assertTrue(seen >= near - 1)
        assertEquals(0, unseen)
        assertEquals(0, flying.size)
        assertTrue(far in near * 7 / 10..near * 13 / 10, "$far, $near")
        player.location = Location(world, 5.5, 70.0, -8.5)
        until("somebody has come", 20) { flying.size == 1 }
    }

    @Test
    fun `the float is gone when the fisher is called away, and when nobody says any more that it fishes`() {
        lake()
        throwing = true
        var called = false
        others = listOf(calls { called })
        hut()
        begin(strong())
        until("it flies") { flying.size == 1 }
        called = true
        server.scheduler.performTicks(80)
        assertEquals(0, flying.size)
        called = false
        until("it flies again") { flying.size == 1 }
        // No look of the crew comes any more, for whatever reason.
        val stuck = flying.single()
        lines.look()
        assertTrue(stuck.isValid)
        HandlerList.unregisterAll(plugin)
        running.close()
        server.scheduler.performTicks(6)
        assertFalse(stuck.isValid)
    }

    @Test
    fun `a float that misses the water is taken away, and not thrown again for the same catch`() {
        lake()
        throwing = true
        inWater = false
        hut()
        begin(strong())
        until("it has caught some") { pulls == 4 }
        assertTrue(floats.size in 4..5, "${floats.size}")
        assertTrue(floats.take(4).none { it.first.isValid })
    }

    @Test
    fun `a float hooks nobody, and other ones stay as they are`() {
        lake()
        throwing = true
        hut()
        begin(strong())
        until("it flies") { flying.size == 1 }
        fun hit(float: FishHook) = ProjectileHitEvent(float, player).also(server.pluginManager::callEvent).isCancelled
        assertTrue(hit(flying.single()))
        assertFalse(hit(FishHookMock(server, UUID.randomUUID())))
    }

    @Test
    fun `it comes down where it should after 14 ticks of the game`() {
        val from = Vector(0.5, 64.6, 0.5)
        for (to in listOf(Vector(4.5, 62.9, 0.5), Vector(0.5, 61.9, -0.5))) {
            val at = from.clone()
            val speed = Floats.arc(from, to)
            repeat(14) {
                speed.y -= 0.03
                at.add(speed)
                speed.multiply(0.92)
            }
            assertEquals(0.0, at.distance(to), 1e-9)
        }
    }

    @Test
    fun `without a rod it catches nothing, says so once and asks for one, and with one it begins`() {
        lake()
        val hut = hut()
        begin(*emptyArray())
        seconds(60)
        assertEquals("the fisher waits: there is no fishing rod. Put one into the barrel of the hut", state(hut))
        assertEquals(listOf("The fisher has no fishing rod and cannot fish without one. Put one into the barrel of the Fisher's Hut."), messages())
        assertEquals(0, pulls)
        barrel(hut).addItem(ItemStack.of(Material.FISHING_ROD))
        until("it fishes") { pulls > 0 }
        assertEquals(0, inBarrel(hut, Material.FISHING_ROD))
    }

    @Test
    fun `the feature asks for a rod on the page of requests until there is one`() {
        lake()
        val hut = hut()
        work = FisherFeature::start
        begin(*emptyArray())
        seconds(5)
        val asked = running.requests(colony).single()
        assertEquals(Triple("fishing_rod", 1, "the Fisher's Hut. Any fishing rod will do"), Triple(asked.item, asked.count, asked.who))
        assertEquals(listOf("Cannot work: no fishing rod"), running.about(service.workerOf(hut)!!))
        // For the board: it stands still until the owner helps.
        val call = running.workOf(service.workerOf(hut)!!)!!.needs!!
        assertEquals("The fisher has no fishing rod and cannot fish without one." to true, call.words to call.stops)
        barrel(hut).addItem(ItemStack.of(Material.FISHING_ROD))
        until("it fishes") { state(hut) == "the fisher fishes" }
        assertEquals(0, running.requests(colony).size)
    }

    private val hall = "there is no water to fish in"

    private fun whyNot(): String? = hutDesign.let { Waters(world, Building(UUID.randomUUID(), colony.id, it.name, 1, at(0, 70, 0), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH).site, it, colony.claim).find().whyNot }
    private val hutDesign get() = FisherFeature.designs.first()

    @Test
    fun `it takes 20 blocks of still water in one piece under the open sky, and no less`() {
        fill(8..11, 0..4)
        assertNull(whyNot())
        world.getBlockAt(8, 69, 0).type = Material.GRASS_BLOCK
        assertTrue(whyNot()!!.startsWith(hall))
        // Another piece beside it that only touches it at a corner.
        world.getBlockAt(12, 69, 5).type = Material.WATER
        assertTrue(whyNot()!!.startsWith(hall))
        world.getBlockAt(12, 69, 4).type = Material.WATER
        assertNull(whyNot())
        fill(8..12, 0..5, Material.GLASS, 75)
        assertTrue(whyNot()!!.startsWith(hall), "under a roof")
        fill(8..12, 0..5, Material.AIR, 75)
        assertNull(whyNot())
        for (x in 9..11) world.getBlockAt(x, 69, 2).run { blockData = (blockData as Levelled).apply { level = 3 } }
        assertTrue(whyNot()!!.startsWith(hall), "it flows")
    }

    @Test
    fun `it goes 24 blocks from its walls and not out of the claim, and loads nothing`() {
        fill(25..34, 0..4)
        assertTrue(whyNot()!!.startsWith(hall))
        fill(15..24, 0..4)
        assertNull(whyNot())
        // The claim ends at x = 0 now.
        colony = colony.copy(centre = at(-88, 70, 0))
        assertTrue(whyNot()!!.startsWith(hall))
        colony = colony.copy(centre = at(5, 70, -12))
        fill(15..34, 0..4, Material.GRASS_BLOCK)
        world.unloadChunk(-2, 1)
        assertEquals("the land around the hut is not loaded, because nobody is near", whyNot())
        assertFalse(world.isChunkLoaded(-2, 1))
    }

    @Test
    fun `the outline of a hut far from water warns, one beside water and other buildings do not`() {
        val hut = hut()
        begin()
        val feature = FisherFeature.start(shared)
        val warning = feature.warning(world, hut.site, hutDesign, colony)!!
        assertTrue(warning.startsWith("The fisher would have no work here: there is no water to fish in within 24 blocks of the hut"), warning)
        assertNull(feature.warning(world, hut.site, Blueprints.BUILDERS_HUT, colony))
        lake()
        assertNull(feature.warning(world, hut.site, hutDesign, colony))
        feature.close()
    }

    /** The moat has 19 blocks, so it is no water to fish in. Straight on it would go through it, there and back. */
    @Test
    fun `it goes round a water that lies on its way, there and back`() {
        fill(4..4, -9..9)
        fill(8..13, -3..3)
        val hut = hut()
        begin()
        until("it has caught some") { pulls == 32 }
        assertTrue(stands.values.single().x > 4)
        until("it has brought it") { inBarrel(hut) == 32 }
        // With a better rod it goes home too.
        until("it fishes") { state(hut) == "the fisher fishes" }
        barrel(hut).addItem(ItemStack.of(Material.FISHING_ROD).apply { addEnchantment(Enchantment.LURE, 2) })
        until("it has it") { barrel(hut).contents.filterNotNull().none { it.containsEnchantment(Enchantment.LURE) } }
        assertEquals(1, inBarrel(hut, Material.FISHING_ROD))
        assertEquals(0, puts)
    }

    @Test
    fun `when its water is gone it goes back on the dry way before it goes elsewhere`() {
        fill(4..4, -9..9)
        fill(8..13, -3..3)
        val hut = hut()
        begin()
        until("it fishes") { pulls == 1 }
        assertTrue(stands.getValue(hut.id).x > 4)
        fill(8..13, -3..3, Material.GRASS_BLOCK)
        fill(-20..-12, 0..5)
        until("it has moved") { pulls == 3 }
        assertTrue(stands.getValue(hut.id).x < 0)
        assertEquals(0, puts)
    }

    @Test
    fun `when too little is left of its water it goes home, also when its float is still in it`() {
        val hut = behindMoat()
        val spot = Waters(world, hut.site, hutDesign, colony.claim).find().spot!!
        assertEquals(spot.stand, stands.getValue(hut.id))
        fill(8..13, -3..3, Material.GRASS_BLOCK)
        world.blockAt(spot.float).type = Material.WATER
        until("it has brought it") { inBarrel(hut) == 1 }
        until("it says so") { "there is no water to fish in" in state(hut) }
        assertEquals(1, pulls)
        assertEquals(0, puts)
    }

    /** That it looks at these while it fishes: the test before this one. */
    @Test
    fun `each rule by which it takes a place also holds while it stands there`() {
        fill(8..13, -3..3)
        val hut = hut()
        fun waters(claim: Claim = colony.claim) = Waters(world, hut.site, hutDesign, claim)
        val spot = waters().find().spot!!
        val (stand, float) = spot.stand to spot.float
        assertEquals(4, abs(stand.x - float.x) + abs(stand.z - float.z))
        fun block(place: BlockPosition, up: Int = 0) = world.blockAt(place.copy(y = place.y + up))
        fun without(what: String, block: Block, type: Material) {
            val before = block.type
            assertTrue(waters().isGood(spot), "before: $what")
            block.type = type
            assertFalse(waters().isGood(spot), what)
            block.type = before
        }
        without("the ground is dug away", block(stand, -1), Material.AIR)
        without("magma under it", block(stand, -1), Material.MAGMA_BLOCK)
        without("a wall where it stands", block(stand, 1), Material.STONE)
        without("water where it stands", block(stand), Material.WATER)
        without("no water at the float", block(float), Material.STONE)
        without("a roof over the float", block(float, 6), Material.GLASS)
        val between = float.copy(x = float.x + (stand.x - float.x).sign * 2, z = float.z + (stand.z - float.z).sign * 2)
        without("something between it and the float", block(between), Material.STONE)
        // Three rows of it are on this land, 18 blocks.
        assertFalse(waters(Claim(colony.claim.world, 0, -6)).isGood(spot), "outside the claim")
        val others = (8..13).flatMap { x -> (-3..3).map { z -> at(x, 69, z) } }.sortedBy { abs(it.x - float.x) + abs(it.z - float.z) }
        others.drop(20).forEach { block(it).type = Material.STONE }
        assertTrue(waters().isGood(spot), "20 are enough")
        block(others[19]).type = Material.STONE
        assertFalse(waters().isGood(spot), "19 are not")
    }

    @Test
    fun `it leaves its place to another fisher that has it too`() {
        lake()
        val one = hut()
        val two = hut(z = 12)
        begin()
        until("it fishes") { pulls == 1 }
        val stand = stands.getValue(one.id)
        // A hut that is not there any more has no place.
        stands[UUID.randomUUID()] = stand
        until("it stays") { pulls == 2 }
        assertEquals(stand, stands.getValue(one.id))
        assertEquals(0, inBarrel(one))
        stands[two.id] = stand
        until("it fishes elsewhere") { pulls == 3 }
        assertNotEquals(stand, stands.getValue(one.id))
    }

    @Test
    fun `when there is water on its way now it takes another one`() {
        fill(8..13, -3..3)
        val hut = hut()
        begin()
        until("it is on its way") { stands[hut.id] != null && body(hut)!!.at!!.x in 1.0..3.0 }
        fill(5..5, -9..9)
        until("it is in it") { wet.isNotEmpty() }
        wet.clear()
        body(hut)!!.at!!.subtract(0.0, 0.8, 0.0)
        until("it is out of it", 1) { puts == 1 }
        until("it fishes") { pulls == 1 }
        until("it has brought it", 3000) { inBarrel(hut) == 32 }
        assertEquals(1, puts)
    }

    @Test
    fun `called away between two points of its way it still finds back to it, also when its water is gone`() {
        fill(4..4, -9..9)
        fill(8..13, -3..3)
        val hut = hut()
        var called = false
        others = listOf(calls { called })
        begin()
        until("it fishes") { pulls == 1 }
        fill(8..13, -3..3, Material.GRASS_BLOCK)
        until("it is halfway") { body(hut)!!.at!!.run { x > 5 && abs(z) in 6.0..8.0 } }
        called = true
        held = true
        until("it lets go", 5) { "the fisher is called" in state(hut) }
        body(hut)!!.target = null
        held = false
        assertTrue(body(hut)!!.at!!.run { x > 5 && abs(z) < 9 })
        fill(-20..-12, 0..5)
        seconds(5)
        called = false
        until("it has moved") { pulls == 3 }
        assertTrue(stands.getValue(hut.id).x < 0)
        assertEquals(0, puts)
    }

    /** A hut whose fisher has caught one thing in a lake behind a moat. Straight home from there it would go through the moat. */
    private fun behindMoat(rod: ItemStack = ItemStack.of(Material.FISHING_ROD)): Building {
        fill(4..4, -9..9)
        fill(8..13, -3..3)
        val hut = hut()
        begin(rod)
        until("it fishes") { pulls == 1 }
        assertTrue(stands.getValue(hut.id).x > 4)
        return hut
    }

    @Test
    fun `moved by others while it is called away it goes home on a dry way`() {
        var called = false
        others = listOf(calls { called })
        val hut = behindMoat()
        called = true
        until("it lets go", 5) { "the fisher is called" in state(hut) }
        body(hut)!!.at = Location(world, 6.5, 70.0, if (stands.getValue(hut.id).z > -5) -6.5 else 6.5)
        body(hut)!!.target = null
        called = false
        until("it has brought it") { inBarrel(hut) == 1 }
        until("it fishes again") { pulls == 2 }
        assertEquals(0, puts)
    }

    /** Its place is still good, but from behind the water the old way begins on the other side. */
    @Test
    fun `moved by others with empty hands it finds a dry way too`() {
        catches = { emptyList() }
        var called = false
        others = listOf(calls { called })
        val hut = behindMoat()
        called = true
        until("it lets go", 5) { "the fisher is called" in state(hut) }
        body(hut)!!.at = Location(world, 16.5, 70.0, 0.5)
        // Until it works again it would walk about, also through the water.
        held = true
        called = false
        until("it works", 60) { people.workerOf(hut)!!.atWork }
        body(hut)!!.target = null
        held = false
        until("it fishes again") { pulls == 2 }
        assertEquals(0, puts)
    }

    /** As after an upgrade: the worker is a new one, the body stands where it stood. */
    @Test
    fun `a crew that begins anew brings it home on a dry way`() {
        val hut = behindMoat()
        val before = body(hut)!!
        running.close()
        until("it fishes again") { pulls == 2 }
        assertTrue(before === body(hut))
        assertEquals(0, puts)
    }

    @Test
    fun `it goes for a new rod on the dry way, and home on another one when the first is dug up`() {
        catches = { emptyList() }
        val hut = behindMoat(ItemStack.of(Material.FISHING_ROD).apply { editMeta(Damageable::class.java) { it.damage = Material.FISHING_ROD.maxDurability - 1 } })
        until("it is broken") { "there is no fishing rod" in state(hut) }
        assertTrue(body(hut)!!.at!!.x > 4)
        barrel(hut).addItem(strong())
        until("it fishes with the new one") { pulls == 2 }
        val southwards = Waters(world, hut.site, hutDesign, colony.claim).find().spot!!.way.any { it.z > 9 }
        fill(4..4, if (southwards) 10..13 else -13..-10)
        barrel(hut).addItem(strong().apply { addUnsafeEnchantment(Enchantment.LURE, 1) })
        until("it has the better one") { barrel(hut).contents.filterNotNull().none { it.containsEnchantment(Enchantment.LURE) } }
        until("it fishes with that") { pulls == 3 }
        assertEquals(0, puts)
    }

    @Test
    fun `behind water without a dry way it says so, and does not swim`() {
        fill(4..4, -30..30)
        fill(-30..4, -30..-30)
        // On its own side the bank is walled.
        for (y in 70..72) {
            fill(3..3, -29..30, Material.STONE, y)
            fill(-30..3, -29..-29, Material.STONE, y)
        }
        val hut = hut()
        begin()
        seconds(60)
        assertEquals("the fisher waits: there is no dry way from the hut to a place beside the water", state(hut))
        assertEquals(0, pulls)
    }

    @Test
    fun `it climbs no wall, but goes over it where there are steps`() {
        fill(10..14, 0..4)
        for (y in 70..71) {
            for (x in listOf(-12, 7)) fill(x..x, -6..13, Material.STONE, y)
            for (z in listOf(-6, 13)) fill(-12..7, z..z, Material.STONE, y)
        }
        assertEquals("there is no dry way from the hut to a place beside the water", whyNot())
        for (x in listOf(6, 8)) world.getBlockAt(x, 70, 2).type = Material.STONE
        assertNull(whyNot())
    }

    /** The lake has two places to stand, and the one towards the huts is the nearest for both. */
    @Test
    fun `two fishers share a water, but not a place, and the place of one that is gone is free`() {
        lake()
        for (y in 70..71) for (x in 7..14) for (z in -1..6) {
            if ((x == 7 || x == 14 || z == -1 || z == 6) && z != 2) world.getBlockAt(x, y, z).type = Material.STONE
        }
        val one = hut()
        val two = hut(z = 12)
        begin(ItemStack.of(Material.FISHING_ROD), ItemStack.of(Material.FISHING_ROD))
        until("both fish") { listOf(one, two).all { state(it) == "the fisher fishes" } }
        assertEquals(2, stands.values.toSet().size)
        val places = listOf(one, two).map { body(it)!!.at!!.run { at(blockX, blockY, blockZ) } }
        assertEquals(stands.values.toSet(), places.toSet())
        // One that no building has any more.
        val near = Waters(world, one.site, hutDesign, colony.claim).find().spot!!.stand
        stands.clear()
        stands[UUID.randomUUID()] = near
        storage.buildings -= two
        service.close()
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger).also { it.skills.chance = NoLuck }
        restart()
        until("it fishes") { state(one) == "the fisher fishes" }
        assertEquals(near, stands[one.id])
    }

    @Test
    fun `when it was called away it brings what it has before it fishes again`() {
        lake()
        val hut = hut()
        var called = false
        others = listOf(calls { called })
        begin()
        until("it has some") { pulls == 5 }
        called = true
        until("it lets go", 5) { "the fisher is called" in state(hut) }
        assertEquals("the fisher waits: the fisher is called. Carrying 5 items", state(hut))
        seconds(60)
        assertEquals(5, pulls)
        called = false
        until("it has brought it") { inBarrel(hut) == 5 }
        assertEquals(5, pulls)
        until("it fishes again") { pulls == 6 }
    }

    @Test
    fun `it fishes neither at night nor in the rain`() {
        lake()
        val hut = hut()
        world.time = 14000
        begin()
        seconds(120)
        assertEquals("the fisher waits: nobody fishes at night", state(hut))
        world.time = 1000
        raining = true
        seconds(120)
        assertEquals("the fisher waits: nobody fishes in the rain", state(hut))
        assertEquals(0, pulls)
        raining = false
        until("it fishes") { pulls > 0 }
    }

    @Test
    fun `the catch goes into its own hut, wherever the rod comes from, and with a full barrel it waits and keeps it`() {
        lake()
        world.getBlockAt(5, 70, -20).type = Material.CHEST
        val hut = hut()
        fun store() = Stock(world, hut, at(5, 70, -20), "the other store")
        instead = { _, _ -> store() }
        val chest = (world.getBlockAt(5, 70, -20).getState(false) as Container).inventory
        chest.addItem(ItemStack.of(Material.FISHING_ROD))
        for (slot in 1 until barrel(hut).size) barrel(hut).setItem(slot, ItemStack.of(Material.STONE, 64))
        barrel(hut).setItem(0, ItemStack.of(Material.COD, 50))
        begin(*emptyArray())
        until("it is full") { "full" in state(hut) }
        assertEquals("the fisher waits: the barrel of the Fisher's Hut is full. Carrying 18 items", state(hut))
        assertEquals(64, inBarrel(hut))
        assertTrue(chest.contents.none { it?.type == Material.COD })
        assertEquals(listOf("The fisher waits: the barrel of the Fisher's Hut is full. Work goes on by itself as soon as possible."), messages())
        barrel(hut).setItem(1, null)
        until("it has brought the rest") { inBarrel(hut) == 82 }
        assertEquals(32, pulls)
    }

    @Test
    fun `at a higher level it uses the second barrel too`() {
        lake()
        val hut = hut(level = 2)
        for (slot in 1 until barrel(hut).size) barrel(hut).setItem(slot, ItemStack.of(Material.STONE, 64))
        begin()
        until("it has its rod") { barrel(hut).getItem(0) == null }
        barrel(hut).setItem(0, ItemStack.of(Material.COD, 64))
        until("it has brought it") { pulls > 32 }
        val second = stores.containersOf(world, hut)[1]
        assertEquals(32, second.count("cod"))
    }

    @Test
    fun `what is not as fresh from the game goes back into the water`() {
        lake()
        val hut = hut()
        catches = {
            val worn = ItemStack.of(Material.LEATHER_BOOTS).apply { editMeta(Damageable::class.java) { it.damage = 20 } }
            val charmed = ItemStack.of(Material.FISHING_ROD).apply { addEnchantment(Enchantment.LURE, 3) }
            listOf(worn, charmed, ItemStack.empty(), ItemStack.of(Material.SALMON))
        }
        begin()
        until("it has brought it") { inBarrel(hut, Material.SALMON) == 32 }
        assertEquals(setOf(Material.SALMON), barrel(hut).contents.filterNotNull().map { it.type }.toSet())
        assertEquals(32, pulls)
    }

    @Test
    fun `the rod wears by one with each pull, and when it breaks the catch goes home and it asks for another`() {
        lake()
        val hut = hut()
        val most = Material.FISHING_ROD.maxDurability.toInt()
        val worn = mutableListOf<Int>()
        catches = { rod -> listOf(ItemStack.of(Material.COD)).also { worn += (rod.itemMeta as Damageable).damage } }
        begin(ItemStack.of(Material.FISHING_ROD).apply { editMeta(Damageable::class.java) { it.damage = most - 3 } })
        until("it is broken") { "there is no fishing rod" in state(hut) }
        assertEquals(listOf(most - 3, most - 2, most - 1), worn)
        assertEquals(3, inBarrel(hut))
        assertEquals(0, inBarrel(hut, Material.FISHING_ROD))
    }

    @Test
    fun `who falls in is back on the bank at once, and when the water goes it fishes elsewhere`() {
        lake()
        val hut = hut()
        begin()
        until("it fishes") { pulls == 1 }
        val stand = stands.getValue(hut.id)
        body(hut)!!.at = Location(world, 10.5, 69.2, 2.5)
        server.scheduler.performTicks(4)
        assertEquals(stand, body(hut)!!.at!!.run { at(blockX, blockY, blockZ) })
        assertEquals(1, puts)
        fill(8..13, 0..5, Material.GRASS_BLOCK)
        fill(-20..-12, 0..5)
        until("it has moved") { pulls == 4 }
        assertNotEquals(stand, stands.getValue(hut.id))
        assertTrue(stands.getValue(hut.id).x < 0)
        // Somebody builds a roof over it: it stops at once, and does not catch until it has enough.
        fill(-20..-12, 0..5, Material.GLASS, 75)
        until("it says so") { hall in state(hut) }
        assertEquals(4, pulls)
    }

    /** From the numbers of the game: 5 to 30 seconds until a fish comes, 1 to 4 until it bites, and a second and a half for the player. */
    @Test
    fun `it takes as long as for a player, less with Lure, and a tenth less with each level`() {
        fun average(lure: Int) = Random(3).let { random -> List(20000) { Fisher.ticksToBite(lure, random) }.average() }
        assertEquals(430.0, average(0), 5.0)
        assertEquals(330.0, average(1), 5.0)
        // Lure 3 takes off more than the shortest times have, and those are rolled again.
        assertEquals(230.0, average(3), 5.0)
        assertTrue(average(255) < 180)
        assertEquals(listOf(1.0, 1.1, 1.2, 1.3, 1.4), (1..5).map(Fisher::speedAt))
    }

    @Test
    fun `a fisher of level 4 catches more in the same time`() {
        fun pullsAt(level: Int): Int {
            pulls = 0
            storage.buildings.clear()
            val hut = hut(level = level)
            service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger).also { it.skills.chance = NoLuck }
            catches = { emptyList() }
            barrel(hut).addItem(strong())
            startWork(speed = 1.0)
            until("it fishes") { state(hut) == "the fisher fishes" }
            // It is always day.
            repeat(43) {
                world.time = 1000
                seconds(100)
            }
            running.close()
            people.close()
            server.scheduler.cancelTasks(plugin)
            service.close()
            stands.clear()
            return pulls
        }
        lake()
        val slow = pullsAt(1)
        val fast = pullsAt(4)
        assertEquals(200.0, slow.toDouble(), 20.0)
        assertEquals(1.3, fast.toDouble() / slow, 0.12)
    }

    @Test
    fun `the hut is there in three styles with five levels, four for a colony, out of fish or string`() {
        assertEquals(Styles.all.associate { it.id to listOf(1, 2, 3, 4, 5) }, FisherFeature.designs.groupBy(Blueprint::style) { it.level })
        assertEquals(Styles.all.map { it.id }, Styles.of(FisherFeature.TYPE).map { it.id })
        assertEquals(4, Features.most(FisherFeature.TYPE))
        assertEquals("fisher", Features.workplaces.getValue(FisherFeature.TYPE).job.id)
        val recipe = FisherFeature.recipes().single()
        assertEquals(Blueprint.STYLE, recipe.design.style)
        val fine = listOf(Material.COD, Material.SALMON, Material.TROPICAL_FISH, Material.PUFFERFISH, Material.STRING)
        assertTrue(fine.all { recipe.around.test(ItemStack.of(it)) })
        assertFalse(recipe.around.test(ItemStack.of(Material.COOKED_COD)))
    }

    @Test
    fun `it learns by each catch that it keeps, and not by one that it throws away`() {
        lake()
        val hut = hut()
        begin(strong())
        val learnt = Learnt(service, service.workerOf(hut)!!)
        until("it has caught something") { pulls == 3 }
        learnt.assertIs(3 * Act.FISH_CAUGHT.points)
        catches = { emptyList() }
        until("it has caught nothing") { pulls == 6 }
        learnt.assertIs(3 * Act.FISH_CAUGHT.points)
    }
}
