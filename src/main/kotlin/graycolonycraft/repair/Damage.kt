package graycolonycraft.repair

import graycolonycraft.building.Blueprint
import graycolonycraft.building.PlacedGround
import graycolonycraft.building.Site
import graycolonycraft.building.Step
import graycolonycraft.building.blockAt
import graycolonycraft.building.isOf
import graycolonycraft.building.stands
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block

/**
 * What of a finished building is not as in its design. [lost] are the steps that the builder can put there again, in the order of the plan, and
 * [blocks] how many blocks those are. In [others] places something else stands, or a door or a bed is there by half: that stays as it is.
 */
internal class Damage(val lost: List<Step>, val others: Int) {
    val blocks: Int get() = lost.sumOf { it.parts.size }
}

/** Nothing stands here that a repair would take away: air, water, fire, or a wild plant that gives way. What somebody has put down stays, but for fire. */
internal fun Block.isGap(): Boolean = isEmpty || Tag.FIRE.isTagged(type) || (isReplaceable && type != Material.LAVA && this !in PlacedGround)

/** Whether a repair puts [step] there again: nothing of it stands, and nothing else does. */
private fun World.isLost(site: Site, step: Step): Boolean =
    step.parts.all { (cell, part) -> blockAt(site.at(cell)).run { !isOf(part) && isGap() } }

/** What the builder still has to put down: with [isRepair] only what is lost, else whatever does not stand. The place must be loaded. */
internal fun World.stepsLeft(site: Site, blueprint: Blueprint, isRepair: Boolean): List<Step> =
    blueprint.steps.filter { if (isRepair) isLost(site, it) else !stands(site, it) }

/** Of these [steps] of a building. The place must be loaded. */
internal fun World.damageOf(site: Site, steps: List<Step>): Damage {
    val (lost, rest) = steps.partition { isLost(site, it) }
    return Damage(lost, rest.sumOf { step -> step.parts.count { (cell, part) -> !blockAt(site.at(cell)).isOf(part) } })
}

/** As in "14 blocks are missing". */
internal fun missingBlocks(count: Int) = if (count == 1) "1 block is missing" else "$count blocks are missing"

/** What the owner reads about the [Damage.others], or null. */
internal fun wordsOfOthers(others: Int): String? = when (others) {
    0 -> null
    1 -> "1 spot has a different block and stays as it is."
    else -> "$others spots have different blocks and stay as they are."
}
