package graycolonycraft.craft

import graycolonycraft.building.Building
import graycolonycraft.colony.Colony
import graycolonycraft.feature.LOOK_TICKS
import graycolonycraft.feature.Request
import graycolonycraft.feature.Shared
import graycolonycraft.mine.workingLevel
import org.bukkit.Material
import java.util.UUID

/**
 * What is wanted and who can make it, for the makers of all trades together. To work that out takes some milliseconds, so there is one list for all of them,
 * a second old at most when it has to be, and whatever costs as much needs a [turn].
 */
internal class Demand private constructor(private val shared: Shared) {
    private class Seen(val all: List<Request>, val at: Int)

    /** Who waits for a [turn], the first in front, and when each has asked last. */
    private class Line(var givenAt: Int = -1, var seenAt: Int = -1, val waiting: LinkedHashMap<Any, Int> = LinkedHashMap())

    /** By the id of the colony. */
    private val lists = HashMap<UUID, Seen>()
    private val lines = HashMap<UUID, Line>()
    private val trades = mutableListOf<Trade>()

    /** What [trade] makes [what] for a colony. Its material is asked for once, however many huts could make it. */
    private data class Work(val colony: UUID, val trade: String, val what: String)

    /** The [hut] asks for the material of a [Work]. Since [quietSince] it has not looked at its list, as another one saw it at [seenAt] the last time. */
    private class Claim(val hut: UUID, var quietSince: Int? = null, var seenAt: Int = 0)

    private val claims = HashMap<Work, Claim>()

    /** When each hut has looked at its list the last time. */
    private val looks = HashMap<UUID, Int>()

    fun add(trade: Trade) {
        trades += trade
    }

    /**
     * Ask before each [graycolonycraft.feature.Wanted.promise], [graycolonycraft.feature.Wanted.stillWanted] and look at the chests: there is one of these in a
     * tick for a colony, over all trades. False: [who] stands in line now, and has to ask again at each look of a worker, or it loses its place. They look in the
     * same order each time, so without the line the first one would have every turn.
     */
    fun turn(colony: Colony, who: Any): Boolean {
        val now = shared.plugin.server.currentTick
        val line = lines.getOrPut(colony.id) { Line() }
        if (line.seenAt != now) line.waiting.values.removeIf { now - it > 2 * LOOK_TICKS }
        line.seenAt = now
        line.waiting[who] = now
        if (line.givenAt == now || line.waiting.keys.first() != who) return false
        line.givenAt = now
        line.waiting -= who
        return true
    }

    /** What nobody has and nobody makes, the most urgent first, as it was about [age] ticks ago. Never ask from inside [graycolonycraft.feature.Running.requests]. */
    fun of(colony: Colony, age: Int = SECOND): List<Request> {
        val now = shared.plugin.server.currentTick
        lists[colony.id]?.takeIf { now - it.at < age }?.let { return it.all }
        if (!turn(colony, lists)) return lists[colony.id]?.all.orEmpty()
        return shared.wanted.toMake(colony).also { lists[colony.id] = Seen(it, now) }
    }

    /** The buildings of this [trade] where somebody could work, the oldest first. Each has its own recipes. */
    fun hutsOf(colony: Colony, trade: Trade): List<Building> = shared.colonies.buildingsOf(colony).filter { it.type == trade.type && it.isInUse }

    /** What has been taught in any hut of this [trade]: one that knows how to make something is enough. */
    fun taughtIn(colony: Colony, trade: Trade): Set<String> = hutsOf(colony, trade).flatMapTo(HashSet()) { shared.colonies.knownIn(it, trade) }

    /**
     * The hut of this [trade] that the owner should teach something new, so that he is told of one only: the oldest with a worker and room for another
     * recipe, else the oldest with room, else the oldest. Null: there is none.
     */
    fun hutToTeach(colony: Colony, trade: Trade): Building? {
        val huts = hutsOf(colony, trade)
        if (huts.size < 2) return huts.firstOrNull()
        val withRoom = huts.filter { shared.colonies.taughtIn(it).size < trade.roomAt(it.workingLevel) }
        return withRoom.find { shared.colonies.workerOf(it) != null } ?: withRoom.firstOrNull() ?: huts.first()
    }

    /** Who could make [item], with its recipe, also when nobody has taught it. Null: there is no such building. */
    fun makerOf(colony: Colony, item: String): Pair<Trade, Recipe>? =
        trades.firstNotNullOfOrNull { trade -> trade.recipeFor(item)?.let { trade to it } }?.takeIf { (trade, _) -> hutsOf(colony, trade).isNotEmpty() }

    /** All that the crafters of [colony] can make, if somebody teaches them, and whether somebody has. What uses up something precious is there only when it is taught. */
    fun products(colony: Colony): Map<Material, Boolean> {
        val all = LinkedHashMap<Material, Boolean>()
        for (trade in trades) {
            if (hutsOf(colony, trade).isEmpty()) continue
            val taught = taughtIn(colony, trade)
            for (recipe in trade.recipes) if (recipe.key in taught || recipe.precious == null) all.merge(recipe.product, recipe.key in taught, Boolean::or)
        }
        return all
    }

    /** By which recipe somebody makes [type] here. Null: nobody does. */
    fun knownFor(colony: Colony, type: Material): Recipe? = makerOf(colony, type.key.key)?.takeIf { (trade, recipe) ->
        hutsOf(colony, trade).any { recipe.key in shared.colonies.knownIn(it, trade) && shared.colonies.workerOf(it) != null }
    }?.second

    /**
     * What is wanted of [trade], no hut of it has been taught, and this [hut] should be, the most urgent first. See [hutToTeach]. What only the minimum stock
     * lacks or the owner has ordered for himself is not in it: that stands on the list, and calls nobody.
     */
    fun untaught(colony: Colony, trade: Trade, hut: Building, age: Int = SECOND): List<Recipe> {
        if (hutToTeach(colony, trade)?.id != hut.id) return emptyList()
        val taught = taughtIn(colony, trade)
        return of(colony, age).filter { it.isNeeded }.mapNotNull { toTeachFor(trade, it, taught) }.distinct()
    }

    /** What the owner should teach, so that [request] can be made. Null: this [trade] does not make it, or knows how to. */
    fun toTeachFor(trade: Trade, request: Request, taught: Collection<String>): Recipe? =
        trade.recipesFor(request).filter { it.precious == null }.takeIf { all -> all.none { it.key in taught } }?.firstOrNull()

    // ---- Who asks for the material

    /** The worker of [hut] looks at its list now. */
    fun looks(hut: Building) {
        looks[hut.id] = shared.plugin.server.currentTick
    }

    /**
     * Whether [hut] is the one that asks for the material of [what], which several huts of the [trade] can make: else each of them would, and twice as much
     * would be made or brought. The first one that lacks it does, until it [lets go][keepOnly] of it. Another one takes its place only when that one has not
     * looked at its list for [QUIET] ticks while the other did: at night all rest, and in the morning it is the same one as before.
     */
    fun asksFor(colony: Colony, trade: Trade, hut: Building, what: String): Boolean {
        val work = Work(colony.id, trade.type, what)
        val claim = claims.getOrPut(work) { Claim(hut.id) }
        if (claim.hut == hut.id) {
            claim.quietSince = null
            return true
        }
        val now = shared.plugin.server.currentTick
        val other = hutsOf(colony, trade).find { it.id == claim.hut }
        val isThere = other != null && shared.colonies.workerOf(other) != null
        if (isThere && now - (looks[claim.hut] ?: now) <= AWAKE) {
            claim.quietSince = null
            return false
        }
        val since = claim.quietSince?.takeIf { now - claim.seenAt <= AWAKE } ?: now
        claim.quietSince = since
        claim.seenAt = now
        if (isThere && now - since < QUIET) return false
        claims[work] = Claim(hut.id)
        return true
    }

    /** Of all that [hut] was to ask the material for it still needs only that of [whats]. */
    fun keepOnly(hut: Building, whats: Set<String>) {
        claims.entries.removeIf { (work, claim) -> claim.hut == hut.id && work.what !in whats }
    }

    /** False: another hut has taken the place of [hut] for one of [whats], so what it asks for is old. */
    fun stillAsksFor(hut: Building, whats: Set<String>): Boolean = whats.all { what -> claims[Work(hut.colony, hut.type, what)]?.hut == hut.id }

    companion object {
        const val SECOND = 20

        /** In ticks. Who works looks at its list more often than that, also when it has to wait for its turn. */
        private const val AWAKE = 200
        private const val QUIET = 600
        private var last: Demand? = null

        /** One for all features that run together. */
        fun of(shared: Shared): Demand = last?.takeIf { it.shared === shared } ?: Demand(shared).also { last = it }
    }
}
