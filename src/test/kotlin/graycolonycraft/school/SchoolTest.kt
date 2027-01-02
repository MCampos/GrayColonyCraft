package graycolonycraft.school

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Job
import graycolonycraft.building.designs.SCHOOL_LECTERN
import graycolonycraft.building.designs.SCHOOL_LEVELS
import graycolonycraft.building.designs.schoolSeats
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.PassingStorageException
import graycolonycraft.colony.Rank
import graycolonycraft.colony.Right
import graycolonycraft.colony.Settings
import graycolonycraft.colony.StoreResult
import graycolonycraft.composter.HutsWorld
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.growth.CHILDHOOD
import graycolonycraft.growth.GrowthFeature
import graycolonycraft.skill.Skill
import graycolonycraft.skill.Skills
import graycolonycraft.skill.levelAt
import graycolonycraft.skill.pointsAt
import graycolonycraft.skill.workFactorAt
import org.bukkit.Location
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.entity.PlayerMock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Children, a teacher and one School or more. It is always noon, unless a test says otherwise. */
internal class SchoolTest : HutsWorld() {
    private lateinit var school: Building
    private var clock = 6000L

    /** In this building nothing can be stored. */
    @Volatile
    private var refuses: UUID? = null

    /** Nothing is stored in a building before this is open. */
    @Volatile
    private var gate = CountDownLatch(0)

    override val storage = object : MemoryStorage() {
        override fun setInBuilding(building: UUID, name: String, value: Int?) {
            gate.await(20, TimeUnit.SECONDS)
            if (building == refuses && value != null) throw PassingStorageException(RuntimeException("planned"))
            super.setInBuilding(building, name, value)
        }
    }

    override val stands = SCHOOL_LEVELS.flatMap { it.parts.values }.map { it.block }.toSet()

    override fun features(shared: Shared): List<Running> = listOfNotNull(SchoolFeature.start(shared), GrowthFeature.start(shared))

    private fun newSchool(x: Int = 0, level: Int = 1, z: Int = 30, teacher: Boolean = true): Building = building("school", x, z, level).also { new ->
        if (teacher) worker(new, "teacher")
    }

    private fun child(age: Int = 0, home: Building? = null, intelligence: Int = 5): Colonist {
        val born = Instant.ofEpochSecond(1_000_000L + storage.colonists.size)
        val who = Colonist(UUID.randomUUID(), colony.id, "Kid${storage.colonists.size}", born)
        storage.colonists += who
        storage.lives[who.id] = Life(home = home?.id, childSince = born.minusSeconds(60L * age))
        storage.skills[who.id] = Skills(mapOf(Skill.INTELLIGENCE to pointsAt(intelligence)), Skill.STRENGTH, Skill.AGILITY)
        return who
    }

    private fun starts() = begin()

    /** The clock of this world goes on whatever its rules say, so it is set back again and again. */
    private fun passes(ticks: Int) {
        for (some in List(ticks / 1000) { 1000 } + ticks % 1000) {
            world.time = clock
            ticks(some)
        }
    }

    private fun pupilsIn(of: Building) = service.settingsIn(of).filterKeys { it.startsWith(Settings.PUPIL) }.mapKeys { it.key.removePrefix(Settings.PUPIL) }
    private fun goesTo(of: Building, who: Colonist) = who.id.toString() in pupilsIn(of)
    private fun isAtSchool(who: Colonist) = shared.people.personOf(who)!!.calledAway == "is at school"
    private fun at(who: Colonist): Location? = shared.people.personOf(who)?.body?.location
    private fun points(who: Colonist) = service.skills.of(who).points[Skill.INTELLIGENCE] ?: 0.0
    private fun levelOf(who: Colonist) = service.skills.levelOf(who, Skill.INTELLIGENCE)
    private fun lessonOf(of: Building = school) = shared.running.flatMap { it.menuOf(of) }.first().picture.words
    private fun about(who: Colonist) = shared.running.flatMap { it.about(who) }.filterNot { it.startsWith("Grows up") }
    private fun lacks(of: Building = school) = shared.running.sumOf { running -> running.runsShortOf(of) { count(of, it) }[Material.PAPER] ?: 0 }
    private fun messages() = generateSequence { player.nextComponentMessage() }.map(::plain).toList()

    /** In the middle of a block. */
    private fun middle(at: BlockPosition) = place(at).add(0.5, 0.0, 0.5)

    private fun learnsNothing(who: Colonist, ticks: Int = 2000) {
        passes(100)
        val before = points(who)
        passes(ticks)
        assertEquals(before, points(who))
    }

    // ---- Places

    @Test
    fun `each child gets the nearest School with a free place, two at level 1, and keeps it over a restart`() {
        val (near, far) = newSchool(0) to newSchool(30, level = 2)
        val home = building("residence", 0, -20)
        val children = List(5) { child(home = home) }
        starts()
        passes(60)
        assertEquals(2, pupilsIn(near).size)
        assertEquals(3, pupilsIn(far).size)
        assertEquals(listOf(5, 105), pupilsIn(near).values.sorted())
        val before = children.associate { who -> who.id to listOf(near, far).filter { goesTo(it, who) } }
        assertTrue(before.values.all { it.size == 1 })
        again()
        passes(60)
        assertEquals(before, children.associate { who -> who.id to listOf(near, far).filter { goesTo(it, who) } })
    }

    @Test
    fun `who finds no free place plays, and reads so on its page`() {
        school = newSchool()
        val children = List(3) { child() }
        starts()
        passes(100)
        val last = children.single { !goesTo(school, it) }
        assertEquals(listOf("Does not go to school: no place is free"), about(last))
        assertFalse(isAtSchool(last))
        assertTrue("No free place" in lessonOf())
        // The first one is gone for good, and its place is free at once.
        val first = children.first { it != last }
        service.lose(first) {}
        passes(20)
        until("the next one has the place") { goesTo(school, last) }
        assertFalse(goesTo(school, first))
    }

    @Test
    fun `what is stored for nobody, for a seat that is not there or twice is taken out`() {
        school = newSchool()
        val second = newSchool(30)
        val who = child()
        storage.setInBuilding(school.id, "pupil nobody", 5)
        storage.setInBuilding(school.id, "pupil ${UUID.randomUUID()}", 105)
        storage.setInBuilding(second.id, "pupil ${who.id}", 905)
        starts()
        passes(100)
        assertEquals(listOf(5), (pupilsIn(school) + pupilsIn(second)).values.toList())
        service.setIn(school, Settings.PUPIL + who.id, 7) {}
        service.setIn(second, Settings.PUPIL + who.id, 8) {}
        passes(100)
        assertEquals(1, pupilsIn(school).size + pupilsIn(second).size)
    }

    // ---- A lesson

    @Test
    fun `by day each child stands at its own place and learns, and the teacher goes about and learns too`() {
        school = newSchool(level = 2)
        val children = List(4) { child() }
        starts()
        val teacher = service.workerOf(school)!!
        val before = service.skills.of(teacher)
        passes(200)
        assertTrue(children.all(::isAtSchool))
        val seats = schoolSeats(2).map { middle(school.site.at(it.place)) }.toSet()
        assertEquals(seats, children.map { at(it)!! }.toSet())
        assertTrue("There is a lesson now" in lessonOf(), lessonOf())
        val places = HashSet<Location>()
        repeat(200) {
            passes(20)
            places += at(teacher)!!
        }
        assertTrue(places.size >= 3, "$places")
        assertTrue(places.none { it in seats })
        assertTrue(children.all { points(it) > pointsAt(5) })
        assertTrue(service.skills.of(teacher).levelOf(Skill.KNOWLEDGE) >= before.levelOf(Skill.KNOWLEDGE) && service.skills.of(teacher) != before)
        assertTrue(stateOf(school).startsWith("the teacher teaches 4 children"), stateOf(school))
        assertEquals("Goes to school: School", about(children.first()).first().substringBefore("."))
    }

    @Test
    fun `at level 5 ten children have places on both floors`() {
        school = newSchool(level = 5)
        val children = List(10) { child() }
        starts()
        passes(400)
        assertTrue(children.all(::isAtSchool))
        assertEquals(10, children.map { at(it)!! }.toSet().size)
        assertEquals(4, children.count { at(it)!!.blockY == school.corner.y + 4 })
        assertTrue("Pupils: 10 of 10" == shared.running.flatMap { it.menuOf(school) }.first().picture.title)
        val before = children.map(::points)
        passes(1000)
        assertTrue(children.map(::points).zip(before).all { (now, then) -> now > then })
    }

    @Test
    fun `nobody learns in the evening, without a teacher, when he is away, in a damaged School or while its owner is away, and the page says why`() {
        school = newSchool()
        val who = child()
        starts()
        passes(600)
        assertTrue(points(who) > pointsAt(5))
        fun isShut(why: String) {
            learnsNothing(who)
            assertFalse(isAtSchool(who), why)
            assertTrue("No lesson now: $why" in lessonOf(), lessonOf())
        }
        fun goesOn() {
            val before = points(who)
            passes(1000)
            assertTrue(points(who) > before && isAtSchool(who))
        }
        clock = 11600
        passes(40)
        assertTrue("No lesson now: school is over for today" in lessonOf())
        assertFalse(isAtSchool(who))
        clock = 15000
        isShut("school is over for today")
        clock = 1000
        goesOn()
        val lectern = world.getBlockAt(place(school.site.at(SCHOOL_LECTERN)))
        val was = lectern.blockData
        lectern.type = Material.AIR
        passes(200)
        isShut("the School is damaged")
        lectern.blockData = was
        passes(200)
        goesOn()
        val teacher = service.workerOf(school)!!
        service.change(teacher) { it.copy(job = null, workplace = null, childSince = Instant.now()) }
        isShut("the School has no teacher")
        service.change(teacher) { it.copy(job = "teacher", workplace = school.id, childSince = null) }
        goesOn()
        player.disconnect()
        learnsNothing(who)
        assertFalse(isAtSchool(who))
        player.reconnect()
        goesOn()
    }

    @Test
    fun `while the School gets its next level there is no lesson, the places stay, and then there are more`() {
        school = newSchool()
        val children = List(3) { child() }
        starts()
        passes(200)
        val before = pupilsIn(school)
        val now = service.buildingsOf(colony).first { it.id == school.id }
        storage.buildings.replaceAll { if (it.id == school.id) now.copy(level = 2, state = BuildingState.UNDER_CONSTRUCTION) else it }
        again()
        learnsNothing(children.first())
        assertTrue("No lesson now: the builder is at work on the School" in lessonOf(), lessonOf())
        assertEquals(before, pupilsIn(school))
        for ((cell, part) in now.copy(level = 2).blueprint!!.parts) world.getBlockAt(place(school.site.at(cell))).type = Material.matchMaterial(part.block)!!
        storage.buildings.replaceAll { if (it.id == school.id) now.copy(level = 2) else it }
        again()
        passes(200)
        assertEquals(before, pupilsIn(school).filterKeys { it in before })
        assertEquals(3, pupilsIn(school).size)
    }

    @Test
    fun `when a School has lost its teacher for a minute, its pupils go to another one and keep what they came with`() {
        school = newSchool()
        val other = newSchool(30)
        val who = child(intelligence = 7)
        starts()
        passes(100)
        assertTrue(goesTo(school, who))
        service.change(who) { it.copy(happiness = 6.0) }
        service.skills.set(who, Skills(mapOf(Skill.INTELLIGENCE to pointsAt(9)), Skill.STRENGTH, Skill.AGILITY))
        service.change(service.workerOf(school)!!) { it.copy(job = null, workplace = null, childSince = Instant.now()) }
        passes(600)
        assertTrue(goesTo(school, who))
        passes(700)
        until("it has gone to the other School") { goesTo(other, who) && !goesTo(school, who) }
        assertEquals(7, pupilsIn(other).getValue(who.id.toString()) % 100)
    }

    private fun losesItsTeacher(of: Building) = service.change(service.workerOf(of)!!) { it.copy(job = null, workplace = null, childSince = Instant.now()) }

    @Test
    fun `when the new place cannot be stored a pupil keeps the old one with what it came with, and goes later`() {
        school = newSchool()
        val other = newSchool(30, level = 2)
        val who = child(intelligence = 7)
        starts()
        passes(100)
        assertTrue(goesTo(school, who))
        refuses = other.id
        losesItsTeacher(school)
        passes(3000)
        assertEquals(7, pupilsIn(school).getValue(who.id.toString()) % 100)
        // It may count for a moment, until storing it has failed.
        assertTrue(storage.loadBuildingSettings()[other.id].orEmpty().isEmpty())
        refuses = null
        passes(200)
        until("it has gone to the other School") { goesTo(other, who) && !goesTo(school, who) }
        assertEquals(7, pupilsIn(other).getValue(who.id.toString()) % 100)
    }

    @Test
    fun `while the new places are still being stored no old one goes, and no seat is given out twice`() {
        school = newSchool()
        val other = newSchool(30, level = 3)
        val children = listOf(child(intelligence = 7), child(intelligence = 8))
        starts()
        passes(100)
        assertTrue(children.all { goesTo(school, it) })
        gate = CountDownLatch(1)
        losesItsTeacher(school)
        passes(1400)
        assertTrue(children.all { goesTo(school, it) && goesTo(other, it) })
        passes(200)
        assertTrue(children.all { goesTo(school, it) && goesTo(other, it) })
        gate.countDown()
        until("both have gone") { children.all { goesTo(other, it) && !goesTo(school, it) } }
        passes(200)
        val places = children.map { pupilsIn(other).getValue(it.id.toString()) }
        assertEquals(listOf(7, 8), places.map { it % 100 })
        val seats = pupilsIn(other).values.map { it / 100 }
        assertEquals(seats.distinct(), seats)
    }

    // ---- The School goes, or goes somewhere else

    @Test
    fun `when the School moves with pupils in it, they keep their places and have the lesson at the new one`() {
        school = newSchool()
        val children = List(2) { child(intelligence = 6) }
        starts()
        passes(200)
        assertTrue(children.all(::isAtSchool))
        val before = pupilsIn(school)
        val old = service.buildingsOf(colony).single { it.id == school.id }
        // The new place stands already, and the old one is in use until everything is there.
        val site = BlockPosition(old.corner.world, 30, 70, 30)
        val new = Building(UUID.randomUUID(), colony.id, "school", 1, site, old.look, BuildingState.FINISHED, Instant.now(), replaces = old.id)
        for ((cell, part) in new.blueprint!!.parts.filterValues { it.block in stands }) world.getBlockAt(place(new.site.at(cell))).type = Material.matchMaterial(part.block)!!
        service.add(new) {}
        passes(100)
        assertTrue("the School is moving" in lessonOf(), lessonOf())
        assertEquals(before, pupilsIn(school))
        var result: StoreResult? = null
        service.changeOver(new, Instant.now()) { result = it }
        until("it has moved") { result != null }
        assertEquals(StoreResult.STORED, result)
        val now = service.buildingsOf(colony).single { it.id == school.id }
        assertEquals(site, now.corner)
        shared.running.forEach { it.hasMoved(old, now) }
        passes(1500)
        assertEquals(before, pupilsIn(now))
        for (who in children) {
            assertTrue(isAtSchool(who), lessonOf())
            assertTrue(at(who)!!.distance(middle(now.site.at(schoolSeats(1).first().place))) < 12, "${at(who)}")
        }
        val was = points(children.first())
        passes(1000)
        assertTrue(points(children.first()) > was)
    }

    @Test
    fun `when the School is taken down with pupils in it they play, and get a place again at the next one`() {
        school = newSchool()
        worker(hut, "builder")
        val children = List(2) { child(intelligence = 6) }
        starts()
        passes(200)
        assertTrue(children.all(::isAtSchool))
        var result: StoreResult? = null
        service.remove(service.buildingsOf(colony).single { it.id == school.id }) { result = it }
        until("it is gone") { result != null }
        passes(100)
        assertTrue(children.none(::isAtSchool))
        assertTrue(children.all { about(it).isEmpty() })
        learnsNothing(children.first())
        val next = Building(UUID.randomUUID(), colony.id, "school", 1, school.corner, school.look, BuildingState.UNDER_CONSTRUCTION, Instant.now())
        service.add(next) {}
        passes(20)
        service.finish(next)
        passes(600)
        assertTrue(children.all { goesTo(next, it) })
    }

    // ---- Who may do what

    private fun gives(rank: Rank): PlayerMock {
        val other = server.addPlayer()
        var result: StoreResult? = null
        service.friends.give(colony, other.uniqueId, other.name, rank) { result = it }
        until("the rank is stored") { result != null }
        return other
    }

    @Test
    fun `an officer switches the paper, a friend cannot, and who clicked reads that it could not be saved`() {
        school = newSchool()
        starts()
        val (officer, friend) = gives(Rank.OFFICER) to gives(Rank.FRIEND)
        fun click(by: PlayerMock) = button(school, "Use paper").click!!(by).also { passes(20) }
        fun PlayerMock.read() = generateSequence { nextComponentMessage() }.map(::plain).toList()
        fun isOn() = service.settingIn(school, Settings.USE_PAPER) != 0
        for (one in listOf(player, officer, friend)) one.read()
        click(friend)
        assertTrue(isOn())
        assertEquals(listOf("This is no longer your colony."), friend.read())
        click(officer)
        until("it is stored") { storage.loadBuildingSettings()[school.id]?.get(Settings.USE_PAPER) == 0 }
        assertFalse(isOn())
        assertEquals(emptyList<String>(), officer.read())
        refuses = school.id
        officer.openInventory(server.createInventory(null, 9))
        click(officer)
        until("it has failed") { !isOn() }
        assertEquals(listOf("That could not be saved, so nothing has changed. Please try again later."), officer.read())
        assertEquals(emptyList<String>(), player.read())
        // In the menus the click itself asks for the right.
        assertEquals(Right.MANAGE, button(school, "Use paper").right)
        refuses = null
        val who = child()
        again()
        passes(100)
        assertTrue(goesTo(school, who))
        assertEquals(Right.DOORS, button(school, "Pupils: 1 of 2").right)
    }

    @Test
    fun `with only an officer there the children get places and learn, and with only a friend they do not`() {
        school = newSchool()
        val who = child()
        starts()
        val friend = gives(Rank.FRIEND)
        val officer = gives(Rank.OFFICER)
        // So that nobody has a place yet.
        service.setIn(school, Settings.PUPIL + who.id, null) {}
        player.disconnect()
        officer.disconnect()
        passes(400)
        assertTrue(friend.isOnline)
        assertFalse(goesTo(school, who))
        officer.reconnect()
        passes(200)
        assertTrue(goesTo(school, who))
        val was = points(who)
        passes(1000)
        assertTrue(points(who) > was)
    }

    // ---- Paper

    @Test
    fun `one sheet lasts a child five minutes and it learns half as much again, and without the switch nobody takes any`() {
        school = newSchool()
        val who = child(intelligence = 1)
        starts()
        passes(100)
        fun gained(ticks: Int): Double {
            val before = points(who)
            passes(ticks)
            return points(who) - before
        }
        assertEquals(16, lacks())
        assertEquals(16, shared.running.sumOf { it.keeps(school, Material.PAPER) })
        assertTrue(shared.running.flatMap { it.requests(colony) }.none { it.item == "paper" })
        val plain = gained(2000)
        put(school, Material.PAPER, 9)
        assertEquals(0, lacks())
        passes(400)
        assertEquals(8, count(school, Material.PAPER))
        // It knows more already, so it is a little more than that.
        assertTrue(gained(2000) / plain in 1.45..1.65)
        passes(3400)
        assertEquals(8, count(school, Material.PAPER))
        passes(1000)
        assertEquals(7, count(school, Material.PAPER))
        assertEquals(9, lacks())
        button(school, "Use paper").click!!(player)
        passes(7000)
        assertEquals(7, count(school, Material.PAPER))
        assertEquals(0, lacks() + shared.running.sumOf { it.keeps(school, Material.PAPER) })
        assertTrue(button(school, "Use paper").picture.words.startsWith("OFF"))
        again()
        assertTrue(button(school, "Use paper").picture.words.startsWith("OFF"))
        val stranger = server.addPlayer()
        button(school, "Use paper").click!!(stranger)
        assertEquals("This is no longer your colony.", plain(stranger.nextComponentMessage()!!))
    }

    // ---- The end of it

    @Test
    fun `who grows up gives its place to the next one, and its owner reads once what it has learnt`() {
        school = newSchool()
        val who = child(age = CHILDHOOD - 11, intelligence = 1)
        val (second, third) = child() to child()
        starts()
        passes(100)
        assertEquals(listOf(true, true, false), listOf(who, second, third).map { goesTo(school, it) })
        passes(11 * 1200)
        val told = messages()
        val now = levelOf(who)
        assertTrue(now > 2)
        assertEquals(1, told.count { who.name in it }, "$told")
        assertTrue(told.any { it.startsWith("${who.name} has grown up and ") && it.endsWith(". At school, Intelligence rose from 1 to $now.") }, "$told")
        assertFalse(goesTo(school, who))
        assertTrue(goesTo(school, third))
        assertFalse(isAtSchool(who))
        assertEquals(emptyList<String>(), about(who))
    }

    @Test
    fun `when nothing can be stored nobody gets a place, and nothing else happens`() {
        school = newSchool()
        val who = child()
        starts()
        service.close()
        passes(600)
        assertFalse(isAtSchool(who))
    }

    @Test
    fun `the pages have no empty line and none that is too long, and there is nothing of it without a School`() {
        school = newSchool(level = 5)
        repeat(10) { child() }
        starts()
        passes(300)
        for (one in shared.running.flatMap { it.menuOf(school) }) assertTrue(one.picture.lore()!!.map(::plain).all { it.length in 1..40 }, one.picture.words)
        shared.running.flatMap { it.menuOf(school) }.first().click!!(player)
        assertEquals(10, pictures.size)
        assertTrue(pictures.all { "Came with Intelligence 5" in it.words && it.lore()!!.map(::plain).all { line -> line.length in 1..40 } })
        assertTrue(shared.running.flatMap { it.menuOf(hut) }.isEmpty())
        assertNull(shared.running.firstNotNullOfOrNull { it.stateOf(hut) })
    }

    @Test
    fun `a colony without a School has no lesson and nothing on the page of a child`() {
        val who = child()
        starts()
        passes(200)
        assertEquals(emptyList<String>(), about(who))
        assertFalse(isAtSchool(who))
    }

    @Test
    fun `a look at ten children costs little`() {
        school = newSchool(level = 5)
        val children = List(10) { child() }
        starts()
        passes(4000)
        val classes = Classes(shared)
        fun timed(what: String, work: () -> Unit) {
            repeat(2000) { work() }
            val start = System.nanoTime()
            repeat(2000) { work() }
            println("$what with ten pupils: ${(System.nanoTime() - start) / 2000 / 1000} microseconds")
        }
        timed("Who has which place, once a second", classes::look)
        val atSchool = shared.running.flatMap { it.activities }.single { it is AtSchool }
        val bodies = children.associateWith { shared.people.personOf(it)!!.body }
        timed("Whether they go there, once a second") { children.forEach { atSchool.wants(it, colony, world) } }
        timed("All of them at their places, once a second") { bodies.forEach { (who, body) -> atSchool.look(who, body, world) } }
        assertTrue(children.all(::isAtSchool))
    }

    // ---- How much it is

    /** A childhood of [minutes] of lessons, step by step as in the game. */
    private fun learnt(hut: Int, home: Int, knowledge: Int, paper: Boolean, minutes: Int, from: Int = 8): Int {
        var points = pointsAt(from)
        val top = if (home == 5) 99 else (home + 1) * 10
        repeat(minutes * 1200 / Classes.STEP) {
            val faster = (1 + (hut + home) / 10.0) * (1 + levelAt(points) / 100.0)
            points = minOf(pointsAt(top), points + Classes.pointsFor(workFactorAt(knowledge), paper) * faster)
        }
        return levelAt(points) - from
    }

    @Test
    fun `a whole childhood at a good School gives 10 to 15 levels, and at a poor one about a third of that`() {
        for (minutes in listOf(45, 60, 80)) {
            val good = learnt(5, 5, 40, true, minutes)
            val middling = learnt(3, 3, 20, true, minutes)
            val plain = learnt(3, 3, 20, false, minutes)
            val poor = learnt(1, 1, 5, false, minutes)
            println("$minutes minutes of lessons: good $good, middling $middling, without paper $plain, poor $poor")
            assertTrue(good in 10..15, "$good")
            assertTrue(poor in good / 4..(good + 1) / 2, "$good $poor")
            assertTrue(good > middling && middling > plain && plain > poor)
        }
    }

    @Test
    fun `it is a building like the others, with a job of its own`() {
        assertEquals(Job.TEACHER, SchoolFeature.workplaces.single().job)
        assertTrue("school" in Blueprints.all)
    }
}
