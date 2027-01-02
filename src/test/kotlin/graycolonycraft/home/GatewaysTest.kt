package graycolonycraft.home

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.building.Rooms
import graycolonycraft.building.blockAt
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.feature.Arrival
import graycolonycraft.feature.Features
import graycolonycraft.feature.Way
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.data.Openable
import org.bukkit.block.data.Powerable
import org.bukkit.entity.Cow
import org.bukkit.entity.LivingEntity
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerInteractEvent
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
import kotlin.math.floor

/** Gates of pens, and doors and gates that a player has put into the land. The bodies are fakes that find their way from block to block, and through nothing that is shut. */
internal class GatewaysTest {
    private inner class Walker(var at: Location, number: Int) : Body {
        private var steps = ArrayDeque<Location>()
        var puts = 0
        var isGone = false
        private val entity = PlayerMock(server, "Walker$number")
        override val location get() = at.clone().takeUnless { isGone }
        override val walking get() = steps.isNotEmpty()
        override val being: LivingEntity? get() = entity.apply { location = at.clone() }

        override fun walkTo(place: Location, slowly: Boolean) {
            steps = ArrayDeque(pathTo(at, place))
        }

        override fun putAt(place: Location) {
            puts++
            steps.clear()
            at = place.clone()
        }

        override fun attend(face: Location) = steps.clear()
        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit
        override fun remove() = Unit

        /** So much before its end a walk ends, in blocks. */
        var short = 0.0

        /** A block in 4 ticks. Who finds something shut on the way stops there. */
        fun tick() {
            val next = steps.removeFirstOrNull() ?: return
            if (!isFree(next)) return steps.clear()
            val way = next.toVector().subtract(at.toVector())
            at = if (steps.isEmpty() && way.length() > short) next.clone().subtract(way.normalize().multiply(short)) else next
        }
    }

    private lateinit var server: ServerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var world: WorldMock
    private lateinit var service: ColonyService
    private lateinit var entrances: Entrances
    private val doors = Doors()
    private val storage = MemoryStorage()
    private val walkers = mutableListOf<Walker>()
    private lateinit var hut: Building

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        server.scheduler.cancelTasks(plugin)
        world = WorldMock(Material.GRASS_BLOCK, 69)
        server.addWorld(world)
        for (x in -3..3) for (z in -3..3) world.loadChunk(x, z)
        val colony = Colony(UUID.randomUUID(), UUID.randomUUID(), "Alpha", BlockPosition(world.key.toString(), 0, 70, 0), 1, Instant.EPOCH)
        storage.stored += colony
        hut = Building(UUID.randomUUID(), colony.id, "cowhands_hut", 1, BlockPosition(world.key.toString(), 10, 70, 0), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
    }

    private fun begin(building: Building? = hut) {
        if (building != null) {
            for ((cell, part) in building.blueprint!!.parts) {
                val block = world.blockAt(building.site.at(cell))
                if (part.block.endsWith("_door") || part.block.endsWith("_gate")) block.setBlockData(Bukkit.createBlockData(building.site.blockString(part)), false)
                else block.type = Material.matchMaterial(part.block)!!
            }
            storage.buildings += building
        }
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        entrances = Entrances(plugin, service, doors)
        server.scheduler.runTaskTimer(plugin, Runnable { walkers.forEach { it.tick() } }, 4, 4)
    }

    @AfterEach
    fun stop() {
        try {
            if (::service.isInitialized) service.close()
        } finally {
            MockBukkit.unmock()
        }
    }

    private fun isFree(place: Location): Boolean {
        val (x, z) = place.blockX to place.blockZ
        val y = floor(place.y + 0.01).toInt()
        fun isOpen(up: Int) = world.getBlockAt(x, y + up, z).let { !it.type.isSolid || (it.blockData as? Openable)?.isOpen == true }
        return isOpen(0) && isOpen(1) && world.getBlockAt(x, y - 1, z).run { type.isSolid && !type.name.endsWith("_FENCE") && !type.name.endsWith("_GATE") }
    }

    /** From block to block, up and down by one. When there is no way, to where it is nearest. */
    private fun pathTo(from: Location, to: Location): List<Location> {
        fun Location.key() = Triple(blockX, floor(y + 0.01).toInt(), blockZ)
        fun place(at: Triple<Int, Int, Int>) = Location(world, at.first + 0.5, at.second.toDouble(), at.third + 0.5)
        val before = HashMap<Triple<Int, Int, Int>, Triple<Int, Int, Int>?>().apply { put(from.key(), null) }
        val next = ArrayDeque(listOf(from.key()))
        while (next.isNotEmpty() && before.size < 4000) {
            val at = next.removeFirst()
            if (at == to.key()) break
            for ((x, z) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) for (y in -1..1) {
                val there = Triple(at.first + x, at.second + y, at.third + z)
                if (there !in before && isFree(place(there))) {
                    before[there] = at
                    next += there
                }
            }
        }
        val end = before.keys.minBy { place(it).distanceSquared(to) }
        return generateSequence(end) { before[it] }.toList().asReversed().drop(1).map(::place)
    }

    private fun walker(x: Int = 4, z: Int = -8) = Walker(Location(world, x + 0.5, 70.0, z + 0.5), walkers.size).also { walkers += it }
    private val outside get() = Location(world, 4.5, 70.0, -7.5)
    private val yard get() = Rooms.of(hut.blueprint!!).yard!!
    private val gate get() = world.blockAt(hut.site.at(yard.gate))
    private fun isInPen(walker: Walker) = hut.site.let { site -> yard.cells.any { site.at(it).run { x == walker.at.blockX && z == walker.at.blockZ } } }

    /** The place in the pen that is farthest from its gate. */
    private val deepIn: Location get() = yard.cells.maxBy { kotlin.math.abs(it.x - yard.gate.x) + kotlin.math.abs(it.z - yard.gate.z) }.let { hut.site.at(it) }.let(::middle)
    private fun middle(place: BlockPosition) = Location(world, place.x + 0.5, place.y.toDouble(), place.z + 0.5)
    private val Block.open get() = (blockData as Openable).isOpen

    private fun ends(body: Body, place: Location, each: () -> Unit = {}): Arrival {
        val way = Way(place, mayBePut = false)
        repeat(1000) {
            val now = way.look(body, 2)
            if (now != Arrival.ON_THE_WAY) return now
            server.scheduler.performTicks(2)
            each()
        }
        return Arrival.ON_THE_WAY
    }

    // ---- Pens

    @Test
    fun `behind every gate of a building is a yard, with a place on both sides of the gate, and only the mine has none`() {
        val gated = Features.designs.values.flatten().filter { design -> design.parts.values.any { it.block.endsWith("_fence_gate") } }
        assertTrue(gated.size > 10)
        assertEquals(listOf("mine"), gated.filter { Rooms.of(it).yard == null }.map { it.name }.distinct())
    }

    @ParameterizedTest
    @ValueSource(doubles = [0.0, 0.15, 0.35])
    fun `he goes into the pen through the gate and out again, and it is shut behind him each time`(short: Double) {
        begin()
        val walker = walker().also { it.short = short }
        val body = entrances.guided(walker)
        var open = 0
        assertEquals(Arrival.THERE, ends(body, deepIn) { if (gate.open) open++ })
        assertTrue(isInPen(walker))
        assertTrue(open in 1..20, "$open")
        server.scheduler.performTicks(8)
        assertFalse(gate.open)
        open = 0
        assertEquals(Arrival.THERE, ends(body, outside) { if (gate.open) open++ })
        assertTrue(open in 1..20, "$open")
        server.scheduler.performTicks(8)
        assertFalse(gate.open)
        assertEquals(0, walker.puts)
    }

    @ParameterizedTest
    @ValueSource(strings = ["inside", "outside"])
    fun `while an animal is at the gate it stays shut, and he waits`(where: String) {
        begin()
        val walker = walker()
        val body = entrances.guided(walker)
        val cell = if (where == "inside") yard.behind else yard.before
        val cow = world.spawn(hut.site.at(cell).let(::middle), Cow::class.java)
        val sent = mutableListOf<Location>()
        entrances.sends = { who, to -> assertEquals(cow, who).also { _ -> sent += to } }
        body.walkTo(deepIn)
        repeat(60) {
            server.scheduler.performTicks(2)
            assertFalse(gate.open)
        }
        // Away from the gate, and never to the other side of it.
        assertTrue(sent.isNotEmpty())
        val middle = gate.location.clone().add(0.5, 0.0, 0.5)
        for (to in sent) {
            assertTrue(to.distance(middle) > 4, "$to")
            assertTrue(to.distance(cow.location) < to.distance(middle), "$to")
        }
        cow.remove()
        assertEquals(Arrival.THERE, ends(body, deepIn))
        assertTrue(isInPen(walker))
        assertEquals(0, walker.puts)
    }

    @Test
    fun `when an animal comes while the gate is open it is shut again before him`() {
        begin()
        val walker = walker()
        val body = entrances.guided(walker)
        body.walkTo(deepIn)
        var ticks = 0
        while (!gate.open && ticks++ < 400) server.scheduler.performTicks(1)
        assertTrue(gate.open)
        world.spawn(middle(hut.site.at(yard.behind)), Cow::class.java)
        // Who stands in the gate by now goes on, and it is shut behind him.
        server.scheduler.performTicks(30)
        assertFalse(gate.open)
    }

    @Test
    fun `who is asked again in the middle of the gate goes on, and does not turn back`() {
        begin()
        val walker = walker().also { it.at = deepIn }
        val body = entrances.guided(walker)
        body.walkTo(outside)
        var ticks = 0
        while (walker.at.block != gate && ticks++ < 400) server.scheduler.performTicks(1)
        assertEquals(gate, walker.at.block)
        assertTrue(body.passesTo(outside) && body.passesTo(deepIn))
        // To another place out there.
        val farther = outside.clone().add(0.0, 0.0, -2.0)
        body.walkTo(farther)
        ticks = 0
        while (body.walking && ticks++ < 400) {
            server.scheduler.performTicks(1)
            assertFalse(isInPen(walker))
        }
        assertTrue(walker.at.distance(farther) < 0.8, "${walker.at}")
        server.scheduler.performTicks(8)
        assertFalse(gate.open)
        assertEquals(0, walker.puts)
    }

    @ParameterizedTest
    @ValueSource(strings = ["turns round", "is gone", "is put", "stops", "the server stops"])
    fun `whatever happens to who has opened the gate, it is shut`(what: String) {
        begin()
        val walker = walker()
        val body = entrances.guided(walker)
        body.walkTo(deepIn)
        var ticks = 0
        while (!gate.open && ticks++ < 400) server.scheduler.performTicks(1)
        assertTrue(gate.open)
        when (what) {
            "turns round" -> body.walkTo(outside)
            "is gone" -> walker.isGone = true
            "is put" -> body.putAt(outside)
            "stops" -> body.attend(outside)
            "the server stops" -> doors.close().also { assertFalse(gate.open) }
        }
        walkers.takeIf { what == "is gone" }?.clear()
        server.scheduler.performTicks(if (what == "the server stops") 1 else 40)
        assertFalse(gate.open)
    }

    @Test
    fun `several go through one after the other, and it is shut in the end`() {
        begin()
        val all = List(3) { walker(it * 2, -8) }
        val ways = all.map { entrances.guided(it) to Way(deepIn, mayBePut = false) }
        repeat(300) {
            ways.forEach { (body, way) -> way.look(body, 2) }
            server.scheduler.performTicks(2)
        }
        assertTrue(all.all(::isInPen))
        assertFalse(gate.open)
        assertEquals(0, all.sumOf { it.puts })
    }

    @ParameterizedTest
    @ValueSource(strings = ["gate", "near", "animal"])
    fun `what a player has left open is shut when nobody has been near for a minute`(what: String) {
        begin()
        gate.blockData = (gate.blockData as Openable).apply { isOpen = true }
        val player = server.addPlayer()
        player.location = gate.location.clone().add(0.5, 0.0, if (what == "near") -6.0 else -30.0)
        val cow = if (what == "animal") world.spawn(gate.location.clone().add(0.5, 0.0, 0.5), Cow::class.java) else null
        server.scheduler.performTicks(1000)
        assertTrue(gate.open)
        server.scheduler.performTicks(600)
        assertEquals(what != "gate", gate.open)
        cow?.remove()
        player.location = gate.location.clone().add(0.5, 0.0, -30.0)
        server.scheduler.performTicks(1400)
        assertFalse(gate.open)
    }

    // ---- In the land

    /** A wall right across the loaded land, with [type] in the middle of it. */
    private fun wall(type: Material, isLong: Boolean = true): Block {
        for (x in if (isLong) -48..63 else -5..5) for (y in 70..71) world.getBlockAt(x, y, -20).type = Material.STONE
        val gate = world.getBlockAt(0, 70, -20)
        gate.type = type
        val upper = world.getBlockAt(0, 71, -20)
        if (type.name.endsWith("_DOOR")) upper.setBlockData(Bukkit.createBlockData("${type.key}[half=upper]"), false) else upper.type = Material.AIR
        return gate
    }

    private fun goesAcross(walker: Walker, from: Int = -40, to: Int = -2): Arrival {
        walker.at = Location(world, 0.5, 70.0, from + 0.5)
        return ends(entrances.guided(walker), Location(world, 0.5, 70.0, to + 0.5))
    }

    @ParameterizedTest
    @ValueSource(strings = ["OAK_FENCE_GATE", "OAK_DOOR", "COPPER_DOOR"])
    fun `he opens what a player has built, walks through and shuts it`(type: String) {
        begin(null)
        val gate = wall(Material.valueOf(type))
        val walker = walker()
        for (from in listOf(-40, -26)) {
            var open = 0
            walker.at = Location(world, 0.5, 70.0, from + 0.5)
            assertEquals(Arrival.THERE, ends(entrances.guided(walker), Location(world, 0.5, 70.0, if (from == -40) 1.5 else -13.5)) { if (gate.open) open++ }, "$from")
            assertTrue(open in 1..20, "$open")
            server.scheduler.performTicks(8)
            assertFalse(gate.open)
        }
        assertEquals(0, walker.puts)
    }

    @ParameterizedTest
    @ValueSource(strings = ["iron", "redstone", "locked"])
    fun `what no hand opens, and what somebody has locked, stays shut`(what: String) {
        begin(null)
        val gate = wall(if (what == "iron") Material.IRON_DOOR else Material.OAK_FENCE_GATE)
        if (what == "redstone") gate.blockData = (gate.blockData as Powerable).apply { isPowered = true }
        var asked = 0
        if (what == "locked") server.pluginManager.registerEvents(object : Listener {
            @EventHandler
            fun on(event: PlayerInteractEvent) {
                asked++
                event.setUseInteractedBlock(Event.Result.DENY)
            }
        }, plugin)
        val walker = walker()
        walker.at = Location(world, 0.5, 70.0, -39.5)
        assertEquals(Arrival.STUCK, ends(entrances.guided(walker), Location(world, 0.5, 70.0, -1.5)) { assertFalse(gate.open) })
        assertTrue(asked <= 2, "$asked")
        assertEquals(what == "locked", asked > 0)
        assertEquals(0, walker.puts)
    }

    @Test
    fun `around a short wall he goes, and lets the gate be`() {
        begin(null)
        val gate = wall(Material.OAK_FENCE_GATE, isLong = false)
        val walker = walker()
        assertEquals(Arrival.THERE, goesAcross(walker).also { assertFalse(gate.open) })
    }
}
