package graycolonycraft.work

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Job
import graycolonycraft.building.Look
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.PassingStorageException
import graycolonycraft.colony.untilStored
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.logging.Logger

/** What the owner has chosen counts at once, stays, and is stored whole or not at all. Without a world. */
class ChoiceTest {
    /** Remembers every state that the storage was in, and fails when told to. */
    private class Watched(home: Colony) : MemoryStorage(home) {
        val states = ConcurrentLinkedQueue<Map<UUID, Life>>()

        @Volatile
        var failure: Exception? = null

        override fun update(lives: Map<UUID, Life>) {
            failure?.let { throw it }
            super.update(lives)
            states += this.lives.toMap()
        }
    }

    private val home = Colony(UUID.randomUUID(), UUID.randomUUID(), "Alpha", BlockPosition("minecraft:overworld", 0, 64, 0), 1, Instant.EPOCH)
    private val storage = Watched(home)
    private val answers = ConcurrentLinkedQueue<Runnable>()
    private val logger = Logger.getAnonymousLogger().apply { useParentHandlers = false }
    private val builders = building("builders_hut", 0)
    private val farm = building("farm", 1)
    private val mine = building("mine", 2)
    private val people = (0..2).map { colonist(it) }
    private val builder = people[0]
    private val farmer = people[1]
    private val miner = people[2]
    private var service = service()

    private fun service() = ColonyService(storage, answers::add, logger)

    private fun colonist(number: Int) = Colonist(UUID.randomUUID(), home.id, "Name$number", Instant.ofEpochMilli(number.toLong())).also { storage.colonists += it }

    private fun building(type: String, place: Int, level: Int = 1, state: BuildingState = BuildingState.FINISHED) =
        Building(UUID.randomUUID(), home.id, type, level, BlockPosition("minecraft:overworld", place * 20, 64, 0), Look.SOUTH, state, Instant.ofEpochMilli(place.toLong()))
            .also { storage.buildings += it }

    /** All that was handed to the storage is done, and answered. */
    private fun settled() {
        service.untilStored(storage)
        while (true) (answers.poll() ?: return).run()
    }

    private fun restart() {
        service.close()
        service = service()
    }

    private fun add(type: String, place: Int, level: Int = 1, state: BuildingState = BuildingState.FINISHED): Building {
        service.close()
        return building(type, place, level, state).also { service = service() }
    }

    private fun who(place: Building) = service.workersOf(place).map { it.name }

    @AfterEach
    fun stop() = service.close()

    @Test
    fun `sent to a free post it leaves its own one free, and that stays so`() {
        val kitchen = add("cookhouse", 3)
        assertEquals(listOf(listOf("Name1"), listOf("Name2"), emptyList()), listOf(farm, mine, kitchen).map(::who))
        val left = mutableListOf<Pair<Colonist, UUID?>>()
        assertNull(service.send(farmer, kitchen, null) { left += it to service.lifeOf(it).workplace })
        // While it still had its old place.
        assertEquals(listOf(farmer to farm.id), left)
        val chosen = listOf(emptyList(), listOf("Name2"), listOf("Name1"))
        fun assertStays(after: String) = assertEquals(chosen, listOf(farm, mine, kitchen).map(::who), after)
        assertStays("the choice")
        assertEquals("cook", service.lifeOf(farmer).job)
        settled()
        restart()
        assertStays("a restart")
        service.change(farmer) { it.copy(food = 3.0) }
        assertStays("a meal")
        for (hut in listOf(kitchen, farm)) {
            service.replace(hut.copy(level = 2, state = BuildingState.UNDER_CONSTRUCTION)) {}
            settled()
            assertStays("an upgrade begins")
            service.finish(hut.copy(level = 2))
            assertStays("an upgrade ends")
            service.replace(hut.copy(level = 2, state = BuildingState.UNDER_REPAIR)) {}
            settled()
            assertStays("a repair")
        }
        // Only now, and nobody else moves.
        service.settle(home, child = false) {}
        settled()
        assertEquals(1, service.workersOf(farm).size)
        assertEquals(chosen.drop(1), listOf(mine, kitchen).map(::who))
    }

    @Test
    fun `after a death elsewhere, and when a building goes, the choice stays`() {
        val kitchen = add("cookhouse", 3)
        service.send(farmer, kitchen, null)
        service.lose(miner) {}
        settled()
        assertEquals(listOf(emptyList(), emptyList(), listOf("Name1")), listOf(farm, mine, kitchen).map(::who))
        service.remove(kitchen) {}
        settled()
        // Now it is free, and the oldest building gets it.
        assertEquals(listOf("Name1"), who(farm))
    }

    @Test
    fun `two swap, and who had no work gives none`() {
        assertNull(service.send(farmer, mine, miner))
        assertEquals(listOf(listOf("Name2"), listOf("Name1")), listOf(farm, mine).map(::who))
        assertEquals(listOf("miner", "farmer"), listOf(farmer, miner).map { service.lifeOf(it).job })
        settled()
        restart()
        assertEquals(listOf(listOf("Name2"), listOf("Name1")), listOf(farm, mine).map(::who))
        service.settle(home, child = false) {}
        settled()
        val new = service.colonistsOf(home).last()
        assertNull(service.send(new, mine, farmer))
        assertEquals(new, service.workerOf(mine))
        assertEquals(Life(), service.lifeOf(farmer))
    }

    @Test
    fun `the storage never has two at one post, or a post without its worker, whenever the server stops`() {
        repeat(300) {
            val (there, here) = service.workerOf(farm)!! to service.workerOf(mine)!!
            assertNull(service.send(there, mine, here))
            service.change(there) { it.copy(food = 20.0 - (it.food + 1) % 20) }
        }
        settled()
        assertTrue(storage.states.isNotEmpty())
        for (state in storage.states) {
            val places = state.filterKeys { it != builder.id }.values.mapNotNull { it.workplace }
            assertEquals(setOf(farm.id, mine.id), places.toSet())
            assertEquals(2, places.size)
        }
    }

    @Test
    fun `what cannot be is refused, and nothing changes`() {
        val kitchen = add("cookhouse", 3, state = BuildingState.UNDER_CONSTRUCTION)
        val home2 = add("residence", 4)
        val gone = farm.copy(id = UUID.randomUUID())
        val child = colonist(3).also { storage.lives[it.id] = Life(childSince = Instant.now()) }
        restart()
        val left = mutableListOf<Colonist>()
        fun refused(words: String, who: Colonist, place: Building, other: Colonist?) {
            val before = service.colonistsOf(home).associateWith(service::lifeOf)
            val why = service.send(who, place, other) { left += it }
            assertTrue(why != null && words in why, "$words: $why")
            assertEquals(before, service.colonistsOf(home).associateWith(service::lifeOf))
        }
        refused("not in use", farmer, kitchen, null)
        refused("not in use", farmer, home2, null)
        refused("not in use", farmer, gone, null)
        refused("builder stays", builder, mine, miner)
        refused("builder stays", farmer, builders, builder)
        refused("a child", child, mine, miner)
        refused("already works there", farmer, farm, null)
        refused("Somebody else has taken that job", farmer, mine, null)
        refused("no longer works there", farmer, mine, builder)
        refused("no longer in the colony", Colonist(UUID.randomUUID(), home.id, "Nobody", Instant.EPOCH), mine, miner)
        assertEquals(emptyList<Colonist>(), left)
        // The second click of two.
        assertNull(service.send(farmer, mine, miner))
        refused("already works there", farmer, mine, miner)
    }

    @Test
    fun `of two builders one may go, and the last one stays`() {
        val idle = colonist(3)
        val second = add("builders_hut", 3)
        assertEquals(listOf("Name0") to listOf("Name3"), who(builders) to who(second))
        // They may change places.
        assertNull(service.send(builder, second, idle))
        assertEquals(listOf("Name3") to listOf("Name0"), who(builders) to who(second))
        assertNull(service.send(builder, mine, miner))
        assertEquals(listOf("Name0") to listOf("Name2"), who(mine) to who(second))
        service.change(miner) { it.copy(childSince = Instant.now()) }
        assertEquals(emptyList<String>(), who(second))
        assertTrue("builder stays" in service.send(idle, mine, builder).orEmpty())
        assertEquals(1, service.colonistsOf(home).count { service.lifeOf(it).job == Job.BUILDER.id })
    }

    @Test
    fun `of the two in a tower the one who was shown goes`() {
        val tower = add("guard_tower", 3, level = 3)
        val more = (4..5).map { colonist(it) }
        restart()
        assertEquals(more.map { it.name }, who(tower))
        assertNull(service.send(farmer, tower, more[1]))
        assertEquals(listOf("Name1", "Name4"), who(tower))
        assertEquals(listOf("Name5"), who(farm))
    }

    @Test
    fun `when it cannot be stored just now it counts all the same, and the next change stores it`() {
        storage.failure = PassingStorageException(IOException("busy"))
        assertNull(service.send(farmer, mine, miner))
        settled()
        assertEquals(farmer, service.workerOf(mine))
        assertEquals(farm.id, storage.lives[farmer.id]?.workplace)
        storage.failure = null
        service.change(builder) { it.copy(food = 7.0) }
        settled()
        assertEquals(listOf(mine.id, farm.id), listOf(farmer, miner).map { storage.lives[it.id]?.workplace })
        assertEquals(Job.BUILDER.id, storage.lives[builder.id]?.job)
    }
}
