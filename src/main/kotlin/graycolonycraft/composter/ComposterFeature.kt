package graycolonycraft.composter

import graycolonycraft.building.Building
import graycolonycraft.building.designs.COMPOSTER_LEVELS
import graycolonycraft.colony.Colony
import graycolonycraft.craft.Desk
import graycolonycraft.craft.TradeFeature
import graycolonycraft.feature.Hint
import graycolonycraft.feature.Labourer
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Workshop
import graycolonycraft.food.item
import org.bukkit.Material
import java.util.UUID
import kotlin.random.Random

/** Bone meal out of seeds, saplings, leaves and plants that are over. */
internal object ComposterFeature : TradeFeature(COMPOSTER, COMPOSTER_LEVELS, Material.DIRT) {
    private lateinit var composting: Composting
    private var chance: () -> Double = Random::nextDouble

    /** By the id of the building. */
    private val gardeners = HashMap<UUID, Gardener>()

    override fun newWorker(place: Workshop, shared: Shared, desk: Desk): Labourer = Gardener(place, shared, desk, composting, chance).also { gardeners[place.building.id] = it }

    override fun start(shared: Shared): Running = start(shared, Random::nextDouble)

    /** [chance] is between 0 and 1: below that of a thing it makes a layer. */
    fun start(shared: Shared, chance: () -> Double): Running {
        this.chance = chance
        composting = Composting(shared.colonies)
        gardeners.clear()
        val page = CompostingPage(shared, composting)
        val running = super.start(shared)
        return object : Running by running {
            override fun menuOf(building: Building): List<MenuEntry> = if (building.type == COMPOSTER.type) listOf(page.entry(building)) else emptyList()

            /** Also while there is no Composter: who lacks bone meal should hear of it. */
            override fun hintFor(colony: Colony, request: Request): Hint? {
                if (request.kind != null || request.item != Gardener.PRODUCT.item) return null
                val huts = shared.colonies.buildingsOf(colony).filter { it.type == COMPOSTER.type && it.isInUse }
                val able = huts.filter { shared.colonies.workerOf(it) != null }
                return when {
                    huts.isEmpty() -> Hint("A Composter makes bone meal out of seeds, leaves and other plants, and there is none yet. Build one, or bring some bone meal.")
                    able.isEmpty() -> Hint("The Composter makes bone meal, but nobody works there.")
                    able.all { gardeners[it.id]?.lacksPlants == true } -> Hint("The Composter makes bone meal, but there are no seeds, leaves or other plants to spare. Bring some.")
                    else -> null
                }
            }
        }
    }
}
