package graycolonycraft.home

import graycolonycraft.building.Body
import graycolonycraft.building.gateway
import org.bukkit.Location
import org.bukkit.block.Block
import org.bukkit.entity.Animals
import org.bukkit.entity.Mob
import kotlin.math.abs
import kotlin.math.max

/**
 * [body] on its way through a [gate], or a door in the land: to the place [before] it, and when no animal could slip out, through it to the place
 * [behind]. It is open only for these few steps. [mayOpen] is asked once, right before. An animal that does not go by itself he sends away by [send]. Call [goesOn] every [Climb.TICKS].
 */
internal class Crossing(
    private val body: Body,
    private val user: Body,
    private val doors: Doors,
    val gate: Block,
    private val before: Location,
    private val behind: Location,
    private val mayOpen: () -> Boolean,
    private val send: (Animals, Location) -> Unit,
) {
    enum class Step { ON, THROUGH, FAILED }

    private var isOpen = false
    private var waited = 0
    private var walks = 0
    private var isAllowed = false

    /** It stands still for a while, and the gate is shut meanwhile. */
    fun rests() {
        isOpen = false
        walks = 0
        doors.forget(user)
    }

    fun ends() = doors.forget(user)

    fun goesOn(): Step {
        val here = body.location?.takeIf { it.world == gate.world } ?: return fails()
        if (gate.gateway() != gate) return fails()
        if (isBehind(here)) return Step.THROUGH.also { ends() }
        if (isOpen) {
            // Who fills the gate already goes on: if he stood still there, it could not be shut.
            if (alongFrom(here) > -CLEAR || !isCrowded()) return walksTo(behind)
            // An animal comes: it is shut again before that is there.
            rests()
            body.walkTo(before)
            doors.look()
            return Step.ON
        }
        if (!isInGate(here) && !isNear(here, before)) return walksTo(before)
        waited += Climb.TICKS.toInt()
        if (waited > PATIENCE) return fails()
        if (!isInGate(here) && isCrowded()) {
            if (waited >= ASKS && waited % ASKS < Climb.TICKS) sendsAway()
            return Step.ON
        }
        if (!isAllowed && !mayOpen()) return fails()
        isAllowed = true
        doors.open(gate, user)
        isOpen = true
        walks = 1
        body.walkTo(behind)
        return Step.ON
    }

    private fun fails(): Step {
        ends()
        return Step.FAILED
    }

    private fun walksTo(place: Location): Step {
        if (body.walking) return Step.ON
        if (walks++ >= WALKS) return fails()
        body.walkTo(place)
        return Step.ON
    }

    /** An animal or a monster so near that it could be through before the gate is shut. */
    fun isCrowded() = crowd().isNotEmpty()

    private fun crowd() = gate.world.getNearbyEntities(gate.location.clone().add(0.5, 0.5, 0.5), CROWD, CROWD, CROWD) { it is Mob }

    /** Straight away from the gate, each on its own side of it. */
    private fun sendsAway() {
        val out = behind.toVector().subtract(gate.location.clone().add(0.5, 0.0, 0.5).toVector()).setY(0)
        for (animal in crowd().filterIsInstance<Animals>().filter { !it.isLeashed && it.isEmpty && !it.isInsideVehicle }) {
            val side = if (alongFrom(animal.location) >= 0) 1.0 else -1.0
            send(animal, animal.location.add(out.clone().multiply(side * AWAY)))
        }
    }

    private fun isInGate(here: Location) = here.blockX == gate.x && here.blockZ == gate.z

    private fun isNear(here: Location, place: Location) = max(abs(here.x - place.x), abs(here.z - place.z)) < THERE && abs(here.y - place.y) < HIGH

    /** How far past the middle of the gate. Less than zero: before it. */
    private fun alongFrom(here: Location) = (here.x - gate.x - 0.5) * (behind.x - gate.x - 0.5) + (here.z - gate.z - 0.5) * (behind.z - gate.z - 0.5)

    /** Past the gate with all of the body. */
    private fun isBehind(here: Location): Boolean {
        val (x, z) = behind.x - gate.x - 0.5 to behind.z - gate.z - 0.5
        val along = alongFrom(here)
        val beside = abs((here.x - gate.x - 0.5) * z) + abs((here.z - gate.z - 0.5) * x)
        // A walk may end a little short of its end.
        return along > CLEAR && beside < 1.0 && abs(here.y - behind.y) < HIGH || isNear(here, behind) && (along > CLEAR || !body.walking)
    }

    private companion object {
        // In blocks.
        const val THERE = 0.7
        const val HIGH = 1.3
        /** Half of the gate and half of the body. */
        const val CLEAR = 0.8
        const val CROWD = 1.8

        /** So far he sends them. */
        const val AWAY = 4.0

        /** So long it waits before the gate, in ticks. */
        const val PATIENCE = 200

        /** So often he sends animals away meanwhile. */
        const val ASKS = 30
        const val WALKS = 3
    }
}
