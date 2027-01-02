package graycolonycraft.smelt

import graycolonycraft.building.Building
import graycolonycraft.building.designs.SMELTERY_LEVELS
import graycolonycraft.colony.Colony
import graycolonycraft.cook.OvenMarks
import graycolonycraft.craft.Desk
import graycolonycraft.craft.TradeFeature
import graycolonycraft.feature.Labourer
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Workshop
import graycolonycraft.food.item
import graycolonycraft.fuel.Burns
import graycolonycraft.fuel.FIRE
import graycolonycraft.fuel.FuelPage
import graycolonycraft.fuel.Fuels
import graycolonycraft.fuel.inWords
import org.bukkit.Material
import java.util.UUID

/** What needs a fire: iron, glass, stone, bricks and charcoal. */
internal object SmeltFeature : TradeFeature(SMELTERY, SMELTERY_LEVELS, Material.COAL) {
    /** By the ids of their huts. */
    private val smelters = HashMap<UUID, Smelter>()
    private lateinit var fuels: Fuels

    override fun newWorker(place: Workshop, shared: Shared, desk: Desk): Labourer = Smelter(place, shared, desk, fuels).also { smelters[place.building.id] = it }

    override fun start(shared: Shared): Running {
        smelters.clear()
        // Wood only makes charcoal as long as the owner says nothing else: it is worth more in other hands.
        fuels = Fuels(shared.colonies, wood = Burns.ONLY_CHARCOAL)
        val fuels = fuels
        val page = FuelPage(shared, fuels)
        OvenMarks.trades += SMELTS
        val trade = super.start(shared)
        return object : Running by trade {
            private fun smelterOf(hut: Building) = smelters[hut.id]?.takeIf { hut.type == SMELTERY.type && shared.colonies.workerOf(hut) != null }

            override fun keeps(building: Building, item: Material): Int = maxOf(trade.keeps(building, item), coalOf(building, item))

            private fun coalOf(building: Building, item: Material) = if (item != Material.COAL) 0
            else smelterOf(building)?.takeIf { fuels.of(building).any { it.type == item } }?.lastCoal?.keeps(item, shared.plugin.server.currentTick) ?: 0

            override fun menuOf(building: Building): List<MenuEntry> = trade.menuOf(building) + if (building.type == SMELTERY.type) listOf(page.entry(building)) else emptyList()

            override fun requests(colony: Colony): List<Request> = trade.requests(colony) + shared.colonies.buildingsOf(colony)
                .filter { it.isInUse && smelterOf(it)?.lacksFuel == true }
                .mapNotNull { hut ->
                    // Wood and all else it burns only when nobody needs it, so it does not ask for that.
                    val fire = fuels.of(hut).filter { it.type in FIRE }
                    fire.firstOrNull()?.let { Request(it.type.item, LastCoal.AT_HAND, "the ${shared.builds.title(hut)}, to burn ${fire.inWords()}", hut, usesUp = true) }
                }
        }
    }

}
