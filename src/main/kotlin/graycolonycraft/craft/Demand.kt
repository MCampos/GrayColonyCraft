package graycolonycraft.craft

import graycolonycraft.building.Building
import graycolonycraft.colony.Colony
import graycolonycraft.feature.LOOK_TICKS
import graycolonycraft.feature.Request
import graycolonycraft.feature.Shared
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

    /** The building of this [trade], when somebody could work there. */
    fun hutOf(colony: Colony, trade: Trade): Building? = shared.colonies.buildingsOf(colony).find { it.type == trade.type && it.isInUse }

    /** Who could make [item], with its recipe, also when nobody has taught it. Null: there is no such building. */
    fun makerOf(colony: Colony, item: String): Pair<Trade, Recipe>? =
        trades.firstNotNullOfOrNull { trade -> trade.recipeFor(item)?.let { trade to it } }?.takeIf { (trade, _) -> hutOf(colony, trade) != null }

    /** By which recipe somebody makes [type] here. Null: nobody does. */
    fun knownFor(colony: Colony, type: Material): Recipe? = makerOf(colony, type.key.key)?.takeIf { (trade, recipe) ->
        val hut = hutOf(colony, trade)!!
        recipe.key in shared.colonies.taughtIn(hut) && shared.colonies.workerOf(hut) != null
    }?.second

    /** What is wanted of [trade] and it has not been taught, the most urgent first. */
    fun untaught(colony: Colony, trade: Trade, hut: Building, age: Int = SECOND): List<Recipe> {
        val taught = shared.colonies.taughtIn(hut)
        return of(colony, age).mapNotNull { toTeachFor(trade, it, taught) }.distinct()
    }

    /** What the owner should teach, so that [request] can be made. Null: this [trade] does not make it, or knows how to. */
    fun toTeachFor(trade: Trade, request: Request, taught: Collection<String>): Recipe? =
        trade.recipesFor(request).filter { it.precious == null }.takeIf { all -> all.none { it.key in taught } }?.firstOrNull()

    companion object {
        const val SECOND = 20
        private var last: Demand? = null

        /** One for all features that run together. */
        fun of(shared: Shared): Demand = last?.takeIf { it.shared === shared } ?: Demand(shared).also { last = it }
    }
}
