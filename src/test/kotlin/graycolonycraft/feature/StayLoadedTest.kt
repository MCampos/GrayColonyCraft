package graycolonycraft.feature

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Stores
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonies
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Member
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.Rank
import graycolonycraft.colony.untilStored
import graycolonycraft.npc.ChunkHolds
import graycolonycraft.npc.Population
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Chunk
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import kotlin.math.abs

private const val MINUTE = 20 * 60L

class StayLoadedTest {
    /** Has one ticket for each plugin and chunk, sends a player what is within three chunks of him, and answers two ticks after it was asked for land. */
    private inner class Land : WorldMock(Material.GRASS_BLOCK, 4) {
        val tickets = mutableSetOf<Pair<Int, Int>>()
        var isMade: (Int, Int) -> Boolean = { _, _ -> true }
        var made = 0
        var failure: Exception? = null

        /** The answer about any land. */
        var unreadable: Exception? = null

        override fun addPluginChunkTicket(x: Int, z: Int, plugin: Plugin) = tickets.add(x to z)
        override fun removePluginChunkTicket(x: Int, z: Int, plugin: Plugin) = tickets.remove(x to z)

        override fun getPlayersSeeingChunk(x: Int, z: Int): Collection<Player> {
            failure?.let { throw it }
            return players.filter { abs((it.location.blockX shr 4) - x) <= 3 && abs((it.location.blockZ shr 4) - z) <= 3 }
        }

        override fun getChunkAtAsync(x: Int, z: Int, gen: Boolean, urgent: Boolean): CompletableFuture<Chunk> {
            val answer = CompletableFuture<Chunk>()
            if (gen) made++
            val answers = Runnable { unreadable?.let(answer::completeExceptionally) ?: answer.complete(if (isMade(x, z)) getChunkAt(x, z) else null) }
            server.scheduler.runTaskLater(plugin, answers, 2)
            return answer
        }
    }

    private lateinit var server: ServerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var world: Land
    private lateinit var elsewhere: WorldMock
    private lateinit var owner: PlayerMock
    private lateinit var service: ColonyService
    private lateinit var shared: Shared
    private lateinit var home: Colony
    private lateinit var stays: Stays

    /** The colonies of which the others have heard that their land is let go. */
    private val letGo = mutableListOf<Colony>()
    private val hears = object : Running {
        override fun letGo(colony: Colony) {
            letGo += colony
        }
    }
    private val storage = MemoryStorage()

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        server.scheduler.cancelTasks(plugin)
        world = Land().also(server::addWorld)
        // Every world of MockBukkit has the same key.
        elsewhere = object : WorldMock() {
            override fun getKey() = NamespacedKey.minecraft("elsewhere")
        }.also(server::addWorld)
        owner = server.addPlayer()
        home = Colony(UUID.randomUUID(), owner.uniqueId, "Alpha", at(0, 0), 1, Instant.EPOCH)
        storage.stored += home
    }

    @AfterEach
    fun stop() {
        try {
            if (::service.isInitialized) service.close()
        } finally {
            MockBukkit.unmock()
            Features.use(Features.standard)
        }
    }

    private fun begin() {
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        val people = Population(plugin, service) { _, _, _ -> null }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }) { _, _, _ -> InstantBuilder }, Stores(service), people, { listOf(hears) }) { _, _ -> }
        stays = Stays(shared)
    }

    private fun at(x: Int, z: Int) = BlockPosition(world.key.toString(), x, 5, z)

    private fun building(type: String, x: Int, z: Int, state: BuildingState = BuildingState.FINISHED) =
        Building(UUID.randomUUID(), home.id, type, 1, at(x, z), Look.SOUTH, state, Instant.EPOCH).also { storage.buildings += it }

    /** The chunks of every block of [building], and one around each. */
    private fun chunksOf(building: Building): Set<Pair<Int, Int>> = building.blueprint!!.parts.keys.map(building.site::at)
        .flatMap { block -> (-1..1).flatMap { dx -> (-1..1).map { dz -> (block.x shr 4) + dx to (block.z shr 4) + dz } } }.toSet()

    private fun PlayerMock.goTo(x: Int, z: Int, to: WorldMock = this@StayLoadedTest.world) {
        location = Location(to, x + 0.5, 5.0, z + 0.5)
    }

    private fun ticks(count: Long) = server.scheduler.performTicks(count)
    private fun reads() = generateSequence { owner.nextComponentMessage() }.map(PlainTextComponentSerializer.plainText()::serialize).toList()

    private val pauses = listOf("Nobody has been at Alpha for a while, so it pauses now. It goes on where it was as soon as you are back.")

    @Test
    fun `the land around the buildings stays loaded for 20 minutes after the owner has walked away, and he reads once that it pauses`() {
        val hut = building(Blueprints.BUILDERS_HUT.name, 0, 0)
        val site = building(Blueprints.TOWN_HALL.name, 60, 0, BuildingState.UNDER_CONSTRUCTION)
        owner.goTo(1000, 0)
        begin()
        ticks(MINUTE)
        assertEquals(emptySet<Any>(), world.tickets)

        owner.goTo(20, 10)
        ticks(40)
        assertEquals(chunksOf(hut) + chunksOf(site), world.tickets)
        ticks(30 * MINUTE)
        owner.goTo(1000, 0)
        ticks(19 * MINUTE)
        // Coming back starts the time anew.
        owner.goTo(20, 10)
        ticks(40)
        owner.goTo(1000, 0)
        ticks(20 * MINUTE - 40)
        assertEquals(chunksOf(hut) + chunksOf(site), world.tickets)
        assertEquals(emptyList<String>(), reads())
        ticks(80)
        assertEquals(emptySet<Any>(), world.tickets)
        ticks(30 * MINUTE)
        assertEquals(pauses, reads())
        assertEquals(listOf(home), letGo)
        assertEquals(emptySet<Any>(), world.tickets)

        owner.goTo(20, 10)
        ticks(40)
        assertEquals(chunksOf(hut) + chunksOf(site), world.tickets)
    }

    @Test
    fun `another player neither starts the time nor lengthens it`() {
        val hut = building(Blueprints.BUILDERS_HUT.name, 0, 0)
        val guest = server.addPlayer()
        guest.goTo(5, 5)
        owner.goTo(1000, 0)
        begin()
        ticks(MINUTE)
        assertEquals(emptySet<Any>(), world.tickets)
        owner.goTo(5, 5)
        ticks(40)
        owner.goTo(1000, 0)
        ticks(19 * MINUTE)
        assertEquals(chunksOf(hut), world.tickets)
        ticks(2 * MINUTE)
        assertEquals(emptySet<Any>(), world.tickets)
    }

    @Test
    fun `an officer starts the 20 minutes as the owner does, also while the owner is not on the server, and a friend does not`() {
        val hut = building(Blueprints.BUILDERS_HUT.name, 0, 0)
        val (officer, friend) = List(2) { server.addPlayer() }
        storage.members[home.id] = mutableMapOf(
            officer.uniqueId to Member(Rank.OFFICER, officer.name, true), friend.uniqueId to Member(Rank.FRIEND, friend.name, true),
        )
        owner.goTo(1000, 0)
        officer.goTo(1000, 0)
        friend.goTo(5, 5)
        begin()
        ticks(MINUTE)
        assertEquals(emptySet<Any>(), world.tickets)
        officer.goTo(5, 5)
        ticks(40)
        assertEquals(chunksOf(hut), world.tickets)
        officer.goTo(1000, 0)
        owner.disconnect()
        ticks(19 * MINUTE)
        assertEquals(chunksOf(hut), world.tickets)
        ticks(2 * MINUTE)
        assertEquals(emptySet<Any>(), world.tickets)
        // And when nobody of them is left it ends at once.
        officer.goTo(5, 5)
        ticks(40)
        assertEquals(chunksOf(hut), world.tickets)
        officer.disconnect()
        ticks(20)
        assertEquals(emptySet<Any>(), world.tickets)
    }

    @Test
    fun `in another world the owner is away, not gone`() {
        val hut = building(Blueprints.BUILDERS_HUT.name, 0, 0)
        owner.goTo(5, 5)
        begin()
        ticks(40)
        // The same place, but not here.
        owner.goTo(5, 5, elsewhere)
        ticks(19 * MINUTE)
        assertEquals(chunksOf(hut), world.tickets)
        ticks(2 * MINUTE)
        assertEquals(emptySet<Any>(), world.tickets)
        assertEquals(pauses, reads())
    }

    private fun held() {
        building(Blueprints.BUILDERS_HUT.name, 0, 0)
        owner.goTo(5, 5)
        begin()
        ticks(40)
        owner.goTo(1000, 0)
        ticks(40)
        assertFalse(world.tickets.isEmpty())
    }

    @Test
    fun `everything is given back when the owner leaves the server, and only his coming to the colony starts it again`() {
        held()
        owner.disconnect()
        ticks(20)
        assertEquals(emptySet<Any>(), world.tickets)
        owner.reconnect()
        owner.goTo(1000, 0)
        ticks(MINUTE)
        assertEquals(emptySet<Any>(), world.tickets)
    }

    @Test
    fun `everything is given back when the plugin stops`() {
        held()
        stays.close()
        assertEquals(emptySet<Any>(), world.tickets)
    }

    @Test
    fun `everything is given back when the colony is gone`() {
        held()
        // Nothing takes a colony away yet.
        val all = ColonyService::class.java.declaredFields.single { it.type == Colonies::class.java }.apply { isAccessible = true }.get(service)
        val list = Colonies::class.java.declaredFields.single { it.name == "all" }.apply { isAccessible = true }.get(all) as MutableList<*>
        list.clear()
        ticks(20)
        assertEquals(emptySet<Any>(), world.tickets)
    }

    @Test
    fun `everything is given back when its world is gone`() {
        held()
        server.removeWorld(world)
        ticks(20)
        assertEquals(emptySet<Any>(), world.tickets)
    }

    @Test
    fun `after an error nothing stays loaded, and the log tells it once`() {
        held()
        val severe = severe()
        world.failure = IllegalStateException("made up")
        ticks(MINUTE)
        assertEquals(emptySet<Any>(), world.tickets)
        assertEquals(1, severe.size)
    }

    @Test
    fun `when land cannot be read nothing stays loaded, and the log tells it once`() {
        building(Blueprints.BUILDERS_HUT.name, 0, 0)
        building(Blueprints.TOWN_HALL.name, 160, 0)
        world.isMade = { x, _ -> x < 6 }
        owner.goTo(5, 5)
        begin()
        ticks(MINUTE / 2)
        assertTrue(world.tickets.isNotEmpty())
        val severe = severe()
        world.unreadable = IllegalStateException("made up")
        ticks(MINUTE)
        assertEquals(emptySet<Any>(), world.tickets)
        world.unreadable = null
        ticks(2 * MINUTE)
        assertEquals(emptySet<Any>(), world.tickets)
        assertEquals(1, severe.size)
    }

    /** What the log tells as an error from now on. */
    private fun severe(): List<LogRecord> {
        val records = mutableListOf<LogRecord>()
        plugin.logger.addHandler(object : Handler() {
            override fun publish(record: LogRecord) {
                if (record.level == Level.SEVERE) records += record
            }
            override fun flush() = Unit
            override fun close() = Unit
        })
        return records
    }

    @Test
    fun `an answer that comes when it is over holds nothing`() {
        building(Blueprints.BUILDERS_HUT.name, 0, 0)
        owner.goTo(5, 5)
        begin()
        ticks(21)
        assertEquals(emptySet<Any>(), world.tickets)
        stays.close()
        ticks(MINUTE / 60)
        assertEquals(emptySet<Any>(), world.tickets)
    }

    @Test
    fun `where only a part of the land is made a building is not held, and within a minute after the rest is there it is`() {
        val hut = building(Blueprints.BUILDERS_HUT.name, 0, 0)
        // A chunk that works needs two more on each side. Only the last row of those is missing.
        val last = chunksOf(hut).maxOf { it.first } + 2
        world.isMade = { x, _ -> x < last }
        owner.goTo(5, 5)
        begin()
        ticks(2 * MINUTE)
        assertEquals(emptySet<Any>(), world.tickets)
        world.isMade = { _, _ -> true }
        ticks(MINUTE + 20)
        assertEquals(chunksOf(hut), world.tickets)
        assertEquals(0, world.made)
    }

    @Test
    fun `of two buildings that share chunks the one with all its land keeps them, and the other holds none of its own`() {
        val hut = building(Blueprints.BUILDERS_HUT.name, 0, 0)
        val next = building("residence", 32, 0)
        assertTrue(chunksOf(hut).any { it in chunksOf(next) } && !chunksOf(hut).containsAll(chunksOf(next)))
        val last = chunksOf(next).maxOf { it.first } + 2
        world.isMade = { x, _ -> x < last }
        owner.goTo(5, 5)
        begin()
        ticks(2 * MINUTE)
        assertEquals(chunksOf(hut), world.tickets)
        world.isMade = { _, _ -> true }
        ticks(MINUTE + 20)
        assertEquals(chunksOf(hut) + chunksOf(next), world.tickets)
    }

    @Test
    fun `a building without its land takes no room of the next one`() {
        // As many as fit, and the one that comes after them.
        val huts = (0..12).map { building(Blueprints.BUILDERS_HUT.name, 5 + 80 * it, 5) }
        storage.buildings.clear()
        storage.buildings += huts
        building(Blueprints.TOWN_HALL.name, 5, 40)
        owner.goTo(5, 5)
        begin()
        ticks(40)
        val before = huts.filter { world.tickets.containsAll(chunksOf(it)) }
        val without = before.last()
        val next = huts[before.size]
        stays.close()
        val missing = (without.corner.x shr 4) to (without.corner.z shr 4)
        world.isMade = { x, z -> x to z != missing }
        stays = Stays(shared)
        ticks(40)
        assertEquals(before - without + next, huts.filter { world.tickets.containsAll(chunksOf(it)) })
        assertTrue(world.tickets.size <= 80 && missing !in world.tickets)
    }

    @Test
    fun `a colony never holds more than 80 chunks, and the buildings nearest to the Town Hall come first`() {
        // Far apart, so that each needs land of its own. The Town Hall is not the first in the list.
        val others = (1..12).map { building(Blueprints.BUILDERS_HUT.name, 5 + 80 * it, 5) }.reversed()
        storage.buildings.clear()
        storage.buildings += others
        val hall = building(Blueprints.TOWN_HALL.name, 5, 5)
        owner.goTo(5, 5)
        begin()
        ticks(40)
        assertTrue(world.tickets.size in 60..80, "${world.tickets.size}")
        assertTrue(world.tickets.containsAll(chunksOf(hall)))
        val isHeld = others.sortedBy { it.corner.x }.map { world.tickets.containsAll(chunksOf(it)) }
        assertEquals(isHeld.sortedDescending(), isHeld)
        assertTrue(isHeld.first() && !isHeld.last())
        val line = stays.info(home).single()
        assertEquals(isHeld.count { !it }, line.split("the Builder's Hut").size - 1, line)
        storage.buildings.clear()
        service.buildingsOf(home).filter { it.id != hall.id }.forEach { service.remove(it) {} }
        service.untilStored(storage)
        ticks(20)
        assertEquals(emptyList<String>(), stays.info(home))
    }

    @Test
    fun `a building that is gone holds nothing any more`() {
        val hut = building(Blueprints.BUILDERS_HUT.name, 0, 0)
        val far = building(Blueprints.TOWN_HALL.name, 60, 0)
        owner.goTo(5, 5)
        begin()
        ticks(40)
        assertEquals(chunksOf(hut) + chunksOf(far), world.tickets)
        service.remove(far) { }
        val until = System.nanoTime() + 10_000_000_000
        while (service.buildingsOf(home).size > 1 && System.nanoTime() < until) {
            ticks(1)
            Thread.sleep(1)
        }
        ticks(20)
        assertEquals(chunksOf(hut), world.tickets)
    }

    @Test
    fun `it does not end when a colonist who was put into a chunk lets go of it, nor takes it from him`() {
        held()
        val before = world.tickets.toSet()
        val place = Location(world, 5.5, 5.0, 5.5)
        shared.holds.hold(place)
        ticks(10)
        assertEquals(before, world.tickets)
        shared.holds.hold(place)
        stays.close()
        assertEquals(setOf(0 to 0), world.tickets)
        ticks(2)
        assertEquals(emptySet<Any>(), world.tickets)
    }

    @Test
    fun `in the plugin as it starts the colonists and this count together`() {
        MockBukkit.unmock()
        var given: Shared? = null
        val listening = object : Feature {
            override fun start(shared: Shared): Running? {
                given = shared
                return null
            }
        }
        Features.use(Features.standard + listening)
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        assertTrue(StayLoaded in Features.standard)
        // What makes a body keeps the one that it gives to each.
        val newBody = Population::class.java.getDeclaredField("newBody").apply { isAccessible = true }.get(given!!.people)
        val ofBodies = newBody.javaClass.declaredFields.map { it.apply { isAccessible = true }.get(newBody) }.filterIsInstance<ChunkHolds>().single()
        assertSame(ofBodies, given!!.holds)
    }
}
