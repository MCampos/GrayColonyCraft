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
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.ColonyService
import org.bukkit.Location
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.data.Openable
import org.bukkit.plugin.Plugin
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
    }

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

    /** The building with a room behind a door where [place] is. Null: it is outside. */
    private fun around(place: Location): Known? {
        val world = place.world.key.toString()
        val at = BlockPosition(world, place.blockX, floor(place.y + SUNK).toInt(), place.blockZ)
        return allOfThisTick().filter { it.corner.world == world && abs(it.corner.x - at.x) <= LARGEST && abs(it.corner.z - at.z) <= LARGEST }
            .firstNotNullOfOrNull { building -> knownOf(building)?.takeIf { it.isInside(at) && it.house.isLoaded(place.world) } }
    }

    // ---- Through the door

    /** [body] as one that finds its way through doors. */
    fun guided(body: Body): Body = Guided(body) { this }

    /**
     * Where [body], which is at [here], goes first on its way to [place]: before the door that is between, as long as it is not near that. The door is opened
     * as soon as it is. Null: straight on.
     */
    internal fun firstTo(body: Body, here: Location, place: Location): Location? {
        if (here.world != place.world) return null
        val from = around(here)
        val to = around(place)
        // It has changed its mind, or is through.
        passages[body]?.takeUnless { it.known === if (it.isIn) to else from }?.let { passages.remove(body); doors.forget(body) }
        if (from === to) return null
        if (from != null) {
            open(from, body, here.world, isIn = false)
            return from.house.beforeDoor(here.world)
        }
        if (to!!.house.isNearDoor(here)) {
            open(to, body, here.world, isIn = true)
            return null
        }
        return to.house.beforeDoor(here.world)
    }

    /** Where the way over the land to [place] ends: before the door of the building that it is in. */
    fun frontOf(place: Location): Location = around(place)?.house?.beforeDoor(place.world) ?: place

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
        return isWhole(now) && now.isAtPlaceOf(building) && world.isRoom(place)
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

        /** On farmland and paths the feet are a little lower than the block above. */
        const val SUNK = 0.1
    }
}

/** A body that goes through doors, see [Entrances.firstTo]. */
internal class Guided(private val body: Body, private val entrances: () -> Entrances?) : Body by body {
    override fun walkTo(place: Location, slowly: Boolean) {
        val first = location?.let { entrances()?.firstTo(this, it, place) }
        body.walkTo(first ?: place, slowly && first == null)
    }

    /** What hurts it may be inside, behind a shut door. */
    override fun leaveTo(place: Location) {
        location?.let { entrances()?.firstTo(this, it, place) }
        body.leaveTo(place)
    }

    override fun frontOf(place: Location): Location = entrances()?.frontOf(place) ?: place
}

/** Other than beside a building a carpet, a torch or a sign is fine here. */
private fun World.isRoom(place: BlockPosition): Boolean {
    if (place.y - 1 < minHeight || place.y + 1 >= maxHeight) return false
    return blockAt(place.copy(y = place.y - 1)).type.isSolid &&
        listOf(place, place.copy(y = place.y + 1)).map(::blockAt).all { (!it.type.isSolid || Tag.ALL_SIGNS.isTagged(it.type)) && !it.holdsLiquid() && !Tag.FIRE.isTagged(it.type) }
}

private fun Block.isBetween() = type.isSolid && !Tag.ALL_SIGNS.isTagged(type)
