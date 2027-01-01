package graycolonycraft.mine

import graycolonycraft.building.BELOW
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.building.Looks
import graycolonycraft.building.Part
import graycolonycraft.building.Payer
import graycolonycraft.building.Side
import graycolonycraft.building.Site
import graycolonycraft.building.Step
import graycolonycraft.building.Store
import graycolonycraft.building.counted
import graycolonycraft.building.describe
import graycolonycraft.building.isFree
import graycolonycraft.building.isUsable
import graycolonycraft.building.livingIn
import graycolonycraft.building.place
import graycolonycraft.building.plain
import graycolonycraft.feature.Labourer
import graycolonycraft.feature.Waits
import graycolonycraft.feature.Workshop
import graycolonycraft.lumber.position
import graycolonycraft.skill.Act
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import kotlin.math.abs
import kotlin.math.sign

/**
 * What a miner does in the tunnels of its mine. In each look [worksInTunnel] finds out from the world what comes next, goes there and does it: so it
 * goes on after a stop, a crash or a call to somewhere else. What it digs of a tunnel is always closed around it. Server thread only.
 */
internal abstract class Digger(at: Workshop) : Labourer(at) {
    /** The shaft or the tunnel cannot go on, and [why]. When the owner has taken the [obstacle] away, the shaft can. */
    protected class Ends(val why: String, val obstacle: Block? = null) : Exception(why, null, false, false)

    /** Nothing can be done in this tunnel for so many [ticks], and [why]. Another one is taken meanwhile. */
    private class Skips(val why: String, val ticks: Int) : Exception(why, null, false, false)

    /** Something to do, by somebody who stands at this [step] of the way into the tunnel. */
    private class Task(val step: Int, val act: () -> Unit)

    /** What it goes to the store for. */
    protected var wanted: String? = null

    /** Who has to go away first. */
    protected var inTheWay: String? = null

    /** The one that it works in. */
    protected var tunnel: Tunnel? = null
        private set

    /** The slice that was looked at from far around, as the tunnel and its number. */
    private var checked: String? = null

    /** The tunnels that are left alone until when, and why. */
    private val skipped = HashMap<String, Pair<Int, String>>()

    /** What the next support lacks, and how many. Then nothing of its four slices is dug. */
    private var lacks: Map<String, Int> = emptyMap()

    /** A courier brings all of it. */
    private var isComing = false

    /** The level of the mine when it chose its tunnel. At another one the shaft comes first, but nothing stays open. 0: it only closes that one. */
    private var chosenAt = 0

    /** From when on it looks again whether some tunnel is open while the shaft is dug. */
    private var looksForOpen = 0

    /** What it should have for the next supports, in its hands and its hut together. Empty: no tunnel is to be dug. Null: it has not looked yet. */
    var supplies: Map<String, Int>? = null
        private set

    private val now: Int get() = at.plugin.server.currentTick

    /** What is in the containers that it may take from, each read once. For one look: whoever takes something asks the store itself. */
    protected class Stocked(store: Store) {
        private val places = Looks().let { looks -> store.from.map { it.building to it.counted(looks) } }
        private val counts = HashMap<String, List<Pair<Building, Int>>>()

        /** The containers that have some of it, the first first. */
        private fun of(item: String) = counts.getOrPut(item) { places.map { (building, there) -> building to there.count(item) }.filter { it.second > 0 } }

        fun count(item: String): Int = of(item).sumOf { it.second }
        fun countIn(building: Building, item: String): Int = of(item).filter { it.first.id == building.id }.sumOf { it.second }

        /** The building whose container it would be taken out of. */
        fun placeOf(item: String): Building? = of(item).firstOrNull()?.first
    }

    private var stocked: Stocked? = null

    /** At the begin of each look: what was counted in the last one does not count any more. */
    protected fun countsAnew() {
        stocked = null
    }

    protected fun inStore(store: Store): Stocked = stocked ?: Stocked(store).also { stocked = it }

    /** As [isBrought], for who only plans. */
    protected fun comes(store: Store, item: String, count: Int): Boolean =
        inStore(store).placeOf(item)?.id != at.building.id && at.stores.carrier.brings(at.building, item, count)

    fun carries(item: String): Int = hands.count(plain(item).type)

    /** For the owner, one sentence. Null: nothing is lacking. */
    val lacking: String?
        get() = lacks.takeIf { it.isNotEmpty() }?.let { "The tunnel needs ${named(it)} for the next support" + if (isComing) ". The courier is bringing what is missing" else "" }

    protected fun named(items: Map<String, Int>) = items.entries.map { (item, count) -> "$count ${item.replace('_', ' ')}${if (count == 1) "" else if (item.endsWith("ch")) "es" else "s"}" }
        .let { if (it.size < 2) it.joinToString() else it.dropLast(1).joinToString() + " and " + it.last() }

    /** What the owner should put into the hut. Null: nothing. */
    val toBring: String? get() = lacks.takeIf { it.isNotEmpty() && !isComing }?.let(::named)

    fun whySkipped(tunnel: Tunnel): String? = skipped[tunnel.key]?.takeIf { it.first > now }?.second

    /** The owner wants it to be tried again. */
    fun looksAgain(tunnel: Tunnel) {
        skipped -= tunnel.key
        tunnel.told = Tunnel.Told(tunnel.told.length)
    }

    /** Only cobblestone and supports are fetched by the pile. */
    protected fun pileOf(item: String): Int = when {
        item == COBBLESTONE -> COBBLESTONES
        tunnel == null -> 1
        else -> Tunnel.SUPPORT[item]?.times(AHEAD) ?: 1
    }

    // ---- Which tunnel

    /** Finds a tunnel in which there is something to do now. */
    protected fun choosesTunnel(shaft: Shaft, store: Store) {
        tunnel = null
        lacks = emptyMap()
        val level = at.building.workingLevel.also { chosenAt = it }
        val all = if (shaft.knowsOthers()) shaft.tunnels(level) else emptyList()
        val loaded = all.loaded()
        val toDig = all.filter { !it.told.isOver(level) }
        supplies = if (toDig.isEmpty()) emptyMap() else Tunnel.SUPPORT.mapValues { (_, count) -> count * AHEAD }
        // What is open first, wherever it is and whatever is lacking.
        val open = loaded.openOne()
        if (open != null) return takes(open)
        for (one in all) {
            if (whySkipped(one) != null || !hasWork(one, one in loaded, level, store)) continue
            return takes(one)
        }
    }

    private fun takes(one: Tunnel) {
        tunnel = one
        checked = null
    }

    /** The one rule for a tunnel that the miner has to go back to. */
    private fun List<Tunnel>.openOne() = find { whySkipped(it) == null && it.isOpen() }

    /** When a tunnel was left open, by a stop or somebody in the way, it goes there from the shaft, its finds or another tunnel that is not open. */
    protected fun comesBackToOpen(shaft: Shaft) {
        // Its own tunnel is open most of the time. So it looks right after the slice, not 30 seconds later: then the next one may be open.
        if (now < looksForOpen || tunnel?.isOpen() == true) return
        looksForOpen = now + Waits.SLOW
        if (!shaft.knowsOthers()) return
        takes(shaft.tunnels(at.building.workingLevel).loaded().openOne() ?: return)
        chosenAt = 0
    }

    /** Those that may be asked at all, with the right length. Also one that says it is finished: a crash may have taken a part of it back. */
    private fun List<Tunnel>.loaded() = filter { it.isLoaded(minOf(it.told.length + 1, Tunnel.LONGEST)) }.onEach(Tunnel::checkLength)

    private fun hasWork(one: Tunnel, isLoaded: Boolean, level: Int, store: Store): Boolean {
        val told = one.told
        if (!isLoaded) {
            if (!told.isOver(level)) skipped[one.key] = now to FAR
            return false
        }
        if (one.lacking().any { has(store, it.item, 1) }) return true
        if (told.isOver(level)) return !told.isClosed
        val missing = missing(store)
        if (missing.isNotEmpty()) {
            lacks = missing
            isComing = missing.all { (item, _) -> comes(store, item, Tunnel.SUPPORT.getValue(item)) }
        }
        return missing.isEmpty()
    }

    private fun has(store: Store, item: String, count: Int) = carries(item) >= count || !comes(store, item, count) && carries(item) + inStore(store).count(item) >= count

    /** What one support needs and neither the hands nor the store have. */
    private fun missing(store: Store): Map<String, Int> = Tunnel.SUPPORT.filterNot { (item, count) -> has(store, item, count) }.mapValues { (item, count) ->
        maxOf(1, count - carries(item) - inStore(store).countIn(at.building, item))
    }

    private fun leavesTunnel() {
        tunnel = null
    }

    // ---- What it does there

    /** One look. When nothing is left to do in its [tunnel] it chooses another one. */
    protected fun worksInTunnel(world: World, owner: Player, shaft: Shaft, store: Store) {
        val tunnel = tunnel ?: return
        val level = at.building.workingLevel
        inTheWay = null
        if (level != chosenAt && !tunnel.isOpen()) return leavesTunnel()
        try {
            val task = next(world, owner, tunnel, store, level)
            if (task != null) {
                if (wanted == null && goesTo(world, shaft, tunnel, task.step)) task.act()
                return
            }
        } catch (e: Ends) {
            val told = tunnel.told
            if (!told.isOver(level)) {
                tunnel.told = told.copy(endedAt = level, isShut = false, why = e.why)
                return
            }
            // When the rock at its end cannot become cobblestone, it stays as it is. What is open is tried again.
            if (!tunnel.isOpen()) tunnel.told = told.copy(isShut = true)
            skipped[tunnel.key] = now + IN_THE_WAY to e.why
        } catch (e: Skips) {
            skipped[tunnel.key] = now + e.ticks to e.why
        }
        if (level == chosenAt) choosesTunnel(shaft, store) else leavesTunnel()
    }

    /** What comes next. Null: there is nothing left to do, or it has to be fetched first: then it is [wanted]. */
    private fun next(world: World, owner: Player, tunnel: Tunnel, store: Store, level: Int): Task? {
        val told = tunnel.told
        val a = minOf(told.length + 1, Tunnel.LONGEST)
        if (!tunnel.isLoaded(a)) throw Skips(FAR, Waits.SLOW)
        val isOver = told.isOver(level)
        val here = tunnel.stepOf(a - 1)
        // What is open comes first: a support may be refused, and that must not keep a hole from being closed.
        if (!tunnel.isOpen()) tunnel.lacking().firstOrNull { has(store, it.item, 1) }?.let { piece ->
            return needing(store, piece.item, tunnel.stepOf(piece.a - 1)) { putsSupport(world, owner, tunnel, piece) }
        }
        if (!isOver) {
            tunnel.flood()?.let { throw Skips("${it.open()}, and somebody has to remove it", Waits.SLOW) }
            if (checked != "${tunnel.key} $a") {
                tunnel.whyNotAt(a, at.colony.claim, at.colonies.all().flatMap(at.colonies::buildingsOf))?.let { throw Ends(it) }
                checked = "${tunnel.key} $a"
            }
            if (tunnel.openCells().isEmpty()) {
                if (missing(store).isNotEmpty()) return null
                Tunnel.SUPPORT.entries.find { (item, count) -> carries(item) < count }?.let { return needing(store, it.key, here, it.value) {} }
            }
            tunnel.hole(a)?.let { throw Ends(it.open()) }
            tunnel.ceiling(a).find { it.type.hasGravity() }?.let { return needing(store, COBBLESTONE, here) { swaps(world, owner, tunnel, it) } }
            tunnel.rest(a)?.let { return Task(here) { digs(owner, tunnel, it) } }
            val holes = tunnel.holes()
            tunnel.ore(a, at.colony.claim)?.takeIf(::gives)?.let { ore ->
                val item = COBBLESTONE
                // For this hole and all that are open.
                if (carries(item) > holes.size) return Task(here) { takesOre(owner, tunnel, ore) }
                if (holes.isEmpty() && has(store, item, 1)) return needing(store, item, here) {}
            }
        }
        tunnel.holes().firstOrNull()?.let { hole ->
            if (hole.type.hasGravity() || !hole.isReplaceable) return Task(here) { Holes.remove(hole) }
            return needing(store, COBBLESTONE, tunnel.stepOf(tunnel.sliceBeside(hole) - 1)) { if (fills(world, owner, hole)) Holes.remove(hole) }
        }
        if (!isOver) return Task(here) {
            tunnel.told = tunnel.told.copy(length = a)
            wentWell()
        }
        tunnel.openCells().firstOrNull()?.let { return needing(store, COBBLESTONE, here) { if (fills(world, owner, it)) Dug.remove(it) } }
        if (told.isClosed) return null
        // Where nothing was dug the wall of the room is its end.
        tunnel.cells(a).takeIf { told.length > 0 }?.find { it !in Dug && it !in OwnStones && Shaft.isWall(it) && tunnel.whyNotOpen(it, at.colony.claim, isClosedAtOnce = true) == null }
            ?.let { return needing(store, COBBLESTONE, here) { swaps(world, owner, tunnel, it) } }
        return Task(here) { tunnel.told = tunnel.told.copy(isShut = true) }
    }

    /** [act], when it has [count] of [item] in its hands. Otherwise it goes for them first. */
    private fun needing(store: Store, item: String, step: Int, count: Int = 1, act: () -> Unit): Task {
        if (carries(item) < count) {
            if (!has(store, item, count)) throw Skips("there is no ${item.replace('_', ' ')} left", Waits.SLOW)
            wanted = item
        }
        return Task(step, act)
    }

    /** Whether what it works with is good enough for [ore]. By hand it digs as with a tool of iron. */
    private fun gives(ore: Block) = hands.tool?.isUsable != true || dropsOf(ore).any { !it.isEmpty }

    private fun checkOpen(tunnel: Tunnel, block: Block, isClosedAtOnce: Boolean = false) =
        tunnel.whyNotOpen(block, at.colony.claim, isClosedAtOnce)?.let { throw Ends(it) }

    private fun digs(owner: Player, tunnel: Tunnel, block: Block) {
        checkOpen(tunnel, block)
        if (breaks(block)) takesOut(owner, block, Dug)
    }

    private fun takesOre(owner: Player, tunnel: Tunnel, ore: Block) {
        if (breaks(ore) && tunnel.whyNotOpen(ore, at.colony.claim) == null) takesOut(owner, ore, Holes)
    }

    /** [takeAway], and it learns by that. Not by the cobblestone that a miner has put there: it could dig that again and again. */
    protected fun mines(block: Block, owner: Player): Boolean {
        val isOwn = block in OwnStones
        if (!takeAway(block, owner, ItemStack.of(Material.IRON_PICKAXE))) return false
        if (!isOwn) learns(Act.BLOCK_MINED)
        return true
    }

    /** That it was the miner is written down in the same tick, also after an error. */
    private fun takesOut(owner: Player, block: Block, into: Marks) {
        try {
            if (!mines(block, owner)) throw Ends("another plugin or a protected area does not let the miner dig ${block.describe()}")
        } finally {
            if (!Shaft.isWall(block)) into.add(block)
        }
        wentWell()
    }

    /** Cobblestone comes to where [block] is, in the same tick. If that goes wrong it is one of the [Holes] that are closed later. */
    private fun swaps(world: World, owner: Player, tunnel: Tunnel, block: Block) {
        checkOpen(tunnel, block, isClosedAtOnce = true)
        if (!breaks(block)) return
        takesOut(owner, block, Holes)
        if (fills(world, owner, block)) Holes.remove(block)
    }

    private fun fills(world: World, owner: Player, block: Block): Boolean {
        val isIn = puts(world, owner, block, Look.SOUTH, Step(mapOf(HERE to Part(COBBLESTONE)), COBBLESTONE, BELOW), hands)
        if (isIn) OwnStones.add(block)
        return isIn
    }

    private fun putsSupport(world: World, owner: Player, tunnel: Tunnel, piece: Tunnel.Piece) {
        val wall = piece.wall
        val away = Side.entries[(wall.ordinal + 2) % 4]
        val (part, against) = when (piece.item) {
            Tunnel.FENCE -> Part(piece.item, sides = setOf(wall)) to BELOW
            Tunnel.SLAB -> Part(piece.item, mapOf("type" to "bottom")) to BELOW
            else -> Part("wall_torch", facing = away) to Cell(wall.dx, 0, wall.dz)
        }
        if (!puts(world, owner, piece.block, tunnel.shaft.site.look, Step(mapOf(HERE to part), piece.item, against), hands)) return
        Supports.add(piece.block)
        wentWell()
    }

    /** False: somebody is in the way. */
    protected fun puts(world: World, owner: Player, block: Block, look: Look, step: Step, payer: Payer?): Boolean {
        val site = Site(block.position(), look)
        pause(PLACE_TICKS)
        // The miner itself is on the ladder, and may be where the next one comes.
        if (step.item != "ladder" && step.item != Tunnel.TORCH) {
            world.livingIn(site, step)?.let { (being, _) ->
                inTheWay = being.describe()
                pause(Waits.AGAIN)
                return false
            }
        }
        swingAt(world, block.position())
        world.place(site, step, owner, payer)?.let { throw Ends(it) }
        return true
    }

    // ---- Its way

    /** True: the ladder at [depth] is where it is now. Before that it is brought to the ladder, or it goes up or down. */
    protected fun climbs(shaft: Shaft, depth: Int): Boolean {
        val body = at.personOf()?.body ?: return false
        val here = body.location ?: return false
        if (!isOnLadder(shaft, body, here)) return false
        val goal = shaft.onLadder(depth.toDouble())
        val way = goal.y - here.y
        if (abs(way) <= CLIMB) {
            if (abs(way) > 0.1 || abs(here.x - goal.x) + abs(here.z - goal.z) > 0.1) body.putAt(goal)
            return true
        }
        body.putAt(goal.apply { y = here.y + CLIMB * sign(way) })
        return false
    }

    /** False: it was in a tunnel or in the middle of a room, and has come nearer to the ladder. */
    private fun isOnLadder(shaft: Shaft, body: Body, here: Location): Boolean {
        shaft.tunnelAt(here)?.let { inside ->
            glides(body, here, inside.path, 0)
            return false
        }
        val ladder = shaft.onLadder(0.0)
        val away = abs(here.x - ladder.x) + abs(here.z - ladder.z)
        val floor = shaft.rooms().map { shaft.onLadder(it.toDouble()).y }.find { abs(it - here.y) < SLIDES }
        if (away < CLIMB || floor == null) return true
        nears(body, here.clone().apply { y = floor }, ladder.apply { y = floor })
        return false
    }

    /** True: it stands at this [step] of the way into [tunnel]. */
    private fun goesTo(world: World, shaft: Shaft, tunnel: Tunnel, step: Int): Boolean {
        val body = at.personOf()?.body
        val here = body?.location
        if (here == null || !shaft.holds(here)) {
            entersShaft(world, shaft)
            return false
        }
        // It takes the colonist, and moves nobody.
        isAt(world, tunnel.path.first().position()) { null }
        val isInRoom = abs(here.y - tunnel.path.first().y) < SLIDES && shaft.tunnelAt(here).let { it == null || it.key == tunnel.key }
        if (!isInRoom) {
            climbs(shaft, tunnel.depth)
            return false
        }
        tunnel.path.subList(2, step + 1).flatMap { listOf(it, it.getRelative(0, 1, 0)) }.find { !it.isFree() }?.let {
            throw Skips("${it.describe()} is in the way", IN_THE_WAY)
        }
        return glides(body, here, tunnel.path, step)
    }

    /** From before the gate onto the ladder, in as many looks as it takes. */
    protected abstract fun entersShaft(world: World, shaft: Shaft)

    /** Goes along [path], whose blocks touch each other, to its [step]. True: it is there. */
    private fun glides(body: Body, from: Location, path: List<Block>, step: Int): Boolean {
        val here = from.clone().apply { y = path.first().y.toDouble() }
        fun at(i: Int) = path[i].location.clone().add(0.5, 0.0, 0.5)
        val goal = at(step)
        if (abs(here.x - goal.x) + abs(here.z - goal.z) < 0.1) return true
        val nearest = path.indices.minBy { at(it).distanceSquared(here) }
        // Past the nearest one already, or not yet: the next one towards the goal is right when it is not further than a block away.
        val next = (nearest + sign((step - nearest).toDouble()).toInt()).takeIf { at(it).distance(here) <= 1.01 } ?: nearest
        nears(body, here, at(next))
        return false
    }

    private fun nears(body: Body, here: Location, to: Location) {
        val way = to.toVector().subtract(here.toVector())
        body.putAt((if (way.length() <= CLIMB) to else here.clone().add(way.multiply(CLIMB / way.length()))).lookingFrom(here))
    }

    protected companion object {
        const val COBBLESTONE = "cobblestone"
        val HERE = Cell(0, 0, 0)

        /** So much cobblestone it takes along, and material for so many supports. */
        const val COBBLESTONES = 32
        const val AHEAD = 4

        const val FAR = "the land there is not loaded, because nobody is near"

        // In ticks.
        const val PLACE_TICKS = 6
        const val IN_THE_WAY = 20 * 300

        /** In blocks for each look: 4 in a second. */
        const val CLIMB = 0.4

        /** Less than so far somebody slides down a ladder from one look to the next. He is still in the room then. */
        const val SLIDES = 0.6
    }
}
