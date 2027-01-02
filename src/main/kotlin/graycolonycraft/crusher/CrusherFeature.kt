package graycolonycraft.crusher

import graycolonycraft.building.Building
import graycolonycraft.building.designs.CRUSHER_LEVELS
import graycolonycraft.colony.Colony
import graycolonycraft.craft.Desk
import graycolonycraft.craft.TradeFeature
import graycolonycraft.craft.many
import graycolonycraft.feature.Hint
import graycolonycraft.feature.Labourer
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Workshop
import org.bukkit.Material

/** Gravel, sand and clay out of cobblestone, and clay balls. */
internal object CrusherFeature : TradeFeature(CRUSHER, CRUSHER_LEVELS, Material.COBBLESTONE) {
    private lateinit var useUp: CrushUp

    override fun newWorker(place: Workshop, shared: Shared, desk: Desk): Labourer = Grinder(place, shared, desk, useUp)

    override fun start(shared: Shared): Running {
        useUp = CrushUp(shared.colonies)
        val page = CrushUpPage(shared, useUp)
        val running = super.start(shared)
        return object : Running by running {
            override fun menuOf(building: Building): List<MenuEntry> = if (building.type == CRUSHER.type) listOf(page.entry(building)) else emptyList()

            /** Also while there is no Crusher: who lacks sand should hear of it. */
            override fun hintFor(colony: Colony, request: Request): Hint? {
                val recipe = CRUSHER.recipesFor(request).firstOrNull() ?: return null
                val huts = shared.colonies.buildingsOf(colony).filter { it.type == CRUSHER.type && it.isInUse }
                val what = recipe.product.many
                return when {
                    huts.isEmpty() -> Hint("A Crusher makes $what out of ${recipe.raw.many}, and there is none yet. Build one, or bring some $what.")
                    huts.none { shared.colonies.workerOf(it) != null } -> Hint("The Crusher makes $what, but nobody works there.")
                    else -> null
                }
            }
        }
    }
}
