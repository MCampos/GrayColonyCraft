package graycolonycraft.herd

import graycolonycraft.building.Building
import graycolonycraft.building.Job
import graycolonycraft.building.Workplace
import graycolonycraft.building.letGo
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Right
import graycolonycraft.colony.StoreResult
import graycolonycraft.command.SWITCHED_OFF
import graycolonycraft.command.refuse
import graycolonycraft.feature.ByHand
import graycolonycraft.feature.CoreRecipe
import graycolonycraft.feature.Crew
import graycolonycraft.feature.Feature
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.WorkNow
import graycolonycraft.food.hasFoodForAll
import graycolonycraft.food.item
import graycolonycraft.mine.workingLevel
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.Clickable
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import java.util.UUID

/** The four huts with animals, each with one herder. */
internal object HerdFeature : Feature {
    /** So much feed of each kind stays in a hut, and with less than half of it a courier brings some. */
    const val FEED = 16

    override val designs = Kind.entries.flatMap { it.designs }
    override val workplaces = Kind.entries.map { Workplace(it.type, Job.HERDER) }

    override val most = Kind.entries.associate { it.type to 3 }

    override fun recipes() = Kind.entries.map { CoreRecipe(it.designs.first(), it.around()) }

    override fun start(shared: Shared): Running = start(shared, Herder::ofTheGame)

    /** [wool] is what a sheep gives. */
    fun start(shared: Shared, wool: Wool): Running {
        val herders = HashMap<UUID, Herder>()
        val workers = ByHand(shared)
        val crews = Kind.entries.map { kind ->
            Crew(shared, kind.type) { place -> Herder(place, shared, kind, wool).also { herders[place.building.id] = it; workers.add(place.building, it) } }
        }
        return workers.with(Herders(shared, crews, herders))
    }
}

private const val PAGE = "Animals"

/** Of a [ClickMenu]. */
private const val PLACES = 54

/** The [crews] of the four huts as one feature. */
private class Herders(private val shared: Shared, private val crews: List<Running>, private val herders: Map<UUID, Herder>) : Running {
    override fun stateOf(building: Building): String? = crews.firstNotNullOfOrNull { it.stateOf(building) }
    override fun workOf(who: Colonist): WorkNow? = crews.firstNotNullOfOrNull { it.workOf(who) }
    override fun carriedBy(who: Colonist) = crews.firstNotNullOfOrNull { it.carriedBy(who) }
    override fun lost(who: Colonist) = crews.firstNotNullOfOrNull { it.lost(who) }
    override fun handsOver(who: Colonist) {
        herders.values.find { it.isDoneBy(shared.people.personOf(who)) }?.let { letGo(shared.plugin, it::isPutOut) }
        crews.forEach { it.handsOver(who) }
    }

    override fun keepsTool(building: Building, tool: ItemStack) = crews.any { it.keepsTool(building, tool) }
    override fun keepTools() = crews.forEach { it.keepTools() }
    override fun close() = crews.forEach { it.close() }

    override fun keeps(building: Building, item: Material): Int = if (Kind.of(building.type)?.eats?.contains(item) == true) HerdFeature.FEED else 0

    /** Only while the colony has enough to eat: the herder gives nothing before. */
    override fun runsShortOf(building: Building, there: (Material) -> Int): Map<Material, Int> {
        val kind = Kind.of(building.type) ?: return emptyMap()
        val has = kind.eats.sumOf(there)
        if (has * 2 >= HerdFeature.FEED) return emptyMap()
        val colony = shared.colonies.all().find { it.id == building.colony } ?: return emptyMap()
        val kept = shared.colonies.keptFoodOf(colony)
        val feed = kind.eats.find { it.item !in kept } ?: return emptyMap()
        return if (shared.hasFoodForAll(colony)) mapOf(feed to HerdFeature.FEED - has) else emptyMap()
    }

    // ---- The menu

    private fun hutsOf(colony: Colony) = shared.colonies.buildingsOf(colony).filter { Kind.of(it.type) != null }

    override fun menu(colony: Colony): List<MenuEntry> {
        if (hutsOf(colony).isEmpty()) return emptyList()
        val lines = "Shows the animals of each hut, and lets you choose whether the herder slaughters the spare ones.".inLines()
        return listOf(MenuEntry(picture(Material.WHEAT, PAGE, lines)) { player -> shared.open(player, page(colony)) })
    }

    /** The huts after the first [skipped] ones. When there are more than a page has places, its last picture opens the next one. */
    private fun page(colony: Colony, skipped: Int = 0): ClickMenu = ClickMenu(shared.plugin.server, PAGE, colony) {
        val huts = hutsOf(colony).drop(skipped)
        if (huts.size <= PLACES) huts.flatMap(::menuOf)
        else huts.take(PLACES - 1).flatMap(::menuOf) + MenuEntry(picture(Material.ARROW, "More huts", "Shows the next ones.".inLines())) { player -> shared.open(player, page(colony, skipped + PLACES - 1)) }
    }

    override fun menuOf(building: Building): List<MenuEntry> = if (Kind.of(building.type) == null) emptyList() else listOf(entry(building))

    private fun entry(hut: Building): MenuEntry {
        val kind = Kind.of(hut.type)!!
        val on = shared.colonies.slaughtersIn(hut)
        val there = herders[hut.id]?.count()?.let { (grown, young) -> "There are $grown grown and $young young ${kind.many}." } ?: "The ${kind.many} cannot be counted right now."
        val keeps = "The herder always keeps ${EACH_LEVEL * hut.workingLevel} grown ones. Animals with a name or on a lead are yours: they do not count, and nothing happens to them."
        val state = when {
            !on -> line("Slaughter: OFF. Click to switch it on.", NamedTextColor.RED)
            shared.colonies.maySlaughterIn(hut) -> line("Slaughter: ON. Click to switch it off.", NamedTextColor.GREEN)
            else -> line("Slaughter: being switched on. Click to switch it off.", NamedTextColor.YELLOW)
        }
        val lines = "At ${hut.corner.x}, ${hut.corner.y}, ${hut.corner.z}".inLines() + there.inLines() + keeps.inLines() + state
        return MenuEntry(picture(if (on) kind.leaves.first() else Material.BARRIER, "${shared.builds.title(hut)}, level ${hut.level}", lines)) { player -> switch(player, hut, !on) }
    }

    /** To what the picture has offered, whatever has been clicked since. */
    private fun switch(player: Player, hut: Building, on: Boolean) {
        val colony = shared.colonies.where(player.uniqueId, Right.MANAGE, hut.colony) ?: return player.refuse("This is no longer your colony.")
        if (hutsOf(colony).none { it.id == hut.id }) return player.refuse("This hut is no longer there.")
        shared.colonies.letSlaughter(hut, on) { result ->
            val now = shared.plugin.server.getPlayer(player.uniqueId) ?: return@letSlaughter
            if (result != StoreResult.STORED) now.refuse(if (result == StoreResult.SWITCHED_OFF) SWITCHED_OFF else "That could not be saved, so nothing has changed for the ${shared.builds.title(hut)}. Please try again later.")
            (now.openInventory.topInventory.holder as? Clickable)?.takeIf { it !is ClickMenu || it.title == PAGE }?.let { shared.open(now, it.again()) }
        }
    }

    override fun requests(colony: Colony): List<Request> = shared.colonies.buildingsOf(colony)
        .filter { it.isInUse && shared.colonies.workerOf(it) != null }
        .mapNotNull { hut -> herders[hut.id]?.takeIf { it.lacking > 0 }?.let { Request(it.feed, it.lacking, "the ${shared.builds.title(hut)}", hut, usesUp = true) } }
}
