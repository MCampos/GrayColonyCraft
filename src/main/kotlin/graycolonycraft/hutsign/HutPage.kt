package graycolonycraft.hutsign

import graycolonycraft.board.rightNow
import graycolonycraft.board.sentence
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.counted
import graycolonycraft.building.hasSeveral
import graycolonycraft.building.posts
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.feature.Call
import graycolonycraft.feature.Features
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.NOBODY_HAS_IT
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Wanted
import graycolonycraft.feature.whereaboutsOf
import graycolonycraft.feature.whyPaused
import graycolonycraft.food.worldOf
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import graycolonycraft.warehouse.KnowsRoom
import graycolonycraft.warehouse.WAREHOUSE
import graycolonycraft.skill.PageMenu
import graycolonycraft.skill.ShowsPeople
import graycolonycraft.skill.markOf
import graycolonycraft.skill.neededNowBy
import graycolonycraft.work.WHO_WORKS_WHERE
import graycolonycraft.work.WorkPage
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.entity.Player

/**
 * The page of one building: who works there, or what lies in a Warehouse, what is lacking, what can be set, and the news. Everybody can read it, and only the clicks of who may do that
 * something. Everything is asked anew when it is drawn. Server thread only.
 */
internal class HutPage(private val shared: Shared) {
    private val colonies = shared.colonies

    fun open(player: Player, colony: Colony, building: Building) =
        shared.open(player, PageMenu(player.server, shared.builds.title(building), colony) { page(player, colony, building) })

    private fun page(player: Player, colony: Colony, old: Building): Map<Int, MenuEntry> {
        val building = colonies.buildingsOf(colony).find { it.id == old.id } ?: return mapOf(0 to MenuEntry(picture(Material.PAPER, "This building is no longer there", emptyList())))
        val workers = colonies.workersOf(building)
        val paused = shared.plugin.server.whyPaused(colonies, colony, building)
        // Nobody works in a Warehouse. What lies there has this place.
        val people = if (building.type == WAREHOUSE) shared.running.firstNotNullOfOrNull { it as? KnowsRoom }?.contentsOf(building).orEmpty()
        else workers.map { worker(colony, building, it, paused) } + List(maxOf(0, building.posts - workers.size)) { nobody(colony) }
        val matters = shared.mattersOf(building, workers).map(::matter) + shared.wanted.lackingIn(colony, building, age = 20).map { lacking(colony, building, it) }
        val rows = listOf(
            listOf(summary(building, matters.size, paused)) + people.take(ROW - 1),
            if (matters.size <= ROW) matters else matters.take(ROW - 1) + MenuEntry(picture(Material.PAPER, "and ${matters.size - ROW + 1} more", emptyList())),
            shared.running.flatMap { it.menuOf(building) + it.menuFor(building, player) }.take(ROW),
        ).filter { it.isNotEmpty() }
        val top = rows.flatMapIndexed { row, entries -> entries.mapIndexed { i, entry -> row * ROW + i to entry } }
        return (top + news(colony, building).mapIndexed { i, entry -> rows.size * ROW + i to entry }).toMap()
    }

    // ---- Status

    private fun summary(building: Building, matters: Int, paused: String?): MenuEntry {
        val icon = Blueprints.all[building.type]?.core?.let { Material.matchMaterial(it.item) } ?: Material.OAK_DOOR
        val state = when {
            building.state != BuildingState.FINISHED -> sentence(shared.builds.state(building)).inLines()
            paused != null -> "Paused: $paused.".inLines()
            matters == 0 -> listOf(line("Nothing is missing", NamedTextColor.GREEN))
            else -> listOf(line("See below what is missing", NamedTextColor.YELLOW))
        }
        return MenuEntry(picture(icon, "${shared.builds.title(building)}, level ${building.level}", state))
    }

    private fun worker(colony: Colony, building: Building, who: Colonist, paused: String?): MenuEntry {
        val job = Features.workplaces.getValue(building.type).job
        val skill = shared.neededNowBy(who)?.let { colonies.skills.markOf(who, it).inLines() }.orEmpty()
        val does = if (paused != null) "Right now: paused" else shared.rightNow(who, job, shared.workNow(who), building)
        val lines = listOf(line(job.title)) + skill + does.inLines() + line("Click to see more", NamedTextColor.YELLOW)
        return MenuEntry(picture(job.icon, who.name, lines)) { player ->
            shared.running.firstNotNullOfOrNull { it as? ShowsPeople }?.show(player, colony, who)
        }
    }

    private fun nobody(colony: Colony): MenuEntry {
        val lines = "Click to choose somebody on the page \"$WHO_WORKS_WHERE\"".inLines().map { it.color(NamedTextColor.YELLOW) }
        return MenuEntry(picture(Material.BARRIER, "Nobody works here", lines)) { player -> shared.running.firstNotNullOfOrNull { it as? WorkPage }?.open(player, colony) }
    }

    private fun matter(call: Call): MenuEntry {
        val colour = if (call.stops) NamedTextColor.RED else NamedTextColor.YELLOW
        return MenuEntry(picture(Material.BELL, sentence(call.brief.substringAfter(": ")), call.words.inLines().map { it.color(colour) } + call.todo?.let { "$it.".inLines() }.orEmpty()))
    }

    private fun lacking(colony: Colony, building: Building, one: Wanted.Standing): MenuEntry {
        val item = one.request.item
        val parts = shared.whereaboutsOf(colony, one).flatMap { where ->
            val colour = if (where.words == NOBODY_HAS_IT) NamedTextColor.RED else NamedTextColor.GREEN
            "${where.count}: ${where.words}".inLines().map { it.color(colour) }
        }
        val any = one.request.kind?.let { "Any ${it.name.lowercase().replace('_', ' ')} will do.".inLines() }.orEmpty()
        val house = if (shared.colonies.hasSeveral(colony, WAREHOUSE)) "a Warehouse" else "the Warehouse"
        val todo = if (one.nobody > 0) "Put it into the ${shared.builds.title(building)} or $house.".inLines() else emptyList()
        // As on the page "Requests": why nobody makes it although somebody could.
        val hint = if (one.nobody > 0) shared.running.firstNotNullOfOrNull { it.hintFor(colony, one.request) } else null
        val lines = parts + any + todo + hint?.words?.inLines().orEmpty().map { it.color(NamedTextColor.YELLOW) }
        val type = Material.matchMaterial(item)?.takeIf { it.isItem } ?: Material.CHEST
        return MenuEntry(picture(type, "Missing: ${counted(one.request.count, item)}", lines), click = hint?.click)
    }

    // ---- News

    private fun news(colony: Colony, building: Building): List<MenuEntry> {
        val chunk = shared.worldOf(colony)?.let { Notebook.chunkOf(it, building.corner) }
        val all = chunk?.let { Notebook.of(it, building.id).news }.orEmpty()
        if (all.isEmpty()) return listOf(MenuEntry(picture(Material.PAPER, "No news yet", emptyList())))
        val now = System.currentTimeMillis()
        return all.map { one -> MenuEntry(picture(Material.PAPER, agoOf(now - one.at), one.words.inLines() + if (one.count > 1) listOf(line("${one.count} times in a row")) else emptyList())) }
    }

    internal companion object {
        const val ROW = 9

        /** How long ago that is, in whole units. */
        fun agoOf(millis: Long): String {
            val minutes = maxOf(0, millis) / 60_000
            fun of(count: Long, unit: String) = "$count $unit${if (count == 1L) "" else "s"} ago"
            return when {
                minutes < 1 -> "Just now"
                minutes < 60 -> of(minutes, "minute")
                minutes < 24 * 60 -> of(minutes / 60, "hour")
                else -> of(minutes / (24 * 60), "day")
            }
        }
    }
}
