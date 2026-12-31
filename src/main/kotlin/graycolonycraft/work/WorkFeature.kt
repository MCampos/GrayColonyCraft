package graycolonycraft.work

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Job
import graycolonycraft.building.jobsOf
import graycolonycraft.building.posts
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.command.SWITCHED_OFF
import graycolonycraft.command.refuse
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Features
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.entity.Player

/** The name of the page. Others send the owner there. */
internal const val WHO_WORKS_WHERE = "Who works where"

/** The page in the menu of the Town Hall on which the owner chooses who works where. */
internal object WorkFeature : Feature {
    override fun start(shared: Shared): Running = WorkPage(shared)
}

/** First the workplaces, then for one of them the people. Everything is asked anew when it is drawn, and again at the click. Server thread only. */
private class WorkPage(private val shared: Shared) : Running {
    private val colonies = shared.colonies

    /** One place to work in [building], and who has it. */
    private class Post(val building: Building, val worker: Colonist?)

    /** Those without anybody first, then the oldest. */
    private fun postsOf(colony: Colony): List<Post> = colonies.buildingsOf(colony).filter { it.isInUse && it.type in Features.workplaces }.flatMap { building ->
        val there = colonies.workersOf(building)
        there.map { Post(building, it) } + List(maxOf(0, building.posts - there.size)) { Post(building, null) }
    }.sortedBy { it.worker != null }

    private fun title(building: Building) = shared.builds.title(building)

    private fun isForBuilder(building: Building) = Features.workplaces[building.type]?.job == Job.BUILDER

    // ---- The workplaces

    override fun menu(colony: Colony): List<MenuEntry> {
        val posts = postsOf(colony).ifEmpty { return emptyList() }
        val free = posts.filter { it.worker == null }.map { title(it.building) }.distinct()
        val state = if (free.isEmpty()) "Every workplace has enough workers.".inLines() else "Workers needed: ${free.joinToString()}.".inLines().map { it.color(NamedTextColor.RED) }
        val lines = state + line("Click to choose who works where", NamedTextColor.YELLOW)
        return listOf(MenuEntry(picture(Material.NAME_TAG, WHO_WORKS_WHERE, lines)) { open(it, colony) })
    }

    private fun open(player: Player, colony: Colony) =
        shared.open(player, ClickMenu(player.server, WHO_WORKS_WHERE, colony.owner) { postsOf(colony).map { entry(colony, it) } })

    private fun entry(colony: Colony, post: Post): MenuEntry {
        val building = post.building
        val icon = Blueprints.all[building.type]?.core?.let { Material.matchMaterial(it.item) } ?: Material.OAK_DOOR
        val who = if (post.worker == null) line("Nobody works here", NamedTextColor.RED) else line("${post.worker.name} works here", NamedTextColor.GREEN)
        val at = line("At ${building.corner.x}, ${building.corner.y}, ${building.corner.z}")
        val name = "${title(building)}, level ${building.level}"
        if (isForBuilder(building)) return MenuEntry(picture(icon, name, listOf(at, who) + BUILDER_STAYS.inLines()))
        val last = line(if (post.worker == null) "Click to choose somebody" else "Click to choose somebody else", NamedTextColor.YELLOW)
        return MenuEntry(picture(icon, name, listOf(at, who, last))) { player ->
            shared.open(player, ClickMenu(player.server, "Who works in the ${title(building)}?", colony.owner) { people(colony, post) })
        }
    }

    // ---- The people

    /** Who has no work comes first, and who has to stay last. */
    private fun people(colony: Colony, post: Post): List<MenuEntry> = colonies.jobsOf(colony).filter { it.first.id != post.worker?.id }
        .sortedBy { (_, job) -> if (job == Job.NONE) 0 else if (job == Job.CHILD || job == Job.BUILDER) 2 else 1 }.map { (who, job) -> entry(colony, post, who, job) }
        .ifEmpty { listOf(MenuEntry(picture(Material.PAPER, "Nobody else lives here", emptyList()))) }

    private fun entry(colony: Colony, post: Post, who: Colonist, job: Job): MenuEntry {
        val place = placeOf(colony, who)
        val now = if (place == null) job.title else "${job.title}, in the ${title(place)}"
        val does = shared.people.personOf(who)?.calledAway ?: shared.running.firstNotNullOfOrNull { it.workOf(who) }?.state?.removePrefix("the ${job.title.lowercase()} ")
        val lines = now.inLines() + does?.let { "Right now: $it".inLines() }.orEmpty()
        val whyNot = if (job == Job.CHILD) "A child cannot work yet." else BUILDER_STAYS.takeIf { job == Job.BUILDER }
        if (whyNot != null) return MenuEntry(picture(job.icon, who.name, lines + whyNot.inLines().map { it.color(NamedTextColor.RED) }))
        val then = when {
            post.worker != null -> if (place == null) "${post.worker.name} will have no job." else "${post.worker.name} will move to the ${title(place)}."
            place != null -> "The ${title(place)} will have one fewer worker."
            else -> ""
        }
        val last = "Click to send ${who.name} to the ${title(post.building)}. $then".inLines().map { it.color(NamedTextColor.YELLOW) }
        return MenuEntry(picture(job.icon, who.name, lines + last)) { player -> send(player, colony, post, who) }
    }

    private fun placeOf(colony: Colony, who: Colonist): Building? = colonies.lifeOf(who).workplace?.let { id -> colonies.buildingsOf(colony).find { it.id == id } }

    private fun send(player: Player, colony: Colony, post: Post, who: Colonist) {
        val whyNot = if (!colonies.canWrite()) SWITCHED_OFF
        else colonies.send(who, post.building, post.worker) { leaving -> shared.running.forEach { it.handsOver(leaving) } }
        if (whyNot != null) {
            player.refuse(whyNot)
        } else {
            val other = post.worker?.let { worker -> placeOf(colony, worker)?.let { " ${worker.name} now works in the ${title(it)}." } ?: " ${worker.name} has no job now." }
            player.sendMessage(text("${who.name} now works in the ${title(post.building)}.${other.orEmpty()}", NamedTextColor.GREEN))
        }
        open(player, colony)
    }

    private companion object {
        const val BUILDER_STAYS = "The builder stays: there is only one, and nothing gets built without them."
    }
}
