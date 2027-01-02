package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Claim
import graycolonycraft.herd.Pen
import graycolonycraft.home.Entrances
import graycolonycraft.home.Stand
import graycolonycraft.skill.Act
import graycolonycraft.skill.ToolLimit
import org.bukkit.Location
import org.bukkit.block.Block
import org.bukkit.World
import org.bukkit.entity.Animals
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import java.util.UUID
import java.util.logging.Level
import kotlin.math.abs
import kotlin.math.max

/**
 * The body of a builder in a world. It can go missing at any time: killed, removed by another plugin, or unloaded with
 * its chunk. Server thread only.
 */
interface Body {
    /** Where the feet are. Null while it is not in a world, also in the first ticks. */
    val location: Location?
    val walking: Boolean

    /** False while it falls. A walk can end in the air, above its place. */
    val onGround: Boolean get() = true

    /**
     * Sets off, away from any other goal. It may end anywhere: who wants to know looks at [walking] and [location]. [slowly] is for a
     * walk without a purpose: it ends about there, and rather goes around water.
     */
    fun walkTo(place: Location, slowly: Boolean = false)

    /**
     * Out of what hurts it, to [place], which is where that ends: this way alone may lead over more of it. Until it is out, [walkTo] does not send
     * it anywhere else.
     */
    fun leaveTo(place: Location) = walkTo(place)

    /** Where the way over the land to [place] ends: before the door, when it is behind one that somebody has to open. */
    fun frontOf(place: Location): Location = place

    /** The land on which it is to stay on its way to [place]: both it and [place] are on that, and it has gaps or corners that point inwards. Null: any way is as good. */
    fun landTo(place: Location): Claim? = null

    /** Whether it gets to [place] upstairs by a ladder. */
    fun climbsTo(place: Location): Boolean = false

    /** Whether it gets to [place] through the gate of a pen or a field, which it opens and shuts itself. */
    fun passesTo(place: Location): Boolean = false

    /** To [place], which is right behind [gate], a door or a gate in the land. It opens that and shuts it behind it, when nobody refuses it. */
    fun goThrough(gate: Block, place: Location) = walkTo(place)

    /** Whether it flees. Then it walks through water at once, and not only after a walk that has failed. */
    fun flees(yes: Boolean) = Unit

    /** So many times the usual speed it goes from its next walk on, but not when it only strolls. */
    fun hurries(times: Double) = Unit

    /** Stops and is at [place] at once, whatever is there: see [putSafely]. */
    fun putAt(place: Location)

    /** For the log: it was at [from] and is put to [to] now, because it did not get there on foot. */
    fun hasFailedToWalk(from: Location, to: Location) = Unit

    /** Turns to [block] and swings its arm. */
    fun workAt(block: Location)

    /** Above its head from now on. It stays where it is, but stops. */
    fun rename(name: String)

    /** Lies in the bed at [bed], as a player does, until [getUp]. It must be near. No player's night is changed by it. */
    fun sleepIn(bed: Location) = Unit

    /** Out of the bed. Nothing when it is in none. */
    fun getUp() = Unit

    /** What is seen in its hand; null: nothing. It is a picture only, and never drops. */
    fun hold(item: ItemStack?) = Unit

    /** What it has on, by the slots of a player's armour; a slot that is not in here is bare. Copies: they protect it, and never drop. */
    fun wear(armour: Map<EquipmentSlot, ItemStack>) = Unit

    /** Turns its head to [block] and keeps it there until it walks on or looks elsewhere. */
    fun lookAt(block: Location) = Unit

    /** Looks straight ahead again. */
    fun lookAhead() = Unit

    /** Stops and looks at [face], until [goOn] or until it is sent somewhere. Who lies in a bed stays as it is. Call it again when [face] has moved. */
    fun attend(face: Location) = Unit

    /** After [attend]: it walks on to where it was going, or looks where it looked before. */
    fun goOn() = Unit

    /** Whether it can be hurt. At first it cannot. */
    fun mayBeHurt(yes: Boolean) = Unit

    /** What the game sees of it. Null while it is not in a world. After [rename], and when its chunk was gone, it is another one. */
    val being: LivingEntity? get() = null

    /** Whether [entity] is what the game sees of it, also when that has just died and is no [being] any more. */
    fun isSeenAs(entity: Entity): Boolean = being == entity

    /** For how many ticks it is in the world as it is now: it has neither come, nor been put anywhere, nor got another [being]. */
    val settledFor: Int get() = Int.MAX_VALUE

    /** How large it is; 1.0 is a player. */
    fun resize(size: Double) = Unit

    /** For good, also when it is not in a world. */
    fun remove()
}

/**
 * A way over a block beside the place ends in the air: the body has arrived along x and z, and still sinks for some ticks. That is not a walk
 * that has failed. It is waited for [LIMIT] ticks at most, on one way.
 */
internal class Landing {
    private var waited = 0

    /** Whether [body], which is at [here], only has to come down to [place]. [since] is how many ticks the last call is ago. */
    fun isAwaited(body: Body, here: Location, place: Location, since: Int): Boolean {
        if (body.walking || body.onGround || waited >= LIMIT) return false
        if (max(abs(here.x - place.x), abs(here.z - place.z)) >= NEAR || here.y - place.y !in 0.0..HIGH) return false
        waited += since
        return true
    }

    private companion object {
        /** Enough for a block at 0.078 a tick, the first step of every fall. */
        const val LIMIT = 20
        const val NEAR = 0.8

        /** A block, and a little for a step up. */
        const val HIGH = 1.3
    }
}

/**
 * A builder that is seen: it walks to a place beside the site, from which the block can be reached, and answers there.
 * It always answers "yes" in the end while the place is loaded, when its [Trip] is stuck after [GRACE] at most, because a building
 * must not fail on a bad path. [person] is the colonist that does it; between two requests and after the job it is free.
 * [isInUse]: the building stands and only gets better, so the animals in its pen belong there. [limit] is which tools it may use now,
 * [lasting] how many times as long they last in its hands, and [learnt] hears what it has done. [builders] is whose body is that of another builder.
 * At a chest it stands where the [entrances] say: inside, when that building is finished.
 */
class WalkingBuilder internal constructor(
    private val plugin: Plugin,
    private val worldId: UUID,
    private val site: Site,
    private val blueprint: Blueprint,
    private val person: Person,
    override val hands: Hands? = null,
    private val isInUse: Boolean = false,
    private val limit: () -> ToolLimit = { ToolLimit.NONE },
    private val lasting: () -> Double = { 1.0 },
    private val builders: (LivingEntity) -> Body? = { null },
    private val entrances: () -> Entrances? = { null },
    private val learnt: (Act) -> Unit = {},
) : Builder {
    /** [site] with its [blueprint] is the building that [block] belongs to: the one that goes up, or the one with the chest. */
    private class Request(val block: BlockPosition, val site: Site, val blueprint: Blueprint, val house: Building? = null, val answer: (Boolean) -> Unit) {
        lateinit var place: BlockPosition

        /** The [place] is in the [house]. Nobody is put there: when it does not get there on foot, it does its work from outside. */
        var isInside = false
        var ticks = 0

        /** For how long there has been no body: now, and all in all. */
        var missing = 0
        var without = 0
        lateinit var trip: Trip

        /** Since when it is stuck, in [ticks], and whether it was put there. */
        var stuckAt: Int? = null
        var put = false

        /** For how long it has been put the last bit without getting there. */
        var settling = 0
        val landing = Landing()

        /** For how long it has been looking at the block. */
        var looking = 0

        /** For how many ticks it has been leading animals out of where the block comes, and where to, by their ids. */
        var leading = 0
        val led = HashMap<UUID, BlockPosition>()
    }

    /** Measured with the real NPC on flat ground: 1630 ticks for the 74 steps of the hut, before it took [TURN_TICKS] to look at the block. */
    override val ticksOnTheWay get() = 22 + TURN_TICKS
    override val remark get() = ""
    override val calledAway get() = person.calledAway
    override val isHeld get() = person.isHeld

    /** It gives up by itself, see [Trip]. */
    override val isOnItsWay get() = request != null
    override val speed get() = person.speed
    override val diggingSpeed get() = person.diggingSpeed
    override val toolLimit get() = limit()
    override val toolsLast get() = lasting()

    private val body: Body? get() = person.body
    private var request: Request? = null
    private var task: BukkitTask? = null

    /** The building goes up without a body from now on. */
    private var bodyless = false
    private var replaced = 0
    private var moves = 0
    private var fromAfar = 0

    override fun goTo(place: BlockPosition, answer: (Boolean) -> Unit) = begin(Request(place, site, blueprint, answer = answer))

    override fun goToChest(chest: BlockPosition, building: Building, answer: (Boolean) -> Unit) =
        begin(Request(chest, building.site, building.design!!, building, answer))

    private fun begin(new: Request) {
        val answer = new.answer
        close()
        // It is at another building of the colony. The first block of a building, when it was lost, goes up without waiting for the builder.
        if (bodyless || !person.work()) return answer(true)
        guarded {
            // The job has just looked: the world is there and the place is loaded.
            val world = checkNotNull(plugin.server.getWorld(worldId)) { "the world is gone" }
            val stand = placeFor(new, world)
            if (stand == null) {
                fromAfar++
                workFromAfar(world, new)
            } else {
                task = plugin.server.scheduler.runTaskTimer(plugin, Runnable(::look), 1, LOOK_TICKS.toLong())
                new.place = stand.place
                new.isInside = stand.isInside
                new.trip = Trip(stand.place.middle(world))
                request = new
            }
        }
        if (request == null) {
            person.rest()
            answer(true)
        }
    }

    override fun hold(tool: ItemStack?) {
        body?.hold(tool)
    }

    override fun learns(act: Act) = learnt(act)

    override fun putsAside(being: LivingEntity): Boolean {
        val world = plugin.server.getWorld(worldId)?.takeIf { it == being.world } ?: return false
        val other = builders(being)?.takeIf { it !== body } ?: return false
        return world.placeOutside(being, site, blueprint, emptyList())?.let { other.putSafely(it.middle(world)) } == true
    }

    override fun release() {
        close()
        body?.hold(null)
        val notes = listOfNotNull(
            "moved because it did not get there on foot: $moves".takeIf { moves > 0 },
            "blocks placed from afar because no place beside them was free: $fromAfar".takeIf { fromAfar > 0 },
            "replaced because it was gone: $replaced".takeIf { replaced > 0 },
        )
        if (notes.isNotEmpty()) plugin.logger.info("${describe()} in numbers: ${notes.joinToString("; ")}")
        person.leaveWork()
    }

    /** Every [LOOK_TICKS] while a request is open. */
    private fun look() {
        val now = request ?: return
        if (person.isHeld) return
        // An unloaded world or place makes the job wait. That is the job's business.
        val world = plugin.server.getWorld(worldId)?.takeIf { it.hasLoaded(now.site, now.blueprint) } ?: return
        var there = false
        guarded { there = isThere(now, world) }
        if (!there && !bodyless) return
        close()
        // Last, because the answer can end the job or bring the next request.
        now.answer(true)
    }

    private fun close() {
        if (request == null) return
        task?.cancel()
        request = null
        person.rest()
    }

    private fun isThere(now: Request, world: World): Boolean {
        now.ticks += LOOK_TICKS
        if (now.stuckAt?.let { now.ticks > it + GRACE } == true) {
            goOnWithoutBody("it neither walked nor could be moved to ${now.place.run { "$x, $y, $z" }}", null)
            return false
        }
        if (now.isInside && now.stuckAt != null) {
            entrances()?.hasFailed(now.house!!)
            now.stuckAt = null
            now.without = 0
            return isElsewhere(now, world)
        }
        if (if (now.isInside) entrances()?.isStillGood(world, now.place, now.house!!) != true else !world.canStandAt(now.place)) {
            // Somebody has built there meanwhile, or taken the ground away.
            if (isElsewhere(now, world)) return true
        }
        val place = now.place.middle(world)
        val body = body
        val here = body?.location?.takeIf { it.world == world }
        if (body == null || here == null) {
            now.missing += LOOK_TICKS
            now.without += LOOK_TICKS
            if (now.without > LIMIT && now.stuckAt == null) now.stuckAt = now.ticks
            if (body != null && now.missing <= APPEAR_TICKS) return false
            // Nobody appears beside what hurts either.
            if (replaceBody(now, world)) return false
            fromAfar++
            return true
        }
        now.missing = 0
        val away = max(abs(here.x - place.x), abs(here.z - place.z))
        val level = abs(here.y - place.y) < 0.6
        val near = level && away < NEARLY_THERE
        // Nobody is put beside what hurts, not for the last bit either. Then it works from where it has come on foot, if that is out of the site.
        val hurts = near && world.harmBeside(now.place) != null
        val arrived = level && away < (if (now.isInside) NEARLY_THERE else THERE) || hurts && site.isBeside(blueprint, here.x, here.z, HALF_WIDTH)
        when {
            // First, so that it is not put down for the last bit, and does not set off again in the air.
            now.landing.isAwaited(body, here, place, LOOK_TICKS) -> Unit
            // Not while it walks: that may be the way to a place it has lost, and lead on through the site.
            arrived && !body.walking -> {
                now.settling = 0
                val block = now.block.middle(world).add(0.0, 0.5, 0.0)
                if (now.looking == 0) body.lookAt(block)
                now.looking += LOOK_TICKS
                // It has to turn its head first.
                if (now.looking <= TURN_TICKS || leadsOut(now, world)) return false
                body.workAt(block)
                return true
            }
            // Walking ends somewhere in the block. The last bit is a small step to its middle, and out of the site.
            near && !hurts -> {
                now.settling += LOOK_TICKS
                if (now.settling > GRACE) goOnWithoutBody("it could not be moved the last bit to ${now.place.run { "$x, $y, $z" }}", null)
                else body.putSafely(place)
            }
            // It may still walk to where it wanted to go before.
            now.stuckAt == null && now.trip.goesOn(body, here, LOOK_TICKS) -> Unit
            now.isInside -> now.stuckAt = now.ticks
            else -> {
                if (now.stuckAt == null) now.stuckAt = now.ticks
                if (!body.putSafely(place)) {
                    fromAfar++
                    workFromAfar(world, now)
                    return true
                }
                if (!now.put) {
                    moves++
                    body.hasFailedToWalk(here, place)
                }
                now.put = true
            }
        }
        return false
    }

    /**
     * Leads the animals away that stand where the block comes, to the nearest free ground outside the box. Who has not gone after [LEAD_TICKS], or
     * finds no way, is put there. Who is in the pen of an animal hut in use goes to a free place in it, and with none it stays. False: nobody is led any more. Who is still in the way then has to stay, and the job waits for it.
     */
    private fun leadsOut(now: Request, world: World): Boolean {
        if (now.leading > LEAD_TICKS) return false
        val step = blueprint.steps.find { site.at(it.cell) == now.block }
        // Without a step it is at the ground.
        val inTheWay = world.animalsIn(step?.parts?.keys?.map(site::at) ?: listOf(now.block))
        if (inTheWay.isEmpty()) return false
        now.leading += LOOK_TICKS
        // This is not its way.
        now.stuckAt = now.stuckAt?.plus(LOOK_TICKS)
        val last = now.leading > LEAD_TICKS
        val pen = if (isInUse) Pen.of(blueprint) else null
        for (animal in inTheWay) {
            if (!last && animal.uniqueId in now.led) continue
            val taken = now.led.filterKeys { it != animal.uniqueId }.values
            val belongs = pen?.holds(site, animal.location, fence = true) == true
            val place = (if (belongs) world.placeInside(animal, pen.placesAt(site), taken) else world.placeOutside(animal, site, blueprint, taken)) ?: continue
            val path = animal.pathfinder.findPath(place.middle(world))
                ?.takeIf { path -> path.canReachFinalPoint() && world.isSafe(path.points.map { it.position(now.block.world) }, animal) }
            // It only leans in from outside. Without a way there may be a fence between, and it is where it belongs.
            if (path == null && animal.location.let { site.isBeside(blueprint, it.x, it.z, 0.0) }) continue
            now.led[animal.uniqueId] = place
            if (last || path == null || !animal.pathfinder.moveTo(path, 1.0)) putAt(animal, place.middle(world))
        }
        return now.led.isNotEmpty()
    }

    private fun putAt(animal: Animals, place: Location) {
        animal.pathfinder.stopPathfinding()
        animal.fallDistance = 0f
        animal.teleport(place.apply { yaw = animal.location.yaw })
    }

    private fun placeFor(now: Request, world: World): Stand? {
        val from = body?.location?.position(now.block.world)
        if (now.house != null) entrances()?.let { return it.standFor(world, now.block, now.house, from, body) }
        return world.placeFor(now.block, now.site, now.blueprint, from)?.let { Stand(it, isInside = false) }
    }

    /** It goes to another place for the same block. True: there is none, and it does it from where it is. */
    private fun isElsewhere(now: Request, world: World): Boolean {
        val other = placeFor(now, world)
        if (other == null) {
            fromAfar++
            workFromAfar(world, now)
            return true
        }
        now.place = other.place
        now.isInside = other.isInside
        now.trip.goal = other.place.middle(world)
        now.stuckAt = null
        now.put = false
        now.settling = 0
        now.looking = 0
        return false
    }

    /** False: beside the site there is no place for a new one where nothing hurts. */
    private fun replaceBody(now: Request, world: World): Boolean {
        now.missing = 0
        if (body != null) replaced++
        val start = now.place.takeIf { now.stuckAt != null && world.harmBeside(it) == null } ?: world.placeToAppear(now.place, now.site, now.blueprint)
        if (world.harmBeside(start) != null) {
            person.vanish()
            return false
        }
        if (!person.appear(start.middle(world))) goOnWithoutBody("Citizens does not run any more", null)
        return true
    }

    private fun workFromAfar(world: World, now: Request) {
        val body = body ?: return
        val here = body.location ?: return
        if (here.world == world && site.isBeside(blueprint, here.x, here.z, HALF_WIDTH) && !isIn(now.block, here)) {
            // It may still be on its way, and the way may lead through the site.
            body.putAt(here)
            body.workAt(now.block.middle(world).add(0.0, 0.5, 0.0))
        } else {
            // On its way through the site when the last place was lost, or in the hollow that is filled. It would be built in.
            person.vanish()
        }
    }

    /** Whether a body at [here] has a part in [block]. */
    private fun isIn(block: BlockPosition, here: Location) = max(abs(here.x - block.x - 0.5), abs(here.z - block.z - 0.5)) < 0.5 + HALF_WIDTH &&
        here.y < block.y + 1 && here.y + HEIGHT > block.y

    private fun goOnWithoutBody(reason: String, cause: Throwable?) {
        bodyless = true
        plugin.logger.log(Level.WARNING, "${describe()} is gone, and the ${blueprint.name} goes up without it: $reason", cause)
        try {
            person.vanish()
        } catch (e: Exception) {
            plugin.logger.log(Level.WARNING, "${describe()} could not be removed", e)
        }
    }

    /** Whatever goes wrong with the body, the building goes on. */
    private fun guarded(work: () -> Unit) {
        try {
            work()
        } catch (e: Exception) {
            goOnWithoutBody("an error", e)
        } catch (e: LinkageError) {
            // Another version of Citizens than the one this was compiled against.
            goOnWithoutBody("this version of Citizens does not fit", e)
        }
    }

    private fun describe() = site.at(Cell(0, 0, 0)).run { "The builder of the ${blueprint.name} at $x, $y, $z in $world" }

    private fun BlockPosition.middle(world: World) = Location(world, x + 0.5, y.toDouble(), z + 0.5)

    private fun Location.position(world: String) = BlockPosition(world, blockX, blockY, blockZ)

    private companion object {
        const val LOOK_TICKS = 2

        /** It turns its head by 40 degrees in each tick (Citizens, RotationTrait). */
        const val TURN_TICKS = 4

        /** So long an animal may walk out of the way: 4 seconds. */
        const val LEAD_TICKS = 80

        /** So long it may have no body before it comes at its place: 15 seconds. */
        const val LIMIT = 300

        /** Then it is given up: 3 seconds more. */
        const val GRACE = 60

        /** Then a missing body is replaced: 2 seconds. A new one needs a few ticks to appear. */
        const val APPEAR_TICKS = 40

        // From the middle of the place, along x or z. A body is 0.6 wide, so at 0.15 it does not touch the site.
        const val THERE = 0.15
        const val NEARLY_THERE = 0.8
        const val HALF_WIDTH = 0.3
        const val HEIGHT = 1.8
    }
}
