package graycolonycraft.fisher

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Job
import graycolonycraft.building.Site
import graycolonycraft.building.Workplace
import graycolonycraft.building.designs.FISHERS_HUT_LEVELS
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.feature.ByHand
import graycolonycraft.feature.CoreRecipe
import graycolonycraft.feature.Crew
import graycolonycraft.feature.Feature
import graycolonycraft.feature.LOOK_TICKS
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.inventory.RecipeChoice
import java.util.UUID

/** The Fisher's Hut and who works there. */
internal object FisherFeature : Feature {
    const val TYPE = "fishers_hut"

    /** What is laid around the barrel, also mixed. */
    private val around = listOf(Material.COD, Material.SALMON, Material.TROPICAL_FISH, Material.PUFFERFISH, Material.STRING)

    override val designs = FISHERS_HUT_LEVELS
    override val workplaces = listOf(Workplace(TYPE, Job("fisher", "Fisher", "Fisher ", Material.FISHING_ROD)))
    override val most = mapOf(TYPE to 4)

    override fun recipes() = listOf(CoreRecipe(designs.first(), RecipeChoice.MaterialChoice(around)))

    override fun start(shared: Shared): Running {
        val workers = ByHand(shared)
        val stands = HashMap<UUID, BlockPosition>()
        val floats = Floats(shared.plugin.server)
        shared.plugin.server.pluginManager.registerEvents(floats, shared.plugin)
        shared.plugin.server.scheduler.runTaskTimer(shared.plugin, Runnable(floats::look), LOOK_TICKS.toLong(), LOOK_TICKS.toLong())
        val crew = workers.with(Crew(shared, TYPE) { place -> Fisher(place, stands, floats).also { workers.add(place.building, it) } })
        return object : Running by crew {
            override fun close() {
                floats.close()
                crew.close()
            }

            override fun warning(world: World, site: Site, blueprint: Blueprint, colony: Colony): String? =
                if (blueprint.name != TYPE) null
                else Waters(world, site, blueprint, colony.claim).find().whyNot?.let { "The fisher would have no work here: $it." }
        }
    }
}
