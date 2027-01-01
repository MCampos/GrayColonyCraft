package graycolonycraft.feature

import graycolonycraft.building.Body
import graycolonycraft.building.Landing
import graycolonycraft.building.Trip
import graycolonycraft.building.describe
import graycolonycraft.building.harmBeside
import graycolonycraft.building.putSafely
import graycolonycraft.building.safePlace
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import org.bukkit.GameRules
import org.bukkit.Location
import org.bukkit.World
import kotlin.math.abs
import kotlin.math.max

/** Something that a colonist does instead of its work. As soon as it [wants], the work stops after its step and goes on afterwards. */
internal interface Activity {
    /** As in "the lumberjack waits: the lumberjack sleeps". */
    val what: String

    /** The one with the higher number goes first. */
    val priority: Int

    /** Asked every second for each colonist. It must be quick and change nothing. */
    fun wants(who: Colonist, colony: Colony, world: World): Boolean

    /**
     * Every second while it is on and nobody works with the colonist. [body] is null while it is not in the world, for example because no
     * player is near. False: it does nothing with the body, and that walks about as in its free time.
     */
    fun look(who: Colonist, body: Body?, world: World): Boolean

    /** It is over, or one that goes first has come. Not at the end of the plugin: then the body goes too. */
    fun end(who: Colonist, body: Body?) = Unit

    /** The same for who wants to know what comes [next]: null when that is its work or its free time. */
    fun end(who: Colonist, body: Body?, next: Activity?) = end(who, body)

    /** Whether it is done behind a door. It is not for who is [Running.onDuty]. */
    val isInside: Boolean get() = false

    companion object {
        /** From a monster that has not hurt it yet. */
        const val FLEE = 250
        const val SLEEP = 200

        /** This one and all above it are not for who is [Running.onDuty]. */
        const val SHELTER = 150
        const val EAT = 100

        /** Who is hungry goes out to eat; who starves stays inside. */
        const val INSIDE = EAT - 1
    }
}

/** Which activity is on for whom. [activities] are those of all features. Server thread only. */
internal class Day(private val activities: () -> List<Activity>, private val failed: (Activity, Throwable) -> Unit) {
    /** Until when an activity that has thrown is left out for a colonist, in looks. */
    private val leftOut = HashMap<Pair<Activity, Colonist>, Int>()

    /**
     * What [who] does now instead of work, or null. Once in each look. Who is [onDuty] leaves out [Activity.SHELTER], all above it and all that is
     * [Activity.isInside]. Of two with the same priority the one inside goes first.
     */
    fun activityOf(who: Colonist, colony: Colony, world: World, onDuty: Boolean = false): Activity? {
        leftOut.entries.removeIf { (key, looks) -> key.second.id == who.id && looks <= 0 }
        leftOut.replaceAll { key, looks -> if (key.second.id == who.id) looks - 1 else looks }
        return activities().filter { !onDuty || (it.priority < Activity.SHELTER && !it.isInside) }
            .sortedWith(compareByDescending<Activity> { it.priority }.thenByDescending { it.isInside })
            .find { it to who !in leftOut && tried(it, who, false) { it.wants(who, colony, world) } }
    }

    /** [work] with [activity]; when that throws, [otherwise], and the activity is left out for this colonist for a while. */
    fun <T> tried(activity: Activity, who: Colonist, otherwise: T, work: () -> T): T = try {
        work()
    } catch (e: Exception) {
        leaveOut(activity, who, e, otherwise)
    } catch (e: LinkageError) {
        // Another version of Citizens than the one this was compiled against.
        leaveOut(activity, who, e, otherwise)
    }

    private fun <T> leaveOut(activity: Activity, who: Colonist, cause: Throwable, otherwise: T): T {
        leftOut[activity to who] = LOOKS
        failed(activity, cause)
        return otherwise
    }

    companion object {
        /** A minute. */
        const val LOOKS = 60

        /** When a player can sleep in clear weather, or in at most [soon] ticks. A world without a day has no night. */
        fun isNight(world: World, soon: Int = 0): Boolean {
            val before = if (soon > 0 && world.getGameRuleValue(GameRules.ADVANCE_TIME) != false) soon else 0
            return world.environment == World.Environment.NORMAL && world.time in 12542L - before..23459L
        }
    }
}

/** What came of a look at a [Way]. */
internal enum class Arrival { THERE, ON_THE_WAY, STUCK }

/**
 * The way of a body to [place], on foot as a [Trip] goes. Who is stuck is put there; [Arrival.STUCK] when that does not work either. Nobody is put
 * beside what hurts: then it is put near there, and tries the last bit on foot. Who is [hurried] does not try for long. Where nobody [mayBePut] it is
 * [Arrival.STUCK] as soon as the walk has failed: for who can do the same from another place.
 */
internal class Way(val place: Location, val hurried: Boolean = false, private val mayBePut: Boolean = true) {
    private var trip = Trip(place, hurried)

    /** Since it set off. */
    private var ticks = 0

    /** For how many ticks it has been put there. Null: it walks. */
    private var put: Int? = null
    private var landing = Landing()
    private var isNear = false

    /** Why it is [Arrival.STUCK], when something that hurts is to blame. */
    var whyNot: String? = null
        private set

    /** Call it again and again until it is there; [since] is how many ticks the last call is ago. */
    fun look(body: Body, since: Int): Arrival {
        val here = body.location ?: return Arrival.ON_THE_WAY
        ticks += since
        // First, so that it does not set off again in the air.
        if (here.world == place.world && landing.isAwaited(body, here, place, since)) return Arrival.ON_THE_WAY
        if (here.world == place.world && max(abs(here.x - place.x), abs(here.z - place.z)) < NEAR && abs(here.y - place.y) < 0.6 && !body.walking) {
            trip = Trip(place, hurried)
            ticks = 0
            put = null
            landing = Landing()
            isNear = false
            return Arrival.THERE
        }
        val before = put
        if (before == null && trip.goesOn(body, here, since)) return Arrival.ON_THE_WAY
        if (!mayBePut) return Arrival.STUCK
        if (before != null && before > GRACE && ticks > PATIENCE) return Arrival.STUCK
        if (body.putSafely(place)) {
            if (before == null) body.hasFailedToWalk(here, place)
            put = (before ?: 0) + since
            return Arrival.ON_THE_WAY
        }
        val near = if (isNear) null else place.safePlace()
        if (near == null) {
            whyNot = "there is no way to the workplace on foot, and nobody can appear there, because ${place.harmBeside()?.describe()} is right beside it"
            return Arrival.STUCK
        }
        isNear = true
        trip = Trip(place, hurried = true)
        if (body.putSafely(near)) body.hasFailedToWalk(here, near)
        return Arrival.ON_THE_WAY
    }

    private companion object {
        // In ticks. So long it is put there again and again at least, and so long it all takes before it is [Arrival.STUCK], also when the walk has ended
        // at once: who can leave this place alone for another one does that sooner.
        const val GRACE = 100
        const val PATIENCE = 460

        const val NEAR = 0.8
    }
}
