package graycolonycraft.skill

import org.bukkit.Material
import kotlin.random.Random

/**
 * What a child is born with. It takes after its [parents], two or one: most of what it has beyond other new people is in the two best skills of each. Without
 * any it can be good at everything.
 */
internal fun Skills.Companion.ofChild(parents: List<Skills>, random: Random = Random): Skills {
    val good = parents.map { it.best(2) }
    return ofSomebody(random).withMore(CHILD_MORE.random(random)) {
        if (good.isNotEmpty() && random.nextDouble() < FROM_PARENTS) good.random(random).random(random) else Skill.entries.random(random)
    }
}

/** So many levels [more], each in the skill that [next] says. */
private fun Skills.withMore(more: Int, next: () -> Skill): Skills {
    val levels = Skill.entries.associateWithTo(LinkedHashMap(), ::levelOf)
    repeat(more) { levels.merge(next(), 1, Int::plus) }
    return copy(points = levels.mapValues { (_, level) -> pointsAt(level) })
}

/** What a traveler wants before he stays. It goes by his best skill: a price is for who has level [from] there, and for everybody above it up to the next one. */
internal enum class Price(val item: Material, val count: Int, val from: Int) {
    BREAD(Material.BREAD, 16, 1),
    IRON(Material.IRON_INGOT, 8, 15),
    GOLD(Material.GOLD_INGOT, 8, 20),
    MUCH_GOLD(Material.GOLD_INGOT, 16, 25);

    companion object {
        fun of(skills: Skills): Price = skills.levelOf(skills.best(1).single()).let { level -> entries.last { level >= it.from } }
    }
}

/**
 * Somebody who would like to join a colony. Everything about him comes out of his [number], which is all that is stored: the same number is the same traveler
 * with the same price, also after a restart.
 */
internal class Traveler(val number: Int) {
    val skills: Skills
    val price: Price

    init {
        val random = Random(number)
        val begun = Skills.ofSomebody(random)
        val main = MAINS.random(random)
        val second = (Skill.entries - main).random(random)
        val most = travelerMore((number and HALL).coerceIn(1, HIGHEST_HALL))
        val more = minOf(random.nextInt(most + 1), random.nextInt(most + 1))
        skills = begun.withMore(more) {
            val chance = random.nextDouble()
            if (chance < TO_MAIN) main else if (chance < TO_MAIN + TO_SECOND) second else Skill.entries.random(random)
        }
        price = Price.of(skills)
    }

    companion object {
        /** The lowest bits of a number are the level of the Town Hall. */
        private const val HALL = 7
        private const val HIGHEST_HALL = 5

        /** What travelers can be best at: the main skills of the trades. Another order would make other people of those who wait somewhere. */
        internal val MAINS = listOf(
            Skill.ADAPTABILITY, Skill.STRENGTH, Skill.STAMINA, Skill.AGILITY, Skill.FOCUS, Skill.KNOWLEDGE, Skill.CREATIVITY, Skill.ATHLETICS,
        )

        /** Somebody new, for a colony whose Town Hall has the level [hall]. */
        fun comingTo(hall: Int, random: Random = Random): Traveler = Traveler((random.nextInt() and HALL.inv()) or hall.coerceIn(1, HIGHEST_HALL))
    }
}
