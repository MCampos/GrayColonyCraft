package graycolonycraft.skill

import graycolonycraft.building.Store
import graycolonycraft.building.Tool
import graycolonycraft.building.isUsable
import graycolonycraft.building.worth
import graycolonycraft.colony.Colonist
import graycolonycraft.feature.Shared
import org.bukkit.Material
import org.bukkit.inventory.ItemStack

// Which tools somebody may use. The levels are in Numbers.kt, and go for armour too, see [levelFor].

/** Whoever takes, brings, makes or counts a tool for somebody asks this: whether [tool] is of this kind, can still be used, and is allowed at [level]. */
internal fun Tool.fits(tool: ItemStack, level: Int): Boolean = all.isTagged(tool.type) && tool.isUsable && levelFor(tool.type) <= level

/** What a guard can wear, from head to foot. */
internal val ARMOUR = listOf(Tool.HELMET, Tool.CHESTPLATE, Tool.LEGGINGS, Tool.BOOTS)

/** It is worn, and nobody works with it. */
internal val Tool.isArmour: Boolean get() = this in ARMOUR

/** Whether it is made of better and worse materials. The others are for everybody. */
internal val Tool.hasLimit: Boolean get() = this != Tool.BOW && this != Tool.FISHING_ROD && this != Tool.SHEARS

/** As in "fishing rod". */
internal val Tool.words: String get() = name.lowercase().replace('_', ' ')

/** What [who] may use with so much of [skill]: everything up to [level]. Without a name nobody is meant, and there is no limit. */
class ToolLimit internal constructor(internal val level: Int, private val who: String? = null, internal val skill: Skill? = null) {
    internal fun allows(type: Material): Boolean = levelFor(type) <= level

    /** Why this one does not work with a [tool] that is there. Without a full stop at its end. */
    internal fun whyNot(tool: Material): String {
        val name = tool.key.key.replace('_', ' ')
        if (name.endsWith("s")) return "There are $name, but $who needs ${skill?.title} ${levelFor(tool)} for them and has $level"
        return "There is ${if (name.first() in "aeiou") "an" else "a"} $name, but $who needs ${skill?.title} ${levelFor(tool)} for it and has $level"
    }

    /** The same for the best one of this [kind] in [store], when it would be better than all that it may use there and than what is [inUse]. Null: nothing better is there. */
    internal fun tooGoodIn(store: Store, kind: Tool, inUse: ItemStack?): String? {
        val best = store.bestTool(kind)?.takeIf { !allows(it.type) } ?: return null
        val worth = maxOf(inUse?.worth ?: 0.0, store.bestTool(kind, level)?.worth ?: 0.0)
        return if (best.worth > worth) whyNot(best.type) else null
    }

    /** What the owner should bring, as in "one of stone". */
    internal val one: String
        get() = when (bestMaterialAt(level)) {
            SIMPLE -> "one of stone"
            "iron" -> "one of iron"
            else -> "one"
        }

    companion object {
        /** For whom nobody knows. */
        internal val NONE = ToolLimit(TOP_LEVEL)
    }
}

/**
 * Which tools of this [kind] [who] may use in the work that it has: the main skill of that decides, for a guard the one of the weapon. Whoever had work before
 * there were skills has no limit until its tool has been looked at, see [Skills.hadWork].
 */
internal fun Learning.toolLimitOf(who: Colonist, kind: Tool): ToolLimit {
    if (!kind.hasLimit || of(who).hadWork != null) return ToolLimit.NONE
    val skill = neededBy(who, bow = kind == Tool.BOW)?.main ?: return ToolLimit.NONE
    return ToolLimit(levelOf(who, skill), who.name, skill)
}

/** How many times as long a tool lasts in the hands of [who]: by the main skill of its work, for a guard by that of its weapon, a [bow] or a sword. */
internal fun Learning.toolsLastFor(who: Colonist, bow: Boolean): Double = neededBy(who, bow)?.let { lastingFactorAt(levelOf(who, it.main)) } ?: 1.0

/** Which armour [who] may wear: that goes by the skill of the weapon that it has in its hand. As in [toolLimitOf], who had work before has no limit at first. */
internal fun Shared.armourLimitOf(who: Colonist): ToolLimit {
    val skills = colonies.skills
    if (skills.of(who).hadWork != null) return ToolLimit.NONE
    val skill = neededNowBy(who)?.main ?: return ToolLimit.NONE
    return ToolLimit(skills.levelOf(who, skill), who.name, skill)
}

/** Which tools of this [kind] will do for who is at [level], as in "Any pickaxe up to iron will do". */
internal fun anyOf(kind: Tool, level: Int): String {
    val best = if (kind.hasLimit) bestMaterialAt(level) else null
    return "Any ${kind.words} ${if (best == null) "" else if (best == SIMPLE) "of ${if (kind.isArmour) "leather, gold, copper or chain" else "wood, gold, stone or copper"} " else "up to $best "}will do"
}

/** What the owner should put there, as in "a stone pickaxe": one that everybody at [level] may use. */
internal fun oneOf(kind: Tool, level: Int): String {
    if (kind == Tool.SHEARS) return kind.words
    val name = (if (!kind.hasLimit) "" else when (bestMaterialAt(level)) { SIMPLE -> "stone "; "iron" -> "iron "; else -> "" }) + kind.words
    return if (name.first() in "aeiou") "an $name" else "a $name"
}
