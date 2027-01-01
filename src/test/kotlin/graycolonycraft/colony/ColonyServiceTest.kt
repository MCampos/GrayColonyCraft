package graycolonycraft.colony

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.logging.Logger

class ColonyServiceTest {
    /** Every write first passes [gate]. */
    private class FakeStorage : MemoryStorage() {
        val createdOn = LinkedBlockingQueue<Thread>()
        val gate = CountDownLatch(1)

        /** Thrown by the next write only. */
        @Volatile
        var failure: Exception? = null

        val closed = CountDownLatch(1)

        override fun create(colony: Colony, colonists: List<Colonist>): Refusal? {
            pass()
            return super.create(colony, colonists)
        }

        /** Thrown by [add] once the building is stored, as when a commit fails after it has taken effect. */
        @Volatile
        var failureAfterStoring: Exception? = null

        override fun add(building: Building) {
            pass()
            super.add(building)
            failureAfterStoring?.let { throw it }
        }

        override fun rename(colony: Colony): Refusal? {
            pass()
            return super.rename(colony)
        }

        override fun restyle(colony: UUID, style: String) {
            pass()
            super.restyle(colony, style)
        }

        override fun update(building: Building) {
            pass()
            super.update(building)
        }

        override fun changeOver(old: Building, new: Building, at: Instant) {
            pass()
            super.changeOver(old, new, at)
        }

        override fun remove(building: Building) {
            pass()
            super.remove(building)
        }

        private fun pass() {
            createdOn.add(Thread.currentThread())
            check(gate.await(10, TimeUnit.SECONDS)) { "the gate stayed shut" }
            failure?.let {
                failure = null
                throw it
            }
        }

        override fun close() {
            closed.countDown()
        }
    }

    private val storage = FakeStorage()
    private val serverWork = LinkedBlockingQueue<Runnable>()
    private val service = ColonyService(storage, serverWork::add, quietLogger())
    private val here = BlockPosition("minecraft:overworld", 1, 64, 2)
    private val answers = mutableListOf<CreateResult>()

    @AfterEach
    fun stop() {
        storage.gate.countDown()
        service.close()
    }

    private fun quietLogger() = Logger.getAnonymousLogger().apply { useParentHandlers = false }

    /** Waits for the next piece of work for the server thread and runs it here. */
    private fun runServerWork() = checkNotNull(serverWork.poll(10, TimeUnit.SECONDS)) { "nothing came back" }.run()

    @Test
    fun `storing runs on another thread and the answer on the server thread`() {
        val owner = UUID.randomUUID()
        service.create(owner, "Alpha", here) { answers += it }

        // The storage is still busy; the caller is not held up.
        assertNotEquals(Thread.currentThread(), storage.createdOn.poll(10, TimeUnit.SECONDS)!!)
        assertTrue(answers.isEmpty())
        storage.gate.countDown()
        runServerWork()

        val colony = (answers.single() as CreateResult.Created).colony
        assertEquals(listOf("Alpha", owner, here, 1), listOf(colony.name, colony.owner, colony.centre, colony.level))
        assertEquals(colony, service.ownedBy(owner))
        assertEquals(colony, service.at(here.world, here.x, here.z))
    }

    @Test
    fun `of two creations before the first answer one wins`() {
        val owner = UUID.randomUUID()
        service.create(owner, "Alpha", here) { answers += it }
        service.create(owner, "Beta", here.copy(x = 5000)) { answers += it }
        storage.gate.countDown()
        repeat(2) { runServerWork() }

        val winner = (answers[0] as CreateResult.Created).colony
        assertEquals(CreateResult.Refused(Refusal.OwnerHasColony(winner)), answers[1])
        assertEquals(winner, service.ownedBy(owner))
    }

    @Test
    fun `of two colonies that take the same new name at once one gets it`() {
        val names = mutableListOf<RenameResult>()
        storage.gate.countDown()
        for ((i, name) in listOf("Alpha", "Beta").withIndex()) service.create(UUID.randomUUID(), name, here.copy(x = i * 5000)) { answers += it }
        repeat(2) { runServerWork() }
        val (alpha, beta) = service.all()
        service.rename(alpha, "Gamma") { names += it }
        service.rename(beta, "GAMMA") { names += it }
        repeat(2) { runServerWork() }
        val gamma = alpha.copy(name = "Gamma")
        assertEquals(listOf(RenameResult.Renamed(gamma), RenameResult.Refused(Refusal.NameTaken(gamma))), names)
        assertEquals(listOf(gamma, beta), service.all())
        assertEquals(service.all(), storage.stored)
    }

    @Test
    fun `a new style and a new name at the same time both stay, and a style that is not stored does not count`() {
        storage.gate.countDown()
        service.create(UUID.randomUUID(), "Alpha", here) { answers += it }
        runServerWork()
        val alpha = service.all().single()
        assertEquals("standard", service.styleOf(alpha))
        val results = mutableListOf<StoreResult>()
        service.restyle(alpha, "nordic") { results += it }
        service.rename(alpha, "Gamma") { }
        service.restyle(alpha, "medieval") { results += it }
        assertEquals("standard", service.styleOf(alpha))
        repeat(3) { runServerWork() }
        val now = alpha.copy(name = "Gamma", style = "medieval")
        assertEquals(listOf(now), service.all())
        assertEquals(listOf(now), storage.stored.toList())
        // [alpha] is how it was at first.
        service.rename(alpha, "Delta") { }
        runServerWork()
        assertEquals(listOf(alpha.copy(name = "Delta", style = "medieval")), service.all())
        storage.failure = PassingStorageException(IOException("busy"))
        service.restyle(alpha, "standard") { results += it }
        runServerWork()
        assertEquals(listOf(StoreResult.STORED, StoreResult.STORED, StoreResult.FAILED), results)
        assertEquals("medieval", service.styleOf(alpha))
        assertThrows(IllegalArgumentException::class.java) { service.restyle(alpha, "round") { } }
    }

    @Test
    fun `a passing failure is reported, no colony appears and the next creation works`() {
        storage.failure = PassingStorageException(IOException("disk full"))
        storage.gate.countDown()
        val owner = UUID.randomUUID()
        service.create(owner, "Alpha", here) { answers += it }
        runServerWork()

        assertEquals(listOf<CreateResult>(CreateResult.Failed), answers)
        assertNull(service.ownedBy(owner))
        service.create(owner, "Alpha", here) { answers += it }
        runServerWork()
        assertEquals("Alpha", service.ownedBy(owner)?.name)
    }

    @Test
    fun `an unusable storage gets no further creations, and reading goes on`() {
        storage.gate.countDown()
        val owner = UUID.randomUUID()
        service.create(owner, "Alpha", here) { answers += it }
        runServerWork()
        storage.failure = UnusableStorageException("damaged")
        service.create(UUID.randomUUID(), "Beta", here.copy(x = 5000)) { answers += it }
        runServerWork()
        service.create(UUID.randomUUID(), "Gamma", here.copy(x = 9000)) { answers += it }

        assertEquals(List(2) { CreateResult.SwitchedOff }, answers.drop(1))
        assertEquals(2, storage.createdOn.size)
        assertEquals("Alpha", service.ownedBy(owner)?.name)
    }

    @Test
    fun `creations queued behind the one that finds the damage are refused too, even if the storage recovers`() {
        storage.failure = UnusableStorageException("damaged")
        repeat(3) { n -> service.create(UUID.randomUUID(), "Colony $n", here.copy(x = n * 5000)) { answers += it } }
        // The first is at the gate and the others wait behind it. After its failure the storage would work again.
        storage.gate.countDown()
        repeat(3) { runServerWork() }

        assertEquals(List(3) { CreateResult.SwitchedOff }, answers)
        assertEquals(emptyList<Colony>(), storage.stored)
        assertEquals(1, storage.createdOn.size)
    }

    private val home = colony()
    private val results = mutableListOf<StoreResult>()

    private fun states() = service.buildingsOf(home).map { it.state }

    @Test
    fun `a building counts at once, is stored, finished and removed, each on the storage's thread`() {
        val hut = building(home)
        service.add(hut) { results += it }
        assertEquals(listOf(hut), service.buildingsOf(home))
        assertEquals(emptyList<Building>(), service.buildingsOf(colony()))
        assertEquals(emptyList<Building>(), storage.buildings)
        storage.gate.countDown()
        runServerWork()
        assertEquals(listOf(hut), storage.buildings)

        service.finish(hut)
        assertEquals(listOf(BuildingState.FINISHED), states())
        service.storeFinished(hut)
        runServerWork()
        assertEquals(2, storage.createdOn.size)
        assertEquals(listOf(hut.copy(state = BuildingState.FINISHED)), storage.buildings)

        service.remove(hut) { results += it }
        runServerWork()
        assertEquals(emptyList<Building>(), storage.buildings + service.buildingsOf(home))
        assertEquals(List(2) { StoreResult.STORED }, results)
        assertEquals(3, storage.createdOn.count { it != Thread.currentThread() })
    }

    @Test
    fun `a building that cannot be stored does not count, and one that cannot be removed still does`() {
        storage.gate.countDown()
        storage.failure = PassingStorageException(IOException("disk full"))
        service.add(building(home)) { results += it }
        runServerWork()
        assertEquals(emptyList<BuildingState>(), states())

        val hut = building(home)
        service.add(hut) { results += it }
        runServerWork()
        storage.failure = PassingStorageException(IOException("disk full"))
        service.remove(hut) { results += it }
        runServerWork()
        assertEquals(listOf(BuildingState.UNDER_CONSTRUCTION), states())
        service.remove(hut) { results += it }
        runServerWork()
        assertEquals(listOf(StoreResult.FAILED, StoreResult.STORED, StoreResult.FAILED, StoreResult.STORED), results)
    }

    private val old = building(home, "depot", createdAt = 1).copy(state = BuildingState.FINISHED)
    private val new = building(home, "depot", createdAt = 2).copy(level = 1, corner = here, look = Look.EAST, style = "large", state = BuildingState.FINISHED, replaces = old.id)
    private val later = Instant.ofEpochMilli(99)

    private fun bothPlaces() {
        for (one in listOf(old, new)) service.add(one) { results += it }
        storage.gate.countDown()
        repeat(2) { runServerWork() }
        results.clear()
    }

    @Test
    fun `at the change-over the building is at its new place with its id, and the other row stands for what is left at the old one`() {
        bothPlaces()
        assertEquals(new, service.otherPlaceOf(old))
        service.changeOver(new, later) { results += it }
        // Until it is stored both are as before, and nobody changes them.
        service.replace(old.copy(level = 3, state = BuildingState.UNDER_CONSTRUCTION)) { results += it }
        service.remove(new) { results += it }
        service.changeOver(new, later) { results += it }
        assertEquals(listOf(old, new), service.buildingsOf(home))
        runServerWork()
        assertEquals(List(3) { StoreResult.FAILED } + StoreResult.STORED, results)
        val moved = old.copy(level = 1, corner = here, look = Look.EAST, style = "large")
        val left = new.copy(level = 2, corner = old.corner, look = old.look, style = old.style, state = BuildingState.TAKEN_DOWN, orderedAt = later)
        assertEquals(listOf(moved, left), service.buildingsOf(home))
        assertEquals(listOf(moved, left), storage.buildings)
        assertEquals(listOf(true, false), service.buildingsOf(home).map { it.isInUse })
        assertNull(service.numberOf(moved))
        // And then it changes as every other one.
        service.replace(moved.copy(state = BuildingState.UNDER_REPAIR)) { results += it }
        runServerWork()
        assertEquals(StoreResult.STORED, results.last())
    }

    @Test
    fun `a write of the old building that is under way when the change-over comes is not lost, and nothing has moved`() {
        bothPlaces()
        val mended = old.copy(state = BuildingState.UNDER_REPAIR)
        service.replace(mended) { results += it }
        service.changeOver(new, later) { results += it }
        repeat(2) { runServerWork() }
        assertEquals(listOf(StoreResult.STORED, StoreResult.FAILED), results)
        assertEquals(listOf(mended, new), service.buildingsOf(home))
        assertEquals(listOf(mended, new), storage.buildings)
        // Not while it is under repair.
        service.changeOver(new, later) { results += it }
        assertEquals(StoreResult.FAILED, results.last())
        assertEquals(listOf(mended, new), storage.buildings)
    }

    @Test
    fun `one that is finished only in memory is stored at the first try and moves at the second`() {
        bothPlaces()
        storage.buildings.replaceAll { if (it.id == new.id) it.copy(state = BuildingState.UNDER_CONSTRUCTION) else it }
        service.changeOver(new, later) { results += it }
        // The change-over, and then that both are finished.
        repeat(3) { runServerWork() }
        service.changeOver(new, later) { results += it }
        runServerWork()
        assertEquals(listOf(StoreResult.FAILED, StoreResult.STORED), results)
        assertEquals(here, service.buildingsOf(home).single { it.id == old.id }.corner)
    }

    @Test
    fun `when finished cannot be stored it is finished all the same, and an unusable storage gets no more writes`() {
        storage.gate.countDown()
        val hut = building(home)
        service.add(hut) { results += it }
        runServerWork()
        storage.failure = UnusableStorageException("damaged")
        service.finish(hut)
        service.storeFinished(hut)
        runServerWork()
        assertEquals(listOf(BuildingState.FINISHED), states())
        assertEquals(listOf(hut), storage.buildings)

        service.add(building(home)) { results += it }
        service.remove(hut) { results += it }
        service.create(UUID.randomUUID(), "Alpha", here) { answers += it }
        repeat(2) { runServerWork() }
        assertEquals(listOf(StoreResult.STORED, StoreResult.SWITCHED_OFF, StoreResult.SWITCHED_OFF), results)
        assertEquals(listOf<CreateResult>(CreateResult.SwitchedOff), answers)
        assertEquals(listOf(BuildingState.FINISHED), states())
        assertEquals(2, storage.createdOn.size)
    }

    @Test
    fun `cancelling an order whose storing fails in a way that can pass is no failure, whatever comes of the removal`() {
        val hut = building(home)
        storage.failure = PassingStorageException(IOException("disk full"))
        service.add(hut) { results += it }
        service.remove(hut) { results += it }
        storage.gate.countDown()
        runServerWork()
        // The removal may fail as well, or not: nothing was ever stored.
        runServerWork()
        storage.failure = PassingStorageException(IOException("disk full"))
        service.remove(hut) { results += it }
        runServerWork()
        assertEquals(listOf(StoreResult.FAILED, StoreResult.STORED, StoreResult.STORED), results)
        assertEquals(emptyList<BuildingState>(), states())
    }

    @Test
    fun `the cancel is answered after the order, also when the storage is known to be unusable by then`() {
        val hut = building(home)
        storage.gate.countDown()
        storage.failure = UnusableStorageException("damaged")
        service.add(hut) { results += it }
        // The storage thread is done with the order, and the server thread has not heard of it yet.
        val answerToTheOrder = checkNotNull(serverWork.poll(10, TimeUnit.SECONDS)) { "nothing came back" }
        var left: List<BuildingState>? = null
        service.remove(hut) { left = states() }
        assertNull(left)
        answerToTheOrder.run()
        runServerWork()
        assertEquals(emptyList<BuildingState>(), left)
    }

    @Test
    fun `a cancel is not called stored when the order may be in the storage although storing it has failed`() {
        val hut = building(home)
        storage.failureAfterStoring = UnusableStorageException("nobody knows what came of the commit")
        service.add(hut) { results += it }
        service.remove(hut) { results += it }
        storage.gate.countDown()
        repeat(2) { runServerWork() }
        assertEquals(listOf(hut), storage.loadBuildings())
        assertEquals(listOf(StoreResult.SWITCHED_OFF, StoreResult.SWITCHED_OFF), results)
        assertEquals(emptyList<BuildingState>(), states())
    }

    @Test
    fun `a colonist who is out of the storage is gone, and that is answered, also when what it leaves behind fails`() {
        storage.gate.countDown()
        service.create(UUID.randomUUID(), "Alpha", here) { answers += it }
        runServerWork()
        val colony = (answers.single() as CreateResult.Created).colony
        val who = service.colonistsOf(colony).single { service.lifeOf(it).job == "builder" }
        var left = 0
        repeat(2) { service.lose(who, leaving = { left++; error("planted") }) { results += it } }
        assertEquals(4, service.colonistsOf(colony).size)
        repeat(2) { runServerWork() }
        assertEquals(1, left)
        assertEquals(listOf(StoreResult.STORED, StoreResult.STORED), results)
        assertEquals(3, service.colonistsOf(colony).size)
        assertTrue(service.colonistsOf(colony).none { it.id == who.id })
        assertEquals(1, service.colonistsOf(colony).count { service.lifeOf(it).job == "builder" })
    }

    @Test
    fun `closing finishes the work handed in`() {
        service.create(UUID.randomUUID(), "Alpha", here) { answers += it }
        storage.gate.countDown()
        service.close()

        assertEquals(1, storage.stored.size)
        service.create(UUID.randomUUID(), "Beta", here.copy(x = 5000)) { answers += it }
        assertEquals(listOf<CreateResult>(CreateResult.SwitchedOff), answers)
        assertEquals(0, storage.closed.count)
    }

    @Test
    fun `closing stops waiting for a stuck storage, which still closes later and starts nothing new`() {
        service.create(UUID.randomUUID(), "Alpha", here) { answers += it }
        service.create(UUID.randomUUID(), "Beta", here.copy(x = 5000)) { answers += it }
        storage.createdOn.poll(10, TimeUnit.SECONDS)!!

        assertTimeoutPreemptively(Duration.ofSeconds(10)) { service.close(Duration.ofMillis(50)) }
        assertEquals(1, storage.closed.count)

        storage.gate.countDown()
        assertTrue(storage.closed.await(10, TimeUnit.SECONDS))
        assertEquals(listOf("Alpha"), storage.stored.map { it.name })
    }
}
