package graycolonycraft.fisher

import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.Tool
import graycolonycraft.building.blockAt
import graycolonycraft.building.canStandAt
import graycolonycraft.building.holdsLiquid
import graycolonycraft.building.isUsable
import graycolonycraft.building.putSafely
import graycolonycraft.building.some
import graycolonycraft.colony.BlockPosition
import graycolonycraft.feature.Day
import graycolonycraft.feature.LOOK_TICKS
import graycolonycraft.feature.Labourer
import graycolonycraft.feature.TURN_TICKS
import graycolonycraft.feature.Waits
import graycolonycraft.feature.Workshop
import graycolonycraft.life.Weather
import graycolonycraft.mine.workingLevel
import graycolonycraft.skill.Act
import org.bukkit.Location
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.loot.LootContext
import org.bukkit.loot.LootTables
import java.util.UUID
import kotlin.math.abs
import kotlin.random.Random
import kotlin.random.asJavaRandom

/** What comes out of the water at a place for one pull with a rod, in the name of a player. */
internal typealias Catch = (Location, Player, ItemStack) -> Collection<ItemStack>

/** Where the fishers of all huts stand, by the hut. Two never stand in one place. */
internal typealias Stands = MutableMap<UUID, BlockPosition>

/**
 * The fisher of one hut. It walks to the nearest water on dry land, casts, waits and pulls in, until it has enough; then it brings the catch to
 * the barrels of its own hut. There is no hook in the world: the line is only shown, so nothing of it can stay behind. Server thread only.
 */
internal class Fisher(
    at: Workshop,
    private val stands: Stands,
    private val random: Random = Random,
    private val catch: Catch = { place, owner, rod -> ofTheGame(place, owner, rod, random) },
) : Labourer(at) {
    override val tool = Tool.FISHING_ROD
    override val withoutTool = "cannot fish without one"
    override val worksByHand = false

    /** It is on its way with what it has, until the hands are empty. */
    private var bringing = false

    /** Where it fishes. It looks for one anew each time that it leaves its hut. */
    private var spot: Spot? = null

    /** The dry way that it is on, from the hut outwards, and at which point of it it was last. Null: it still has to get to one. */
    private var track: List<BlockPosition> = emptyList()
    private var passed: Int? = null

    /** It is on its way home on [track], or it is there. */
    private var homeward = false
    private var isHome = false

    /** Whose way that was. Another body is somewhere else. */
    private var walker: Body? = null

    /** It has turned to the water, and for how many ticks nothing bites yet. Null: the line is not cast. */
    private var turned = false
    private var biteIn: Double? = null
    private var looks = 0

    private val load get() = hands.contents.values.sum()

    override val doing: String
        get() = when {
            bringing -> "the fisher brings ${some(load, "item")} to the hut"
            biteIn != null || turned -> "the fisher fishes"
            else -> "the fisher walks to the water"
        }

    /** Whatever it is called away for: what it has goes home first when it is back. */
    override fun waits(why: Waits): Boolean {
        if (!hands.isEmpty) bringing = true
        isLost()
        return super.waits(why)
    }

    /** From the water it goes home by the dry way before it walks anywhere else. */
    override fun canWalkToChest(world: World, of: Building): Boolean = comesHome(world)

    override fun work(world: World, owner: Player) {
        val body = at.personOf()?.body
        if (body !== walker) {
            walker = body
            isLost()
        }
        getsOut(world)
        if (load >= LOAD) bringing = true
        if (bringing) {
            if (comesHome(world) && bringsCatch(world)) bringing = false
            return
        }
        // Also when its chest is gone: then that is what it says.
        store(world)
        val rod = hands.tool?.takeIf { it.isUsable }
        if (rod == null && !hands.isEmpty) {
            bringing = true
            return
        }
        // The owner has read it already, as of every worker without a tool.
        if (rod == null) throw if (toolIsBrought) awaits("a fishing rod") else Waits("there is no fishing rod. Put one into the barrel of the hut")
        // Whoever is not called inside anyway.
        if (Day.isNight(world)) throw Waits("nobody fishes at night")
        if (Weather.isWet(world, at.building.corner)) throw Waits("nobody fishes in the rain")
        // It may have been to another building since, for its rod.
        if (isHome) isLost()
        val there = spot?.takeIf { it.isGood(world) && isOnWayTo(world, it) }
        if (there == null && !comesHome(world)) return
        val spot = there ?: findSpot(world)
        if (goes(world, spot.way.lastIndex)) fish(world, owner, spot, rod)
    }

    // ---- The way

    /** What made it a place to fish is still so, and no other fisher has it. */
    private fun Spot.isGood(world: World) = stand !in taken() && waters(world).isGood(this)

    /** Where the fishers of the other huts stand. */
    private fun taken(): Set<BlockPosition> {
        val others = stands.filter { (hut, _) -> hut != at.building.id }
        if (others.isEmpty()) return emptySet()
        val huts = at.colonies.all().flatMap(at.colonies::buildingsOf).filter { it.isInUse }.map { it.id }.toSet()
        return others.filterKeys(huts::contains).values.toSet()
    }

    private fun waters(world: World) = Waters(world, at.building.site, at.building.design!!, at.colony.claim)

    private fun findSpot(world: World): Spot {
        leaveSpot()
        val found = waters(world).find(taken())
        val spot = found.spot ?: throw Waits(found.whyNot!!, told = true, ticks = Waits.SLOW, brief = "no place to fish")
        stands[at.building.id] = spot.stand
        isHome = false
        track = spot.way
        return spot.also { this.spot = it }
    }

    private fun leaveSpot() {
        stands -= at.building.id
        spot = null
        isLost()
    }

    /** From here on it may be anywhere. */
    private fun isLost() {
        track = emptyList()
        passed = null
        homeward = false
        isHome = false
        reelIn()
    }

    /** Along the [track], from where it is to the point [to]. True: it is there. */
    private fun goes(world: World, to: Int): Boolean {
        val from = passed
        val next = when {
            // First onto the way: from beside it the next step could lead through water.
            from == null -> nearest(world, track) ?: if (homeward) track.lastIndex else 0
            from < to -> from + 1
            from > to -> from - 1
            else -> to
        }
        if (!isAt(world, track[next]) { track[next] }) return false
        passed = next
        return next == to
    }

    /** The point of [way] that it is beside. Null: it is somewhere else. */
    private fun nearest(world: World, way: List<BlockPosition>): Int? {
        val here = whereIn(world) ?: return null
        return way.indices.find { way[it].run { abs(x + 0.5 - here.x) < NEAR && abs(z + 0.5 - here.z) < NEAR && abs(y - here.y) < NEAR } }
    }

    private fun whereIn(world: World) = at.personOf()?.body?.location?.takeIf { it.world == world }

    /** Whether it can go on to [spot] from where it is. */
    private fun isOnWayTo(world: World, spot: Spot): Boolean {
        if (track === spot.way) return true
        if (homeward || nearest(world, spot.way) == null) return false
        track = spot.way
        return true
    }

    /**
     * The one way back, wherever it is and whatever took it there: it looks for a dry way from that place to its hut, and walks on it. True: it is
     * there. When there is no such way, or when it is out of reach of the hut's land, it walks as everybody does.
     */
    private fun comesHome(world: World): Boolean {
        if (isHome) return true
        reelIn()
        if (!homeward) {
            val here = whereIn(world)?.run { BlockPosition(world.key.toString(), blockX, blockY, blockZ) }
            track = here?.let { waters(world).wayFrom(it) }.orEmpty()
            passed = null
            homeward = true
        }
        if (track.isNotEmpty() && !goes(world, 0)) return false
        leaveSpot()
        isHome = true
        return true
    }

    /** Somebody has pushed it in, or dug the ground away under it. */
    private fun getsOut(world: World) {
        val point = passed?.let(track::getOrNull) ?: return
        val body = at.personOf()?.body ?: return
        if (body.location?.takeIf { it.world == world }?.block?.holdsLiquid() != true) return
        reelIn()
        val isOut = !world.canStandAt(point) || body.putSafely(point.middle(world))
        // On its way: there is water on it now, so it looks for another one. Also when something beside it hurts by now.
        if (!isOut || homeward || passed != track.lastIndex) leaveSpot()
    }

    // ---- The catch

    /** Into the barrels of its own hut, one after the other. True: the hands are empty. */
    private fun bringsCatch(world: World): Boolean {
        if (hands.isEmpty) return true
        val own = at.stores.ownOf(world, at.building) ?: throw Waits("the hut has no barrel", told = true)
        own.whyNot?.let { throw Waits(it, told = true) }
        return deliver(world, own)
    }

    /** One look at the water: it turns to it, casts, waits for a bite, and pulls in. */
    private fun fish(world: World, owner: Player, spot: Spot, rod: ItemStack) {
        val place = spot.float.middle(world).add(0.0, 0.9, 0.0)
        if (!turned) {
            turned = true
            turnTo(world, spot.float)
            return pause(TURN_TICKS)
        }
        val left = biteIn
        if (left == null) {
            swingAt(world, spot.float)
            world.playSound(spot.stand.middle(world), Sound.ENTITY_FISHING_BOBBER_THROW, 0.5f, 0.5f)
            world.playSound(place, Sound.ENTITY_FISHING_BOBBER_SPLASH, 0.2f, 1.2f)
            world.spawnParticle(Particle.SPLASH, place, 8, 0.1, 0.0, 0.1, 0.0)
            biteIn = ticksToBite(rod.getEnchantmentLevel(Enchantment.LURE), random).toDouble()
            looks = 0
            return
        }
        if (looks++ % SHOWN_LOOKS == 0) {
            turnTo(world, spot.float)
            world.spawnParticle(Particle.FISHING, place, 2, 0.1, 0.0, 0.1, 0.0)
        }
        val now = left - LOOK_TICKS * (at.personOf()?.speed ?: 1.0) * speedAt(at.building.workingLevel)
        biteIn = now
        if (now > 0) return
        biteIn = null
        swingAt(world, spot.float)
        world.playSound(place, Sound.ENTITY_FISHING_BOBBER_SPLASH, 0.25f, 1f)
        world.playSound(spot.stand.middle(world), Sound.ENTITY_FISHING_BOBBER_RETRIEVE, 0.5f, 0.5f)
        world.spawnParticle(Particle.SPLASH, place, 20, 0.2, 0.0, 0.2, 0.0)
        // The hands hold plain things only. A worn boot or a bottle would come out as another thing than it was, so it goes back into the water.
        val kept = catch(place, owner, rod).filter { !it.isEmpty && ItemStack.of(it.type).isSimilar(it) }
        hands.add(kept)
        if (kept.isNotEmpty()) learns(Act.FISH_CAUGHT)
        wear(world.blockAt(spot.stand))
        wentWell()
    }

    private fun reelIn() {
        turned = false
        biteIn = null
    }

    private fun BlockPosition.middle(world: World) = Location(world, x + 0.5, y.toDouble(), z + 0.5)

    companion object {
        /** With so many things it goes home. */
        const val LOAD = 32

        /** In blocks. */
        private const val NEAR = 1.0

        /** Every two seconds something is seen at the float. */
        private const val SHOWN_LOOKS = 40 / LOOK_TICKS

        /** From the pull to the next cast, for a player who does nothing else, with the flight of the hook. In ticks. */
        private const val AGAIN = 30

        /** Each level is a tenth of the first one faster. */
        fun speedAt(level: Int): Double = 1 + 0.1 * (level - 1)

        /** As the game rolls it for a player's hook: until a fish comes, less 5 seconds for each level of [lure], and until it bites. */
        fun ticksToBite(lure: Int, random: Random): Int {
            // With more than 5 no fish would ever come.
            val less = 100 * lure.coerceIn(0, 5)
            val until = generateSequence { random.nextInt(100, 601) - less }.first { it > 0 }
            return until + random.nextInt(20, 81) + AGAIN
        }

        /**
         * Out of the game's own list for fishing, with Luck of the Sea. The list gives treasure only for a hook in open water, and there is
         * no hook here.
         */
        fun ofTheGame(place: Location, owner: Player, rod: ItemStack, random: Random): Collection<ItemStack> {
            val luck = rod.getEnchantmentLevel(Enchantment.LUCK_OF_THE_SEA).toFloat()
            // The list wants to know a rod, and only a player can have one here; no entry of it asks which.
            return LootTables.FISHING.lootTable.populateLoot(random.asJavaRandom(), LootContext.Builder(place).luck(luck).killer(owner).build())
        }
    }
}
