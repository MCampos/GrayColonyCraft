package graycolonycraft.colony

import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * How a colonist lives, as it is stored; [ColonyService.change] changes it. [job] is the id of a [graycolonycraft.building.Job], which this
 * version may not know. [workplace] and [home] are ids of buildings. [food] goes from 0 to 20 and [happiness] from 0 to 12. A child has
 * [childSince], in whole milliseconds. [lived] counts the minutes in which it got hungrier, and [meals] says for each food that it has eaten, by the
 * game's name, at which of them it was the last time.
 */
data class Life(
    val job: String? = null,
    val workplace: UUID? = null,
    val home: UUID? = null,
    val food: Double = 20.0,
    val happiness: Double = 5.0,
    val childSince: Instant? = null,
    val lived: Int = 0,
    val meals: Map<String, Int> = emptyMap(),
)

/** Somebody who lives in a colony, as it is stored. What can change is in its [Life]. [createdAt] is in whole milliseconds. */
data class Colonist(val id: UUID, val colony: UUID, val name: String, val createdAt: Instant) {
    companion object {
        /** How many a new colony has. */
        const val FIRST = 4

        /** The oldest first, as the database sorts them. */
        val ORDER: Comparator<Colonist> = compareBy({ it.createdAt }, { it.id.toString() })

        /** The first ones of [colony], in their order. No two have the same name. */
        fun firstOf(colony: Colony): List<Colonist> {
            val now = Instant.now().truncatedTo(ChronoUnit.MILLIS)
            return NAMES.shuffled().take(FIRST).map { Colonist(UUID.randomUUID(), colony.id, it, now) }.sortedWith(ORDER)
        }

        /** Plain first names. 8 letters at most: the game shows 16 characters, and "Builder " comes before one of them. */
        internal val NAMES = listOf(
            "Ada", "Agnes", "Alma", "Anton", "Arthur", "Beatrice", "Bruno", "Clara", "Conrad", "Cora", "Daisy", "Edgar", "Edith",
            "Elsa", "Emil", "Felix", "Flora", "Frieda", "George", "Greta", "Harold", "Hazel", "Hugo", "Ida", "Iris", "Ivan", "Jasper",
            "Judith", "Karl", "Leo", "Lina", "Mabel", "Martha", "Matilda", "Max", "Nora", "Olive", "Oscar", "Otto", "Paula", "Rosa",
            "Rufus", "Selma", "Theo", "Vera", "Victor", "Walter", "Wilma",
        )
    }
}
