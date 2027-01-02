package graycolonycraft.smelt

import graycolonycraft.cook.COOKHOUSE
import graycolonycraft.feature.Request
import graycolonycraft.food.item
import graycolonycraft.fuel.FIRE
import org.bukkit.Material

/**
 * Who gets the last coal: the cook. He asks for some only when none is left that he could take. From then on the Smeltery neither takes any nor keeps its own,
 * until a minute after he has asked last: in that time it is fetched for him, or he fetches it. What else burns is not held for him.
 */
internal class LastCoal {
    private var askedAt: Int? = null

    /** He asks for charcoal when coal may not burn in his ovens. */
    private var onlyCharcoal = false

    /** The [requests] of the colony as they are [now], in ticks. Call it at each look at what is wanted. */
    fun see(now: Int, requests: List<Request>) {
        val his = requests.filter { it.to?.type == COOKHOUSE && it.count > 0 && FIRE.any { fuel -> fuel.item == it.item } }
        if (his.isEmpty()) return
        askedAt = now
        onlyCharcoal = his.all { it.item == Material.CHARCOAL.item }
    }

    fun isForCook(now: Int): Boolean = askedAt?.let { now - it <= A_MINUTE } == true

    /** Whether [type] is left to the cook now, and does not burn here. */
    fun leaves(type: Material, now: Int): Boolean = isForCook(now) && (type == Material.CHARCOAL || type == Material.COAL && !onlyCharcoal)

    /** How much of [item] stays in the Smeltery. No charcoal: that is made there for others, and would never leave. */
    fun keeps(item: Material, now: Int): Int = if (item == Material.COAL && !leaves(item, now)) AT_HAND else 0

    companion object {
        /** So much coal the Smeltery asks for, and so much stays there. */
        const val AT_HAND = 8
        private const val A_MINUTE = 20 * 60
    }
}
