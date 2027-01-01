package graycolonycraft.craft

import graycolonycraft.building.designs.STONEMASONS_HUT_LEVELS
import graycolonycraft.building.manyOf
import graycolonycraft.colony.Colony
import graycolonycraft.feature.Hint
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import org.bukkit.Material

/** Out of stone. */
internal object StonemasonFeature : TradeFeature(STONEMASONS_HUT, STONEMASONS_HUT_LEVELS, Material.STONE_BRICKS) {
    private const val SMELTERY = "smeltery"

    /** What this trade cuts and only an oven makes. */
    private val outOfAnOven = setOf("stone", "smooth_stone")

    override fun start(shared: Shared): Running {
        val running = super.start(shared)
        return object : Running by running {
            override fun hintFor(colony: Colony, request: Request): Hint? = running.hintFor(colony, request) ?: request.item.takeIf { it in outOfAnOven && request.kind == null }?.let { item ->
                if (shared.colonies.buildingsOf(colony).any { it.type == SMELTERY && it.isInUse }) null
                else Hint("Nobody in the colony can make ${manyOf(item)} yet: it is made in an oven, and there is no Smeltery. Bring some.")
            }
        }
    }
}
