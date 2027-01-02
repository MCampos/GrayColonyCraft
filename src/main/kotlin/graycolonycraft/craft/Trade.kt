package graycolonycraft.craft

import graycolonycraft.building.Building
import graycolonycraft.building.Job
import graycolonycraft.building.inOneList
import graycolonycraft.building.manyOf
import graycolonycraft.colony.ColonyService
import graycolonycraft.feature.Request
import graycolonycraft.food.item
import graycolonycraft.skill.Act
import org.bukkit.Material
import org.bukkit.Sound

/** [count] of one of [any], all of the same: the game leaves open of which. The first is what is asked for when nothing speaks for another one. */
internal class Need(val count: Int, val any: List<Material>)

/**
 * What a worker can be taught: so many of [product] out of [needs], as the game itself makes them. In one step it is done [atOnce] times at most. The
 * database holds the [key]. It can be taught [from] this level on. With [precious], as in "diamonds", it uses up something that the owner would miss: its
 * material is never asked for and nobody proposes to teach it, and its page says so.
 */
internal class Recipe(val product: Material, val makes: Int, val needs: List<Need>, val atOnce: Int = 1, val from: Int = 1, val precious: String? = null) {
    val key: String = product.key.toString()

    /** How often it has to be done for [count] of them. */
    fun timesFor(count: Int): Int = (count + makes - 1) / makes
}

/** A kind of building whose worker makes things at its [table] when somebody asks for them. How one is added: docs/CRAFTERS.md. */
internal open class Trade(val type: String, val job: Job, val table: String, val recipes: List<Recipe>) {
    private val byItem = recipes.associateBy { it.product.item }
    val keys: Set<String> = recipes.mapTo(LinkedHashSet()) { it.key }

    /** Who works here knows all its recipes from the start, and nobody can teach them or take them away. */
    open val knowsAll: Boolean get() = false

    /** So many steps at a time, that something more urgent does not wait long. */
    open val load: Int get() = 16

    /** So often at most [recipe] is done in one step at a hut of this [level]. */
    open fun atOnce(recipe: Recipe, level: Int): Int = recipe.atOnce

    /** How long a step takes at the usual speed, in ticks. */
    open fun ticksFor(level: Int): Int = Crafter.ticksAt(level)

    /** By what its worker learns, once for each step. */
    open val act: Act get() = Act.PIECE_MADE

    /** What is heard now and then while it works. */
    open val sound: Sound? get() = null

    init {
        require(byItem.size == recipes.size) { "$type makes something in two ways" }
    }

    /** By a name as in [graycolonycraft.feature.Request.item]. */
    fun recipeFor(item: String): Recipe? = byItem[item]

    /** All by which it could make what [request] asks for, the one to be used first in front. A tool of any kind is for a trade that says so. */
    open fun recipesFor(request: Request): List<Recipe> = if (request.kind == null) listOfNotNull(recipeFor(request.item)) else emptyList()

    /** At which blocks of its building [product] is made, the one that fits best first. Where none of them is there it is the [table]. */
    open fun stationsFor(product: Material): List<String> = emptyList()

    /** [wanted], the most urgent first, in the order in which material is spent on it. */
    open fun inTurn(wanted: List<Request>): List<Request> = wanted

    /** The same for this trade: at the highest level one can know all its recipes. */
    fun roomAt(level: Int): Int = if (level >= 5) maxOf(room(level), recipes.size) else room(level)

    companion object {
        /** How many recipes one can know at this [level]. */
        fun room(level: Int): Int = 10 shl (level.coerceIn(1, 5) - 1)
    }
}

/** The recipes by which [hut], one of this [trade], can make something, by their keys. */
internal fun ColonyService.knownIn(hut: Building, trade: Trade): Set<String> = if (trade.knowsAll) trade.keys else taughtIn(hut)

/** One of it, as in "oak slab": for a title. */
internal val Material.words: String get() = item.replace('_', ' ')

/** However many of it, as in "oak slabs". */
internal val Material.many: String get() = manyOf(item)

/** As in "oak stairs, oak slabs and 3 more". */
internal fun List<Material>.inWords(most: Int = 3): String = (take(most).map { it.many } + listOfNotNull("${size - most} more".takeIf { size > most })).inOneList()
