package graycolonycraft.mine

import graycolonycraft.building.Building
import graycolonycraft.building.Job
import graycolonycraft.building.Workplace
import graycolonycraft.building.designs.MINE_LEVELS
import graycolonycraft.building.designs.styledLevelsOf
import graycolonycraft.building.letGo
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.feature.ByHand
import graycolonycraft.feature.Call
import graycolonycraft.feature.CoreRecipe
import graycolonycraft.feature.Crew
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import org.bukkit.Material
import org.bukkit.inventory.RecipeChoice
import java.util.UUID

/** The mine and its miner. */
internal object MineFeature : Feature {
    const val TYPE = "mine"

    override val designs = MINE_LEVELS + styledLevelsOf(TYPE)

    override val most = mapOf(TYPE to 4)

    /** What a shaft is made of: so much of it a courier sees to, and so much stays. */
    private val AT_HAND = mapOf(Material.LADDER to 16, Material.TORCH to 16, Material.COBBLESTONE to 32)
    private const val KEPT = 64

    /** What the supports of its tunnels are made of besides torches. */
    private val WOOD = mapOf(Material.OAK_FENCE to Tunnel.FENCE, Material.OAK_SLAB to Tunnel.SLAB)

    override fun recipes() = listOf(CoreRecipe(MINE_LEVELS.first(), RecipeChoice.MaterialChoice(Material.COBBLESTONE)))

    override val workplaces = listOf(Workplace(TYPE, Job.MINER))

    override fun start(shared: Shared): Running {
        shared.plugin.server.pluginManager.registerEvents(OwnStones, shared.plugin)
        shared.plugin.server.pluginManager.registerEvents(Supports, shared.plugin)
        shared.plugin.server.pluginManager.registerEvents(Planted, shared.plugin)
        val miners = HashMap<UUID, Miner>()
        val workers = ByHand(shared)
        val crew = workers.with(Crew(shared, TYPE) { place -> Miner(place).also { workers.add(place.building, it) }.also { miners[place.building.id] = it } })
        val menu = TunnelMenu(shared)

        /** The mines of [colony] with somebody who works there. */
        fun working(colony: Colony) = shared.colonies.buildingsOf(colony).filter { it.type == TYPE && it.isInUse && shared.colonies.workerOf(it) != null }
            .mapNotNull { mine -> miners[mine.id]?.let { mine to it } }

        return object : Running by crew {
            override fun keeps(building: Building, item: Material): Int = when {
                building.type != TYPE -> 0
                item in AT_HAND -> KEPT
                else -> WOOD[item]?.let { name -> miners[building.id]?.let { miner -> miner.supplies.let { if (it == null) KEPT else it[name] } } } ?: 0
            }

            /** Material for the next supports: somebody makes it, and a courier brings it. */
            override fun requests(colony: Colony): List<Request> = crew.requests(colony) + working(colony).flatMap { (mine, miner) ->
                val own = shared.plugin.server.worlds.find { it.key.toString() == mine.corner.world }?.let { shared.stores.containersOf(it, mine) }.orEmpty()
                if (own.isEmpty()) return@flatMap emptyList()
                miner.supplies.orEmpty().map { (item, count) -> Request(item, count - miner.carries(item) - own.sumOf { it.count(item) }, "the tunnels of the ${shared.builds.title(mine)}", mine) }
                    .filter { it.count > 0 }
            }

            override fun calls(colony: Colony): List<Call> = crew.calls(colony) + shared.colonies.buildingsOf(colony).flatMap(::callsOf)

            /** The owner has to do nothing about what somebody brings or makes. */
            override fun callsOf(building: Building): List<Call> {
                val colony = shared.colonies.all().find { it.id == building.colony } ?: return emptyList()
                val (_, miner) = working(colony).find { (mine, _) -> mine.id == building.id } ?: return emptyList()
                val toBring = miner.toBring ?: return emptyList()
                val lacking = shared.wanted.lackingIn(colony, building, age = 100)
                if (lacking.isNotEmpty() && lacking.none { it.nobody > 0 }) return emptyList()
                return listOf(Call("Miner: no supports", "The miner cannot go on with the tunnel. ${miner.lacking}.", "Put $toBring into the ${shared.builds.title(building)}", stops = false))
            }

            override fun menu(colony: Colony) = crew.menu(colony) + menu.entries(colony) { miners[it.id] }

            override fun menuOf(building: Building) = if (building.type == TYPE) menu.entriesOf(building) { miners[it.id] } else emptyList()

            /** Whoever is sent to another place while he is down there gets up first: his next work knows nothing of ladders, and without any he would stay. */
            override fun handsOver(who: Colonist) {
                miners[shared.colonies.lifeOf(who).workplace]?.let { letGo(shared.plugin, it::leavesMine) }
                crew.handsOver(who)
            }

            override fun runsShortOf(building: Building, there: (Material) -> Int): Map<Material, Int> =
                if (building.type != TYPE) emptyMap() else AT_HAND.filter { (item, count) -> there(item) * 2 < count }.mapValues { (item, count) -> count - there(item) }
        }
    }
}
