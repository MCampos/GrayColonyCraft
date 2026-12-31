package graycolonycraft.building

import org.bukkit.World
import org.bukkit.entity.Player

private fun none(blueprint: Blueprint) = "You have no ${blueprint.title} with you."

/** Why [player] cannot put the core of [blueprint] down: somebody stands there, or there is no item for it. Null: nothing is against it. */
internal fun World.whyNoCore(site: Site, blueprint: Blueprint, player: Player): String? {
    livingIn(site, blueprint.core!!)?.let { (being, at) ->
        return "${if (being == player) "You are" else "${being.describe()} is"} in the way at $at."
    }
    return if (player.inventory.none { BuildingItem.blueprintOf(it)?.name == blueprint.name }) none(blueprint) else null
}

/**
 * Puts the core of [blueprint] down on behalf of [player] and takes one item for it. Null when that is done; otherwise nothing
 * has changed and this is the reason; only a core that a listener has laid something into is left there. The caller has
 * checked that the place fits. Server thread only.
 */
internal fun World.putCoreDown(site: Site, blueprint: Blueprint, player: Player): String? {
    val core = blueprint.core!!
    whyNoCore(site, blueprint, player)?.let { return it }
    val block = blockAt(site.at(core.cell))
    val before = block.state
    place(site, core, player)?.let { return "The ${blueprint.title} cannot be put down: $it." }
    // A listener of the event may have taken the item away.
    if (!BuildingItem.takeOne(player, blueprint)) {
        // Or laid something into the core. Then it stays with it, for nothing.
        if (!block.holdsThings()) before.update(true, false)
        return none(blueprint)
    }
    BuildingItem.markBlock(block, blueprint)
    return null
}
