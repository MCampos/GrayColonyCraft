package graycolonycraft.skill

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.PassingStorageException
import graycolonycraft.colony.building
import graycolonycraft.colony.colony
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.logging.Logger

/** A farmer, a home, and what comes of its work. */
class LearningTest {
    private class SkillStorage : MemoryStorage() {
        override val allAlike = false

        @Volatile
        var isFull = false

        /** What came with each write: how many lives, and how many skills. */
        val writes = LinkedBlockingQueue<Pair<Int, Int>>()

        override fun update(lives: Map<UUID, Life>, skills: Map<UUID, Skills>) {
            if (isFull) throw PassingStorageException(java.io.IOException("full"))
            super.update(lives, skills)
            writes += lives.size to skills.size
        }
    }

    private val home = colony()
    private val storage = SkillStorage()
    private val serverWork = LinkedBlockingQueue<Runnable>()
    private val farm = finished("farm", level = 1)
    private val residence = finished("residence", level = 1)
    private val people = Colonist.firstOf(home)
    private val farmer = people[1]
    private var service: ColonyService? = null

    /** Everything at level 5, without Intelligence, and the gift and the weakness where no farmer learns. */
    private val plain = Skills(Skill.entries.associateWith { pointsAt(5) } + (Skill.INTELLIGENCE to 0.0), Skill.CREATIVITY, Skill.INTELLIGENCE)

    private fun finished(type: String, level: Int): Building = building(home, type).copy(level = level, state = BuildingState.FINISHED)

    private fun begin(residence: Building? = this.residence, food: Double = 20.0): ColonyService {
        storage.stored += home
        storage.colonists += people
        storage.buildings += listOfNotNull(farm, residence)
        people.forEach { storage.skills[it.id] = plain }
        storage.lives[farmer.id] = Life("farmer", farm.id, residence?.id, food)
        return start()
    }

    private fun start() = ColonyService(storage, serverWork::add, Logger.getAnonymousLogger().apply { useParentHandlers = false }).also {
        service = it
        storage.writes.clear()
    }

    @AfterEach
    fun stop() {
        service?.close()
    }

    private fun ColonyService.gained(skill: Skill = Skill.STAMINA) = skills.of(farmer).points.getValue(skill) - plain.points.getValue(skill)

    @Test
    fun `what is done teaches at once, more with a hut and a home, and as often as it was done`() {
        val service = begin()
        // Intelligence begins at 1.
        val each = Act.CROP_HARVESTED.points * 1.2 * 1.01
        service.skills.learns(farmer, Act.CROP_HARVESTED)
        assertEquals(each, service.gained(), 1e-9)
        service.skills.learns(farmer, Act.CROP_HARVESTED, times = 3)
        assertEquals(4 * each, service.gained(), 1e-9)
        assertEquals(2 * each, service.gained(Skill.ATHLETICS), 1e-9)
    }

    @Test
    fun `nobody learns without work, with an empty stomach or for nothing`() {
        val service = begin(food = 0.0)
        service.skills.learns(farmer, Act.CROP_HARVESTED)
        service.change(farmer) { it.copy(food = 5.0) }
        service.skills.learns(farmer, Act.CROP_HARVESTED, times = 0)
        service.skills.learns(farmer, Act.CROP_HARVESTED, times = -4)
        service.skills.learns(people[2], Act.CROP_HARVESTED)
        service.skills.learns(Colonist(UUID.randomUUID(), home.id, "Zoe", Instant.EPOCH), Act.CROP_HARVESTED)
        assertTrue(people.all { service.skills.of(it) == plain })
        service.skills.learns(farmer, Act.CROP_HARVESTED)
        assertTrue(service.gained() > 0)
    }

    @Test
    fun `without a home nobody gets beyond level 10, and in one of the last level there is no limit`() {
        val service = begin(residence = null)
        service.skills.learns(farmer, Act.CROP_HARVESTED, times = 1_000_000)
        assertEquals(10 to 10, service.skills.levelOf(farmer, Skill.STAMINA) to service.skills.limitOf(farmer))
        service.close()
        storage.buildings += residence.copy(level = 5)
        storage.lives[farmer.id] = Life("farmer", farm.id, residence.id)
        val later = start()
        assertEquals(TOP_LEVEL, later.skills.limitOf(farmer))
        later.skills.learns(farmer, Act.CROP_HARVESTED, times = 10_000_000)
        assertEquals(TOP_LEVEL, later.skills.levelOf(farmer, Skill.STAMINA))
    }

    @Test
    fun `what is learnt waits and goes with the hunger in one write`() {
        val service = begin()
        repeat(50) { service.skills.learns(farmer, Act.CROP_HARVESTED) }
        assertNull(storage.writes.poll(200, TimeUnit.MILLISECONDS))
        assertTrue(service.hasUnsavedSkills)
        service.change(farmer) { it.copy(food = 19.0) }
        assertEquals(1 to 1, storage.writes.poll(10, TimeUnit.SECONDS))
        assertEquals(service.skills.of(farmer), storage.skills[farmer.id])
        assertFalse(service.hasUnsavedSkills)
    }

    @Test
    fun `what was learnt last is stored when the server stops`() {
        val service = begin()
        service.skills.learns(farmer, Act.CROP_HARVESTED)
        val last = service.skills.of(farmer)
        service.close()
        assertEquals(last, storage.skills[farmer.id])
        assertEquals(last, start().skills.of(farmer))
    }

    @Test
    fun `what could not be stored is stored later, with what came after it`() {
        val service = begin()
        storage.isFull = true
        service.skills.learns(farmer, Act.CROP_HARVESTED)
        service.saveSkills()
        val end = System.nanoTime() + 10_000_000_000
        while (service.skillsSaved == 0 && System.nanoTime() < end) Thread.sleep(1)
        storage.isFull = false
        service.skills.learns(farmer, Act.CROP_HARVESTED)
        service.close()
        assertEquals(service.skills.of(farmer), storage.skills[farmer.id])
        assertEquals(2 * Act.CROP_HARVESTED.points * 1.2 * 1.01, service.gained(), 1e-9)
    }

    @Test
    fun `whoever has no skills yet gets some at the start, and keeps them`() {
        storage.stored += home
        storage.colonists += people
        storage.buildings += farm
        storage.lives[farmer.id] = Life("farmer", farm.id)
        storage.hadWork[farmer.id] = farm.id.toString()
        val first = start()
        val begun = people.map(first.skills::of)
        assertEquals(20, first.skills.levelOf(farmer, Skill.STAMINA))
        assertEquals(farm.id.toString(), first.skills.of(farmer).hadWork)
        // It became the builder just now, and had no work before.
        assertTrue(Skill.entries.all { first.skills.levelOf(people[0], it) in 1..9 })
        first.close()
        assertEquals(begun, people.map(start().skills::of))
    }

    @Test
    fun `a new one has skills as soon as it is there, and they go with it`() {
        val service = begin()
        var new: Colonist? = null
        service.settle(home, child = true) { new = it }
        serverWork.poll(10, TimeUnit.SECONDS)!!.run()
        assertTrue(Skill.entries.any { service.skills.levelOf(new!!, it) > 1 })
        val before = service.skills.of(new!!).points.getValue(Skill.INTELLIGENCE)
        service.skills.teach(new!!, Skill.INTELLIGENCE, 5.0)
        assertTrue(service.skills.of(new!!).points.getValue(Skill.INTELLIGENCE) > before)
        val grown = people[0]
        val known = service.skills.of(grown)
        service.skills.teach(grown, Skill.INTELLIGENCE, 5.0)
        assertEquals(known, service.skills.of(grown))
        service.lose(new!!) {}
        serverWork.poll(10, TimeUnit.SECONDS)!!.run()
        service.close()
        assertFalse(storage.skills.containsKey(new!!.id))
        assertEquals(1, service.skills.levelOf(new!!, Skill.FOCUS))
    }
}
