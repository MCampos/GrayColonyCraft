package graycolonycraft.home

import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Cell
import graycolonycraft.building.Rooms
import graycolonycraft.building.blockAt
import graycolonycraft.building.gateway
import graycolonycraft.building.harmBeside
import graycolonycraft.building.hasLoaded
import graycolonycraft.building.hasSightOf
import graycolonycraft.building.holdsLiquid
import graycolonycraft.building.isSafe
import graycolonycraft.building.livingAt
import graycolonycraft.building.placeFor
import graycolonycraft.building.putSafely
import graycolonycraft.building.standsOpen
import graycolonycraft.building.turnGateway
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Claim
import graycolonycraft.colony.ColonyService
import org.bukkit.Location
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Openable
import org.bukkit.entity.Animals
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.plugin.Plugin
import org.bukkit.util.BoundingBox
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

        private val yard: Set<BlockPosition> = rooms.yard?.cells?.mapTo(HashSet(), site::at).orEmpty()

        /** In the pen, or on the field. */
        fun isInYard(place: BlockPosition) = place in yard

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
    private class Spot(val known: Known, val floor: Int, val ladder: Rooms.Ladder?, val isInYard: Boolean = false) {
        val isUp get() = floor > 0 || ladder != null
        val isBehindDoor get() = !isUp && !isInYard
    }

    /** What somebody does first on a way. Null for all: straight on. */
    internal class First(val by: Location? = null, val climb: Climb? = null, val down: Location? = null, val crossing: Crossing? = null)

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
        plugin.server.scheduler.runTaskTimer(plugin, Runnable(::shutsWhatIsLeftOpen), SWEEP_TICKS, SWEEP_TICKS)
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

    /** Where in a building [place] is: behind its door, upstairs, on a ladder, or in its yard. Null: outside. */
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
        // At the foot too: who walks off from there is pushed up the ladder by the game.
        val ladder = known.rooms.ladders.find { ladder ->
            val foot = known.at(ladder.bottom)
            foot.x == at.x && foot.z == at.z && at.y <= foot.y + ladder.top.y - ladder.bottom.y + 1 && y > foot.y - SUNK
        }
        return if (ladder != null) Spot(known, 0, ladder) else if (known.isInside(at)) Spot(known, 0, null)
        else if (known.isInYard(at) || known.isInYard(at.copy(y = at.y + 1))) Spot(known, 0, null, isInYard = true) else null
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
        val fromHouse = from?.takeIf { it.isBehindDoor }?.known
        val toHouse = to?.takeUnless { it.isInYard }?.known?.takeIf { it.house.hasDoor }
        // It has changed its mind, or is through.
        passages[body]?.takeUnless { it.known === if (it.isIn) toHouse else from?.known }?.let { passages.remove(body); doors.forget(body) }
        if (from != null && from.isUp) {
            val floor = if (to?.known === from.known && !to.isInYard) to.floor else 0
            if (from.ladder != null || from.floor != floor) return climbs(body, here, from, floor)
            return First()
        }
        if (from != null && from.isInYard && !(to != null && to.isInYard && to.known === from.known)) return crosses(body, from.known, here.world, isIn = false)
        if (from == null) gateAt(here)?.takeUnless { to?.isInYard == true && to.known === it }?.let { return crosses(body, it, here.world, isIn = false) }
        if (fromHouse != null && fromHouse !== to?.takeUnless { it.isInYard }?.known) {
            open(fromHouse, body, here.world, isIn = false)
            return First(fromHouse.house.beforeDoor(here.world))
        }
        if (to == null) return First()
        if (to.isInYard) return if (from?.isInYard == true) First() else crosses(body, to.known, here.world, isIn = true)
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

    // ---- Through a gate

    /** Gates through which nobody has got, and until when nobody tries it again. */
    private val jammed = HashMap<Block, Int>()

    /** Both sides of the gate of that yard, the outer one first. Null: nobody gets through it now. */
    private fun sidesOf(known: Known, world: World): Triple<Block, Location, Location>? {
        val yard = known.rooms.yard ?: return null
        val gate = world.blockAt(known.at(yard.gate))
        if (gate.gateway() != gate || (jammed[gate] ?: 0) > now) return null
        val (before, behind) = listOf(yard.before, yard.behind).map { cell -> known.at(cell).let { listOf(it, it.copy(y = it.y + 1), it.copy(y = it.y - 1)) }.find(world::isRoom) ?: return null }
            .map { Location(world, it.x + 0.5, it.y.toDouble(), it.z + 0.5) }
        return Triple(gate, before, behind)
    }

    /** In the gate of whose yard somebody at [here] stands. */
    private fun gateAt(here: Location): Known? {
        val at = BlockPosition(here.world.key.toString(), here.blockX, floor(here.y + SUNK).toInt(), here.blockZ)
        return allOfThisTick().filter { it.corner.world == at.world && abs(it.corner.x - at.x) <= LARGEST && abs(it.corner.z - at.z) <= LARGEST }
            .firstNotNullOfOrNull { building -> knownOf(building)?.takeIf { known -> known.rooms.yard?.let { known.at(it.gate) } == at } }
    }

    private fun crosses(body: Body, known: Known, world: World, isIn: Boolean): First {
        val (gate, before, behind) = sidesOf(known, world) ?: return First()
        return First(crossing = if (isIn) crossing(body, gate, before, behind) { true } else crossing(body, gate, behind, before) { true })
    }

    private fun crossing(body: Body, gate: Block, from: Location, to: Location, mayOpen: () -> Boolean) = Crossing(inner(body), body, doors, gate, from, to, mayOpen, sends)

    /** An animal on its own feet to about a place, when nothing on the way harms it. The tests have animals without a mind. */
    internal var sends: (Animals, Location) -> Unit = { animal, place ->
        val path = animal.pathfinder.findPath(place)
        if (path != null && place.world.isSafe(path.points.map { BlockPosition(it.world.key.toString(), it.blockX, it.blockY, it.blockZ) }, animal)) animal.pathfinder.moveTo(path, BRISK)
    }

    /** For a while everybody finds another way. Animals before the gate are soon elsewhere. */
    internal fun isJammed(crossing: Crossing) {
        jammed.values.removeIf { it <= now }
        jammed[crossing.gate] = now + if (crossing.isCrowded()) CROWD_TICKS else JAM_TICKS
    }

    /** Whether there is a gate between [here] and [place] through which somebody gets. */
    internal fun passesTo(here: Location, place: Location): Boolean {
        if (here.world != place.world) return false
        // Who stands in it goes on.
        if (gateAt(here) != null) return true
        val (from, to) = listOf(here, place).map { around(it)?.takeIf(Spot::isInYard)?.known }
        return from !== to && listOfNotNull(from, to).all { sidesOf(it, here.world) != null }
    }

    /**
     * Through a [gate] or a door in the land to [place], for [body] at [here]. Who has locked it refuses the click. Null: it belongs to a building, whose
     * ways are known, or somebody has not got through it.
     */
    internal fun through(body: Body, here: Location, gate: Block, place: Location): Crossing? {
        val at = BlockPosition(gate.world.key.toString(), gate.x, gate.y, gate.z)
        if (here.world != gate.world || (jammed[gate] ?: 0) > now || allOfThisTick().any { near -> near.corner.world == at.world && knownOf(near)?.cells?.containsKey(at) == true }) return null
        val (x, z) = place.blockX - gate.x to place.blockZ - gate.z
        val before = Location(gate.world, gate.x - x + 0.5, here.y, gate.z - z + 0.5)
        val feet = listOf(0, 1, -1).map { BlockPosition(at.world, gate.x - x, gate.y + it, gate.z - z) }.find(gate.world::isRoom)
        return crossing(body, gate, before.apply { if (feet != null) y = feet.y.toDouble() }, place) { isAllowed(body, gate) }
    }

    private fun isAllowed(body: Body, gate: Block): Boolean {
        val who = body.being as? Player ?: return true
        val event = PlayerInteractEvent(who, Action.RIGHT_CLICK_BLOCK, null, gate, BlockFace.NORTH)
        plugin.server.pluginManager.callEvent(event)
        return event.useInteractedBlock() != Event.Result.DENY
    }

    /** For who has a way of its own through the gate of its building: [body] is about to go through. False: it cannot be opened. */
    fun opens(gate: Block, body: Body): Boolean {
        if (gate.gateway() != gate) return false
        doors.open(gate, body)
        return true
    }

    /** It is through. */
    fun isThrough(body: Body) = doors.forget(body)

    /** What stands open in a building, and since when nobody was near it: a player may have left it so, or a server that was killed. */
    private val leftOpen = HashMap<Block, Int>()

    /** Looks at the few doors and gates of each building only. */
    private fun shutsWhatIsLeftOpen() {
        val open = HashSet<Block>()
        for (building in all()) {
            val known = knownOf(building) ?: continue
            val world = plugin.server.worlds.find { it.key.toString() == building.corner.world }?.takeIf(known.house::isLoaded) ?: continue
            for (cell in known.rooms.gateways) {
                val block = world.blockAt(known.at(cell))
                if (block.gateway() != block || !block.standsOpen) continue
                open += block
                val middle = block.location.clone().add(0.5, 0.0, 0.5)
                val isWatched = doors.isUsed(block) || world.players.any { !it.hasMetadata("NPC") && it.location.distanceSquared(middle) < WATCHED * WATCHED }
                val since = if (isWatched) now else leftOpen[block] ?: now
                leftOpen[block] = since
                if (now - since >= OPEN_TICKS && world.livingAt(BoundingBox.of(block)).isEmpty()) block.turnGateway(open = false)
            }
        }
        leftOpen.keys.retainAll(open)
    }

    private fun inner(body: Body) = (body as? Guided)?.body ?: body

    /** Whether [place] is upstairs, and somebody gets there by ladders that are all there. */
    internal fun climbsTo(place: Location): Boolean = around(place)?.let { it.floor > 0 && it.known.leadsTo(place.world, 0, it.floor) } == true

    /** See [Body.landTo]. */
    fun landBetween(from: Location, to: Location): Claim? {
        if (from.world != to.world) return null
        val land = colonies.at(from.world.key.toString(), from.blockX, from.blockZ)?.claim?.takeIf { it.outer.isNotEmpty() } ?: return null
        return land.takeIf { it.containsBlock(it.world, to.blockX, to.blockZ) }
    }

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
            val isThrough = here != null && if (passage.isIn) house.isBehindDoor(here) else !house.isNearDoor(here) && !house.isBehindDoor(here) || !house.isPastDoor(here) && !body.walking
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

    /**
     * Where in or beside [building] somebody can stand who looks at [sight], or only stands about inside when that is null, without being in the way: not where
     * others go in and out or work, in no yard, and with [inOpen] only where he gets without a door and a ladder. The best first, or in any order without a [sight].
     * Each is looked at only when it is asked for. Empty also while somebody builds there.
     */
    fun quietPlacesAt(world: World, sight: Cell?, building: Building, who: Body, inOpen: Boolean = false): Sequence<BlockPosition> {
        val now = all().find { it.id == building.id } ?: return emptySequence()
        if (!isWhole(now) || !now.isAtPlaceOf(building) || !world.hasLoaded(now.site, now.design ?: return emptySequence())) return emptySequence()
        val it = knownOf(now) ?: return emptySequence()
        val mayEnter = !inOpen && !isShut(now) && canPass(world, it)
        val block = sight?.let(it::at)
        fun isReached(place: BlockPosition): Boolean {
            val floor = it.upstairs[place] ?: return mayEnter || !it.isInside(place)
            return mayEnter && it.leadsTo(world, 0, floor)
        }
        fun isFine(place: BlockPosition) = if (block != null) isGood(world, place, block) else world.isRoom(place) && world.harmBeside(place) == null
        return (if (sight == null) it.rooms.behindDoor.shuffled() else it.rooms.placesAt(sight)).asSequence().filterNot(it.rooms::isWay).map(it::at)
            .filter { place -> !it.isInYard(place) && !isTaken(place, who) && isReached(place) && isFine(place) }
    }

    /** Whether somebody else has chosen [place] to work there. */
    private fun isTaken(place: BlockPosition, who: Body) = taken.any { (body, it) -> body !== who && it.place == place && now - it.since <= KEPT_TICKS }

    fun isTaken(place: Location, who: Body): Boolean =
        taken.isNotEmpty() && isTaken(BlockPosition(place.world.key.toString(), place.blockX, place.blockY, place.blockZ), who)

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

        /** So long it is left alone by who has nothing to do. Who works there longer than that chooses it again meanwhile. */
        const val KEPT_TICKS = 1200

        /** In blocks. No building is larger. */
        const val LARGEST = 32

        const val SWEEP_TICKS = 100L

        /** So long a door of a building stands open with no player near: a minute. In blocks, how near. */
        const val OPEN_TICKS = 1200
        const val WATCHED = 10.0

        /** So long nobody tries a gate again. */
        const val JAM_TICKS = 600
        const val CROWD_TICKS = 200

        /** How fast an animal goes that is sent away from a gate. */
        const val BRISK = 1.25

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
    private var crossing: Crossing? = null
    private var isHeld = false

    override val walking: Boolean get() = climb != null || crossing != null || by != null || body.walking

    /** Who is on a ladder does not fall. */
    override val onGround: Boolean get() = climb != null || body.onGround

    override fun walkTo(place: Location, slowly: Boolean) {
        isHeld = false
        // Who asks again on the ladder or in a gate does not begin anew.
        if ((climb != null || crossing != null) && goal?.first == place) return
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
        crossing = first?.crossing
        // Not again and again to where it is already.
        by = first?.by?.takeUnless { it == last && here != null && isAt(here, it) }
        if (climb != null || crossing != null || by != null) all?.follow(this)
        if (climb == null && crossing == null) body.walkTo(by ?: place, slowly && by == null)
    }

    override fun goThrough(gate: Block, place: Location) {
        isHeld = false
        val all = entrances()
        val through = location?.let { all?.through(this, it, gate, place) } ?: return walkTo(place)
        letsGo()
        goal = place.clone() to false
        crossing = through
        all!!.follow(this)
    }

    /** True: it is still on its way through. */
    private fun goesThrough(now: Crossing, place: Location, slowly: Boolean): Boolean {
        val step = now.goesOn()
        if (step == Crossing.Step.ON) return true
        crossing = null
        if (step == Crossing.Step.FAILED) {
            entrances()?.isJammed(now)
            letsGo()
        } else {
            setsOff(place, slowly)
        }
        return false
    }

    /** Every [Climb.TICKS]. False: nothing is left to do but to walk. */
    internal fun goesOn(): Boolean {
        val (place, slowly) = goal ?: return false
        val here = location ?: return letsGo().let { false }
        if (isHeld) return true
        val now = climb
        val through = crossing
        if (through != null) {
            if (goesThrough(through, place, slowly)) return true
        } else if (now != null) {
            if (now.goesOn()) return true
            climb = null
            setsOff(place, slowly)
        } else if (by != null && !body.walking) {
            if (isAt(here, by!!)) setsOff(place, slowly) else letsGo()
        }
        return climb != null || crossing != null || by != null
    }

    private fun isAt(here: Location, place: Location) = here.world == place.world && max(abs(here.x - place.x), abs(here.z - place.z)) < THERE && abs(here.y - place.y) < THERE

    private fun letsGo() {
        climb = null
        crossing?.ends()
        crossing = null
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
        crossing?.rests()
        body.attend(face)
    }

    override fun goOn() {
        isHeld = false
        body.goOn()
    }

    override fun frontOf(place: Location): Location = entrances()?.frontOf(place) ?: place

    override fun landTo(place: Location): Claim? = location?.let { entrances()?.landBetween(it, place) }

    override fun passesTo(place: Location): Boolean = location?.let { entrances()?.passesTo(it, place) } == true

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

/** Whether others go through [cell]: at the door, at the gate of the yard, and where a ladder begins or ends. */
internal fun Rooms.isWay(cell: Cell): Boolean {
    fun isBeside(way: Cell?) = way != null && abs(cell.x - way.x) + abs(cell.z - way.z) <= 1 && abs(cell.y - way.y) <= 1
    return isBeside(door) || isBeside(yard?.gate) || ladders.any { ladder -> ladder.holds(cell) || ladder.landings.any { it.cell == cell } }
}
