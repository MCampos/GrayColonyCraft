package graycolonycraft.home

import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Cell
import graycolonycraft.building.Rooms
import graycolonycraft.building.blockAt
import graycolonycraft.building.harmBeside
import graycolonycraft.building.hasLoaded
import graycolonycraft.building.hasSightOf
import graycolonycraft.building.holdsLiquid
import graycolonycraft.building.placeFor
import graycolonycraft.building.putSafely
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.ColonyService
import org.bukkit.Location
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.data.Openable
import org.bukkit.plugin.Plugin
import org.bukkit.util.Vector
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/** Where somebody works, and whether that is a place of the building itself. Else it is the ground beside it, as for a building that is not finished. */
internal class Stand(val place: BlockPosition, val isInside: Boolean)

/**
 * How colonists get into buildings and out again, and where they stand there. A body that is made by [guided] goes through the door whenever one is between it
 * and where it is sent: first before the door, which opens for it, and then on. So whoever sends it somewhere need not think of doors. Server thread only.
 *
 * It costs no search: where to stand is worked out once for each design, see [Rooms], and in the world only these few places are looked at.
 */
internal class Entrances(private val plugin: Plugin, private val colonies: ColonyService, private val doors: Doors) {
    /** What does not change about a building while it stands there as it is. */
    private class Known(val house: House) {
        val rooms = Rooms.of(house.design)
        private val site = house.building.site
        val cells: Map<BlockPosition, Cell> = house.design.cells.associateBy(site::at)
        val behindDoor: Set<BlockPosition> = rooms.behindDoor.mapTo(HashSet(), site::at)

        fun isInside(place: BlockPosition) = place in behindDoor

        /** On which floor upstairs a place is. Those on the ground are not here. */
        val upstairs: Map<BlockPosition, Int> = rooms.floors.withIndex().drop(1).flatMap { (floor, cells) -> cells.map { site.at(it) to floor } }.toMap()

        fun at(cell: Cell) = site.at(cell)

        fun rungs(world: World, ladder: Rooms.Ladder, from: Rooms.Landing, to: Rooms.Landing): Rungs {
            val behind = ladder.facing?.let { Cell(-it.dx, 0, -it.dz) } ?: Cell(ladder.bottom.x - to.cell.x, 0, ladder.bottom.z - to.cell.z)
            val (one, two) = site.at(ladder.bottom) to site.at(ladder.bottom + behind)
            return Rungs(world, { y -> one.copy(y = y) }, site.at(from.cell), site.at(to.cell), Vector(two.x - one.x, 0, two.z - one.z))
        }

        fun rungs(world: World, hop: Rooms.Hop) = rungs(world, hop.ladder, hop.from, hop.to)

        /** Whether all ladders from the floor [from] to the floor [to] can be used. */
        fun leadsTo(world: World, from: Int, to: Int): Boolean {
            var at = from
            while (at != to) {
                val hop = rooms.hop(at, to) ?: return false
                if (!rungs(world, hop).isWhole()) return false
                at = hop.to.floor
            }
            return true
        }
    }

    /** Where somebody is in a building: on which [floor], and on which [ladder], if he is on one. */
    private class Spot(val known: Known, val floor: Int, val ladder: Rooms.Ladder?) {
        val isUp get() = floor > 0 || ladder != null
    }

    /** What somebody does first on a way. Null for both: straight on. */
    internal class First(val by: Location? = null, val climb: Climb? = null, val down: Location? = null)

    private class Passage(val known: Known, val isIn: Boolean, var since: Int)

    private class Taken(val place: BlockPosition, val since: Int)

    /** By the id of the building. */
    private val known = HashMap<UUID, Known>()

    /** Who is on the way through a door. */
    private val passages = HashMap<Body, Passage>()

    /** Who has chosen which place last. */
    private val taken = HashMap<Body, Taken>()

    /** Into which building nobody could get on foot, and until when nobody tries it again. */
    private val shut = HashMap<UUID, Int>()

    /** Why somebody has worked from outside although there is a place inside, and how often, for the log. */
    private val fromOutside = LinkedHashMap<String, Int>()
    private var inside = 0

    init {
        plugin.server.scheduler.runTaskTimer(plugin, Runnable(::look), LOOK_TICKS, LOOK_TICKS)
        plugin.server.scheduler.runTaskTimer(plugin, Runnable(::goOn), Climb.TICKS, Climb.TICKS)
        plugin.server.scheduler.runTaskTimer(plugin, Runnable(::write), LOG_TICKS, LOG_TICKS)
        plugin.server.scheduler.runTaskTimer(plugin, Runnable(::tidyUp), TIDY_TICKS, TIDY_TICKS)
    }

    private val now get() = plugin.server.currentTick

    private fun all(): List<Building> = colonies.all().flatMap(colonies::buildingsOf)

    /** What stood somewhere at the begin of this tick: for the walks, of which there can be many in one. */
    private var nearby = emptyList<Building>()
    private var nearbyAt = -1

    private fun allOfThisTick(): List<Building> {
        if (nearbyAt != now) {
            nearby = all()
            nearbyAt = now
        }
        return nearby
    }

    /** Nothing stays of buildings that are gone, nor of bodies. */
    private fun tidyUp() {
        val there = all().mapTo(HashSet()) { it.id }
        known.keys.retainAll(there)
        shut.entries.removeIf { (id, until) -> id !in there || until <= now }
        forgetWhoLeft()
    }

    /** For the tests: how many buildings and how many bodies it remembers. */
    internal val remembered: Pair<Int, Int> get() = known.size to taken.size

    /** Null: this version does not know its design. */
    private fun knownOf(building: Building): Known? {
        val design = homeDesignOf(building) ?: building.design ?: return null
        return known[building.id]?.takeIf { it.house.design === design && it.house.building.isAtPlaceOf(building) }
            ?: Known(House(building, design)).also { known[building.id] = it }
    }

    /** Where in a building [place] is: behind its door, upstairs, or on a ladder. Null: outside. */
    private fun around(place: Location): Spot? {
        val world = place.world.key.toString()
        val at = BlockPosition(world, place.blockX, floor(place.y + SUNK).toInt(), place.blockZ)
        return allOfThisTick().filter { it.corner.world == world && abs(it.corner.x - at.x) <= LARGEST && abs(it.corner.z - at.z) <= LARGEST }
            .firstNotNullOfOrNull { building -> knownOf(building)?.let { spotIn(it, at, place.y) }?.takeIf { it.known.house.isLoaded(place.world) } }
    }

    private fun spotIn(known: Known, at: BlockPosition, y: Double): Spot? {
        // On a slab or a step the feet are in the block under the place.
        val floor = known.upstairs[at] ?: known.upstairs[at.copy(y = at.y + 1)]
        if (floor != null) return Spot(known, floor, null)
        val ladder = known.rooms.ladders.find { ladder ->
            val foot = known.at(ladder.bottom)
            foot.x == at.x && foot.z == at.z && at.y <= foot.y + ladder.top.y - ladder.bottom.y + 1 && y > foot.y + SUNK
        }
        return if (ladder != null) Spot(known, 0, ladder) else if (known.isInside(at)) Spot(known, 0, null) else null
    }

    // ---- Through the door

    /** [body] as one that finds its way through doors and over ladders. */
    fun guided(body: Body): Body = Guided(body) { this }

    /** Who is on a ladder or goes by way of something. */
    private val underway = LinkedHashSet<Guided>()

    internal fun follow(body: Guided) {
        underway += body
    }

    private fun goOn() {
        if (underway.isNotEmpty()) underway.toList().forEach { if (!it.goesOn()) underway -= it }
    }

    /**
     * What [body], which is at [here], does first on its way to [place]: it goes before the door that is between, as long as it is not near that, or to the
     * foot of a ladder, or it climbs. The door is opened as soon as it is near.
     */
    internal fun firstTo(body: Body, here: Location, place: Location): First {
        if (here.world != place.world) return First()
        val from = around(here)
        val to = around(place)
        val fromHouse = from?.takeUnless { it.isUp }?.known
        val toHouse = to?.known?.takeIf { it.house.hasDoor }
        // It has changed its mind, or is through.
        passages[body]?.takeUnless { it.known === if (it.isIn) toHouse else from?.known }?.let { passages.remove(body); doors.forget(body) }
        if (from != null && from.isUp) {
            val floor = if (to?.known === from.known) to.floor else 0
            if (from.ladder != null || from.floor != floor) return climbs(body, here, from, floor)
            return First()
        }
        if (fromHouse != null && fromHouse !== to?.known) {
            open(fromHouse, body, here.world, isIn = false)
            return First(fromHouse.house.beforeDoor(here.world))
        }
        if (to == null) return First()
        if (toHouse != null && fromHouse == null) {
            if (!toHouse.house.isNearDoor(here)) return First(toHouse.house.beforeDoor(here.world))
            open(toHouse, body, here.world, isIn = true)
        }
        return if (to.floor > 0) climbs(body, here, Spot(to.known, 0, null), to.floor) else First()
    }

    /** From where it is in that building to the floor [to] of it: to the next ladder, and onto that. */
    private fun climbs(body: Body, here: Location, from: Spot, to: Int): First {
        val rooms = from.known.rooms
        val world = here.world
        if (from.ladder != null) {
            val landings = from.ladder.landings
            val off = landings.find { it.floor == to } ?: landings.find { rooms.hop(it.floor, to) != null } ?: return First()
            val rungs = from.known.rungs(world, from.ladder, (if (off.cell.y > landings.minOf { it.cell.y }) landings.minBy { it.cell.y } else landings.maxBy { it.cell.y }), off)
            return First(climb = Climb(inner(body), rungs, here, rungs.to))
        }
        val hop = rooms.hop(from.floor, to)
        val rungs = hop?.let { from.known.rungs(world, it) }
        if (rungs == null || !rungs.isWhole()) {
            // Up there is no way. Down there is always one.
            return if (to > 0) First() else First(down = from.known.house.behindDoor(world) ?: from.known.house.beforeDoor(world) ?: rungs?.beside(rungs.to))
        }
        val foot = rungs.beside(rungs.from)
        return if (here.distance(foot) < AT_LADDER) First(climb = Climb(inner(body), rungs, here, rungs.to)) else First(foot)
    }

    private fun inner(body: Body) = (body as? Guided)?.body ?: body

    /** Whether [place] is upstairs, and somebody gets there by ladders that are all there. */
    internal fun climbsTo(place: Location): Boolean = around(place)?.let { it.floor > 0 && it.known.leadsTo(place.world, 0, it.floor) } == true

    /** Where the way over the land to [place] ends: before the door of the building that it is in, or at its ladder. */
    fun frontOf(place: Location): Location {
        val spot = around(place) ?: return place
        if (spot.known.house.hasDoor) return spot.known.house.beforeDoor(place.world) ?: place
        return spot.known.rooms.hop(0, spot.floor)?.let { spot.known.rungs(place.world, it).run { beside(from) } } ?: place
    }

    private fun open(through: Known, body: Body, world: World, isIn: Boolean) {
        passages.remove(body)?.let { if (it.known !== through) doors.forget(body) }
        doors.open(through.house, world, body)
        passages[body] = Passage(through, isIn, now)
    }

    /** The door is shut behind who is through, and also when somebody does not get on. */
    private fun look() {
        passages.entries.removeIf { (body, passage) ->
            val here = body.location
            val house = passage.known.house
            val isThrough = here != null && if (passage.isIn) house.isBehindDoor(here) else !house.isNearDoor(here) || !house.isPastDoor(here) && !body.walking
            if (body.walking) passage.since = maxOf(passage.since, now - PATIENCE + GRACE)
            (here == null || isThrough || now - passage.since > PATIENCE).also { if (it) doors.forget(body) }
        }
        doors.look()
    }

    // ---- Where to work

    /**
     * Where [who] stands to work at [block] of [building], coming [from] there. Inside, when the building is finished, nobody works on it, and there is a
     * place from which nothing is between; of several one that nobody else has. Else beside the building, as for who builds it. Null: nowhere.
     */
    fun standFor(world: World, block: BlockPosition, building: Building, from: BlockPosition?, who: Body?): Stand? {
        val now = colonies.all().find { it.id == building.colony }?.let(colonies::buildingsOf)?.find { it.id == building.id } ?: building
        val design = now.design ?: return null
        val places = placesAt(world, block, now)
        if (places.isNotEmpty()) {
            val others = others(who)
            val place = places.find { it !in others } ?: places.first()
            if (who != null) taken[who] = Taken(place, this.now)
            inside++
            return Stand(place, isInside = true)
        }
        if (who != null) taken.remove(who)
        return world.placeFor(block, now.site, design, from)?.let { Stand(it, isInside = false) }
    }

    /** All good places inside for [block], the best first. Empty: it is done from outside. */
    fun placesAt(world: World, block: BlockPosition, building: Building): List<BlockPosition> {
        if (!isWhole(building) || !world.hasLoaded(building.site, building.design ?: return emptyList())) return emptyList()
        val it = knownOf(building) ?: return emptyList()
        val planned = it.rooms.placesAt(it.cells[block] ?: return emptyList())
        // What is best reached from the ground before the building is done from there.
        if (planned.isEmpty() || planned.first().let { cell -> cell !in it.house.design.cells }) return emptyList()
        val site = building.site
        val places = planned.filter { cell -> cell in it.house.design.cells }.map(site::at).filter { place -> isGood(world, place, block) }
        if (places.isEmpty()) return emptyList<BlockPosition>().also { _ -> count("no place inside was free", building) }
        val floor = it.upstairs[places.first()]
        if (floor != null) {
            if (isShut(building)) return emptyList()
            if (it.leadsTo(world, 0, floor) && (!it.house.hasDoor || canPass(world, it))) return places
            count("the way upstairs is not free", building)
            return emptyList()
        }
        val (behind, open) = places.partition(it::isInside)
        if (behind.isEmpty()) return if (isShut(building)) emptyList() else open
        if (!isShut(building) && canPass(world, it)) return places
        count("nobody could get in", building)
        return if (isShut(building)) emptyList() else open
    }

    /** Finished, and nobody mends it, makes it better or moves it. */
    private fun isWhole(building: Building) =
        building.state == BuildingState.FINISHED && building.replaces == null && all().none { it.replaces == building.id }

    /** Whether who stands at [place] in [building] can go on there. */
    fun isStillGood(world: World, place: BlockPosition, building: Building): Boolean {
        val now = all().find { it.id == building.id } ?: return false
        if (!isWhole(now) || !now.isAtPlaceOf(building) || !world.isRoom(place)) return false
        val known = knownOf(now) ?: return false
        return known.upstairs[place]?.let { known.leadsTo(world, 0, it) } != false
    }

    /** Nobody has got to a place in [building] on foot. For a while everybody works there from outside. */
    fun hasFailed(building: Building) {
        shut[building.id] = now + SHUT_TICKS
        count("the way inside led nowhere", building)
    }

    private fun isShut(building: Building): Boolean {
        shut.values.removeIf { it <= now }
        return building.id in shut
    }

    private fun isGood(world: World, place: BlockPosition, block: BlockPosition) = world.isRoom(place) && world.harmBeside(place) == null &&
        Cell(place.x, place.y, place.z).hasSightOf(Cell(block.x, block.y, block.z)) { world.getBlockAt(it.x, it.y, it.z).isBetween() }

    /** Its door is one that they can open, or it is gone. */
    private fun canPass(world: World, known: Known): Boolean {
        val lower = known.house.building.site.at(known.rooms.door ?: return true)
        val isOpen = listOf(lower, lower.copy(y = lower.y + 1)).map(world::blockAt).all { Tag.WOODEN_DOORS.isTagged(it.type) || !it.type.isSolid || (it.blockData as? Openable)?.isOpen == true }
        return isOpen && known.house.beforeDoor(world) != null && known.house.behindDoor(world) != null
    }

    private fun others(who: Body?): Set<BlockPosition> {
        forgetWhoLeft()
        return taken.filterKeys { it !== who }.values.mapTo(HashSet()) { it.place }
    }

    private fun forgetWhoLeft() {
        taken.entries.removeIf { (body, it) ->
            val here = body.location
            here == null || now - it.since > TAKEN_TICKS && max(abs(here.x - it.place.x - 0.5), abs(here.z - it.place.z - 0.5)) > 1
        }
    }

    // ---- For the log

    private fun count(why: String, building: Building) {
        fromOutside.merge("${building.type} at ${building.corner.run { "$x, $y, $z" }}, because $why", 1, Int::plus)
    }

    private fun write() {
        if (fromOutside.isNotEmpty()) {
            plugin.logger.info("Work from inside a building: $inside times. From outside: ${fromOutside.entries.joinToString("; ") { (what, times) -> "$times times at the $what" }}")
        }
        fromOutside.clear()
        inside = 0
    }

    private companion object {
        const val LOOK_TICKS = 4L

        /** In ticks: 10 minutes. */
        const val LOG_TICKS = 20L * 600

        /** So long a door is held open for who does not walk on, and at least so long after its last step. */
        const val PATIENCE = 200
        const val GRACE = 60

        /** So long nobody tries to get into a building where somebody has failed: a minute. */
        const val SHUT_TICKS = 1200

        const val TIDY_TICKS = 1200L

        /** So long a place is kept for who is on the way to it. */
        const val TAKEN_TICKS = 400

        /** In blocks. No building is larger. */
        const val LARGEST = 32

        /** So near to the foot of a ladder somebody gets onto it. */
        const val AT_LADDER = 1.3

        /** On farmland and paths the feet are a little lower than the block above. */
        const val SUNK = 0.1
    }
}

/**
 * A body that goes through doors and climbs ladders, see [Entrances.firstTo]. It goes on by itself from one part of its way to the next, and counts as walking
 * all the time.
 */
internal class Guided(internal val body: Body, private val entrances: () -> Entrances?) : Body by body {
    /** Where it was sent, and whether that is a stroll. */
    private var goal: Pair<Location, Boolean>? = null

    /** Where it goes first. */
    private var by: Location? = null
    private var climb: Climb? = null
    private var isHeld = false

    override val walking: Boolean get() = climb != null || by != null || body.walking

    /** Who is on a ladder does not fall. */
    override val onGround: Boolean get() = climb != null || body.onGround

    override fun walkTo(place: Location, slowly: Boolean) {
        isHeld = false
        // Who asks again on the ladder does not begin anew.
        if (climb != null && goal?.first == place) return
        setsOff(place, slowly)
    }

    private fun setsOff(place: Location, slowly: Boolean) {
        val last = by
        letsGo()
        val all = entrances()
        val here = location
        val first = if (all == null || here == null) null else all.firstTo(this, here, place)
        if (first?.down != null && here != null) {
            // The ladder is gone.
            if (body.putSafely(first.down, orNear = true)) body.hasFailedToWalk(here, first.down)
            return body.walkTo(place, slowly)
        }
        goal = place.clone() to slowly
        climb = first?.climb
        // Not again and again to where it is already.
        by = first?.by?.takeUnless { it == last && here != null && isAt(here, it) }
        if (climb != null || by != null) all?.follow(this)
        if (climb == null) body.walkTo(by ?: place, slowly && by == null)
    }

    /** Every [Climb.TICKS]. False: nothing is left to do but to walk. */
    internal fun goesOn(): Boolean {
        val (place, slowly) = goal ?: return false
        val here = location ?: return letsGo().let { false }
        if (isHeld) return true
        val now = climb
        if (now != null) {
            if (now.goesOn()) return true
            climb = null
            setsOff(place, slowly)
        } else if (by != null && !body.walking) {
            if (isAt(here, by!!)) setsOff(place, slowly) else letsGo()
        }
        return climb != null || by != null
    }

    private fun isAt(here: Location, place: Location) = here.world == place.world && max(abs(here.x - place.x), abs(here.z - place.z)) < THERE && abs(here.y - place.y) < THERE

    private fun letsGo() {
        climb = null
        by = null
        goal = null
    }

    /** What hurts it may be inside, behind a shut door. */
    override fun leaveTo(place: Location) {
        letsGo()
        location?.let { entrances()?.firstTo(this, it, place) }
        body.leaveTo(place)
    }

    override fun putAt(place: Location) {
        // Who is held on a ladder is put back onto it, and goes on afterwards.
        if (!isHeld || climb?.isAt(place) == false) letsGo()
        body.putAt(place)
    }

    override fun sleepIn(bed: Location) {
        letsGo()
        body.sleepIn(bed)
    }

    override fun attend(face: Location) {
        isHeld = true
        body.attend(face)
    }

    override fun goOn() {
        isHeld = false
        body.goOn()
    }

    override fun frontOf(place: Location): Location = entrances()?.frontOf(place) ?: place

    override fun climbsTo(place: Location): Boolean = entrances()?.climbsTo(place) == true

    private companion object {
        const val THERE = 0.9
    }
}

/** Other than beside a building a carpet, a torch or a sign is fine here. */
internal fun World.isRoom(place: BlockPosition): Boolean {
    if (place.y - 1 < minHeight || place.y + 1 >= maxHeight) return false
    return blockAt(place.copy(y = place.y - 1)).type.isSolid &&
        listOf(place, place.copy(y = place.y + 1)).map(::blockAt).all { (!it.type.isSolid || Tag.ALL_SIGNS.isTagged(it.type)) && !it.holdsLiquid() && !Tag.FIRE.isTagged(it.type) }
}

private fun Block.isBetween() = type.isSolid && !Tag.ALL_SIGNS.isTagged(type)
