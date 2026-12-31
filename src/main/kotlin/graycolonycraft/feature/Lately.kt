package graycolonycraft.feature

/** Remembers for so many [ticks] what a worker has learnt by, so that the same thing done again and again teaches nothing. */
internal class Lately<T>(private val ticks: Int) {
    private val until = HashMap<T, Int>()

    /** Whether [what] was not there in the last [ticks] before [now]. From now on it is. */
    fun isNew(what: T, now: Int): Boolean {
        until.values.removeIf { it <= now }
        return until.putIfAbsent(what, now + ticks) == null
    }

    fun forget(what: T) {
        until -= what
    }
}
