package graycolonycraft.farm

import graycolonycraft.building.Building
import graycolonycraft.building.Job
import graycolonycraft.building.Workplace
import graycolonycraft.building.blockAt
import graycolonycraft.building.designs.FARM_LEVELS
import graycolonycraft.building.designs.LARGE_FARM_LEVELS
import graycolonycraft.building.designs.styledLevelsOf
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.composter.BoneMeal
import graycolonycraft.composter.fertilize
import graycolonycraft.feature.ByHand
import graycolonycraft.feature.CoreRecipe
import graycolonycraft.feature.Crew
import graycolonycraft.feature.Feature
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.food.item
import graycolonycraft.food.worldOf
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockFormEvent
import org.bukkit.inventory.RecipeChoice
import java.util.UUID

/** The farm and who works there. */
internal object FarmFeature : Feature {
    const val TYPE = "farm"

    override val designs = LARGE_FARM_LEVELS + styledLevelsOf(TYPE) + FARM_LEVELS
    override val workplaces = listOf(Workplace(TYPE, Job.FARMER))

    /** Small ones do not count. */
    override val most = mapOf(TYPE to 8)

    override fun recipes() = listOf(CoreRecipe(designs.first(), RecipeChoice.MaterialChoice(Material.WHEAT_SEEDS)))

    override fun start(shared: Shared): Running = start(shared, ::fertilize)

    /** [gives] uses a piece of bone meal on a block, see [fertilize]. */
    fun start(shared: Shared, gives: (Block) -> Boolean): Running {
        val boneMeal = BoneMeal(shared, TYPE, "The farmer uses it on his growing crops, and asks for more when he has few.", gives)
        shared.plugin.server.pluginManager.registerEvents(FarmWater(shared.colonies), shared.plugin)
        val farmers = HashMap<UUID, Farmer>()
        val workers = ByHand(shared)
        val crew = workers.with(
            Crew(shared, TYPE) { place -> Farmer(place, boneMeal = boneMeal, wheatFor = { wheatFor(shared, it) }).also { farmers[place.building.id] = it; workers.add(place.building, it) } },
        )
        return object : Running by crew {
            private fun fieldIn(building: Building) = building.design?.let(::fieldOf)?.size ?: 0

            /** Seed for the whole field twice, of each kind. */
            override fun keeps(building: Building, item: Material): Int =
                if (building.type == TYPE && Crop.entries.any { it.seed == item }) 2 * fieldIn(building) else boneMeal.keeps(building, item)

            override fun menuOf(building: Building): List<MenuEntry> = if (building.type == TYPE && building.isInUse) listOf(boneMeal.entry(building)) else emptyList()

            override fun runsShortOf(building: Building, there: (Material) -> Int): Map<Material, Int> {
                if (building.type != TYPE) return emptyMap()
                val seeds = Crop.entries.sumOf { there(it.seed) }
                return if (seeds * 2 < fieldIn(building)) mapOf(Material.WHEAT_SEEDS to fieldIn(building) - seeds) else emptyMap()
            }

            override fun requests(colony: Colony): List<Request> = crew.requests(colony) + shared.colonies.buildingsOf(colony)
                .filter { it.isInUse && shared.colonies.workerOf(it) != null }
                .mapNotNull { farm -> farmers[farm.id]?.lacking?.let { Request("wheat_seeds", it, "the ${shared.builds.title(farm)}", farm) } }.filter { it.count > 0 } + boneMeal.requests(colony)
        }
    }

    /**
     * How much wheat the other huts of the colony run short of that lies ready for them nowhere and that nobody brings: so much a [farm] does not turn into
     * bread. The animal huts run short of nothing while the colony has less to eat than for a day.
     */
    fun wheatFor(shared: Shared, farm: Building): Int {
        val colony = shared.colonies.all().find { it.id == farm.colony } ?: return 0
        val world = shared.worldOf(colony) ?: return 0
        val wheat = Material.WHEAT.item
        val short = shared.goods.huts(colony).filter { it.id != farm.id }.sumOf { hut ->
            val chests = shared.stores.containersOf(world, hut)
            shared.running.sumOf { it.runsShortOf(hut) { item -> chests.sumOf { chest -> chest.count(item.item) } }[Material.WHEAT] ?: 0 }
        }
        if (short == 0) return 0
        val ready = shared.colonies.buildingsOf(colony).filter { it.id != farm.id && it.isInUse }.sumOf { shared.goods.toFetch(world, it).sumOf { chest -> chest.count(wheat) } }
        return maxOf(0, short - ready - shared.goods.onTheWay(colony).sumOf { it.things[Material.WHEAT] ?: 0 })
    }
}

/** Keeps the water of every farm from freezing, in any biome and also while the farm goes up. The game asks by this event before it makes ice. */
internal class FarmWater(private val colonies: ColonyService) : Listener {
    @EventHandler(ignoreCancelled = true)
    fun on(event: BlockFormEvent) {
        if (event.newState.type != Material.ICE) return
        val farms = colonies.all().flatMap(colonies::buildingsOf).filter { it.type == FarmFeature.TYPE && it.corner.world == event.block.world.key.toString() }
        if (farms.any { farm -> farm.design?.let(::waterOf).orEmpty().any { event.block.world.blockAt(farm.site.at(it)) == event.block } }) event.isCancelled = true
    }
}
