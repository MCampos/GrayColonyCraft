package graycolonycraft.school

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.designs.SchoolSeat
import graycolonycraft.building.designs.schoolSeats
import graycolonycraft.building.hasLoaded
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Settings
import graycolonycraft.colony.StoreResult
import graycolonycraft.colony.runnerOf
import graycolonycraft.feature.Day
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Way
import graycolonycraft.feature.whyPaused
import graycolonycraft.mine.workingLevel
import graycolonycraft.repair.damageOf
import graycolonycraft.skill.Skill
import org.bukkit.Material
import org.bukkit.World
import java.util.UUID

/** Why there is no lesson, as in "the School is damaged", and the same for one line of a sign. */
internal class Closed(val words: String, val brief: String)

/** A child with a place of its own in a [room]. */
internal class Pupil(val id: UUID, val room: Classroom, val seat: Int, val began: Int) {
    var way: Way? = null

    /** The tick in which it was last seen at its place. */
    var seenAt: Int? = null

    /** It has not got to its place, and does not try again before this tick. */
    var staysAwayUntil = 0

    /** For how long it has learnt since it got the last points, and for how many times more its sheet of paper lasts. */
    var ticks = 0
    var sheet = 0
}

/** One School that is in use. */
internal class Classroom(val id: UUID) {
    val pupils = LinkedHashMap<UUID, Pupil>()

    /** Null: nothing is in the way of a lesson. */
    var closed: Closed? = Closed("the day has just begun", "No lesson now")

    /** The tick in which the teacher was last seen teaching. */
    var taughtAt: Int? = null

    /** Somebody has learnt something, and the teacher has not had his share of it yet. */
    var hasTaught = false

    /** Since which tick nobody has the job here. Null: somebody has it. */
    var emptySince: Int? = null
    var missing = 0
    var countAt = 0

    fun isTeaching(now: Int) = closed == null && taughtAt.let { it != null && now - it <= Classes.TEACHES }

    /** The children stay a while when the teacher goes to eat something: often he is back in a moment. */
    fun isOpen(now: Int) = closed == null && taughtAt.let { it != null && now - it <= Classes.PATIENCE }

    fun present(now: Int): List<Pupil> = pupils.values.filter { pupil -> pupil.seenAt.let { it != null && now - it <= 2 * Classes.LOOK } }
}

/**
 * Who goes to which School, and what is learnt there. Each child of a colony gets a place at the nearest School that has one, and keeps it. That is stored as a setting
 * of this building, with the Intelligence that the child came with: so it is there after a restart, and gone with the building. Server thread only.
 */
internal class Classes(private val shared: Shared) {
    private val colonies = shared.colonies
    private val server = shared.plugin.server

    /** By the id of the building. */
    private val rooms = HashMap<UUID, Classroom>()

    /** By the id of the child. */
    private var pupils: Map<UUID, Pupil> = emptyMap()

    /** Something could not be stored, so that nothing is before this tick. */
    private var writesAgainAt = 0

    /** Children whose new place is being stored. Until that is done they have two, neither is taken out, and nobody else gets one. */
    private val moving = HashSet<UUID>()

    val now: Int get() = server.currentTick

    init {
        server.scheduler.runTaskTimer(shared.plugin, Runnable(::look), LOOK.toLong(), LOOK.toLong())
    }

    fun pupil(who: UUID): Pupil? = pupils[who]
    fun roomOf(school: Building): Classroom? = rooms[school.id]
    fun pupilsIn(school: Building): Collection<Pupil> = rooms[school.id]?.pupils?.values.orEmpty()
    fun schoolOf(pupil: Pupil, colony: Colony): Building? = colonies.buildingsOf(colony).find { it.id == pupil.room.id }
    fun schoolsIn(colony: Colony): List<Building> = colonies.buildingsOf(colony).filter { it.type == SchoolFeature.TYPE && it.isInUse }

    /** Paper is a switch that is on at first. */
    fun usesPaper(school: Building): Boolean = school.type == SchoolFeature.TYPE && colonies.settingIn(school, Settings.USE_PAPER) != 0

    /** At another place all ways are others. The children keep their places. */
    fun forget(school: Building) {
        rooms.remove(school.id)?.let { room -> pupils = pupils.filterValues { it.room !== room } }
    }

    // ---- Once a second

    internal fun look() {
        val there = HashSet<UUID>()
        val all = HashMap<UUID, Pupil>()
        for (colony in colonies.all()) {
            val schools = schoolsIn(colony).ifEmpty { continue }.sortedBy { it.createdAt }
            schools.forEach { there += it.id }
            val children = colonies.colonistsOf(colony).filter { colonies.lifeOf(it).childSince != null }
            val places = seated(schools, children.mapTo(HashSet()) { it.id })
            for (school in schools) look(colony, school, places.filterValues { it.school.id == school.id }, all)
            if (colonies.runnerOf(colony, server) != null) giveOut(colony, schools, children, places)
        }
        rooms.keys.retainAll(there)
        pupils = all
    }

    private class Place(val school: Building, val seat: Int, val began: Int) {
        val value get() = seat * A_SEAT + began
    }

    /** Who has which place, by what is stored. What is no longer right is taken out. */
    private fun seated(schools: List<Building>, children: Set<UUID>): Map<UUID, Place> {
        val places = LinkedHashMap<UUID, Place>()
        for (school in schools) {
            val taken = HashSet<Int>()
            for ((name, value) in colonies.settingsIn(school)) {
                if (!name.startsWith(Settings.PUPIL)) continue
                val id = runCatching { UUID.fromString(name.removePrefix(Settings.PUPIL)) }.getOrNull()
                if (id in places && id in moving) continue
                val seat = value / A_SEAT
                if (id == null || id !in children || id in places || seat !in seatsOf(school).indices || !taken.add(seat)) store(school, name, null)
                else places[id] = Place(school, seat, value % A_SEAT)
            }
        }
        return places
    }

    private fun look(colony: Colony, school: Building, places: Map<UUID, Place>, all: MutableMap<UUID, Pupil>) {
        val room = rooms.getOrPut(school.id) { Classroom(school.id) }
        room.pupils.keys.retainAll(places.keys)
        for ((id, place) in places) {
            val pupil = room.pupils[id]?.takeIf { it.seat == place.seat } ?: Pupil(id, room, place.seat, place.began).also { room.pupils[id] = it }
            all[id] = pupil
        }
        room.emptySince = if (colonies.workerOf(school) == null) room.emptySince ?: now else null
        room.closed = whyClosed(colony, school, room)
        if (room.closed != null) room.taughtAt = null
    }

    private fun whyClosed(colony: Colony, school: Building, room: Classroom): Closed? {
        server.whyPaused(colonies, colony, school)?.let { return Closed(it, "Paused") }
        if (school.state != BuildingState.FINISHED) return Closed("the builder is at work on the School", "Builder at work")
        // What is left at the old place after the move is in nobody's way.
        if (colonies.otherPlaceOf(school)?.let { it.state != BuildingState.TAKEN_DOWN } == true) return Closed("the School is moving", "School is moving")
        if (room.emptySince != null) return Closed("the School has no teacher", "No teacher")
        val world = worldOf(school) ?: return Closed("the world of the School is not loaded", "Paused")
        if (Day.isNight(world, EVENING)) return Closed("school is over for today", "No school now")
        if (now >= room.countAt) {
            room.countAt = now + COUNT
            room.missing = school.design?.let { world.damageOf(school.site, it.steps).blocks } ?: 0
        }
        return if (room.missing > 0) Closed("the School is damaged", "School is damaged") else null
    }

    /** A place for each child that has none, and another one for who waits in vain for a teacher. */
    private fun giveOut(colony: Colony, schools: List<Building>, children: List<Colonist>, places: Map<UUID, Place>) {
        if (children.isEmpty() || moving.isNotEmpty() || now < writesAgainAt || !colonies.canWrite()) return
        val able = schools.filter { rooms[it.id]?.emptySince == null }.ifEmpty { return }
        val free = able.associateWithTo(LinkedHashMap()) { school -> seatsOf(school).indices.toMutableList().apply { removeAll(places.values.filter { it.school.id == school.id }.map { it.seat }.toSet()) } }
        for (child in children) {
            val has = places[child.id]
            if (has != null && rooms[has.school.id]?.emptySince.let { it == null || now - it < WITHOUT_TEACHER }) continue
            val home = colonies.lifeOf(child).home?.let { id -> colonies.buildingsOf(colony).find { it.id == id } }?.corner ?: colony.centre
            val (school, seats) = free.filterValues { it.isNotEmpty() }.minByOrNull { (one, _) -> one.corner.run { square(x - home.x) + square(z - home.z) } } ?: return
            val began = has?.began ?: colonies.skills.levelOf(child, Skill.INTELLIGENCE)
            val value = Place(school, seats.removeFirst(), began).value
            if (has == null) store(school, nameOf(child.id), value)
            else {
                // The old place goes only when the new one is stored: with both gone nobody would know with what the child came.
                moving += child.id
                store(school, nameOf(child.id), value) { isStored ->
                    moving -= child.id
                    if (isStored && colonies.settingIn(school, nameOf(child.id)) != null) store(has.school, nameOf(child.id), null)
                }
            }
        }
    }

    /** It has moved, and something still stands at its old place. Until that is gone nobody chooses a place to work inside, see [graycolonycraft.home.Entrances]. */
    fun hasRemains(school: Building): Boolean = colonies.otherPlaceOf(school) != null

    private fun worldOf(school: Building) = server.worlds.find { it.key.toString() == school.corner.world }

    private fun square(n: Int) = n.toLong() * n

    private fun nameOf(child: UUID) = Settings.PUPIL + child

    private fun store(school: Building, name: String, value: Int?, done: (isStored: Boolean) -> Unit = {}) {
        if (now < writesAgainAt || !colonies.canWrite()) return done(false)
        colonies.setIn(school, name, value) {
            if (it != StoreResult.STORED) writesAgainAt = now + AGAIN
            done(it == StoreResult.STORED)
        }
    }

    // ---- What is learnt

    /** [who] has been at its place for so many [ticks] of a lesson in [school], which is in [world]. */
    fun learns(who: Colonist, pupil: Pupil, school: Building, world: World, ticks: Int) {
        pupil.ticks += ticks
        if (pupil.ticks < STEP) return
        pupil.ticks = 0
        if (pupil.sheet == 0 && usesPaper(school) && takesSheet(world, school)) pupil.sheet = STEPS_A_SHEET
        val pace = colonies.workerOf(school)?.let(shared.people::personOf)?.speed ?: 1.0
        colonies.skills.teach(who, Skill.INTELLIGENCE, pointsFor(pace, hasPaper = pupil.sheet > 0), school.workingLevel)
        if (pupil.sheet > 0) pupil.sheet--
        pupil.room.hasTaught = true
    }

    /** Null: nobody can look now. */
    fun paperIn(school: Building): Int? {
        val world = worldOf(school) ?: return null
        if (school.design?.let { world.hasLoaded(school.site, it) } != true) return null
        return shared.stores.containersOf(world, school).sumOf { it.count(PAPER) }
    }

    private fun takesSheet(world: World, school: Building): Boolean =
        shared.stores.containersOf(world, school).find { it.count(PAPER) > 0 }?.take(PAPER) == true

    fun farewell(who: Colonist): String? {
        val colony = colonies.all().find { it.id == who.colony } ?: return null
        val (school, value) = schoolsIn(colony).firstNotNullOfOrNull { school -> colonies.settingIn(school, nameOf(who.id))?.let { school to it } } ?: return null
        store(school, nameOf(who.id), null)
        val (from, to) = value % A_SEAT to colonies.skills.levelOf(who, Skill.INTELLIGENCE)
        return if (to > from) "At school, Intelligence rose from $from to $to." else null
    }

    companion object {
        private val PAPER = Material.PAPER.key.key

        /** So much paper lies ready in a School. */
        const val STOCK = 16

        // In ticks.
        const val LOOK = 20
        const val TEACHES = 60
        const val PATIENCE = 600
        private const val COUNT = 200
        private const val AGAIN = 200
        private const val WITHOUT_TEACHER = 1200

        /** So long before the night school is over, so that everybody is at home in time. */
        const val EVENING = 1000

        /** A pupil gets points each time it has been in a lesson for so long. */
        const val STEP = 400

        /** One sheet of paper lasts for five minutes of lessons. */
        const val STEPS_A_SHEET = 15

        /** In a minute of a lesson, with a teacher who works at the usual speed. What makes everybody learn faster comes on top of it, see [graycolonycraft.skill.Learning.teach]. */
        private const val A_MINUTE = 3.5
        private const val WITH_PAPER = 1.5

        /** What one [STEP] is worth with a teacher of this [pace]. */
        fun pointsFor(pace: Double, hasPaper: Boolean): Double = A_MINUTE * STEP / 1200 * pace * if (hasPaper) WITH_PAPER else 1.0

        /** Of what is stored for a pupil the last two digits are the level, and those before it are the seat. */
        private const val A_SEAT = 100

        fun seatsOf(school: Building): List<SchoolSeat> = schoolSeats(school.workingLevel)
    }
}
