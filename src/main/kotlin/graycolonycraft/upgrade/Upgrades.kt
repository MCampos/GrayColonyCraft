package graycolonycraft.upgrade

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.commonBuildingsOf
import graycolonycraft.building.counted
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Right
import graycolonycraft.command.refuse
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.entity.Player
import java.util.UUID

/** A second click sooner than this belongs to a double click and confirms nothing: half a second. */
private const val DOUBLE_CLICK_TICKS = 10

/** The picture in the menu of the Town Hall and the page behind it. */
internal class Upgrades(private val shared: Shared) : Running {
    private val builds = shared.builds
    private val server = shared.plugin.server

    override fun menu(colony: Colony): List<MenuEntry> {
        if (upgradable(colony).isEmpty()) return emptyList()
        val lines = "Shows each building with its level and what the next one costs.".inLines()
        return listOf(MenuEntry(picture(Material.ANVIL, "Upgrades", lines), Right.BUILD) { player -> shared.open(player, page(colony)) })
    }

    /** The old hut without a core cannot be upgraded, and neither can what is only a box. */
    private fun upgradable(colony: Colony) = shared.colonies.commonBuildingsOf(colony).filter { it.isInUse && builds.coreOf(it) != null }

    private fun page(colony: Colony): ClickMenu {
        val choice = Choice()
        return ClickMenu(server, "Upgrades", colony) { upgradable(colony).map { entry(colony, it, choice) } }
    }

    /** What the last click has chosen. The next one on the same picture confirms it. */
    private class Choice {
        var building: UUID? = null
        var level = 0
        var tick = 0

        fun isFor(other: Building) = building == other.id && level == other.level + 1
    }

    private fun entry(colony: Colony, building: Building, choice: Choice): MenuEntry {
        val icon = Blueprints.all[building.type]?.core?.let { Material.matchMaterial(it.item) } ?: Material.OAK_DOOR
        val title = builds.title(building)
        if (building.isUpgraded) {
            val lines = "Going up to level ${building.level}: ${builds.state(building)}. /colony build cancel stops the builder's current work."
            return MenuEntry(picture(icon, "$title, level ${building.level - 1}", lines.inLines()))
        }
        val name = "$title, level ${building.level}"
        if (building.state == BuildingState.UNDER_REPAIR) {
            val lines = "It is ${builds.state(building)}. It can be upgraded when that is done. /colony build cancel stops the builder's current work."
            return MenuEntry(picture(icon, name, lines.inLines()))
        }
        val lower = building.blueprint
        val higher = Blueprints.of(building.type, building.level + 1, building.style)
        if (lower == null || higher == null) return MenuEntry(picture(icon, name, listOf(line("There is no higher level."))))
        val world = worldOf(building)
        val refusal = refusal(world, colony, building)
        val last = when {
            refusal != null -> refusal.inLines().map { it.color(NamedTextColor.RED) }
            choice.isFor(building) -> listOf(line("Click again to confirm the order.", NamedTextColor.GREEN))
            else -> listOf(line("Click to order level ${higher.level}.", NamedTextColor.YELLOW))
        }
        val promise = shared.running.firstNotNullOfOrNull { it.promise(building.site, higher, colony) }?.inLines().orEmpty()
        val lines = news(lower, higher) + promise + price(world, building, higher) + last
        return MenuEntry(picture(icon, name, lines), Right.BUILD) { player -> clicked(player, colony, building, choice) }
    }

    /** Those that could have one level more, by the design. */
    internal fun raisable(colony: Colony): List<Building> =
        upgradable(colony).filter { !builds.isUnfinished(it) && it.blueprint != null && Blueprints.of(it.type, it.level + 1, it.style) != null }

    /** Why [building] cannot get it now. Null: it can. */
    internal fun refusal(colony: Colony, building: Building): String? = refusal(worldOf(building), colony, building)

    /** How many kinds of items it lacks for that. */
    internal fun missing(building: Building): Int {
        val ordered = building.copy(level = building.level + 1, state = BuildingState.UNDER_CONSTRUCTION)
        return worldOf(building)?.let { builds.needs(it, ordered) }.orEmpty().count { it.missing > 0 }
    }

    private fun worldOf(building: Building) = server.worlds.find { it.key.toString() == building.corner.world }

    /** The beds and containers that the higher level has more. */
    private fun news(lower: Blueprint, higher: Blueprint): List<Component> {
        fun count(design: Blueprint, what: String) =
            design.parts.values.count { it.states["part"] != "head" && (it.block == what || it.block.endsWith("_$what")) }
        val more = listOf("bed", "chest", "barrel", "furnace").mapNotNull { what ->
            val count = count(higher, what) - count(lower, what)
            if (count > 0) counted(count, what) else null
        }
        return if (more.isEmpty()) emptyList() else "Level ${higher.level} has more: ${more.joinToString()}.".inLines()
    }

    private fun price(world: World?, building: Building, higher: Blueprint): List<Component> {
        // As it is while the builder is at it.
        val ordered = building.copy(level = higher.level, state = BuildingState.UNDER_CONSTRUCTION)
        val needs = world?.let { builds.needs(it, ordered) } ?: return emptyList()
        val costs = needs.map {
            line("${counted(it.needed, it.item)}, in store: ${it.inChest}", if (it.missing == 0) NamedTextColor.GREEN else NamedTextColor.GRAY)
        }
        return "Level ${higher.level} costs, and what is already in store:".inLines() + costs + "Anything taken down for it goes into the store.".inLines()
    }

    private fun clicked(player: Player, colony: Colony, shown: Building, choice: Choice) {
        // It may have changed since the picture was drawn.
        val building = upgradable(colony).find { it.id == shown.id && !builds.isUnfinished(it) }
            ?: return player.refuse("The ${builds.title(shown)} cannot be upgraded now.")
        val world = worldOf(building)
        refusal(world, colony, building)?.let { return player.refuse(it) }
        if (!choice.isFor(building)) {
            choice.building = building.id
            choice.level = building.level + 1
            choice.tick = server.currentTick
            return
        }
        if (server.currentTick - choice.tick < DOUBLE_CLICK_TICKS) return
        choice.building = null
        builds.upgrade(world!!, building, player::refuse) { job ->
            val words = "The ${builds.title(building)} is being upgraded to level ${building.level + 1}: ${job.outlook()}"
            player.sendMessage(text(words, NamedTextColor.GREEN))
        }
    }

    private fun refusal(world: World?, colony: Colony, building: Building): String? =
        if (world == null) "The world of the ${builds.title(building)} is not loaded." else rule(colony, building) ?: builds.upgradeRefusal(world, building)

    /**
     * No building gets higher than the Town Hall, and the Builder's Hut has the level that it builds. The two would wait for each other, so the
     * Town Hall goes first and may be one level above the hut.
     */
    private fun rule(colony: Colony, building: Building): String? {
        val next = building.level + 1
        val hall = Blueprints.TOWN_HALL
        val hut = Blueprints.BUILDERS_HUT
        val needed = when (building.type) {
            hall.name -> listOf(hut to next - 1)
            hut.name -> listOf(hall to next)
            else -> listOf(hall to next, hut to next)
        }
        val (first, level) = needed.find { (design, level) -> reached(colony, design) < level } ?: return null
        return "The ${first.title} has to reach level $level first."
    }

    /** The highest finished level of this [design] in the colony, 0 without one. */
    private fun reached(colony: Colony, design: Blueprint): Int =
        shared.colonies.buildingsOf(colony).filter { it.type == design.name && it.isInUse }.maxOfOrNull { if (it.isUpgraded) it.level - 1 else it.level } ?: 0
}
