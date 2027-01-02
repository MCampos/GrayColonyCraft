package graycolonycraft.lumber

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Job
import graycolonycraft.building.Workplace
import graycolonycraft.building.designs.styledLevelsOf
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Right
import graycolonycraft.colony.Settings
import graycolonycraft.colony.StoreResult
import graycolonycraft.command.SWITCHED_OFF
import graycolonycraft.command.refuse
import graycolonycraft.composter.BoneMeal
import graycolonycraft.composter.fertilize
import graycolonycraft.feature.ByHand
import graycolonycraft.feature.CoreRecipe
import graycolonycraft.feature.Feature
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.Clickable
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.block.Block
import org.bukkit.entity.Player
import org.bukkit.inventory.RecipeChoice

/** The Lumberjack's Hut and who works there. */
internal object LumberFeature : Feature {
    override val designs = listOf(Blueprints.LUMBERJACKS_HUT) + styledLevelsOf(Blueprints.LUMBERJACKS_HUT.name)
    override val workplaces = listOf(Workplace(Blueprints.LUMBERJACKS_HUT.name, Job.LUMBERJACK))

    override val most = mapOf(Blueprints.LUMBERJACKS_HUT.name to 4)

    /** So many of each kind stay for planting. */
    private const val SAPLINGS = 16

    override fun recipes() = listOf(CoreRecipe(Blueprints.LUMBERJACKS_HUT, RecipeChoice.MaterialChoice(Tag.LOGS)))

    override fun start(shared: Shared): Running = start(shared, ::fertilize)

    /** [gives] uses a piece of bone meal on a block, see [fertilize]. */
    fun start(shared: Shared, gives: (Block) -> Boolean): Running {
        val about = "The lumberjack uses it on saplings that he has planted where the tree has room, and asks for more when he has few."
        val boneMeal = BoneMeal(shared, Blueprints.LUMBERJACKS_HUT.name, about, gives)
        val workers = ByHand(shared)
        val all = Lumberjacks(
            shared.plugin, shared.colonies, shared.stores, workers::add, shared.atWork, shared.entrances, boneMeal = boneMeal, lacking = { lackingLeaves(shared, it) },
        ) { shared.people.workerOf(it) }
        val crew = workers.with(all.also { it.start() })
        return object : Running by crew {
            override fun keeps(building: Building, item: Material): Int =
                if (building.type == Blueprints.LUMBERJACKS_HUT.name && TreeKind.entries.any { it.sapling == item }) SAPLINGS else boneMeal.keeps(building, item)

            override fun requests(colony: Colony): List<Request> = crew.requests(colony) + boneMeal.requests(colony)

            override fun menuOf(building: Building): List<MenuEntry> =
                if (building.type == Blueprints.LUMBERJACKS_HUT.name && building.isInUse) listOf(nestSwitch(shared, building), boneMeal.entry(building)) else emptyList()
        }
    }

    /** What lies nowhere in [colony] and nobody has promised, for all that is ordered or asked for. */
    private fun lackingLeaves(shared: Shared, colony: Colony): Map<Material, Int> {
        val kinds = TreeKind.leaves.associateBy { it.key.key }
        return shared.wanted.toMake(colony).filter { it.kind == null && it.item in kinds }.groupBy({ kinds.getValue(it.item) }, { it.count }).mapValues { it.value.sum() }
    }

    private fun nestSwitch(shared: Shared, hut: Building): MenuEntry {
        val on = shared.colonies.settingIn(hut, Settings.CUT_BEE_NESTS) == 1
        val state = if (on) line("ON. Click to switch it off.", NamedTextColor.GREEN) else line("OFF. Click to switch it on.", NamedTextColor.RED)
        val what = "The bees come out first and are not angry. The nest is lost, unless the axe has Silk Touch. Beehives always stay. A nest you placed yourself long ago may go too."
        return MenuEntry(picture(if (on) Material.BEE_NEST else Material.BARRIER, "Cut trees with bee nests", listOf(state) + what.inLines())) { player ->
            switchNests(shared, player, hut, !on)
        }
    }

    /** To what the picture has offered, whatever has been clicked since. */
    private fun switchNests(shared: Shared, player: Player, hut: Building, on: Boolean) {
        val colony = shared.colonies.where(player.uniqueId, Right.MANAGE, hut.colony) ?: return player.refuse("This is no longer your colony.")
        if (shared.colonies.buildingsOf(colony).none { it.id == hut.id }) return player.refuse("This hut is no longer there.")
        shared.colonies.setIn(hut, Settings.CUT_BEE_NESTS, if (on) 1 else 0) { result ->
            val now = shared.plugin.server.getPlayer(player.uniqueId) ?: return@setIn
            if (result != StoreResult.STORED) now.refuse(if (result == StoreResult.SWITCHED_OFF) SWITCHED_OFF else "That could not be saved, so nothing has changed. Please try again later.")
            (now.openInventory.topInventory.holder as? Clickable)?.takeIf { it !is ClickMenu }?.let { shared.open(now, it.again()) }
        }
    }
}
