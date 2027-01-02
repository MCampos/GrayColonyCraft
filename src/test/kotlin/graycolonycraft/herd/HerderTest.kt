package graycolonycraft.herd

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.BodyRegistry
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.Cell
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Stores
import graycolonycraft.building.blockAt
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.PassingStorageException
import graycolonycraft.farm.FarmFeature
import graycolonycraft.feature.Activity
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.npc.Population
import graycolonycraft.placing.ClickMenu
import graycolonycraft.skill.Act
import graycolonycraft.skill.Learnt
import graycolonycraft.skill.NoLuck
import java.time.Instant
import java.util.UUID
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import kotlin.math.abs
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.DyeColor
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.block.Container
import org.bukkit.block.data.type.Gate
import org.bukkit.entity.Animals
import org.bukkit.entity.Boat
import org.bukkit.entity.Chicken
import org.bukkit.entity.Entity
import org.bukkit.entity.Item
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Pig
import org.bukkit.entity.Sheep
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityEnterLoveModeEvent
import org.bukkit.event.player.PlayerShearEntityEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import org.bukkit.metadata.FixedMetadataValue
import org.bukkit.persistence.PersistentDataType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock

/**
 * The hut is at 0, 70, 0 and reaches to x = -12 and z = 8; its gate is in the row z = 0, and the pen behind it. Bodies are fakes that walk straight on,
 * through everything: whoever is in the pen has walked through the fence or was put there.
 */
internal class HerderTest {
    private inner class FakeBody(private val who: UUID, start: Location) : Body {
        var at: Location? = start.clone()
        var target: Location? = null

        init {
            registry.add(who)
        }

        override val location get() = at?.clone()
        override val walking get() = target != null

        override fun walkTo(place: Location, slowly: Boolean) {
            if (isStuck) return
            target = place.clone()
        }

        override fun putAt(place: Location) {
            if (isStuck) return
            at?.let { jumps += it.distance(place) }
            target = null
            at = place.clone()
        }

        val entity = object : PlayerMock(server, "Body${bodies.size}") {
            override fun attack(target: Entity) {
                struck += target
                if (!shared.leaves.has(service.workerOf(hut)!!, target)) withoutLeave += target
                blow(target as Animals)
            }
        }

        override val being: LivingEntity? get() = at?.let { entity.apply { location = it.clone() } }
        override fun isSeenAs(entity: Entity) = this.entity == entity

        override fun workAt(block: Location) = onSwing()
        override fun rename(name: String) = Unit

        override fun remove() {
            registry.remove(who)
            at = null
            target = null
        }

        fun tick() {
            val to = target ?: return
            val here = at ?: return
            val before = isInPen(here)
            val way = to.toVector().subtract(here.toVector())
            if (way.length() < 0.01) target = null else here.add(way.multiply(minOf(0.25, way.length()) / way.length()))
            // Through the gate while that is open everybody may.
            if (isInPen(here) != before && !(usesGate && (gate.blockData as Gate).isOpen && abs(here.x - gate.x - 0.5) < 0.5)) through += "$here"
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
    private lateinit var colony: Colony
    private lateinit var hut: Building
    private lateinit var home: Building
    private lateinit var kind: Kind
    private class Storage : MemoryStorage() {
        var failsToSwitch = false

        override fun letSlaughter(building: UUID, on: Boolean) {
            if (failsToSwitch) throw PassingStorageException(RuntimeException("planned"))
            super.letSlaughter(building, on)
        }
    }

    private val storage = Storage()
    private val registry = BodyRegistry()
    private val bodies = mutableListOf<FakeBody>()

    /** Where a body has gone through the fence. */
    private val through = mutableListOf<String>()
    private val errors = mutableListOf<String>()

    /** How far a body was put at once. */
    private val jumps = mutableListOf<Double>()

    /** Whom the herder has struck, and whom of them without leave. */
    private val struck = mutableListOf<Entity>()
    private val withoutLeave = mutableListOf<Entity>()
    private var blow: (Animals) -> Unit = { it.remove() }
    private var onSwing: () -> Unit = {}
    private var isStuck = false

    /** It is led through the gate, as in the game. */
    private var usesGate = false
    private val guided = HashMap<Body, FakeBody>()
    private var others = emptyList<Activity>()
    private var raining = false
    private var entitiesThere = true

    private val pen get() = Pen.of(hut.design!!)!!
    private fun isInPen(place: Location) = pen.holds(hut.site, place)

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        // Only the features that a test starts work here: those of the plugin have a store of their own, which knows none of these huts.
        server.scheduler.cancelTasks(plugin)
        plugin.logger.addHandler(object : Handler() {
            override fun publish(record: LogRecord) {
                if (record.level == Level.SEVERE) errors += "${record.message} ${record.thrown}"
            }
            override fun flush() = Unit
            override fun close() = Unit
        })
        world = object : WorldMock(Material.GRASS_BLOCK, 69) {
            override fun save() = Unit
            override fun getHumidity(x: Int, y: Int, z: Int) = 0.4
            override fun hasStorm() = raining
        }
        server.addWorld(world)
        for (x in -4..4) for (z in -4..4) world.loadChunk(x, z)
        world.time = 1000
        player = server.addPlayer()
        player.location = Location(world, 20.5, 70.0, -20.5)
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
        assertEquals(emptyList<String>(), errors)
        assertEquals(emptyList<String>(), through)
    }

    private fun at(x: Int, y: Int, z: Int) = BlockPosition(world.key.toString(), x, y, z)

    private fun building(type: String, corner: BlockPosition, level: Int = 1): Building {
        val made = Building(UUID.randomUUID(), colony.id, type, level, corner, Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
        storage.buildings += made
        for ((cell, part) in made.design!!.parts) world.blockAt(made.site.at(cell)).type = Material.matchMaterial(part.block)!!
        return made
    }

    /** The hut of [kind] with [feed] of its first feed in the barrel, and a store with [bread] for the colony. */
    private fun begin(kind: Kind, level: Int = 1, feed: Int = 16, bread: Int = 640, vararg more: ItemStack) {
        this.kind = kind
        home = building(Blueprints.BUILDERS_HUT.name, at(0, 70, 20))
        hut = building(kind.type, at(0, 70, 0), level)
        put(home, Material.BREAD, bread)
        put(hut, kind.eats.first(), feed)
        more.forEach { barrel(hut).addItem(it) }
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger).also { it.skills.chance = NoLuck }
        server.scheduler.runTaskTimer(plugin, Runnable { bodies.forEach { it.tick() } }, 1, 1)
        people = Population(plugin, service, { others }) { who, _, place -> FakeBody(who.id, place).also { bodies += it }.let { if (usesGate) shared.entrances.guided(it).also { guide -> guided[guide] = it } else it } }
        val stores = Stores(service)
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }) { _, _, _ -> InstantBuilder }, stores, people, { listOf(running) }) { who, menu -> who.openInventory(menu.inventory) }
        // The mock has no loot lists at all. That the game's own one gives wool, see Herder.ofTheGame, only a trial on a real server shows.
        running = HerdFeature.start(shared) { sheep, _ -> listOf(ItemStack.of(Material.valueOf("${sheep.color}_WOOL"), 3)) }
        people.start()
        server.scheduler.performTicks(2)
        people.workerOf(hut)!!.speed = 4.0
    }

    private fun put(where: Building, type: Material, count: Int) {
        repeat(count / 64) { assertTrue(barrel(where).addItem(ItemStack.of(type, 64)).isEmpty()) }
        if (count % 64 > 0) assertTrue(barrel(where).addItem(ItemStack.of(type, count % 64)).isEmpty())
    }

    private fun barrel(where: Building) = where.design!!.parts.entries.first { it.value.block == "chest" || it.value.block == "barrel" }
        .let { (world.blockAt(where.site.at(it.key)).getState(false) as Container).inventory }

    private fun inBarrel(type: Material) = barrel(hut).contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }

    /** In the pen, [right] of the gate and so far [behind] it. */
    private fun place(right: Int, behind: Int): Location = hut.site.at(pen.gate + Cell(right, 0, behind)).let { Location(world, it.x + 0.5, 70.0, it.z + 0.5) }

    private fun animal(right: Int = 0, behind: Int = 4, type: Class<out Animals> = kind.animal.entityClass!!.asSubclass(Animals::class.java)): Animals =
        world.spawn(place(right, behind), type)

    private val state get() = running.stateOf(hut)!!
    private val body get() = people.workerOf(hut)?.body.let { guided[it] ?: it as FakeBody? }
    private val gate get() = world.blockAt(pen.gateAt(hut.site))

    private fun until(what: String, seconds: Int = 300, done: () -> Boolean) {
        repeat(seconds * 10) {
            if (done()) return
            server.scheduler.performTicks(2)
        }
        assertTrue(done(), "$what: $state, ${body?.run { "$at to $target" }}")
    }

    /** For what the storage answers: that takes time of the clock and not of the game. */
    private fun eventually(what: String, done: () -> Boolean) {
        repeat(1000) {
            if (done()) return
            Thread.sleep(5)
            server.scheduler.performOneTick()
        }
        assertTrue(done(), what)
    }

    private fun seconds(count: Int) = server.scheduler.performTicks(count * 20L)

    private fun <T : Listener> hears(listener: T) = listener.also { server.pluginManager.registerEvents(it, plugin) }

    @ParameterizedTest
    @EnumSource(Kind::class)
    fun `it feeds two of its kind, one piece each, in the owner's name, and stands outside again with the gate shut`(kind: Kind) {
        begin(kind)
        val two = listOf(animal(-2, 3), animal(2, 6))
        val fed = mutableListOf<Pair<Entity, Entity?>>()
        var wasOpen = false
        hears(object : Listener {
            @EventHandler
            fun on(event: EntityEnterLoveModeEvent) {
                fed += event.entity to event.humanEntity
            }
        })
        until("both are fed") {
            wasOpen = wasOpen || (gate.blockData as Gate).isOpen
            two.all { it.isLoveMode }
        }
        assertEquals(two.toSet(), fed.map { it.first }.toSet())
        assertEquals(setOf<Entity?>(player), fed.map { it.second }.toSet())
        until("it is outside") { "breed" in state }
        assertEquals(2, fed.size)
        assertEquals(14, inBarrel(kind.eats.first()))
        assertFalse(isInPen(body!!.at!!))
        assertFalse(wasOpen)
        // It walks to the gate and steps over it, inwards and outwards.
        assertTrue(jumps.size >= 2 && jumps.all { it < 3 }, "$jumps")
        assertEquals(listOf(null, null), two.map { it.breedCause })
    }

    private fun makeSomebodys(other: Animals, why: String) {
        when (why) {
            "name" -> other.customName(text("Bertha"))
            "lead" -> other.setLeashHolder(player)
            "boat" -> world.spawn(other.location, Boat::class.java).addPassenger(other)
            "rider" -> other.addPassenger(world.spawn(other.location, Chicken::class.java))
            "data" -> other.persistentDataContainer.set(NamespacedKey("shop", "owner"), PersistentDataType.STRING, "x")
            "tag" -> other.addScoreboardTag("quest")
            "npc" -> other.setMetadata("NPC", FixedMetadataValue(plugin, true))
            "unhurt" -> other.isInvulnerable = true
            "no mind" -> other.setAI(false)
            "outside" -> other.teleport(place(0, -2))
            "gate" -> other.teleport(place(0, 0))
            "above" -> other.teleport(place(2, 5).add(0.0, 4.0, 0.0))
            "young" -> other.setBaby()
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["name", "lead", "boat", "rider", "data", "tag", "npc", "unhurt", "no mind", "other kind", "outside", "gate", "above", "young"])
    fun `one that is somebody's does not count, and nobody feeds it or the only one beside it`(why: String) {
        begin(Kind.COWS)
        val own = animal(-2, 3)
        val other = if (why == "other kind") animal(2, 5, Sheep::class.java) else animal(2, 5)
        makeSomebodys(other, why)
        seconds(60)
        assertFalse(own.isLoveMode || other.isLoveMode, state)
        assertEquals(16, inBarrel(Material.WHEAT))
        val asks = "there are fewer than two cows in the pen" in state
        assertEquals(why != "young", asks, state)
        assertEquals(asks, running.workOf(service.workerOf(hut)!!)?.needs?.todo == "Bring two cows into the pen")
    }

    @Test
    fun `a pig with a saddle and a chicken with a rider's mark are somebody's`() {
        begin(Kind.PIGS)
        val pig = animal() as Pig
        assertTrue(Kind.PIGS.isIts(pig))
        pig.setSaddle(true)
        assertFalse(Kind.PIGS.isIts(pig))
        val chicken = animal(type = Chicken::class.java) as Chicken
        assertTrue(Kind.CHICKENS.isIts(chicken))
        chicken.setIsChickenJockey(true)
        assertFalse(Kind.CHICKENS.isIts(chicken))
        assertFalse(Kind.CHICKENS.isIts(pig))
    }

    @Test
    fun `a pen ends at two grown and two young for each level, whoever is ready`() {
        for (level in 1..5) for (grown in 0..24) for (young in 0..12) for (ready in 0..grown) for (inLove in 0..grown - ready) {
            val due = feedsDue(level, grown, young, ready, inLove)
            val label = "level $level, $grown grown, $young young, $ready ready, $inLove in love: $due"
            assertTrue(due in 0..ready, label)
            if (due == 0) continue
            // Nobody is left without another one, and all their young ones have room.
            assertEquals(0, (inLove + due) % 2, label)
            assertTrue(young + (inLove + due) / 2 <= 2 * level, label)
            assertTrue(grown + young + (inLove + due) / 2 <= 4 * level, label)
        }
        assertEquals(2, feedsDue(1, 2, 0, 2, 0))
        assertEquals(1, feedsDue(1, 2, 0, 1, 1))
        assertEquals(4, feedsDue(1, 4, 0, 4, 0).let { feedsDue(2, 4, 0, 4, 0) })
        assertEquals(0, feedsDue(1, 4, 0, 4, 0))
        assertEquals(0, feedsDue(1, 2, 2, 2, 0))
        assertEquals(0, feedsDue(1, 1, 1, 1, 0))
        assertEquals(2, feedsDue(5, 5, 0, 3, 0))
    }

    @Test
    fun `it gives no feed while the colony has less than a day's food, and goes on when there is`() {
        begin(Kind.PIGS, bread = 1)
        val two = listOf(animal(-2, 3), animal(2, 6))
        seconds(60)
        assertTrue("less than a day of food" in state, state)
        assertEquals(16, inBarrel(Material.CARROT))
        assertEquals(emptyMap<Material, Int>(), running.runsShortOf(hut) { 0 })
        put(home, Material.BREAD, 640)
        until("they are fed") { two.all { it.isLoveMode } }
        assertEquals(mapOf(Material.CARROT to 16), running.runsShortOf(hut) { 0 })
        assertEquals(emptyMap<Material, Int>(), running.runsShortOf(hut) { if (it == Material.POTATO) 8 else 0 })
        assertEquals(16, running.keeps(hut, Material.CARROT))
    }

    /** Somebody eats or takes the bread or breaks the fence between the look and the feeding, or in the very event. */
    @ParameterizedTest
    @ValueSource(strings = ["beside it", "event", "fence", "fence in the event", "gate in the event", "stranger in the event"])
    fun `it gives no feed when the food for the day or a piece of the fence goes in the last moment`(whenever: String) {
        begin(Kind.COWS)
        val two = listOf(animal(-3, 7), animal(3, 7))
        val named = animal(0, 2).also { it.customName(text("Bertha")) }
        var heard = 0
        hears(object : Listener {
            @EventHandler
            fun on(event: EntityEnterLoveModeEvent) {
                heard++
                when (whenever) {
                    "event" -> barrel(home).clear()
                    "fence in the event" -> place(-4, 3).block.type = Material.AIR
                    "stranger in the event" -> named.loveModeTicks = 100_000
                    "gate in the event" -> gate.blockData = (gate.blockData as Gate).apply { isOpen = true }
                }
            }
        })
        // Near the gate, so that nobody shuts it.
        player.location = place(0, -4)
        if ("event" !in whenever) {
            // In every tick from the moment on in which it could reach one within the next look.
            until("it is near one") { body?.at?.let { at -> two.any { it.location.distance(at) < 2.9 } } == true }
            if (whenever == "fence") place(-4, 3).block.type = Material.AIR else barrel(home).clear()
        }
        seconds(30)
        assertEquals(if ("event" in whenever) 1 else 0, heard)
        assertTrue(two.none { it.isLoveMode })
        if ("fence" !in whenever) until("the feed is home") { inBarrel(Material.WHEAT) == 16 }
    }

    /** The game pairs whoever is in love within eight blocks, also over the fence. */
    @ParameterizedTest
    @ValueSource(strings = ["in the pen", "beside it"])
    fun `while somebody's animal wants to breed nobody else is fed, so that it gets none of the hut's`(where: String) {
        begin(Kind.COWS)
        val two = listOf(animal(-2, 3), animal(2, 6))
        val other = animal(0, 5)
        if (where == "in the pen") other.customName(text("Bertha")) else other.teleport(place(6, 4))
        other.loveModeTicks = 100_000
        seconds(60)
        assertTrue(two.none { it.isLoveMode })
        assertTrue("not part of the herd" in state, state)
        other.loveModeTicks = 0
        until("they are fed") { two.all { it.isLoveMode } }
    }

    @Test
    fun `without feed it asks for as much as it needs, and what the owner keeps for himself is no feed`() {
        begin(Kind.PIGS, feed = 0, more = arrayOf(ItemStack.of(Material.POTATO, 1)))
        val two = listOf(animal(-2, 3), animal(2, 6))
        service.keepFood(colony, Material.CARROT.key.key, true) {}
        seconds(2)
        put(hut, Material.CARROT, 5)
        seconds(30)
        val asked = running.requests(colony).single()
        assertEquals(Triple("potato", 2, true), Triple(asked.item, asked.count, asked.usesUp))
        assertEquals(5 to 1, inBarrel(Material.CARROT) to inBarrel(Material.POTATO))
        assertTrue(two.none { it.isLoveMode })
        put(hut, Material.POTATO, 1)
        until("they are fed") { two.all { it.isLoveMode } }
        assertEquals(emptyList<Any>(), running.requests(colony))
        assertEquals(5, inBarrel(Material.CARROT))
    }

    @Test
    fun `feed that the owner keeps for himself from now on goes home, also out of the hands`() {
        begin(Kind.PIGS)
        val two = listOf(animal(-3, 7), animal(3, 7))
        until("it has the feed in its hands") { inBarrel(Material.CARROT) == 14 }
        service.keepFood(colony, Material.CARROT.key.key, true) {}
        // It counts when it is stored, which takes time of the clock and not of the game.
        repeat(200) {
            if (Material.CARROT.key.key in service.keptFoodOf(colony)) return@repeat
            Thread.sleep(5)
            server.scheduler.performOneTick()
        }
        assertTrue(Material.CARROT.key.key in service.keptFoodOf(colony))
        val fed = two.count { it.isLoveMode }
        assertTrue(fed < 2)
        until("the feed is home") { inBarrel(Material.CARROT) == 16 - fed }
        seconds(30)
        assertEquals(fed, two.count { it.isLoveMode })
    }

    @ParameterizedTest
    @EnumSource(Kind::class)
    fun `it slaughters what is more than two grown ones for each level, one by one, and only with leave`(kind: Kind) {
        for (level in 1..2) {
            if (level > 1) {
                stop()
                struck.clear()
                bodies.clear()
                storage.buildings.clear()
                storage.stored.clear()
                start()
            }
            begin(kind, level, feed = 0)
            val all = List(2 * level + 3) { animal(it % 5 - 2, 2 + it % 4) }
            val young = animal(0, 5).also { it.setBaby() }
            until("three are struck") { struck.size >= 3 }
            seconds(120)
            assertEquals(3, struck.toSet().size)
            assertEquals(3, struck.size)
            assertEquals(2 * level, all.count { it.isValid })
            assertTrue(young.isValid)
            assertEquals(emptyList<Entity>(), withoutLeave)
        }
    }

    /** Three grown ones at level 1, and one thing changes: on the way to it, or in the very swing. */
    @ParameterizedTest
    @CsvSource(
        "off, way", "off, swing", "name, way", "name, swing", "lead, way", "lead, swing", "young, way", "young, swing",
        "outside, way", "outside, swing", "fewer, way", "fewer, swing", "breeds, way", "breeds, swing", "gate, way", "gate, swing", "fence, way", "fence, swing", "boat, swing", "rider, swing", "data, swing", "full, swing",
    )
    fun `it strikes nobody when something has changed before the blow`(what: String, whenever: String) {
        begin(Kind.COWS, feed = 0)
        val three = listOf(animal(-2, 3), animal(2, 3), animal(0, 6))
        var changed = false
        fun change() {
            if (changed) return
            changed = true
            val from = body!!.at!!
            val it = three.minBy { one -> one.location.distanceSquared(from) }
            when (what) {
                "off" -> service.letSlaughter(hut, false) { _ -> }
                "name" -> it.customName(text("Bertha"))
                "lead" -> it.setLeashHolder(player)
                "young" -> it.setBaby()
                "outside" -> it.teleport(place(0, -3))
                "fewer" -> three.first { one -> one != it }.remove()
                "breeds" -> three.forEach { one -> one.loveModeTicks = 6000 }
                "full" -> for (slot in 0 until barrel(hut).size) barrel(hut).setItem(slot, ItemStack.of(Material.STONE, 64))
                "gate" -> gate.blockData = (gate.blockData as Gate).apply { isOpen = true }.also { player.teleport(place(0, 0)) }
                "fence" -> place(-4, 3).block.type = Material.AIR
                else -> makeSomebodys(it, what)
            }
        }
        if (whenever == "swing") onSwing = ::change
        until("it goes to one") { "slaughters" in state && body?.at?.let(::isInPen) == true }
        if (whenever == "way") change()
        seconds(90)
        assertTrue(changed)
        assertEquals(emptyList<Entity>(), struck)
    }

    @ParameterizedTest
    @ValueSource(strings = ["name", "lead", "boat", "rider", "data", "tag", "npc", "unhurt", "no mind", "other kind", "outside", "gate", "above", "young"])
    fun `one that is somebody's is neither slaughtered nor counted for it`(why: String) {
        begin(Kind.COWS, feed = 0)
        val own = List(2) { animal(it, 3) }
        val others = List(3) { if (why == "other kind") animal(it - 1, 5, Sheep::class.java) else animal(it - 1, 5) }
        others.forEach { makeSomebodys(it, why) }
        seconds(60)
        assertEquals(emptyList<Entity>(), struck)
        val third = animal(0, 7)
        until("one is struck") { struck.isNotEmpty() }
        seconds(60)
        assertEquals(1, struck.size)
        assertTrue(struck.single() in own + third)
    }

    @Test
    fun `it strikes until the animal is dead, but not one that gets a name in between, and it brings home what falls`() {
        begin(Kind.COWS, feed = 0)
        repeat(3) { animal(it - 1, 3 + it).health = 10.0 }
        blow = {
            it.health -= 3
            if (it.health <= 1) {
                for (type in listOf(Material.BEEF, Material.LEATHER)) world.dropItem(it.location, ItemStack.of(type, 2)).persistentDataContainer
                    .set(NamespacedKey("graycolonycraft", "loose"), PersistentDataType.INTEGER, 0)
                it.remove()
            }
        }
        until("one is hurt") { struck.isNotEmpty() }
        struck.single().customName(text("Bertha"))
        seconds(60)
        assertEquals(1, struck.size)
        animal(2, 6).health = 10.0
        until("the meat is in the barrel") { inBarrel(Material.BEEF) == 2 && inBarrel(Material.LEATHER) == 2 }
        seconds(60)
        assertEquals(4, struck.size)
        assertEquals(1, struck.drop(1).toSet().size)
    }

    @Test
    fun `one that was hit just now it lets be for that moment, and it stays with the same one however long that takes`() {
        begin(Kind.COWS, feed = 0)
        val three = List(3) { animal(it - 1, 3 + it) }
        three.forEach { it.health = 10.0; it.noDamageTicks = it.maximumNoDamageTicks }
        blow = { if (it.health <= 0.2) it.remove() else it.health -= 0.1 }
        seconds(60)
        assertEquals(emptyList<Entity>(), struck)
        three.forEach { it.noDamageTicks = 0 }
        until("one is dead") { three.count { it.isValid } == 2 }
        assertTrue(struck.size > 50, "${struck.size}")
        assertEquals(1, struck.toSet().size)
    }

    @Test
    fun `it brings home the wool and the meat of a sheep`() {
        begin(Kind.SHEEP, feed = 0)
        for (type in listOf(Material.GRAY_WOOL, Material.MUTTON)) world.dropItem(place(1, 4), ItemStack.of(type)).persistentDataContainer
            .set(NamespacedKey("graycolonycraft", "loose"), PersistentDataType.INTEGER, 0)
        until("both are in the barrel") { inBarrel(Material.GRAY_WOOL) == 1 && inBarrel(Material.MUTTON) == 1 }
    }

    @Test
    fun `one that somebody protects is struck once and then left alone, and another one is taken`() {
        begin(Kind.COWS, feed = 0)
        val three = List(3) { animal(it - 1, 3 + it) }
        var safe: Entity? = null
        blow = { if (safe == null) safe = it else if (it != safe) it.remove() }
        seconds(120)
        assertEquals(2, struck.size)
        assertEquals(2, three.count { it.isValid })
        assertTrue(safe!!.isValid)
    }

    @Test
    fun `switched off nobody dies, while it feeds and shears, and switched on again it goes on`() {
        begin(Kind.SHEEP, level = 2, more = arrayOf(ItemStack.of(Material.SHEARS)))
        service.letSlaughter(hut, false) {}
        val five = List(5) { animal(it - 2, 2 + it % 4) as Sheep }
        until("all are shorn") { five.all { it.isSheared } }
        until("some are fed") { five.count { it.isLoveMode } >= 2 }
        five.forEach { it.loveModeTicks = 0 }
        seconds(120)
        assertEquals(emptyList<Entity>(), struck)
        service.letSlaughter(hut, true) {}
        eventually("it is stored") { service.maySlaughterIn(hut) }
        five.forEach { it.loveModeTicks = 0 }
        until("one is struck") { struck.isNotEmpty() }
        seconds(120)
        assertEquals(4, five.count { it.isValid })
    }

    private fun entry() = running.menu(colony).single().let { shown ->
        shown.click!!(player)
        (player.openInventory.topInventory.holder as ClickMenu)
    }

    private fun words() = player.openInventory.topInventory.getItem(0)!!.lore()!!.joinToString(" ") { PlainTextComponentSerializer.plainText().serialize(it) }

    @Test
    fun `the page says how many there are and stay, each click switches at once, and a click that is not stored is taken back and told`() {
        begin(Kind.COWS, level = 2, feed = 0)
        repeat(3) { animal(it - 1, 3) }
        animal(0, 5).setBaby()
        animal(1, 5).customName(text("Bertha"))
        entry()
        assertTrue("3 grown and 1 young cows" in words() && "keeps 4 grown" in words() && "Slaughter: ON" in words(), words())
        entry().at(0)!!(player)
        assertFalse(service.maySlaughterIn(hut))
        entry()
        assertTrue("Slaughter: OFF" in words(), words())
        eventually("it is stored") { storage.noSlaughter == setOf(hut.id) }
        // Two quick ones, and the last one counts.
        entry().at(0)!!(player)
        entry().at(0)!!(player)
        var stored = false
        service.letSlaughter(hut, false) { stored = true }
        eventually("all is stored") { stored }
        assertEquals(setOf(hut.id), storage.noSlaughter)
        assertFalse(service.maySlaughterIn(hut))
        // The open page follows what is stored.
        entry().at(0)!!(player)
        entry()
        assertTrue("being switched on" in words(), words())
        eventually("it is stored") { service.maySlaughterIn(hut) }
        assertTrue("Slaughter: ON" in words(), words())
        entry().at(0)!!(player)
        eventually("it is off again") { storage.noSlaughter == setOf(hut.id) }
        while (player.nextComponentMessage() != null) Unit
        storage.failsToSwitch = true
        entry().at(0)!!(player)
        entry()
        assertTrue("being switched on" in words(), words())
        assertTrue(service.slaughtersIn(hut))
        assertFalse(service.maySlaughterIn(hut))
        eventually("it is taken back") { !service.slaughtersIn(hut) }
        assertTrue("could not be saved" in PlainTextComponentSerializer.plainText().serialize(player.nextComponentMessage()!!))
        assertTrue("Slaughter: OFF" in words(), words())
        assertFalse(service.maySlaughterIn(hut))
        assertEquals(1, errors.count { "planned" in it }, "$errors")
        errors.clear()
        // A click in a page that is still open when the hut is gone.
        storage.failsToSwitch = false
        val old = entry()
        val other = server.addPlayer()
        old.at(0)!!(other)
        assertTrue("no longer your colony" in PlainTextComponentSerializer.plainText().serialize(other.nextComponentMessage()!!))
        assertFalse(service.slaughtersIn(hut))
        service.remove(hut) {}
        eventually("the hut is gone") { service.buildingsOf(colony).none { it.id == hut.id } }
        old.at(0)!!(player)
        assertTrue("no longer there" in PlainTextComponentSerializer.plainText().serialize(player.nextComponentMessage()!!))
        assertEquals(emptyList<Any>(), running.menu(colony))
    }

    @Test
    fun `nobody dies while something lies in the pen that it cannot get to`() {
        begin(Kind.COWS, feed = 0)
        until("it waits") { "there are fewer than two cows" in state }
        val beef = world.dropItem(place(2, 5), ItemStack.of(Material.BEEF))
        beef.persistentDataContainer.set(NamespacedKey("graycolonycraft", "loose"), PersistentDataType.INTEGER, 0)
        until("it is in the pen") { body?.at?.let(::isInPen) == true }
        isStuck = true
        // After 20 seconds it leaves the beef alone for a minute.
        until("it gives up", 60) { "picks up" !in state }
        repeat(3) { animal(it - 1, 3) }
        isStuck = false
        seconds(40)
        assertTrue(beef.isValid)
        assertEquals(emptyList<Entity>(), struck)
        until("one is struck") { struck.isNotEmpty() }
        assertFalse(beef.isValid)
        // Who could not be put anywhere is still inside when it sets off for the hut, and this body walks as the crow flies.
        through.clear()
    }

    @Test
    fun `each hut has its switch, however many there are, also before it has a herder`() {
        begin(Kind.COWS, feed = 0)
        val last = hut
        val who = service.workerOf(hut)!!
        // So many older ones that this one is on the third page.
        val more = List(110) { Building(UUID.randomUUID(), colony.id, Kind.PIGS.type, 1, at(1000 + 20 * it, 70, 0), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH) }
        more.forEach { service.add(it) {} }
        assertNull(service.send(who, more.first { service.workerOf(it) == null }, null) { leaving -> running.handsOver(leaving) })
        assertNull(service.workerOf(last))
        service.remove(last) {}
        eventually("it is gone") { service.buildingsOf(colony).none { it.id == last.id } }
        service.add(last) {}
        entry()
        // Where the click on the last picture of a full page leads.
        repeat(2) { (player.openInventory.topInventory.holder as ClickMenu).at(53)!!(player) }
        val page = player.openInventory.topInventory.holder as ClickMenu
        assertNull(page.at(5))
        page.at(4)!!(player)
        eventually("it is stored") { last.id in storage.noSlaughter }
        assertEquals(setOf(last.id), storage.noSlaughter)
        // The same page again, not the first one.
        eventually("it is drawn again") { player.openInventory.topInventory.holder !== page }
        assertNull((player.openInventory.topInventory.holder as ClickMenu).at(5))
    }

    @Test
    fun `what it has in its hands needs room too`() {
        begin(Kind.CHICKENS, feed = 0)
        for (slot in 0 until barrel(hut).size) if (slot !in 10..11) barrel(hut).setItem(slot, ItemStack.of(Material.STONE, 64))
        world.dropItem(place(1, 4), ItemStack.of(Material.EGG)).persistentDataContainer.set(NamespacedKey("graycolonycraft", "loose"), PersistentDataType.INTEGER, 0)
        repeat(3) { animal(it - 1, 3) }
        until("the egg is in the barrel") { inBarrel(Material.EGG) == 1 }
        seconds(30)
        assertEquals(emptyList<Entity>(), struck)
        barrel(hut).setItem(0, null)
        until("one is struck") { struck.isNotEmpty() }
    }

    /** The sheep may leave their wool too. */
    @ParameterizedTest
    @CsvSource("COWS, 2", "SHEEP, 2", "CHICKENS, 2", "PIGS, 1")
    fun `without an empty slot for each kind that may fall it slaughters nobody`(kind: Kind, kinds: Int) {
        begin(kind, feed = 0)
        repeat(3) { animal(it - 1, 3) }
        for (slot in 0 until barrel(hut).size) barrel(hut).setItem(slot, ItemStack.of(Material.STONE, 64))
        // One more would go in, and not all that may fall.
        kind.leaves.forEachIndexed { slot, type -> barrel(hut).setItem(slot, ItemStack.of(type, 63)) }
        for (slot in 1 until kinds) barrel(hut).setItem(10 + slot, null)
        seconds(60)
        assertEquals(emptyList<Entity>(), struck)
        barrel(hut).setItem(10, null)
        until("one is struck") { struck.isNotEmpty() }
    }

    @ParameterizedTest
    @ValueSource(strings = ["refused", "name", "fed", "gone"])
    fun `who hears of the feeding can refuse it or take the animal, and then no feed is lost`(what: String) {
        begin(Kind.COWS)
        val two = listOf(animal(-2, 3), animal(2, 6))
        var heard = 0
        hears(object : Listener {
            @EventHandler
            fun on(event: EntityEnterLoveModeEvent) {
                heard++
                when (what) {
                    "refused" -> event.isCancelled = true
                    "name" -> event.entity.customName(text("Bertha"))
                    "fed" -> event.entity.loveModeTicks = 77
                    "gone" -> event.entity.remove()
                }
            }
        })
        seconds(100)
        assertTrue(heard in 1..2, "$heard")
        until("the feed is back") { inBarrel(Material.WHEAT) == 16 }
        assertTrue(two.all { it.loveModeTicks == if (what == "fed") 77 else 0 })
    }

    @Test
    fun `it shears grown sheep with its shears, the wool keeps the colour, and somebody's sheep keep theirs`() {
        begin(Kind.SHEEP, more = arrayOf(ItemStack.of(Material.SHEARS)))
        val (red, white, named, young) = List(4) { animal(it - 2, 4) as Sheep }
        red.color = DyeColor.RED
        white.color = DyeColor.WHITE
        named.customName(text("Dolly"))
        young.setBaby()
        val shorn = mutableListOf<Entity>()
        hears(object : Listener {
            @EventHandler
            fun on(event: PlayerShearEntityEvent) {
                shorn += event.entity
                assertEquals(player, event.player)
            }
        })
        until("the wool is in the barrel") { inBarrel(Material.RED_WOOL) == 3 && inBarrel(Material.WHITE_WOOL) == 3 }
        assertEquals(listOf(true, true, false, false), listOf(red, white, named, young).map { it.isSheared })
        assertEquals(setOf<Entity>(red, white), shorn.toSet())
        assertEquals(2, shorn.size)
        assertEquals(2, (running.workOf(service.workerOf(hut)!!)!!.tool!!.itemMeta as Damageable).damage)
        assertEquals(emptyList<ItemStack>(), world.entities.filterIsInstance<Item>().map { it.itemStack })
    }

    @Test
    fun `without shears, with a full barrel or against somebody's word no wool is taken`() {
        begin(Kind.SHEEP, feed = 0)
        val sheep = animal() as Sheep
        seconds(30)
        assertFalse(sheep.isSheared)
        assertEquals("shears", running.requests(colony).single { it.kind != null }.item)
        barrel(hut).addItem(ItemStack.of(Material.SHEARS))
        until("it has them") { inBarrel(Material.SHEARS) == 0 }
        val full = (0 until barrel(hut).size).filter { barrel(hut).getItem(it) == null }.onEach { barrel(hut).setItem(it, ItemStack.of(Material.STONE, 64)) }
        sheep.isSheared = false
        seconds(30)
        assertFalse(sheep.isSheared)
        var heard = 0
        hears(object : Listener {
            @EventHandler
            fun on(event: PlayerShearEntityEvent) {
                heard++
                event.isCancelled = true
            }
        })
        full.forEach { barrel(hut).setItem(it, null) }
        seconds(60)
        assertEquals(1, heard)
        assertFalse(sheep.isSheared)
    }

    @Test
    fun `it picks up the loose eggs of its pen, not one outside and not one that somebody has thrown there`() {
        begin(Kind.CHICKENS)
        fun egg(where: Location, isLoose: Boolean, type: Material = Material.EGG) = world.dropItem(where, ItemStack.of(type)).also {
            if (isLoose) it.persistentDataContainer.set(NamespacedKey("graycolonycraft", "loose"), PersistentDataType.INTEGER, 0)
        }
        // The fence at -4 is thin: what lies on this side of its posts is in the pen.
        fun beside(blocks: Double) = place(-3, 6).let { it.add(place(-4, 6).subtract(it).multiply(blocks)) }
        val mine = listOf(egg(place(-3, 7), true), egg(place(1, 2), true, Material.BROWN_EGG), egg(beside(0.8), true, Material.BLUE_EGG))
        val not = listOf(egg(beside(1.2), true), egg(place(0, 5), false), egg(place(0, -3), true), egg(place(2, 5), true, Material.BEEF))
        until("the eggs are in the barrel") { listOf(Material.EGG, Material.BROWN_EGG, Material.BLUE_EGG).all { inBarrel(it) == 1 } }
        seconds(30)
        assertEquals(listOf(false, false, false) to listOf(true, true, true, true), mine.map { it.isValid } to not.map { it.isValid })
    }

    /** The colonist is called while it stands in the pen: it must not be left in there, behind a gate that nobody opens. */
    @ParameterizedTest
    @ValueSource(strings = ["called", "night", "rain"])
    fun `whatever takes it from its work, it is out of the pen first and brings the feed home`(why: String) {
        begin(Kind.COWS)
        var calls = false
        others = listOf(object : Activity {
            override val what = "is called"
            override val priority = Activity.EAT
            override fun wants(who: Colonist, colony: Colony, world: World) = calls
            override fun look(who: Colonist, body: Body?, world: World) = true
        })
        val two = listOf(animal(-3, 7), animal(3, 7))
        until("it is in the pen") { body?.at?.let(::isInPen) == true }
        when (why) {
            "called" -> calls = true
            "night" -> world.time = 14000
            "rain" -> raining = true
        }
        // It may still end the step that it is at.
        if (calls) until("it is called") { people.workerOf(hut)!!.calledAway != null }
        val before = two.count { it.isLoveMode }
        seconds(5)
        assertFalse(isInPen(body!!.at!!), state)
        assertEquals(before, two.count { it.isLoveMode })
        calls = false
        world.time = 1000
        raining = false
        two.forEach { it.remove() }
        until("the feed is home") { inBarrel(Material.WHEAT) == 16 - before }
    }

    @Test
    fun `one that the owner sends elsewhere from within the pen is out of it, and the next one brings the feed home`() {
        val other = building(Kind.PIGS.type, at(0, 70, 40))
        begin(Kind.COWS)
        val two = listOf(animal(-3, 7), animal(3, 7))
        until("it is in the pen") { body?.at?.let(::isInPen) == true }
        val who = service.workerOf(hut)!!
        val its = body!!
        val fed = two.count { it.isLoveMode }
        assertNull(service.send(who, other, service.workerOf(other)) { leaving -> running.handsOver(leaving) })
        assertFalse(isInPen(its.at!!))
        // Whoever wants it next has it at once.
        assertTrue(people.personOf(who)!!.run { work().also { rest() } })
        two.forEach { it.remove() }
        seconds(20)
        assertFalse(isInPen(its.at!!))
        // Nobody is left for the cows: who goes there next finds the feed.
        if (service.workerOf(hut) == null) assertNull(service.send(who, hut, null) { leaving -> running.handsOver(leaving) })
        until("the feed is home") { inBarrel(Material.WHEAT) == 16 - fed }
    }

    @ParameterizedTest
    @ValueSource(strings = ["feeds", "called", "cow"])
    fun `it opens the gate, walks through and shuts it, and nothing gets out`(what: String) {
        usesGate = true
        var calls = false
        others = listOf(object : Activity {
            override val what = "is called"
            override val priority = Activity.EAT
            override fun wants(who: Colonist, colony: Colony, world: World) = calls
            override fun look(who: Colonist, body: Body?, world: World) = true.also { body?.walkTo(place(0, -5)) }
        })
        begin(Kind.COWS)
        val two = listOf(animal(-3, 7), animal(3, 7))
        // While one stands before the gate it waits, and steps over it in the end.
        val third = if (what == "cow") animal(0, 1) else null
        var openFor = 0
        var longest = 0
        fun watch() {
            openFor = if ((gate.blockData as Gate).isOpen) openFor + 1 else 0
            longest = maxOf(longest, openFor)
            if (third != null) assertEquals(0, openFor)
        }
        fun until(what: String, done: () -> Boolean) {
            repeat(6000) {
                if (done()) return
                server.scheduler.performOneTick()
                watch()
            }
            assertTrue(done(), "$what: $state at ${body?.at}")
        }
        until("it is in the pen") { body?.at?.let(::isInPen) == true }
        if (what == "called") calls = true
        else until("two are fed") { (two + listOfNotNull(third)).count { it.isLoveMode } == 2 }
        until("it is out again") { !isInPen(body!!.at!!) }
        until("the gate is shut") { !(gate.blockData as Gate).isOpen }
        assertEquals(third != null, jumps.isNotEmpty(), "$jumps")
        assertTrue(longest <= 40, "$longest")
    }

    /** The path to the gate may be a block lower or higher, or of slabs, on which nobody is put. */
    @ParameterizedTest
    @ValueSource(strings = ["level", "lower", "higher", "slabs", "path"])
    fun `it gets over the gate from any path before it`(path: String) {
        begin(Kind.COWS)
        for (right in -3..3) for (behind in -4..-1) {
            val place = place(right, behind).block
            val ground = place.getRelative(0, -1, 0)
            when (path) {
                "lower" -> ground.type = Material.AIR
                "higher" -> place.type = Material.DIRT
                "slabs" -> if (behind > -2) ground.type = Material.STONE_SLAB
                "path" -> ground.type = Material.DIRT_PATH
            }
        }
        val two = listOf(animal(-2, 3), animal(2, 6))
        until("they are fed") { two.all { it.isLoveMode } }
        until("it is outside") { "breed" in state }
        assertFalse(isInPen(body!!.at!!))
        // Right before the gate, or further away when nobody can stand there.
        if (path != "slabs") assertTrue(jumps.all { it < 3 }, "$jumps")
        assertFalse((gate.blockData as Gate).isOpen)
    }

    @Test
    fun `it shuts a gate that stands open once nobody is near, and breeds nothing before`() {
        begin(Kind.COWS)
        val two = listOf(animal(-2, 3), animal(2, 6))
        gate.blockData = (gate.blockData as Gate).apply { isOpen = true }
        player.location = place(0, -4)
        repeat(60) {
            seconds(1)
            assertFalse(isInPen(body!!.at!!))
        }
        assertTrue((gate.blockData as Gate).isOpen)
        assertTrue("the gate of the pen is open" in state, state)
        assertTrue(two.none { it.isLoveMode })
        val calf = animal(0, 0)
        player.location = place(0, -12)
        seconds(20)
        assertTrue((gate.blockData as Gate).isOpen)
        calf.remove()
        until("it is shut") { !(gate.blockData as Gate).isOpen }
        until("they are fed") { two.all { it.isLoveMode } }
    }

    @ParameterizedTest
    @ValueSource(strings = ["a gap", "a gap above", "another gate", "no gate", "fire", "magma", "a step"])
    fun `in a pen that is open or that hurts it breeds nothing, and the owner reads why`(what: String) {
        begin(Kind.COWS)
        val (where, type, says) = when (what) {
            "a gap" -> Triple(place(-4, 3), Material.AIR, "the fence of the pen is open")
            "a gap above" -> Triple(place(-4, 3).add(0.0, 1.0, 0.0), Material.AIR, "the fence of the pen is open")
            "another gate" -> Triple(place(-4, 3), Material.OAK_FENCE_GATE, "the fence of the pen is open")
            "no gate" -> Triple(place(0, 0), Material.AIR, "the fence of the pen is open")
            "fire" -> Triple(place(1, 5), Material.FIRE, "fire at")
            "magma" -> Triple(place(1, 5).subtract(0.0, 1.0, 0.0), Material.MAGMA_BLOCK, "magma block at")
            else -> Triple(place(0, 1), Material.STONE, "right behind the gate")
        }
        val before = where.block.blockData
        where.block.type = type
        if (what == "another gate") where.block.blockData = (where.block.blockData as Gate).apply { isOpen = true }
        val two = listOf(animal(-2, 3), animal(2, 6))
        seconds(30)
        assertTrue(says in state, state)
        assertTrue(two.none { it.isLoveMode })
        assertTrue(running.workOf(service.workerOf(hut)!!)!!.needs != null)
        where.block.blockData = before
        until("they are fed") { two.all { it.isLoveMode } }
    }

    @Test
    fun `it leaves an animal that it does not reach, and one that leaves the pen on the way`() {
        begin(Kind.COWS)
        val two = listOf(animal(-2, 3), animal(2, 6))
        until("it is in the pen") { body?.at?.let(::isInPen) == true }
        two.first { !it.isLoveMode }.teleport(place(0, -6))
        seconds(60)
        assertTrue("fewer than two cows" in state, state)
        assertTrue(two.count { it.isLoveMode } <= 1)
        until("no feed is lost") { inBarrel(Material.WHEAT) == 16 - two.count { it.isLoveMode } }
    }

    /** The farm's own rules, but with the huts of its colony: see FarmerTest for what the farmer does with the number. */
    @Test
    fun `a farm hears how much wheat the animal huts run short of, less what lies ready, and nothing while bread is short`() {
        begin(Kind.COWS, feed = 0)
        val farm = building(FarmFeature.TYPE, at(0, 70, -40))
        fun short() = FarmFeature.wheatFor(shared, farm)
        assertEquals(16, short())
        put(hut, Material.WHEAT, 5)
        assertEquals(11, short())
        put(home, Material.WHEAT, 4)
        assertEquals(7, short())
        put(hut, Material.WHEAT, 3)
        assertEquals(0, short())
        barrel(hut).clear()
        assertEquals(12, short())
        barrel(home).clear()
        assertEquals(0, short())
    }

    @Test
    fun `each hut has another recipe, one herder and room for one, and the four pens are known`() {
        begin(Kind.COWS)
        assertEquals(4, HerdFeature.recipes().map { recipe -> Material.entries.filter { !it.isLegacy && it.isItem && !it.isAir && recipe.around.test(ItemStack.of(it)) } }.distinct().size)
        for (kind in Kind.entries) for (design in kind.designs) {
            val pen = Pen.of(design)!!
            assertEquals(49, pen.cells.size)
            assertEquals(setOf(pen.gate.x - 3..pen.gate.x + 3), setOf(pen.cells.minOf { it.x }..pen.cells.maxOf { it.x }))
        }
        assertNull(Pen.of(home.design!!))
    }

    @Test
    fun `it learns by each animal that it feeds, once in five minutes`() {
        begin(Kind.COWS)
        val learnt = Learnt(service, service.workerOf(hut)!!)
        val two = listOf(animal(-2, 3), animal(2, 6))
        until("both are fed") { two.all { it.isLoveMode } }
        learnt.assertIs(2 * Act.ANIMAL_FED.points)
        two.forEach { it.loveModeTicks = 0 }
        until("both are fed again") { two.all { it.isLoveMode } }
        learnt.assertIs(2 * Act.ANIMAL_FED.points)
    }

    @Test
    fun `it learns nothing by a feeding that is refused`() {
        begin(Kind.COWS)
        val learnt = Learnt(service, service.workerOf(hut)!!)
        animal(-2, 3)
        animal(2, 6)
        var heard = 0
        hears(object : Listener {
            @EventHandler
            fun on(event: EntityEnterLoveModeEvent) {
                heard++
                event.isCancelled = true
            }
        })
        until("somebody has refused it") { heard > 0 }
        learnt.assertIs(0.0)
    }

    @Test
    fun `it learns by the blow that kills and not by those before`() {
        begin(Kind.COWS, feed = 0)
        val learnt = Learnt(service, service.workerOf(hut)!!)
        repeat(3) { animal(it - 1, 4) }
        blow = { it.health = maxOf(0.0, it.health - 4) }
        until("it has struck twice") { struck.size == 2 }
        learnt.assertIs(0.0)
        until("it is dead") { struck.size == 3 }
        seconds(1)
        learnt.assertIs(Act.ANIMAL_SLAUGHTERED.points)
    }

    @Test
    fun `it learns by each sheep that it shears`() {
        begin(Kind.SHEEP, feed = 0, more = arrayOf(ItemStack.of(Material.SHEARS)))
        val learnt = Learnt(service, service.workerOf(hut)!!)
        val two = List(2) { animal(it, 4) as Sheep }
        until("both are shorn") { two.all { it.isSheared } }
        learnt.assertIs(2 * Act.ANIMAL_SHORN.points)
    }
}
