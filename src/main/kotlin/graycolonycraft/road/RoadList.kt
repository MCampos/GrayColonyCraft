package graycolonycraft.road

import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyStorage
import graycolonycraft.colony.StoreResult
import java.util.UUID
import java.util.logging.Logger

/** The roads that could be read, and how many could not. */
class StoredRoads(val roads: List<Road>, val unknown: Int)

/** Whether a road can be made of these points: first at least two of its course, each in one line with the next one, then the torches. */
internal fun List<RoadPoint>.areACourse(): Boolean {
    val way = takeWhile { it.part != RoadPart.TORCH }
    return way.size > 1 && drop(way.size).all { it.part == RoadPart.TORCH } && way.zipWithNext().all { (a, b) ->
        val (x, y, z) = Triple(Math.abs(a.at.x - b.at.x), Math.abs(a.at.y - b.at.y), Math.abs(a.at.z - b.at.z))
        (x == 0) != (z == 0) && (y == 0 || y == x + z) && x + z <= RoadLimits.LENGTH
    }
}

/** The roads of all colonies, as they are stored. Server thread only; storing goes the way of [graycolonycraft.colony.ColonyService]. */
class RoadList internal constructor(private val storage: ColonyStorage, logger: Logger, private val write: (String, () -> Unit, (StoreResult) -> Unit) -> Unit) {
    private val roads: MutableList<Road>

    init {
        val stored = storage.loadRoads()
        roads = stored.roads.toMutableList()
        if (stored.unknown > 0) logger.warning("Roads in the database that this version cannot read, and leaves as they are: ${stored.unknown}")
    }

    /** The oldest first. */
    fun of(colony: Colony): List<Road> = roads.filter { it.colony == colony.id }

    fun find(id: UUID): Road? = roads.find { it.id == id }

    /** Which one it is in its colony, from 1 on. */
    fun numberOf(road: Road): Int = roads.filter { it.colony == road.colony }.indexOfFirst { it.id == road.id } + 1

    /** It counts at once, and no more when storing it fails. */
    fun add(road: Road, answer: (StoreResult) -> Unit) {
        roads += road
        write("The new road ${road.id}", { storage.add(road) }) { result ->
            if (result != StoreResult.STORED) forget(road)
            answer(result)
        }
    }

    /** [road] is there already and gets another kind or state. That counts when it is stored, and only then. */
    fun replace(road: Road, answer: (StoreResult) -> Unit) = write("The road ${road.id}, ${road.state}", { storage.update(road) }) { result ->
        if (result == StoreResult.STORED) set(road)
        answer(result)
    }

    /** It is as [road] says at once, but only in memory: until it is given to [store] the next start has it as it was before. */
    fun set(road: Road) = roads.replaceAll { if (it.id == road.id) road else it }

    fun store(road: Road) = write("That the road ${road.id} is ${road.state}", { storage.update(road) }) {}

    /** It counts until its removal is stored. */
    fun remove(road: Road, answer: (StoreResult) -> Unit) = write("The removal of the road ${road.id}", { storage.remove(road) }) { result ->
        if (result == StoreResult.STORED) forget(road)
        answer(result)
    }

    private fun forget(road: Road) {
        roads.removeAll { it.id == road.id }
    }
}
