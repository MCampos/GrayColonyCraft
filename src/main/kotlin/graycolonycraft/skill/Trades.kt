package graycolonycraft.skill

import graycolonycraft.building.Building
import graycolonycraft.colony.Colonist
import graycolonycraft.feature.Features
import graycolonycraft.guard.GuardFeature
import graycolonycraft.herd.Kind

/** What somebody can be good at in a building of the [type]. The herders have one job, and each of their huts is a trade of its own. */
internal class Trade(val title: String, val type: String, val skills: JobSkills)

/** The trades of a building of this [type]: two for a guard, who has another one with a bow. None: nobody works there. */
internal fun tradesAt(type: String): List<Trade> {
    val job = Features.workplaces[type]?.job ?: return emptyList()
    fun trade(title: String, bow: Boolean = false) = skillsFor(job.id, type, bow)?.let { Trade(title, type, it) }
    if (job.id == GuardFeature.GUARD.id) return listOfNotNull(trade("Guard with a sword"), trade("Guard with a bow", bow = true))
    val title = when (Kind.of(type)) {
        Kind.COWS -> "Cowhand"
        Kind.SHEEP -> "Shepherd"
        Kind.CHICKENS -> "Chicken herder"
        Kind.PIGS -> "Pig herder"
        null -> job.title
    }
    return listOfNotNull(trade(title))
}

/** Every trade there is. */
internal fun allTrades(): List<Trade> = Features.workplaces.keys.flatMap(::tradesAt)

/** What who has these [skills] would do best, among all trades there are. */
internal fun bestTradeFor(skills: Skills): Trade? = allTrades().maxByOrNull { skills.suitFor(it.skills) }

/** As in "Strength 23, Stamina 11". */
internal fun Learning.levelsOf(who: Colonist, skills: JobSkills): String =
    listOf(skills.main, skills.second).joinToString { "${it.title} ${levelOf(who, it)}" }

/** As in "★★★☆☆ Strength 23, Stamina 11". */
internal fun Learning.markOf(who: Colonist, skills: JobSkills): String = "${starsFor(levelOf(who, skills.main))} ${levelsOf(who, skills)}"

/** So few skills that the owner should know before he sends [who] to such work. */
internal fun Learning.isBeginner(who: Colonist, skills: JobSkills): Boolean = levelOf(who, skills.main) < BEGINNER

/** The [worker] of [building], and what the work there asks for. */
internal class Held(val building: Building, val worker: Colonist, val skills: JobSkills)

/** [who] goes to the post [to], and whoever is there takes the place [from], which [who] has now. Null: [who] has no work, and then the other one has none. */
internal class Exchange(val who: Colonist, val to: Held, val from: Held?)

/**
 * The exchange that helps the most, or null when there is no clear one: neither post may get anybody worse, and together they have to gain [CLEARLY]
 * levels. [free] are those without work.
 */
internal fun Learning.bestExchange(posts: List<Held>, free: List<Colonist>): Exchange? {
    fun gain(post: Held, who: Colonist) = levelOf(who, post.skills.main) - levelOf(post.worker, post.skills.main)
    val swaps = posts.flatMapIndexed { i, one ->
        posts.drop(i + 1).mapNotNull { other ->
            val (here, there) = gain(one, other.worker) to gain(other, one.worker)
            // The one who gains the most is named first.
            val exchange = if (here >= there) Exchange(other.worker, one, other) else Exchange(one.worker, other, one)
            if (here < 0 || there < 0) null else exchange to here + there
        }
    }
    val entries = posts.flatMap { post -> free.map { Exchange(it, post, null) to gain(post, it) } }
    return (swaps + entries).filter { (_, gain) -> gain >= CLEARLY }.maxByOrNull { (_, gain) -> gain }?.first
}
