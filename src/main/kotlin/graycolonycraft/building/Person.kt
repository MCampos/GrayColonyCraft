package graycolonycraft.building

import org.bukkit.Bukkit
import org.bukkit.Location

/**
 * One colonist as it is seen: its body, if it has one, and whether a builder moves it just now. A [WalkingBuilder] works with it,
 * and in between it is free to walk about. [newBody] makes a body at a place, or null when there can be none now. Server thread only.
 */
class Person(private val newBody: (Location) -> Body?) {
    var body: Body? = null
        private set

    /** Somebody works with it just now. */
    var atWork = false
        private set
    private var looksAtRest = REST_LOOKS

    /** How fast it works: 1.0 is the usual, twice as much takes half as long. */
    var speed = 1.0
        set(value) {
            field = value.coerceIn(0.1, 4.0)
        }

    /** The same for a builder who takes blocks away. */
    var diggingSpeed = 1.0
        set(value) {
            field = value.coerceIn(0.1, 4.0)
        }

    /** How fast it walks: never slower than usual, and not so fast that it misses a door. */
    var walkingSpeed = 1.0
        set(value) {
            val new = value.coerceIn(1.0, 1.3)
            if (new == field) return
            field = new
            body?.hurries(new)
        }

    /** What it does instead of work, as in "sleeps". Who works with it finishes the step, lets go, and does not begin another. */
    var calledAway: String? = null

    /**
     * Somebody has its attention. Whoever works with it, and what it does by itself, leaves everything as it is meanwhile: no step, no walk, and no
     * patience that runs out. This is the one thing that all of them ask.
     */
    var isHeld = false
        private set

    /** It stands still and looks at [face] until [goOn]. Call it again when that has moved. */
    fun attend(face: Location) {
        isHeld = true
        body?.attend(face)
    }

    /** It goes on with what it did before [attend]. */
    fun goOn() {
        if (!isHeld) return
        isHeld = false
        body?.goOn()
    }

    /** The tick in which the last body went. */
    private var gone = -GAP

    /**
     * At [place], in a new body. The old one is removed first: it may only be unloaded, and would come back with its chunk. Then the new one is
     * not there yet: who asks looks again, and asks again. When something right beside [place] hurts, it is at the nearest place where nothing does,
     * and without one there is no body either. False when there can be none.
     */
    fun appear(place: Location): Boolean {
        vanish()
        if (Bukkit.getCurrentTick() - gone < GAP) return true
        body = newBody(place.orSafePlace() ?: return true)?.also { if (walkingSpeed != 1.0) it.hurries(walkingSpeed) }
        return body != null
    }

    fun vanish() {
        isHeld = false
        val last = body ?: return
        body = null
        gone = Bukkit.getCurrentTick()
        last.remove()
    }

    /** From now on only the builder that asked moves it, until [rest]. False when another one has it, or when it is [calledAway]. */
    fun work(): Boolean {
        if (atWork || calledAway != null) return false
        atWork = true
        return true
    }

    /** The next step may come at once, so it stays where it is for a while. */
    fun rest() {
        atWork = false
        looksAtRest = 0
    }

    /** The job is over. Not when another one has it already. */
    fun leaveWork() {
        if (!atWork) looksAtRest = REST_LOOKS
    }

    /** Whether it may walk about. Asked once in each look at the colonists. */
    fun isFree(): Boolean {
        if (atWork) return false
        if (looksAtRest < REST_LOOKS) looksAtRest++
        return looksAtRest >= REST_LOOKS
    }

    private companion object {
        /** 10 seconds. Longer than the job waits between two steps. */
        const val REST_LOOKS = 10

        /** In ticks. Citizens notices only in its next one that a body has gone, and writes an error when the same colonist has another before. */
        const val GAP = 2
    }
}
