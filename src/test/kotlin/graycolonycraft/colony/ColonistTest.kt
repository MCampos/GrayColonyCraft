package graycolonycraft.colony

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Job
import graycolonycraft.building.Look
import graycolonycraft.building.jobsOf
import graycolonycraft.skill.Skill
import graycolonycraft.skill.Skills
import graycolonycraft.skill.pointsAt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

class ColonistTest {
    private class FailingStorage(vararg colonies: Colony) : MemoryStorage(*colonies) {
        @Volatile
        var failure: Exception? = null
        var adds = 0

        override fun add(colonists: List<Colonist>) {
            adds++
            failure?.let { throw it }
            super.add(colonists)
        }
    }

    private val log = mutableListOf<LogRecord>()
    private val serverWork = LinkedBlockingQueue<Runnable>()

    private fun <T> service(storage: ColonyStorage, work: (ColonyService) -> T): T {
        val logger = Logger.getAnonymousLogger().apply {
            useParentHandlers = false
            addHandler(object : Handler() {
                override fun publish(record: LogRecord) {
                    synchronized(log) { log += record }
                }
                override fun flush() = Unit
                override fun close() = Unit
            })
        }
        val service = ColonyService(storage, serverWork::add, logger)
        return try {
            work(service)
        } finally {
            service.close()
        }
    }

    private fun ColonyService.found(owner: UUID): CreateResult {
        var answer: CreateResult? = null
        create(owner, "Alpha", BlockPosition("minecraft:overworld", 0, 64, 0)) { answer = it }
        checkNotNull(serverWork.poll(10, TimeUnit.SECONDS)) { "nothing came back" }.run()
        return answer!!
    }

    @Test
    fun `the names differ and fit above a head, also with the word builder`() {
        assertEquals(Colonist.NAMES.size, Colonist.NAMES.toSet().size)
        for (name in Colonist.NAMES) {
            assertTrue(Regex("[A-Z][a-z]+").matches(name), name)
            assertTrue("Builder $name".length <= 16, name)
        }
    }

    @Test
    fun `the first four of a colony have four names and are in their order`() {
        val home = colony()
        repeat(200) {
            val four = Colonist.firstOf(home)
            assertEquals(4, four.map { it.name }.toSet().size)
            assertEquals(4, four.map { it.id }.toSet().size)
            assertTrue(four.all { it.colony == home.id })
            assertEquals(four.sortedWith(Colonist.ORDER), four)
        }
    }

    @Test
    fun `a new colony has the four that were stored with it`() {
        val storage = FailingStorage()
        val owner = UUID.randomUUID()
        service(storage) { service ->
            val colony = (service.found(owner) as CreateResult.Created).colony
            assertEquals(4, storage.colonists.size)
            assertEquals(storage.colonists.toList(), service.colonistsOf(colony))
            assertEquals(0, storage.adds)
        }
        service(storage) { assertEquals(storage.colonists.toList(), it.colonistsOf(it.ownedBy(owner)!!)) }
        assertEquals(0, storage.adds)
    }

    @Test
    fun `colonies without colonists get four once, the others keep theirs`() {
        val (old, older, new) = listOf(colony("Old"), colony("Older", x = 1000), colony("New", x = 2000))
        val storage = FailingStorage(old, older, new)
        val present = Colonist.firstOf(new)
        storage.colonists += present
        val first = service(storage) { service ->
            assertEquals(present, service.colonistsOf(new))
            listOf(old, older).map(service::colonistsOf)
        }
        assertEquals(listOf(4, 4), first.map { it.size })
        assertEquals(12, storage.colonists.size)
        assertEquals(1, storage.adds)
        service(storage) { service -> assertEquals(first, listOf(old, older).map(service::colonistsOf)) }
        assertEquals(1, storage.adds)
    }

    @Test
    fun `when that cannot be stored just now, they are there for this run and the next start tries again`() {
        val old = colony()
        val storage = FailingStorage(old)
        storage.failure = PassingStorageException(IOException("busy"))
        service(storage) { assertEquals(4, it.colonistsOf(old).size) }
        assertEquals(0, storage.colonists.size)
        assertEquals(1, log.count { it.level == Level.SEVERE })
        storage.failure = null
        service(storage) { assertEquals(storage.colonists.toList(), it.colonistsOf(old)) }
        assertEquals(4, storage.colonists.size)
    }

    private fun hut(home: Colony, type: String) = building(home, type).copy(level = 1, state = BuildingState.FINISHED)

    @Test
    fun `a colony from before there were jobs has the same builder and the same lumberjack, and that is stored`() {
        val home = colony()
        val storage = MemoryStorage(home)
        val four = Colonist.firstOf(home)
        val (lodge, hut) = hut(home, "lumberjacks_hut") to hut(home, "builders_hut")
        storage.colonists += four
        storage.buildings += listOf(lodge, hut)
        val jobs = listOf(Job.BUILDER, Job.LUMBERJACK, Job.NONE, Job.NONE)
        repeat(2) { service(storage) { assertEquals(four.zip(jobs), it.jobsOf(home)) } }
        assertEquals(Life("builder", hut.id), storage.lives[four[0].id])
        assertEquals(Life("lumberjack", lodge.id), storage.lives[four[1].id])
    }

    private fun good(skill: Skill, level: Int) = Skills(mapOf(skill to pointsAt(level)), Skill.MANA, Skill.CREATIVITY)

    @Test
    fun `a free post goes to whoever suits it best, and who has one keeps it`() {
        val home = colony()
        val storage = MemoryStorage(home)
        val four = Colonist.firstOf(home)
        val (lodge, hut) = hut(home, "lumberjacks_hut") to hut(home, "builders_hut")
        storage.colonists += four
        storage.buildings += listOf(lodge, hut)
        storage.skills[four[1].id] = good(Skill.STRENGTH, 5)
        storage.skills[four[2].id] = good(Skill.ADAPTABILITY, 6)
        storage.skills[four[3].id] = good(Skill.STRENGTH, 5)
        val jobs = listOf(Job.NONE, Job.LUMBERJACK, Job.BUILDER, Job.NONE)
        service(storage) { service ->
            assertEquals(four.zip(jobs), service.jobsOf(home))
            // By now somebody else is better.
            service.skills.set(four[3], good(Skill.STRENGTH, 40))
            service.skills.set(four[0], good(Skill.ADAPTABILITY, 40))
            service.change(four[0]) { it.copy(food = 7.0) }
            assertEquals(four.zip(jobs), service.jobsOf(home))
        }
        service(storage) { service ->
            assertEquals(four.zip(jobs), service.jobsOf(home))
            service.change(four[1]) { it.copy(childSince = Instant.now()) }
            assertEquals(four[3], service.workerOf(lodge))
        }
    }

    @Test
    fun `with one colonist only there is a builder and no lumberjack`() {
        val home = colony()
        val storage = MemoryStorage(home)
        storage.colonists += Colonist.firstOf(home).first()
        storage.buildings += listOf(hut(home, "lumberjacks_hut"), hut(home, "builders_hut"))
        service(storage) { assertEquals(listOf(Job.BUILDER), it.jobsOf(home).map { (_, job) -> job }) }
    }

    @Test
    fun `a job or a home whose building is gone is free after the start`() {
        val home = colony()
        val storage = MemoryStorage(home)
        val four = Colonist.firstOf(home)
        storage.colonists += four
        storage.lives[four[2].id] = Life("lumberjack", UUID.randomUUID(), UUID.randomUUID(), food = 3.0)
        service(storage) { assertEquals(Life(food = 3.0), it.lifeOf(four[2])) }
        assertEquals(Life(food = 3.0), storage.lives[four[2].id])
    }

    @Test
    fun `a child has another name and works only when it is grown up`() {
        val home = colony()
        val storage = MemoryStorage(home)
        val one = Colonist.firstOf(home).first()
        val lodge = hut(home, "lumberjacks_hut")
        storage.colonists += one
        storage.buildings += lodge
        service(storage) { service ->
            var child: Colonist? = null
            service.settle(home, child = true) { child = it }
            checkNotNull(serverWork.poll(10, TimeUnit.SECONDS)) { "nothing came back" }.run()
            assertEquals(listOf(one, child), service.colonistsOf(home))
            assertTrue(child!!.name != one.name)
            assertEquals(Job.CHILD, service.jobsOf(home)[1].second)
            service.change(child!!) { it.copy(childSince = null) }
            assertEquals(Job.LUMBERJACK, service.jobsOf(home)[1].second)
            assertEquals(child, service.workerOf(lodge))
        }
        assertEquals(Life("lumberjack", lodge.id), storage.lives[storage.colonists[1].id])
    }

    /** Of the next one that comes. */
    private fun nextName(service: ColonyService, home: Colony): String {
        var new: Colonist? = null
        service.settle(home, child = false) { new = it }
        checkNotNull(serverWork.poll(10, TimeUnit.SECONDS)) { "nothing came back" }.run()
        return new!!.name
    }

    @Test
    fun `a new colonist gets the name of a dead one only when no other is free, also after a start`() {
        val home = colony()
        val storage = MemoryStorage(home)
        // When 20 have died, 21 names are free, and one of them was nobody's yet.
        val all = Colonist.NAMES.drop(1).mapIndexed { i, name -> Colonist(UUID(1, i.toLong()), home.id, name, Instant.EPOCH) }
        val dead = all.take(20)
        storage.colonists += all
        service(storage) { service ->
            for (who in dead) {
                service.lose(who) { }
                checkNotNull(serverWork.poll(10, TimeUnit.SECONDS)) { "nothing came back" }.run()
            }
            assertEquals(Colonist.NAMES[0], nextName(service, home))
        }
        val names = dead.map { it.name }.toSet()
        assertEquals(mapOf(home.id to names), storage.deadNames.toMap())
        storage.colonists.removeAll { it.name == Colonist.NAMES[0] }
        service(storage) { service ->
            assertEquals(Colonist.NAMES[0], nextName(service, home))
            assertTrue(nextName(service, home) in names)
        }
    }

    @Test
    fun `what a building is taught counts at once, for that building only, and no more when it cannot be stored`() {
        val home = colony()
        val mill = Building(UUID.randomUUID(), home.id, "sawmill", 1, home.centre, Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
        val other = mill.copy(id = UUID.randomUUID())
        var fails = false
        val storage = object : MemoryStorage(home) {
            override fun teach(building: UUID, recipe: String, knows: Boolean) {
                if (fails) throw PassingStorageException(RuntimeException("planned"))
                super.teach(building, recipe, knows)
            }
        }
        storage.buildings += listOf(mill, other)
        val answers = mutableListOf<StoreResult>()
        fun answer(): StoreResult {
            checkNotNull(serverWork.poll(10, TimeUnit.SECONDS)) { "nothing came back" }.run()
            return answers.removeLast()
        }
        service(storage) {
            it.teach(mill, "minecraft:oak_stairs", answers::add)
            assertEquals(setOf("minecraft:oak_stairs"), it.taughtIn(mill))
            assertEquals(StoreResult.STORED, answer())
            assertEquals(emptySet<String>(), it.taughtIn(other))
            assertEquals(mapOf(mill.id to setOf("minecraft:oak_stairs")), storage.loadTaught())
            fails = true
            it.teach(mill, "minecraft:barrel", answers::add)
            assertEquals(StoreResult.FAILED, answer())
            it.unlearn(mill, "minecraft:oak_stairs", answers::add)
            assertEquals(StoreResult.FAILED, answer())
            assertEquals(setOf("minecraft:oak_stairs"), it.taughtIn(mill))
            fails = false
            it.unlearn(mill, "minecraft:oak_stairs", answers::add)
            assertEquals(StoreResult.STORED, answer())
            it.teach(mill, "minecraft:barrel", answers::add)
            answer()
            it.remove(mill, answers::add)
            answer()
            assertEquals(emptySet<String>(), it.taughtIn(mill))
        }
    }

    /** All rows of three calls, the same one twice too, and each of them stored or not: what counts at the end is what the storage has. */
    @Test
    fun `whatever is taught and forgotten while it is on its way, at the end counts what is stored`() {
        val home = colony()
        val stair = "minecraft:oak_stairs"
        fun bits(number: Int) = (0..2).map { number shr it and 1 == 1 }
        for (knewIt in listOf(false, true)) for (calls in (0..7).map(::bits)) for (works in (0..7).map(::bits)) {
            val mill = Building(UUID.randomUUID(), home.id, "sawmill", 1, home.centre, Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
            val left = works.toMutableList()
            val storage = object : MemoryStorage(home) {
                override fun teach(building: UUID, recipe: String, knows: Boolean) {
                    if (!left.removeFirst()) throw PassingStorageException(RuntimeException("planned"))
                    super.teach(building, recipe, knows)
                }
            }
            storage.buildings += mill
            if (knewIt) storage.taught[mill.id] = setOf(stair)
            val row = "known: $knewIt, calls $calls, stored $works"
            val answers = mutableListOf<StoreResult>()
            service(storage) {
                for (teach in calls) {
                    if (teach) it.teach(mill, stair, answers::add) else it.unlearn(mill, stair, answers::add)
                    assertEquals(teach, stair in it.taughtIn(mill), row)
                }
                repeat(3) { checkNotNull(serverWork.poll(10, TimeUnit.SECONDS)) { "nothing came back" }.run() }
                assertEquals(works.map { if (it) StoreResult.STORED else StoreResult.FAILED }, answers, row)
                assertEquals(storage.loadTaught()[mill.id].orEmpty(), it.taughtIn(mill), row)
            }
        }
    }

    /** All rows of three clicks, each of them stored or not, on a hut that is on or off: the last click shows, nothing dies meanwhile, and at the end counts what is stored. */
    @Test
    fun `whether a hut slaughters shows the last click, lets nothing die while it is on its way, and ends as it is stored`() {
        val home = colony()
        fun bits(number: Int) = (0..2).map { number shr it and 1 == 1 }
        for (wasOn in listOf(false, true)) for (clicks in (0..7).map(::bits)) for (works in (0..7).map(::bits)) {
            val hut = Building(UUID.randomUUID(), home.id, "cowhands_hut", 1, home.centre, Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
            val other = hut.copy(id = UUID.randomUUID())
            val left = works.toMutableList()
            val storage = object : MemoryStorage(home) {
                override fun letSlaughter(building: UUID, on: Boolean) {
                    if (!left.removeFirst()) throw PassingStorageException(RuntimeException("planned"))
                    super.letSlaughter(building, on)
                }
            }
            storage.buildings += listOf(hut, other)
            if (!wasOn) storage.noSlaughter += hut.id
            val row = "on: $wasOn, clicks $clicks, stored $works"
            val answers = mutableListOf<StoreResult>()
            service(storage) {
                assertEquals(listOf(wasOn, wasOn), listOf(it.slaughtersIn(hut), it.maySlaughterIn(hut)), row)
                for (on in clicks) {
                    it.letSlaughter(hut, on, answers::add)
                    assertEquals(on, it.slaughtersIn(hut), row)
                    assertFalse(it.maySlaughterIn(hut), row)
                }
                repeat(3) { index ->
                    assertFalse(it.maySlaughterIn(hut), "$row, before answer $index")
                    checkNotNull(serverWork.poll(10, TimeUnit.SECONDS)) { "nothing came back" }.run()
                }
                assertEquals(works.map { if (it) StoreResult.STORED else StoreResult.FAILED }, answers, row)
                // What was stored last counts; without any it is as it was.
                val ends = clicks.zip(works).lastOrNull { (_, works) -> works }?.first ?: wasOn
                assertEquals(listOf(ends, ends, ends), listOf(it.slaughtersIn(hut), it.maySlaughterIn(hut), hut.id !in storage.noSlaughter), row)
                assertTrue(it.slaughtersIn(other) && it.maySlaughterIn(other), row)
            }
        }
    }

    @Test
    fun `a storage that is unusable for them is unusable for the colonies too`() {
        val storage = FailingStorage(colony())
        storage.failure = UnusableStorageException("damaged")
        assertThrows(UnusableStorageException::class.java) { service(storage) { } }
    }
}
