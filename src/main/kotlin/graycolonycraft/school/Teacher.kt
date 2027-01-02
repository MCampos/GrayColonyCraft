package graycolonycraft.school

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Cell
import graycolonycraft.building.Rooms
import graycolonycraft.building.canStandAt
import graycolonycraft.building.designs.SCHOOL_LECTERN
import graycolonycraft.building.designs.SCHOOL_TEACHER
import graycolonycraft.building.some
import graycolonycraft.feature.Labourer
import graycolonycraft.feature.Waits
import graycolonycraft.feature.Workshop
import graycolonycraft.skill.Act
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import kotlin.random.Random

/**
 * Who teaches in a School. By day it stands at the lectern, and goes from there to the desk of one pupil after another and to the bookshelves. The lesson counts
 * only while it does that, see [Classroom.taughtAt]. Server thread only.
 */
internal class Teacher(at: Workshop, private val classes: Classes) : Labourer(at) {
    /** Where it stands for a while: at the block [cell] of the building. [pupil] is the one whose desk that is. */
    private class Stop(val cell: Cell, val ticks: Int, val pupil: Pupil? = null)

    private var stop: Stop? = null

    /** Until when it stays at its [stop]. Null: it is on the way there. */
    private var until: Int? = null

    /** It has been at the lectern or at a desk since it began. On the way from one to the next the lesson goes on. */
    private var hasBegun = false
    private var learntAt = 0
    private val book by lazy(LazyThreadSafetyMode.NONE) { ItemStack.of(Material.BOOK) }

    override var doing = "the teacher goes to the School"
        private set

    override fun work(world: World, owner: Player) {
        val building = at.building
        val room = classes.roomOf(building) ?: throw Waits("the School opens in a moment", ticks = Classes.LOOK, brief = "No lesson now")
        room.closed?.let { throw Waits(it.words, brief = it.brief) }
        if (room.pupils.isEmpty()) throw Waits("there are no children to teach", brief = "No pupils")
        val now = classes.now
        val present = room.present(now)
        doing = if (present.isEmpty()) "the teacher waits for the children" else "the teacher teaches ${some(present.size, "child", "children")}"
        if (hasBegun) room.taughtAt = now
        val goal = stop?.takeIf { now < (until ?: Int.MAX_VALUE) && (it.pupil == null || it.pupil in present) } ?: next(present).also {
            stop = it
            until = null
        }
        val block = building.site.at(goal.cell)
        val isThere = if (goal.cell == SCHOOL_LECTERN) isAt(world, block) { building.site.at(SCHOOL_TEACHER).takeIf(world::canStandAt) } else isAt(world, block, building)
        if (!isThere) return
        if (until == null) {
            until = now + goal.ticks
            hasBegun = true
            seenWith(book)
        }
        room.taughtAt = now
        show(world, goal, present)
        // Once for each step of a lesson, however many children have heard it.
        if (room.hasTaught && now - learntAt >= Classes.STEP) {
            room.hasTaught = false
            learntAt = now
            learns(Act.LESSON_GIVEN)
        }
        pause(A_LOOK)
    }

    private fun next(present: List<Pupil>): Stop {
        val building = at.building
        val lectern = Stop(SCHOOL_LECTERN, AT_LECTERN)
        // From everywhere else it comes back to the lectern first.
        if (present.isEmpty() || classes.hasRemains(building) || stop.let { it == null || it.cell != SCHOOL_LECTERN }) return lectern
        if (Random.nextInt(SHELF) == 0) shelvesOf(building.design).randomOrNull()?.let { return Stop(it, AT_SHELF) }
        val pupil = present.random()
        // The desk is right before the chair.
        return Stop(Classes.seatsOf(building)[pupil.seat].chair + Cell(-1, 0, 0), AT_DESK, pupil)
    }

    private fun shelvesOf(design: Blueprint?): List<Cell> =
        design?.parts.orEmpty().filterValues { it.block == "bookshelf" }.keys.filter { Rooms.of(design!!).placesAt(it).isNotEmpty() }

    /** It looks at who it talks to, and moves its arm now and then. */
    private fun show(world: World, goal: Stop, present: List<Pupil>) {
        val site = at.building.site
        val pupil = goal.pupil ?: present.randomOrNull().takeIf { goal.cell == SCHOOL_LECTERN }
        val sight = site.at(pupil?.let { Classes.seatsOf(at.building)[it.seat].place } ?: goal.cell)
        if (present.isNotEmpty() && Random.nextInt(SWING) == 0) swingAt(world, sight) else turnTo(world, sight)
    }

    override fun waits(why: Waits): Boolean {
        stop = null
        until = null
        hasBegun = false
        return super.waits(why)
    }

    private companion object {
        // In ticks.
        const val A_LOOK = 30
        const val AT_LECTERN = 400
        const val AT_DESK = 200
        const val AT_SHELF = 120

        // One of so many times.
        const val SHELF = 4
        const val SWING = 3
    }
}
