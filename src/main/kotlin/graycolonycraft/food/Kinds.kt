package graycolonycraft.food

import graycolonycraft.building.manyOf
import graycolonycraft.colony.Life
import org.bukkit.Material
import kotlin.math.roundToInt

/** A kind of food. A meal of it gives its [benefit] for a day; bread only fills. */
internal enum class Kind(val title: String, val benefit: String) {
    BREAD("bread", "fills"),
    MEAT("meat", "works 15% faster"),
    FISH("fish", "heals twice as fast and takes 20% less damage"),
    PLANTS("vegetables and fruit", "gets hungry 25% slower"),
    SWEETS("sweets", "is 2 points happier"),
}

/** Something to eat: its [points] for a player, and its [kinds]. What is of no kind, such as raw meat, only fills. [inBowl]: the bowl is left. */
internal class Food(val points: Int, vararg kinds: Kind, val inBowl: Boolean = false) {
    val kinds: Set<Kind> = kinds.toSet()
}

/** In [Life.lived], which goes on by one in each minute in which somebody gets hungrier: a day of the game has 20. */
internal const val MINUTES = 20

/** In days: so long a kind counts for the variety. */
private const val VARIETY = 3

private const val NEVER = -1

/** The game's name for it, as in [Life.meals]. */
internal val Material.item: String get() = key.key

/** When [life] had [kind] the last time, by its [Life.lived]. */
private fun lastOf(life: Life, kind: Kind): Int =
    life.meals.maxOfOrNull { (item, at) -> if (kind in kindsOf(item)) at else NEVER } ?: NEVER

private fun kindsOf(item: String): Set<Kind> = Material.matchMaterial(item)?.let(FOODS::get)?.kinds.orEmpty()

/** What [life] has eaten in the last so many [days], the latest first. */
internal fun eatenIn(life: Life, days: Int = 1): List<String> =
    life.meals.entries.filter { life.lived - it.value < days * MINUTES }.sortedByDescending { it.value }.map { it.key }

/** Which kinds it has eaten in the last so many [days]. Those of one day give their benefit, each once. */
internal fun kindsIn(life: Life, days: Int = 1): Set<Kind> = eatenIn(life, days).flatMap(::kindsOf).toSortedSet()

/**
 * What somebody who lives like [life] eats next of all that is [there]: of the kind that it has not had for the longest time the food that it has
 * not had for the longest time, and of several the first in [FOODS]. What only fills comes last, because it may be cooked. The owner has [kept]
 * some for himself, by their names. Null: there is nothing.
 */
internal fun nextFood(life: Life, there: Set<Material>, kept: Set<String>): Material? = FOODS.keys.filter { it in there && it.item !in kept }
    .minWithOrNull(
        compareBy(
            { FOODS.getValue(it).kinds.isEmpty() },
            { food -> FOODS.getValue(food).kinds.minOfOrNull { lastOf(life, it) } ?: NEVER },
            { life.meals[it.item] ?: NEVER },
        ),
    )

/** [life] after one piece of [food]. */
internal fun afterEating(life: Life, food: Material): Life =
    life.copy(food = minOf(FULL, life.food + FOODS.getValue(food).points * PER_POINT), meals = life.meals + (food.item to life.lived))

// ---- What it does for them

/** For three kinds in three days, and for all five. */
internal fun varietyOf(life: Life): Double = kindsIn(life, VARIETY).size.let { if (it == Kind.entries.size) 0.1 else if (it >= 3) 0.05 else 0.0 }

/** So much faster it works for what it has eaten: 0.0 is nothing. */
internal fun fasterBy(life: Life): Double = varietyOf(life) + if (Kind.MEAT in kindsIn(life)) 0.15 else 0.0

/** How much hunger comes in a day. */
internal fun hungerOf(life: Life): Double = if (Kind.PLANTS in kindsIn(life)) DAY * 0.75 else DAY

/** How fast it heals: 1 is the usual. */
internal fun healingOf(life: Life): Int = if (Kind.FISH in kindsIn(life)) 2 else 1

/** How much of a blow it feels. */
internal fun harmOf(life: Life): Double = if (Kind.FISH in kindsIn(life)) 0.8 else 1.0

/** For the owner, below the colonist. */
internal fun mealsOf(life: Life): List<String> {
    val eaten = eatenIn(life).joinToString(transform = ::manyOf).ifEmpty { "nothing" }
    val variety = varietyOf(life).takeIf { it > 0 }?.let { "works ${(it * 100).roundToInt()}% faster for eating ${kindsIn(life, VARIETY).size} kinds of food in $VARIETY days" }
    val benefits = kindsIn(life).filter { it != Kind.BREAD }.map { it.benefit } + listOfNotNull(variety)
    return listOf("Eaten in the last day: $eaten") + if (benefits.isEmpty()) emptyList() else listOf("Thanks to this food: ${benefits.joinToString()}")
}
