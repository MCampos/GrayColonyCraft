package graycolonycraft.home

import graycolonycraft.building.Body
import graycolonycraft.building.livingAt
import graycolonycraft.building.turnGateway
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.util.BoundingBox
import kotlin.math.abs
import kotlin.math.max

/**
 * The doors and gates that colonists have opened, or have gone through when they stood open. One stays open as long as one of them still has to go
 * through, and is closed again after the last. A path of the game does not lead through a closed door, so it must be open before somebody sets off
 * through it.
 */
internal class Doors {
    private class Stay(val at: Location?, val since: Int, val asked: Int)

    private abstract class Opened(val world: World) {
        /** Since when each of them is where it is, and when it asked last. */
        val users = HashMap<Body, Stay>()

        abstract fun isNear(here: Location): Boolean

        /** False when it is not loaded, or somebody stands in it, a player too: then it waits. */
        abstract fun shut(): Boolean
    }

    private class OfHouse(val house: House, world: World) : Opened(world) {
        override fun isNear(here: Location) = house.holds(here) || house.isNearDoor(here)

        override fun shut(): Boolean {
            if (!house.isLoaded(world) || house.isDoorwayUsed(world)) return false
            house.turnDoor(world, open = false)
            return true
        }
    }

    /** A gate of a building, or a door or a gate in the land. */
    private class Single(val block: Block) : Opened(block.world) {
        override fun isNear(here: Location) = max(abs(here.x - block.x - 0.5), abs(here.z - block.z - 0.5)) < NEAR && abs(here.y - block.y) < NEAR

        override fun shut(): Boolean {
            if (!world.isChunkLoaded(block.x shr 4, block.z shr 4) || world.livingAt(BoundingBox.of(block)).isNotEmpty()) return false
            block.turnGateway(open = false)
            return true
        }
    }

    /** By the id of the building, or by the block. */
    private val all = HashMap<Any, Opened>()

    /** [body] wants to go through. Call it again while it does: somebody may close the door. */
    fun open(house: House, world: World, body: Body) {
        house.turnDoor(world, open = true)
        if (house.hasDoor) all.getOrPut(house.building.id) { OfHouse(house, world) }.users[body] = stayOf(body)
    }

    /** The same for a [gate] by itself. */
    fun open(gate: Block, body: Body) {
        gate.turnGateway(open = true)
        all.getOrPut(gate) { Single(gate) }.users[body] = stayOf(body)
    }

    private fun stayOf(body: Body, asked: Int = Bukkit.getCurrentTick()) = Stay(body.location, Bukkit.getCurrentTick(), asked)

    /** Who does not go on, or goes about inside, does not hold a door open for ever. */
    private fun isLeft(door: Opened, body: Body, stay: Stay): Boolean {
        val here = body.location ?: return true
        if (here.world != door.world || !door.isNear(here)) return true
        if (stay.at == null || stay.at.world != here.world || stay.at.distance(here) > STEP) {
            door.users[body] = stayOf(body, stay.asked)
            return Bukkit.getCurrentTick() - stay.asked > LONGEST
        }
        return Bukkit.getCurrentTick() - stay.since > PATIENCE
    }

    /** Whether a colonist goes through that [gate], or just has: then it is shut soon. */
    fun isUsed(gate: Block) = gate in all

    /** Shuts it as soon as nobody goes through any more, also when it stood open before. */
    fun shutAfter(house: House, world: World) {
        all.getOrPut(house.building.id) { OfHouse(house, world) }
    }

    fun forget(body: Body) = all.values.forEach { it.users.remove(body) }

    /** Closes those that nobody needs any more. */
    fun look() {
        all.values.removeIf { door ->
            door.users.toList().filter { (body, stay) -> isLeft(door, body, stay) }.forEach { door.users.remove(it.first) }
            door.users.isEmpty() && door.shut()
        }
    }

    fun close() {
        all.values.forEach { it.shut() }
        all.clear()
    }

    private companion object {
        /** In blocks: who is farther away does not go through any more. */
        const val NEAR = 3.5

        /** So long somebody stands still before he counts as no user, in ticks, and what is more than standing still. */
        const val PATIENCE = 200
        const val STEP = 0.5

        /** In ticks: on the way from the top floor to the door, somebody needs less. */
        const val LONGEST = 600
    }
}
