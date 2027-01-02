package graycolonycraft.mine

import graycolonycraft.building.BELOW
import graycolonycraft.building.Building
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.building.Part
import graycolonycraft.building.Side
import graycolonycraft.building.Step
import graycolonycraft.building.Store
import graycolonycraft.building.Tool
import graycolonycraft.building.canStandAt
import graycolonycraft.building.describe
import graycolonycraft.building.manyOf
import graycolonycraft.building.place
import graycolonycraft.building.plain
import graycolonycraft.building.some
import graycolonycraft.building.whyNotTakeAway
import graycolonycraft.feature.Waits
import graycolonycraft.feature.Workshop
import graycolonycraft.lumber.isLoadedAround
import graycolonycraft.lumber.position
import graycolonycraft.skill.Act
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import kotlin.random.Random

/** The level that a mine works at: while it is upgraded, the one below. */
internal val Building.workingLevel: Int get() = if (isUpgraded) level - 1 else level

/**
 * The miner of one mine. It digs the [Shaft] from the ladder, one block at a time. Before each block everything that the layer touches is made
 * tight with cobblestone; where that cannot be, or might harm something of a player's, the shaft ends. Then the miner digs its [tunnels][Digger].
 * When there is nothing to do in them it goes on in the rock around without changing it, and finds what [Finds] says. Whenever it waits it is above the ground. Server thread only.
 */
internal class Miner(at: Workshop, private val random: Random = Random) : Digger(at) {
    override val tool = Tool.PICKAXE

    /** It is on its way with what it has, until the hands are empty. */
    private var bringing = false

    /** Why the shaft does not go on, and how many finds are left until it looks again. */
    private var end: String? = null
    private var findsLeft = 0

    /** The level of the mine when its shaft had ended. At another one it looks at once whether the shaft goes on, or tunnels would come first. */
    private var endedAt = 0

    /** What ends the shaft and the owner has read of, once until the next start. */
    private val toldOf = HashSet<Block>()

    private var depth = 0

    override val doing: String
        get() {
            val y = at.building.corner.y - depth
            return when {
                bringing -> "the miner brings ${some(hands.contents.values.sum(), "item")} to the store"
                wanted != null -> "the miner fetches ${manyOf(wanted!!)}"
                inTheWay != null -> "the miner waits until $inTheWay is out of the way"
                tunnel != null -> tunnel!!.let { "the miner digs a tunnel to the ${it.way}, at height ${at.building.corner.y - it.depth}" }
                end != null -> "the miner digs at the bottom, at height $y. The shaft ends there: $end" + lacking?.let { ". $it" }.orEmpty()
                else -> "the miner digs the shaft, at height $y"
            }
        }

    /** Nobody is left at the bottom, whatever it waits for. */
    override fun waits(why: Waits): Boolean {
        val told = super.waits(why)
        leavesMine()
        return told
    }

    /** Out of the shaft or a tunnel, and before the gate at once: nobody else finds a way up a ladder. */
    fun leavesMine() {
        val body = at.personOf()?.body ?: return
        val here = body.location?.takeIf { it.world.key.toString() == at.building.corner.world } ?: return
        val shaft = shaftIn(here.world)
        if (shaft.holds(here) || shaft.isOnDoorstep(here)) {
            body.putAt(shaft.onRim())
            at.entrances?.isThrough(body)
        }
    }

    /** Nobody finds a way up a ladder: it climbs out first. */
    override fun canWalkToChest(world: World, of: Building): Boolean = comesUp(world, shaftIn(world))

    private fun shaftIn(world: World) = Shaft(world, at.building.site) { at.colonies.all().flatMap(at.colonies::buildingsOf).filter { it.type == MineFeature.TYPE } }

    override fun work(world: World, owner: Player) {
        countsAnew()
        val shaft = shaftIn(world)
        val store = store(world)
        if (hands.contents.values.sum() - Tunnel.SUPPORT.keys.sumOf(::carries) >= LOAD) bringing = true
        if (bringing) {
            if (comesUp(world, shaft) && deliver(world, store)) bringing = false
            return
        }
        wanted?.let { return fetchIt(world, shaft, store, it) }
        depth = shaft.ladders
        comesBackToOpen(shaft)
        if (tunnel != null) return worksInTunnel(world, owner, shaft, store)
        if (!goesDown(world, shaft)) return
        checkFlood(shaft)
        inTheWay = null
        if (findsLeft > 0 && at.building.workingLevel == endedAt) return find(shaft, store)
        var obstacle: Block? = null
        try {
            if (dig(world, owner, shaft, store)) {
                end = null
                return
            }
            end = "that is as deep as a mine of level ${at.building.workingLevel} goes"
        } catch (e: Ends) {
            end = e.why
            obstacle = e.obstacle
        }
        findsLeft = FINDS
        endedAt = at.building.workingLevel
        if (depth < Shaft.PERIOD - 1) {
            // It never got to its end: while it tries again it digs.
            val why = end
            end = null
            findsLeft = 0
            val advice = if (obstacle == null) "" else ". Remove it, or build the mine somewhere else"
            throw Waits("the shaft cannot go any deeper: $why", told = true, ticks = Waits.SLOW, advice = advice)
        }
        choosesTunnel(shaft, store)
        if (obstacle != null && toldOf.add(obstacle)) {
            val y = at.building.corner.y - depth
            val message = "The shaft of the mine ends at height $y: $end. Remove what is in the way and the miner will dig on after a while, or build the mine somewhere else."
            owner.sendMessage(text(message, NamedTextColor.YELLOW))
        }
    }

    private fun checkFlood(shaft: Shaft) =
        shaft.flood()?.let { throw Waits("there is ${it.describe()} in the shaft, and somebody has to remove it", told = true) }

    private fun fetchIt(world: World, shaft: Shaft, store: Store, item: String) {
        val count = minOf(carries(item) + store.count(item), pileOf(item))
        if (carries(item) >= count) {
            wanted = null
        } else if (comesUp(world, shaft)) {
            fetch(world, store, item, count)
        }
    }

    // ---- Up and down

    /** True: it is on the deepest ladder; before there is one, before the gate. */
    private fun goesDown(world: World, shaft: Shaft): Boolean {
        val body = at.personOf()?.body
        val here = body?.location
        if (depth == 0 || here == null || !shaft.holds(here)) {
            if (depth > 0) entersShaft(world, shaft) else return isAtRim(world, shaft)
            return false
        }
        // It takes the colonist, and moves nobody.
        isAt(world, shaft.ladder(depth).position()) { null }
        // The layer below is dug out and has no ladder yet: there it stands on the ground.
        if (shaft.opened > depth && here.y < shaft.onLadder(depth.toDouble()).y) return true
        return climbs(shaft, depth)
    }

    private fun isAtRim(world: World, shaft: Shaft): Boolean {
        if (!world.canStandAt(shaft.rim)) throw Waits("something is in the way in front of the gate of the mine", told = true)
        return isAt(world, shaft.rim) { shaft.rim }
    }

    override fun entersShaft(world: World, shaft: Shaft) {
        val isOnDoorstep = at.personOf()?.body?.location?.let(shaft::isOnDoorstep) == true
        if (!isOnDoorstep && !isAtRim(world, shaft)) return
        checkFlood(shaft)
        val body = at.personOf()?.body ?: return
        val here = body.location ?: return
        // Over a gate that redstone moves it steps.
        if (at.entrances?.opens(shaft.gate, body) != true) return body.putAt(shaft.onLadder(0.0))
        if (!glides(body, here, shaft.doorstep, 2)) return
        nears(body, here, shaft.onLadder(0.0))
        at.entrances?.isThrough(body)
    }

    /** True: it is not in the shaft. */
    private fun comesUp(world: World, shaft: Shaft): Boolean {
        val body = at.personOf()?.body ?: return true
        val here = body.location ?: return true
        val isOnDoorstep = shaft.isOnDoorstep(here)
        if (!isOnDoorstep && !shaft.holds(here)) return true
        isAt(world, shaft.ladder(0).position()) { null }
        // On its way up from the first ladder to the height of the gate it does not climb down again.
        val top = shaft.onLadder(0.0)
        val isOnTop = !isOnDoorstep && here.y > top.y - 0.1 && here.blockX == top.blockX && here.blockZ == top.blockZ
        if (!isOnDoorstep && !isOnTop && !climbs(shaft, 0)) return false
        // Over the last rung nobody can stay: between two looks it sinks a little, and goes on from there.
        val isOverTop = isOnTop && here.y > shaft.rim.y - SLIDES
        if (at.entrances?.opens(shaft.gate, body) != true) body.putAt(shaft.onRim())
        else if (!isOnDoorstep && !isOverTop) nears(body, body.location ?: return true, top.apply { y = shaft.rim.y.toDouble() })
        else if (glides(body, here, shaft.doorstep, 0) || body.location?.let(shaft::isOnDoorstep) == false) at.entrances?.isThrough(body)
        return false
    }

    // ---- The shaft

    /** One step. False: it is as deep as it may be. */
    private fun dig(world: World, owner: Player, shaft: Shaft, store: Store): Boolean {
        val opened = shaft.opened
        for (d in 1..opened) if (shaft.ladder(d).type != Material.LADDER) return putLadder(world, owner, shaft, store, d)
        if (opened > 0 && finishes(world, owner, shaft, store, opened)) return true
        if (putsTorch(world, owner, shaft, store)) return true
        val next = opened + 1
        if (next > shaft.limit(at.building.workingLevel)) return false
        if (!shaft.knowsOthers()) throw Ends("the land around another mine is not loaded, because nobody is near")
        shaft.layerNearTunnel(next)?.let { throw Ends(it) }
        if (takesOut(world, owner, shaft, store, shaft.ladder(next), next)) shaft.opened = next
        return true
    }

    private fun putLadder(world: World, owner: Player, shaft: Shaft, store: Store, d: Int): Boolean {
        val block = shaft.ladder(d)
        if (!block.isReplaceable) throw Ends("${block.describe()} is where a ladder should be", block)
        shaft.holder(d).let { if (!Shaft.isWall(it)) return true.also { _ -> close(world, owner, shaft, store, it) } }
        val new = d > shaft.ladders
        if (!new && hands.count(Material.LADDER) == 0) {
            if (comes(store, "ladder", 1)) throw awaits("ladders")
            if (inStore(store).count("ladder") == 0) throw Waits("a ladder is missing at ${block.place()}, and ${store.name} has none", told = true, brief = "no ladder", todo = "Put ladders into $house")
            wanted = "ladder"
            return true
        }
        val step = Step(mapOf(HERE to Part("ladder", facing = Side.AWAY)), "ladder", Cell(0, 0, -1))
        if (new) putsFirst({ shaft.ladders = it }, d, d - 1) { puts(world, owner, block, shaft.site.look, step, null) }
        else puts(world, owner, block, shaft.site.look, step, hands)
        wentWell()
        return true
    }

    /**
     * The free one at [d]: that it was there is written down before it is put there. So after an error in the middle of it the next one is paid. Only when
     * somebody has refused it nothing was there, and it is as [before].
     */
    private fun putsFirst(write: (Int) -> Unit, d: Int, before: Int, put: () -> Unit) {
        write(d)
        try {
            put()
        } catch (e: Ends) {
            write(before)
            throw e
        }
    }

    /** What is left to do in the deepest layer. False: nothing. */
    private fun finishes(world: World, owner: Player, shaft: Shaft, store: Store, d: Int): Boolean {
        for (block in shaft.rest(d)) {
            if (Shaft.isFloor(d)) {
                if (Shaft.isWall(block) && !block.type.hasGravity()) continue
                if (block.isReplaceable) close(world, owner, shaft, store, block) else takesOut(world, owner, shaft, store, block, d)
                return true
            }
            if (block.isReplaceable || Shaft.isFixture(block)) continue
            takesOut(world, owner, shaft, store, block, d)
            return true
        }
        return false
    }

    /** The first torch of each room costs nothing. One that is gone is put there again when the store has one. */
    private fun putsTorch(world: World, owner: Player, shaft: Shaft, store: Store): Boolean {
        for (d in LIGHT..shaft.opened step Shaft.PERIOD) {
            val block = shaft.torch(d)
            val new = d > shaft.torches
            if (!new && !block.isEmpty) continue
            if (!block.isEmpty) {
                shaft.torches = d
                continue
            }
            if (!new && hands.count(Material.TORCH) == 0) {
                if (comes(store, "torch", 1) || inStore(store).count("torch") == 0) continue
                wanted = "torch"
                return true
            }
            if (!Shaft.isWall(block.getRelative(shaft.site.look.dx, 0, shaft.site.look.dz))) continue
            val step = Step(mapOf(HERE to Part("wall_torch", facing = Side.TOWARDS)), "torch", Cell(0, 0, 1))
            if (new) putsFirst({ shaft.torches = it }, d, shaft.torches) { puts(world, owner, block, shaft.site.look, step, null) }
            else puts(world, owner, block, shaft.site.look, step, hands)
            return true
        }
        return false
    }

    /**
     * Works at [block], a part of the layer [d], and takes it into the hands in the end. True: it is gone. What is around it is looked at each time, also
     * right before it goes, because something may have changed meanwhile.
     */
    private fun takesOut(world: World, owner: Player, shaft: Shaft, store: Store, block: Block, d: Int): Boolean {
        val touched = shaft.wholeWalls(d) + shaft.layer(d + 1) + if (d > shaft.opened) shaft.layer(d) else emptyList()
        touched.firstNotNullOfOrNull(Shaft::holeAt)?.let {
            // Under sand it may be further down than the shaft will get: there nothing that grows goes.
            if (it !in touched && !it.isEmpty && !it.isLiquid) throw Ends("${it.describe()} is under sand or gravel beside the shaft", it)
            close(world, owner, shaft, store, it)
            return false
        }
        if (!shaft.isRock(block)) throw Ends("${block.describe()} is in the way and may belong to somebody", block)
        if (!breaks(block)) return false
        if (!mines(block, owner)) throw Ends("another plugin or a protected area does not let the miner dig ${block.describe()}")
        wentWell()
        return true
    }

    /** Cobblestone into [hole]: air, water or lava, but nothing that may belong to a room of a player. */
    private fun close(world: World, owner: Player, shaft: Shaft, store: Store, hole: Block) {
        if (!shaft.mayGiveWay(hole)) throw Ends("${hole.describe()} is right beside the shaft and may belong to somebody", hole)
        if (!world.isLoadedAround(hole.x, hole.z, Shaft.AROUND)) throw Waits("the land around the shaft is not loaded, because nobody is near")
        shaft.signOfPlayers(hole)?.let { throw Ends("there is a hole at ${hole.place()}, and ${it.describe()} near it may belong to somebody", it) }
        if (hands.count(Material.COBBLESTONE) == 0) {
            if (inStore(store).count(COBBLESTONE) == 0) throw Ends("the miner needs cobblestone to close the hole at ${hole.place()}")
            wanted = COBBLESTONE
            return
        }
        // Nobody could put a block into leaves or kelp: they are taken away first, as by the owner. In one go, so that no water comes in.
        if (!hole.isReplaceable) whyNotTakeAway(listOf(hole), owner)?.let { throw Ends(it) }
        val step = Step(mapOf(HERE to Part(COBBLESTONE)), COBBLESTONE, BELOW)
        if (puts(world, owner, hole, Look.SOUTH, step, hands)) OwnStones.add(hole)
    }

    // ---- At its end

    /** It works at the rock below or beside it as if it broke it, and its tool wears, but the rock stays. */
    private fun find(shaft: Shaft, store: Store) {
        // Below may be anything, such as water: that would take far too long.
        val block = (listOf(shaft.ladder(depth + 1)) + shaft.walls(depth)).find(shaft::isRock) ?: shaft.holder(depth)
        if (!breaks(block)) return
        findsLeft--
        hands.add(Finds.one(at.building.workingLevel, random), 1, block.position(), isNew = true)
        learns(Act.ROCK_SEARCHED)
        wear(block)
        pause(FIND_TICKS)
        wentWell()
        choosesTunnel(shaft, store)
    }

    private companion object {
        /** So many items it carries before it brings them home. */
        const val LOAD = 128

        /** So many finds until it looks whether the shaft can go on. */
        const val FINDS = 20

        /** The layer of each room that has the torch. */
        const val LIGHT = 2

        // In ticks.
        const val FIND_TICKS = 100
    }
}

/** What the miner finds in the rock when the shaft is dug out: mostly cobblestone. */
internal object Finds {
    /** Of 1000 finds, by the level of the mine. */
    val rates: List<Map<Material, Double>> = listOf(
        mapOf(Material.COAL to 40.0, Material.RAW_IRON to 15.0),
        mapOf(Material.COAL to 50.0, Material.RAW_IRON to 20.0, Material.RAW_GOLD to 4.0, Material.REDSTONE to 8.0),
        mapOf(Material.COAL to 60.0, Material.RAW_IRON to 25.0, Material.RAW_GOLD to 6.0, Material.REDSTONE to 12.0),
        mapOf(Material.COAL to 70.0, Material.RAW_IRON to 30.0, Material.RAW_GOLD to 8.0, Material.REDSTONE to 15.0, Material.DIAMOND to 1.5),
    )

    fun one(level: Int, random: Random): Material {
        var left = random.nextDouble(1000.0)
        for ((type, rate) in rates[level.coerceIn(1, rates.size) - 1]) {
            if (left < rate) return type
            left -= rate
        }
        return Material.COBBLESTONE
    }
}
