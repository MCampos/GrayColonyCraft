package graycolonycraft.smelt

import graycolonycraft.building.Building
import graycolonycraft.building.designs.SMELTERY_LEVELS
import graycolonycraft.colony.Colony
import graycolonycraft.cook.OvenMarks
import graycolonycraft.craft.Desk
import graycolonycraft.craft.TradeFeature
import graycolonycraft.feature.Labourer
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Workshop
import graycolonycraft.food.item
import org.bukkit.Material
import java.util.UUID

/** What needs a fire: iron, glass, stone, bricks and charcoal. */
internal object SmeltFeature : TradeFeature(SMELTERY, SMELTERY_LEVELS, Material.COAL) {
    /** By the ids of their huts. */
    private val smelters = HashMap<UUID, Smelter>()

    override fun newWorker(place: Workshop, shared: Shared, desk: Desk): Labourer = Smelter(place, shared, desk).also { smelters[place.building.id] = it }

    override fun start(shared: Shared): Running {
        smelters.clear()
        OvenMarks.trades += SMELTS
        val trade = super.start(shared)
        return object : Running by trade {
            private fun smelterOf(hut: Building) = smelters[hut.id]?.takeIf { hut.type == SMELTERY.type && shared.colonies.workerOf(hut) != null }

            override fun keeps(building: Building, item: Material): Int =
                maxOf(trade.keeps(building, item), smelterOf(building)?.lastCoal?.keeps(item, shared.plugin.server.currentTick) ?: 0)

            override fun requests(colony: Colony): List<Request> = trade.requests(colony) + shared.colonies.buildingsOf(colony)
                .filter { it.isInUse && smelterOf(it)?.lacksFuel == true }
                .map { Request(Material.COAL.item, LastCoal.AT_HAND, "the ${shared.builds.title(it)}, to smelt with", it, usesUp = true) }
        }
    }

}
