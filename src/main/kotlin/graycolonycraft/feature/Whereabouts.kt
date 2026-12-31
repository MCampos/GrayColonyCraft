package graycolonycraft.feature

import graycolonycraft.building.Building
import graycolonycraft.colony.Colony

internal const val NOBODY_HAS_IT = "nobody has it"

/** Where [count] of something are that is asked for, for the owner: [words] in full and [brief] for a sign. */
internal class Whereabouts(val count: Int, val words: String, val brief: String)

/** What of [one] lies somewhere already. The owner has to do nothing about it. */
internal fun Shared.readyOf(colony: Colony, one: Wanted.Standing): List<Whereabouts> =
    one.there.groupBy { if (it.isOnTheWay) null else builds.title(it.owner) }.map { (title, places) ->
        val count = places.sumOf { it.count }
        when {
            title == null -> Whereabouts(count, "on the way with a courier", "on the way")
            goods.isCarried(colony) -> Whereabouts(count, "in the $title, the courier brings ${them(count)}", "in the $title")
            else -> Whereabouts(count, "in the $title, ready to be fetched", "in the $title")
        }
    }

/** Each part of what [one] tells. What nobody has comes last, and only that is for the owner to see to. */
internal fun Shared.whereaboutsOf(colony: Colony, one: Wanted.Standing): List<Whereabouts> {
    fun title(building: Building) = builds.title(building)
    val made = one.made.groupBy({ (maker, _) -> title(maker) }, { (_, count) -> count })
        .map { (title, counts) -> Whereabouts(counts.sum(), "the $title is making ${them(counts.sum())}", "$title makes ${them(counts.sum())}") }
    return readyOf(colony, one) + made + listOfNotNull(if (one.nobody > 0) Whereabouts(one.nobody, NOBODY_HAS_IT, NOBODY_HAS_IT) else null)
}

private fun them(count: Int) = if (count == 1) "it" else "them"
