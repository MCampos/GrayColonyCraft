package graycolonycraft.school

import graycolonycraft.building.Body
import graycolonycraft.building.designs.SCHOOL_LECTERN
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.feature.Activity
import graycolonycraft.feature.Arrival
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Way
import graycolonycraft.home.isRoom
import org.bukkit.Location
import org.bukkit.World

/**
 * A child goes to its place in the School, stands still there and looks at the teacher, as long as there is a lesson. Everything else goes first: a meal, the night,
 * bad weather and danger. Nobody is put into the School: who does not get there on foot plays and tries it again later. Server thread only.
 */
internal class AtSchool(private val shared: Shared, private val classes: Classes) : Activity {
    override val what = "is at school"
    override val priority = Activity.INSIDE / 2

    override fun wants(who: Colonist, colony: Colony, world: World): Boolean {
        val pupil = classes.pupil(who.id) ?: return false
        val now = classes.now
        return now >= pupil.staysAwayUntil && pupil.room.isOpen(now)
    }

    override fun look(who: Colonist, body: Body?, world: World): Boolean {
        val pupil = classes.pupil(who.id) ?: return false
        val colony = shared.colonies.all().find { it.id == who.colony } ?: return false
        val school = classes.schoolOf(pupil, colony)?.takeIf { it.corner.world == world.key.toString() } ?: return false
        if (body?.location == null) {
            // Nobody sees it, and it learns nothing. When it comes back it sets off again.
            pupil.way = null
            return false
        }
        val place = school.site.at(Classes.seatsOf(school)[pupil.seat].place)
        val way = pupil.way ?: Way(middle(world, place), mayBePut = false).also { pupil.way = it }
        // Damage closes the School, see [Classes]. What is left at the old place of one that has moved does not.
        if (!world.isRoom(place)) return staysAway(pupil)
        when (way.look(body, Classes.LOOK)) {
            Arrival.ON_THE_WAY -> return true
            Arrival.STUCK -> return staysAway(pupil)
            Arrival.THERE -> Unit
        }
        val now = classes.now
        pupil.seenAt = now
        val isTaught = pupil.room.isTeaching(now)
        val teacher = if (isTaught) shared.colonies.workerOf(school)?.let(shared.people::personOf)?.body?.location?.takeIf { it.world == world } else null
        body.lookAt(teacher?.add(0.0, EYES, 0.0) ?: middle(world, school.site.at(SCHOOL_LECTERN)).add(0.0, 0.5, 0.0))
        if (isTaught) classes.learns(who, pupil, school, world, Classes.LOOK)
        return true
    }

    /** Something is in the way. */
    private fun staysAway(pupil: Pupil): Boolean {
        pupil.way = null
        pupil.staysAwayUntil = classes.now + AWAY
        return false
    }

    override fun end(who: Colonist, body: Body?) {
        classes.pupil(who.id)?.way = null
        body?.lookAhead()
    }

    private fun middle(world: World, place: BlockPosition) = Location(world, place.x + 0.5, place.y.toDouble(), place.z + 0.5)

    private companion object {
        /** A minute, in ticks. */
        const val AWAY = 1200
        const val EYES = 1.5
    }
}
