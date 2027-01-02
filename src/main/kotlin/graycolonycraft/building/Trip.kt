package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Claim
import org.bukkit.HeightMap
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Block
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** In blocks: who has not left its cell is still at the same place. */
private const val CELL = 4

private fun cellOf(x: Int, y: Int, z: Int) = Triple(x.floorDiv(CELL), y.floorDiv(CELL), z.floorDiv(CELL))

private fun Location.cell(): Triple<Int, Int, Int> = cellOf(blockX, blockY, blockZ)

/**
 * The way of a body to [goal] on foot, however long it is. The rule: who comes to ground where it has not been on this trip goes on, and only a walk
 * that ends without that has failed.
 *
 * The pathfinder looks at a certain number of blocks only, and finds no way at all to a place beyond them. So a long way goes in stages, along the
 * way that [Overland] has found. Where that does not help, a stage leads somewhat nearer to the goal, or to the side when nothing leads there. It is
 * stuck when nothing leads on from where it is, after [DETOURS] stages in a row or [NO_HEADWAY] that have brought it no further, or when it takes far too
 * long for so long a way.
 *
 * Who is [hurried] walks straight to the goal and is soon stuck: for a few steps, and for who is in danger.
 */
internal class Trip(goal: Location, private val hurried: Boolean = false) {
    /** It can move. What has failed so far does not count for the new one, but the time does. */
    var goal: Location = goal
        set(value) {
            if (value.world != field.world || value.distance(field) > SAME) {
                route = null
                search = null
                searches = 0
            }
            field = value
            isLandKnown = false
            target = null
            tries = 0
            nearest = Double.MAX_VALUE
            headwayAt = Double.MAX_VALUE
        }

    private var ticks = 0
    private var limit = 0

    /** Where it has been, see [cell]. */
    private val seen = HashSet<Triple<Int, Int, Int>>()

    /** Where its last walk leads, whether that has come to new ground, and for how long it has not. */
    private var target: Location? = null
    private var isNew = false
    private var oldFor = 0

    /** How many directions were tried from where it stands, and for how long it waits before the next one. */
    private var tries = 0
    private var rested = 0

    private var nearest = Double.MAX_VALUE
    private var detours = 0

    /** When it was last nearer to the goal than ever before, or further on its way overland, in [ticks]. */
    private var headway = 0

    /** How far away it was then. A block or two nearer is none: along the walls of a shut house there are many of those. */
    private var headwayAt = Double.MAX_VALUE

    /** The way overland, how far it has come on it, and how many walks to its next point have failed. */
    private var route: List<Location>? = null
    private var passed = 0
    private var failed = 0
    private var search: OverlandSearch? = null
    private var searches = 0
    private val shut = HashSet<Column>()

    /** The shut door or gate through which its last walk leads, see [Body.goThrough]. */
    private var gate: Block? = null
    private var near: Boolean? = null

    /** See [Body.landTo]. */
    private var land: Claim? = null
    private var isLandKnown = false

    /** Call it again and again, until it is there. [body] is at [here], and [since] is how many ticks the last call is ago. False: it is stuck. */
    fun goesOn(body: Body, here: Location, since: Int): Boolean {
        ticks += since
        val away = if (here.world == goal.world) here.distance(goal) else 0.0
        if (limit == 0) limit = if (hurried) HURRY else SHORTEST + (away * TICKS_FOR_A_BLOCK).toInt()
        if (away < nearest - 1) {
            detours = 0
            nearest = away
        }
        if (away < headwayAt - CELL) {
            headway = ticks
            headwayAt = away
        }
        if (here.world == goal.world) follow(here) else route = null
        if (!isLandKnown && !hurried) {
            land = body.landTo(goal)
            isLandKnown = true
        }
        if (ticks > limit || !hurried && ticks - headway > NO_HEADWAY) return false
        if (seen.add(here.cell())) {
            isNew = true
            oldFor = 0
        } else {
            oldFor += since
        }
        val last = target
        val passing = gate
        if (last != null && passing != null && !body.walking) {
            gate = null
            if (here.world == last.world && here.distance(last) < THROUGH) {
                tries = 0
                failed = 0
                rested = REST
            } else {
                // Somebody has locked it, or something is in the way.
                shut += Column(passing.x, passing.z)
                route = null
            }
        }
        // It does not stop at each stage.
        val isPassing = gate == null && last != null && last != goal && here.world == last.world && here.distance(last) < PASSING
        if (last != null && body.walking && !isPassing && (hurried || oldFor <= OLD)) return true
        if (last != null && !hurried) {
            if (isNew || isPassing) {
                tries = 0
                failed = 0
                if (route == null && ++detours > DETOURS) return false
            } else if (rested < REST) {
                rested += since
                return true
            }
        }
        if (wantsToSearch(here, away) && isSearching(body, here)) {
            headway += since
            return true
        }
        val next = nextFrom(here, away) ?: return false
        target = next
        isNew = false
        oldFor = 0
        rested = 0
        gate?.let { body.goThrough(it, next) } ?: body.walkTo(next)
        return true
    }

    /** Null: everything was tried. */
    private fun nextFrom(here: Location, away: Double): Location? {
        gate = null
        nextAlong(here)?.let { return it }
        // A second walk to the same place goes through water sooner.
        val turns = when {
            hurried || away < NEAR || here.world != goal.world -> STRAIGHT
            away < FAR -> STRAIGHT.drop(1) + STAGES
            else -> STAGES + STRAIGHT.drop(1)
        }
        while (true) {
            val turn = turns.getOrNull(tries++) ?: return null
            if (turn === TO_GOAL) return goal
            val length = min(turn.length, away * MOST)
            stage(here, turn.angle, length)?.let { return it }
        }
    }

    /** Far away at once, and nearer after the walks straight to the goal. */
    private fun wantsToSearch(here: Location, away: Double) = !hurried && here.world == goal.world && searches < SEARCHES &&
        (route == null || failed >= WALKS) && (away >= FAR || searches == 0 && leavesLand(here, goal) || tries >= STRAIGHT.size - 1 && (away >= SOME_WAY || away >= NEAR && hasGateway(here)))

    /** Whether the straight way from one to the other leads over a gap of the land. */
    private fun leavesLand(from: Location, to: Location) = land?.outsideBetween(from.blockX, from.blockZ, to.blockX, to.blockZ).let { it != null && it > 0 }

    /** Whether it may be a shut door or gate that is in the way, so near to the goal. It is looked for once on a trip, after two walks have failed. */
    private fun hasGateway(here: Location): Boolean = near ?: (!isClear(here, goal) && run {
        val (xs, ys, zs) = listOf(here.blockX to goal.blockX, here.blockY to goal.blockY, here.blockZ to goal.blockZ).map { (a, b) -> min(a, b) to max(a, b) }
        (xs.first - BESIDE..xs.second + BESIDE).any { x -> (zs.first - BESIDE..zs.second + BESIDE).any { z ->
            here.world.isChunkLoaded(x shr 4, z shr 4) && (ys.first..ys.second).any { y -> here.world.getBlockAt(x, y, z).let { !it.letsThrough() && it.gateway() != null } }
        } }
    }).also { near = it }

    /** How far it has come on its way overland, also when it has left that in between. */
    private fun follow(here: Location) {
        val way = route ?: return
        val at = (passed..min(passed + POINT * 2, way.lastIndex)).minBy { way[it].distanceSquared(here) }
        if (at == passed || way[at].distance(here) > PASSING) return
        passed = at
        // The later ones lead around something, maybe around a shut yard again and again: they have to bring it nearer.
        if (searches == 1) headway = ticks
    }

    /** Looks for the way overland, which takes some ticks. Where no walk has led on along the last one, the next goes around that. */
    private fun isSearching(body: Body, here: Location): Boolean {
        route?.let { way ->
            for (i in passed + BLOCKED until min(passed + POINT, way.size)) way[i].run {
                for (x in -1..1) for (z in -1..1) shut += Column(blockX + x, blockZ + z)
            }
        }
        route = null
        val now = search ?: Overland.search(here, body.frontOf(goal), shut, land).also { search = it }
        if (now.goesOn()) return true
        search = null
        searches = if (now.way == null) SEARCHES else searches + 1
        route = now.way
        passed = 0
        failed = 0
        return false
    }

    /** The next point of the way overland. Null: it ends here, or there is none. */
    private fun nextAlong(here: Location): Location? {
        if (failed >= WALKS) route = null
        val way = route ?: return null
        if (way.last().distance(here) < PASSING) {
            route = null
            searches = SEARCHES
            return null
        }
        failed++
        val shutAt = (passed..min(passed + POINT, way.lastIndex - 1)).find { i -> way[i].isLoaded() && way[i].block.let { !it.letsThrough() && it.gateway() != null } }
        if (shutAt != null) {
            gate = way[shutAt].block.gateway()
            return way[shutAt + 1]
        }
        // The next point may be around a corner of the land: then only as far as it can go straight on.
        if (leavesLand(here, way[min(passed + POINT, way.lastIndex)])) {
            (min(passed + POINT, way.lastIndex) downTo passed + 1).find { isGood(way[it]) && !leavesLand(here, way[it]) }?.let { return way[it] }
        }
        // Not in the middle of water or of a field.
        return (passed + POINT..way.lastIndex).firstOrNull { isGood(way[it]) }?.let(way::get) ?: way.last().takeIf { it.isLoaded() }
    }

    private fun Location.isLoaded() = world.isChunkLoaded(blockX shr 4, blockZ shr 4)

    private fun isGood(at: Location) = at.isLoaded() && !at.block.isLiquid && at.clone().subtract(0.0, 1.0, 0.0).block.type != Material.FARMLAND && at.harmBeside() == null

    /** Where somebody can stand about [length] blocks from [here], [angle] off the straight line: not where it has been, and preferably in the open. */
    private fun stage(here: Location, angle: Double, length: Double): Location? {
        val (x, z) = goal.x - here.x to goal.z - here.z
        val far = hypot(x, z)
        if (far < 1) return null
        val toX = here.x + (x * cos(angle) - z * sin(angle)) / far * length
        val toZ = here.z + (x * sin(angle) + z * cos(angle)) / far * length
        val world = here.world
        val key = world.key.toString()
        return AROUND.asSequence().mapNotNull { (dx, dz) ->
            val (blockX, blockZ) = floor(toX + dx).toInt() to floor(toZ + dz).toInt()
            if (!world.isChunkLoaded(blockX shr 4, blockZ shr 4)) return@mapNotNull null
            val open = world.getHighestBlockYAt(blockX, blockZ, HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1
            BlockPosition(key, blockX, open, blockZ).takeIf { world.canStandAt(it) && world.harmBeside(it) == null }
        }.filter { cellOf(it.x, it.y, it.z) !in seen && abs(it.y - here.blockY) <= STEEP && hypot(it.x + 0.5 - here.x, it.z + 0.5 - here.z) > PASSING }
            // A roof is open too, but higher.
            .minByOrNull { abs(it.y - here.blockY) * UP + max(abs(it.x + 0.5 - toX), abs(it.z + 0.5 - toZ)) }
            ?.let { Location(world, it.x + 0.5, it.y.toDouble(), it.z + 0.5) }
    }

    private class Turn(val angle: Double, val length: Double)

    private companion object {
        // In ticks. A block takes about 5.
        const val HURRY = 400
        const val SHORTEST = 600
        const val TICKS_FOR_A_BLOCK = 20

        /** So long it may walk over ground where it has been. */
        const val OLD = 200

        /** Between a walk that has failed and the next one. */
        const val REST = 10

        const val DETOURS = 8

        /** So long it goes on without any headway. */
        const val NO_HEADWAY = 400

        /** So often it looks for a way overland, and sets off to one point of it. The second walk goes through water sooner. */
        const val SEARCHES = 3
        const val WALKS = 2

        // In blocks.
        const val PASSING = 3.0

        /** Nearer than this there are no stages, and farther than [FAR] the goal itself is tried last. */
        const val NEAR = 4.0
        const val FAR = 48.0

        /** From here on it looks for a way overland when none leads straight to the goal. */
        const val SOME_WAY = 16.0

        /** So far beside the straight way it looks for a gate when the goal is nearer than that. */
        const val BESIDE = 4

        /** So near to the place behind a gate it has come through. */
        const val THROUGH = 1.5

        /** A goal so near to the last one is at the end of the same way. */
        const val SAME = 8.0

        // In steps of the way overland: from one point to the next, and where it is blocked when no walk leads to that.
        const val POINT = 16
        const val BLOCKED = 3

        /** A stage is at most so much of the whole way. */
        const val MOST = 0.75

        /** A stage is at most so much higher or lower. */
        const val STEEP = 16

        /** How much worse a place is for each block up or down. */
        const val UP = 2

        val TO_GOAL = Turn(0.0, 0.0)
        val STRAIGHT = listOf(TO_GOAL, TO_GOAL, TO_GOAL)
        val STAGES = listOf(
            Turn(0.0, 32.0), Turn(0.0, 32.0), Turn(PI / 4, 24.0), Turn(-PI / 4, 24.0), Turn(0.0, 12.0),
            Turn(PI / 2, 16.0), Turn(-PI / 2, 16.0),
            // Out of a dead end.
            Turn(PI * 3 / 4, 24.0), Turn(-PI * 3 / 4, 24.0))
        val AROUND = (-3..3).flatMap { x -> (-3..3).map { z -> x to z } }
    }
}
