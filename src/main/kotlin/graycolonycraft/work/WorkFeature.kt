package graycolonycraft.work

import graycolonycraft.board.rightNow
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Job
import graycolonycraft.building.jobsOf
import graycolonycraft.building.posts
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.LAST_BUILDER_STAYS
import graycolonycraft.command.SWITCHED_OFF
import graycolonycraft.command.refuse
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Features
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.guard.KnowsWeapons
import graycolonycraft.hutsign.workNow
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import graycolonycraft.placing.workerTitle
import graycolonycraft.skill.Exchange
import graycolonycraft.skill.Held
import graycolonycraft.skill.JobSkills
import graycolonycraft.skill.bestExchange
import graycolonycraft.skill.isBeginner
import graycolonycraft.skill.levelsOf
import graycolonycraft.skill.markOf
import graycolonycraft.skill.neededNowBy
import graycolonycraft.skill.skillsFor
import net.kyori.adventure.text.Component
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
internal class WorkPage(private val shared: Shared) : Running {
    private val colonies = shared.colonies
    private val skills = colonies.skills

    /** One place to work in [building], and who has it. */
    private class Post(val building: Building, val worker: Colonist?)

    /** Those without anybody first, then the oldest. */
    private fun postsOf(colony: Colony): List<Post> = colonies.buildingsOf(colony).filter { it.isInUse && it.type in Features.workplaces }.flatMap { building ->
        val there = colonies.workersOf(building)
        there.map { Post(building, it) } + List(maxOf(0, building.posts - there.size)) { Post(building, null) }
    }.sortedBy { it.worker != null }

    /** What the work at [post] asks for. A guard goes on with the weapon that is there or chosen, a sword or a bow. */
    private fun neededAt(post: Post): JobSkills? =
        post.worker?.let(shared::neededNowBy)
            ?: skillsFor(Features.workplaces[post.building.type]?.job?.id, post.building.type, bow = shared.running.firstNotNullOfOrNull { it as? KnowsWeapons }?.isForArchers(post.building) == true)

    private fun title(building: Building) = shared.builds.title(building)

    private fun isForBuilder(building: Building) = Features.workplaces[building.type]?.job == Job.BUILDER

    /** Who works at [post] is the only one who builds, and stays. */
    private fun isFixed(post: Post) = isForBuilder(post.building) && post.worker?.let(colonies::isLastBuilder) == true

    // ---- The workplaces

    override fun menu(colony: Colony): List<MenuEntry> {
        val posts = postsOf(colony).ifEmpty { return emptyList() }
        val free = posts.filter { it.worker == null }.map { title(it.building) }.distinct()
        val state = if (free.isEmpty()) "Every workplace has enough workers.".inLines() else "Workers needed: ${free.joinToString()}.".inLines().map { it.color(NamedTextColor.RED) }
        val lines = state + line("Click to choose who works where", NamedTextColor.YELLOW)
        return listOf(MenuEntry(picture(Material.NAME_TAG, WHO_WORKS_WHERE, lines)) { open(it, colony) })
    }

    fun open(player: Player, colony: Colony) =
        shared.open(player, ClickMenu(player.server, WHO_WORKS_WHERE, colony.owner) { listOfNotNull(exchangeIn(colony)?.let { entry(colony, it) }) + postsOf(colony).map { entry(colony, it) } })

    private fun entry(colony: Colony, post: Post): MenuEntry {
        val building = post.building
        val icon = Blueprints.all[building.type]?.core?.let { Material.matchMaterial(it.item) } ?: Material.OAK_DOOR
        val who = if (post.worker == null) line("Nobody works here", NamedTextColor.RED) else line("${post.worker.name} works here", NamedTextColor.GREEN)
        val at = line("At ${building.corner.x}, ${building.corner.y}, ${building.corner.z}")
        val name = "${title(building)}, level ${building.level}"
        if (isFixed(post)) return MenuEntry(picture(icon, name, listOf(at, who) + LAST_BUILDER_STAYS.inLines()))
        val mark = post.worker?.let { worker -> neededAt(post)?.let { line(skills.markOf(worker, it)) } }
        val last = line(if (post.worker == null) "Click to choose somebody" else "Click to choose somebody else", NamedTextColor.YELLOW)
        return MenuEntry(picture(icon, name, listOfNotNull(at, who, mark, last))) { player ->
            shared.open(player, ClickMenu(player.server, workerTitle(title(building)), colony.owner) { people(colony, post) })
        }
    }

    // ---- The people

    /** Who suits the work best comes first; of several alike whoever has no work. Those who have to stay come last. */
    private fun people(colony: Colony, post: Post): List<MenuEntry> {
        val needed = neededAt(post)
        return colonies.jobsOf(colony).filter { it.first.id != post.worker?.id }.sortedWith(
            compareBy<Pair<Colonist, Job>> { (who, job) -> job == Job.CHILD || staysFrom(post, who) }
                .thenByDescending { (who, _) -> needed?.let { skills.suitOf(who, it) } ?: 0 }.thenBy { (_, job) -> job != Job.NONE },
        ).map { (who, job) -> entry(colony, post, needed, who, job) }.ifEmpty { listOf(MenuEntry(picture(Material.PAPER, "Nobody else lives here", emptyList()))) }
    }

    /** Whether [who] cannot go to [post], because nobody else builds. Into another Builder's Hut he can. */
    private fun staysFrom(post: Post, who: Colonist) = !isForBuilder(post.building) && colonies.isLastBuilder(who)

    /** Below what a click does: that [who] knows little of such work. */
    private fun warning(who: Colonist, needed: JobSkills?): List<Component> =
        if (needed == null || !skills.isBeginner(who, needed)) emptyList()
        else "Careful: ${who.name} is a beginner at this work, with ${needed.main.title} ${skills.levelOf(who, needed.main)}, and will be slow at first.".inLines().map { it.color(NamedTextColor.RED) }

    private fun entry(colony: Colony, post: Post, needed: JobSkills?, who: Colonist, job: Job): MenuEntry {
        val place = placeOf(colony, who)
        val now = if (place == null) job.title else "${job.title}, in the ${title(place)}"
        val work = shared.workNow(who)
        val does = if (work == null && shared.people.personOf(who)?.calledAway == null) null else shared.rightNow(who, job, work, place)
        val mark = needed?.let { line(skills.markOf(who, it), NamedTextColor.GREEN) }
        val lines = listOfNotNull(mark) + now.inLines() + does?.inLines().orEmpty()
        val whyNot = if (job == Job.CHILD) "A child cannot work yet." else LAST_BUILDER_STAYS.takeIf { staysFrom(post, who) }
        if (whyNot != null) return MenuEntry(picture(job.icon, who.name, lines + whyNot.inLines().map { it.color(NamedTextColor.RED) }))
        val then = when {
            post.worker != null -> if (place == null) "${post.worker.name} will have no job." else "${post.worker.name} will move to the ${title(place)}."
            place != null -> "The ${title(place)} will have one fewer worker."
            else -> ""
        }
        val last = "Click to send ${who.name} to the ${title(post.building)}. $then".inLines().map { it.color(NamedTextColor.YELLOW) }
        // Whoever has to go may know little of the other work.
        val others = if (post.worker == null || place == null) emptyList() else warning(post.worker, skillsAt(who, place))
        return MenuEntry(picture(job.icon, who.name, lines + last + warning(who, needed) + others)) { player -> send(player, colony, post, who) }
    }

    /** What [who] needs for the work in [place]. */
    private fun skillsAt(who: Colonist, place: Building) = neededAt(Post(place, who))

    // ---- A better exchange

    /** The clearest one of all, or null. */
    private fun exchangeIn(colony: Colony): Exchange? {
        val posts = postsOf(colony).filterNot { isForBuilder(it.building) }
            .mapNotNull { post -> post.worker?.let { worker -> neededAt(post)?.let { Held(post.building, worker, it) } } }
        return skills.bestExchange(posts, colonies.jobsOf(colony).filter { (_, job) -> job == Job.NONE }.map { it.first })
    }

    private fun entry(colony: Colony, exchange: Exchange): MenuEntry {
        val (who, to, from) = Triple(exchange.who, exchange.to, exchange.from)
        val other = to.worker
        val lines = "${who.name} to the ${title(to.building)}: ${skills.levelsOf(who, to.skills)}. ${other.name} has ${skills.levelsOf(other, to.skills)}.".inLines() +
            (if (from == null) "${other.name} will have no job." else "${other.name} to the ${title(from.building)}: ${skills.levelsOf(other, from.skills)}. ${who.name} has ${skills.levelsOf(who, from.skills)}.").inLines() +
            (if (from == null) "Click to send ${who.name} there" else "Click to let them change places").inLines().map { it.color(NamedTextColor.YELLOW) }
        return MenuEntry(picture(Material.EMERALD, "A better exchange", lines)) { player ->
            val now = exchangeIn(colony)
            fun Exchange.what() = listOf(this.who.id, this.to.building.id, this.to.worker.id, this.from?.building?.id)
            if (now?.what() == exchange.what()) {
                send(player, colony, Post(to.building, other), who)
            } else {
                player.refuse("Something has changed meanwhile. Please look again.")
                open(player, colony)
            }
        }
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
    }}
