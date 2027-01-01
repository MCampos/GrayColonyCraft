package graycolonycraft.lumber

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Job
import graycolonycraft.building.Workplace
import graycolonycraft.building.designs.styledLevelsOf
import graycolonycraft.feature.ByHand
import graycolonycraft.feature.CoreRecipe
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.inventory.RecipeChoice

/** The Lumberjack's Hut and who works there. */
internal object LumberFeature : Feature {
    override val designs = listOf(Blueprints.LUMBERJACKS_HUT) + styledLevelsOf(Blueprints.LUMBERJACKS_HUT.name)
    override val workplaces = listOf(Workplace(Blueprints.LUMBERJACKS_HUT.name, Job.LUMBERJACK))

    override val most = mapOf(Blueprints.LUMBERJACKS_HUT.name to 4)

    /** So many of each kind stay for planting. */
    private const val SAPLINGS = 16

    override fun recipes() = listOf(CoreRecipe(Blueprints.LUMBERJACKS_HUT, RecipeChoice.MaterialChoice(Tag.LOGS)))

    override fun start(shared: Shared): Running {
        val workers = ByHand(shared)
        val all = Lumberjacks(shared.plugin, shared.colonies, shared.stores, workers::add, shared.atWork, shared.entrances) { shared.people.workerOf(it) }
        val crew = workers.with(all.also { it.start() })
        return object : Running by crew {
            override fun keeps(building: Building, item: Material): Int =
                if (building.type == Blueprints.LUMBERJACKS_HUT.name && TreeKind.entries.any { it.sapling == item }) SAPLINGS else 0
        }
    }
}
