package graycolonycraft.skill

import graycolonycraft.building.Building
import graycolonycraft.building.Job
import graycolonycraft.building.Tool
import graycolonycraft.building.counted
import graycolonycraft.building.jobsOf
import graycolonycraft.building.some
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Life
import graycolonycraft.colony.Right
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Shared
import graycolonycraft.food.fasterBy
import graycolonycraft.food.isHungry
import graycolonycraft.food.speedOf
import graycolonycraft.food.storeOf
import graycolonycraft.food.topOf
import graycolonycraft.food.worldOf
import graycolonycraft.guard.GuardFeature
import graycolonycraft.guard.ShowsArmour
import graycolonycraft.placing.Clickable
import graycolonycraft.placing.ColonyMenu
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import graycolonycraft.placing.rowsFor
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.Server
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import java.util.UUID
import kotlin.math.roundToInt

private val ICONS = mapOf(
    Skill.ATHLETICS to Material.LEATHER, Skill.DEXTERITY to Material.STRING, Skill.STRENGTH to Material.ANVIL, Skill.AGILITY to Material.FEATHER,
    Skill.STAMINA to Material.BREAD, Skill.MANA to Material.AMETHYST_SHARD, Skill.ADAPTABILITY to Material.CRAFTING_TABLE, Skill.FOCUS to Material.ENDER_EYE,
    Skill.CREATIVITY to Material.PAINTING, Skill.KNOWLEDGE to Material.BOOK, Skill.INTELLIGENCE to Material.LANTERN,
)

/** What a skill looks like on a page. */
internal val Skill.icon: Material get() = ICONS.getValue(this)

/** Who opens the pages of the people out of another menu. */
internal interface ShowsPeople {
    fun showAll(player: Player, colony: Colony)

    fun show(player: Player, colony: Colony, who: Colonist)
}

/** A menu with gaps: [entries] by their slots, asked for again after each click. */
internal class PageMenu(
    private val server: Server,
    private val title: String,
    override val colony: Colony,
    /** The colonist that all of it is about. */
    val about: UUID? = null,
    private val entries: () -> Map<Int, MenuEntry>,
) : Clickable {
    private val shown = entries()
    private val menu: Inventory = server.createInventory(this, rowsFor((shown.keys.maxOrNull() ?: 0) + 1), text(title))

    init {
        // The number at a picture is a level.
        menu.maxStackSize = TOP_LEVEL
        for ((slot, entry) in shown) menu.setItem(slot, entry.picture)
    }

    override fun at(slot: Int) = shown[slot]?.click

    override fun rightAt(slot: Int) = shown[slot]?.right ?: Right.MANAGE

    override fun again() = PageMenu(server, title, colony, about, entries)

    override fun getInventory(): Inventory = menu
}

/** The page "People" of the Town Hall, and one for each colonist. Everything is asked anew when it is drawn. Server thread only. */
internal class PeoplePages(private val shared: Shared) : ShowsPeople {
    private val colonies = shared.colonies
    private val skills = colonies.skills

    fun entry(colony: Colony): MenuEntry {
        val lines = "What each of your colonists is good at, and how fast they work.".inLines() + line("Click to see everybody", NamedTextColor.YELLOW)
        return MenuEntry(picture(Material.BOOK, PEOPLE, lines)) { showAll(it, colony) }
    }

    override fun showAll(player: Player, colony: Colony) = showAll(player, colony, 0)

    private fun showAll(player: Player, colony: Colony, page: Int) = shared.open(player, PageMenu(player.server, PEOPLE, colony) { everybody(colony, page) })

    override fun show(player: Player, colony: Colony, who: Colonist) = shared.open(player, PageMenu(player.server, who.name, colony, who.id) { about(colony, who) })

    private fun showCarried(player: Player, colony: Colony, who: Colonist) =
        shared.open(player, PageMenu(player.server, "${who.name} carries", colony, who.id) { allCarried(colony, who) })

    // ---- Everybody

    private fun everybody(colony: Colony, wanted: Int): Map<Int, MenuEntry> {
        val pages = colonies.jobsOf(colony).chunked(ON_A_PAGE)
        val page = wanted.coerceIn(0, maxOf(0, pages.size - 1))
        val people = pages.getOrNull(page).orEmpty()
        val last = rowsFor(people.size)
        val turns = listOfNotNull(
            if (page > 0) last + 3 to MenuEntry(picture(Material.ARROW, "Page $page", emptyList())) { showAll(it, colony, page - 1) } else null,
            if (page < pages.size - 1) last + 5 to MenuEntry(picture(Material.ARROW, "Page ${page + 2}", emptyList())) { showAll(it, colony, page + 1) } else null,
        )
        return people.withIndex().associate { (slot, one) -> slot to one(colony, one.first, one.second) } + turns + (last to toTownHall(colony))
    }

    private fun toTownHall(colony: Colony) = MenuEntry(picture(Material.LECTERN, "Back to the Town Hall", emptyList())) { player ->
        shared.worldOf(colony)?.let { shared.open(player, ColonyMenu(player.server, colonies, shared.builds, { shared.running }, colony, it)) }
    }

    private fun one(colony: Colony, who: Colonist, job: Job): MenuEntry {
        val its = skills.of(who)
        val needed = shared.neededNowBy(who)
        val good = if (needed != null) skills.markOf(who, needed) else suits(who).firstOrNull()?.let { "Would suit best: ${it.title}, ${skills.levelsOf(who, it.skills)}" }
        val lines = workOf(colony, who, job).inLines() + good?.inLines().orEmpty() + line("Gift: ${its.gift.title}", NamedTextColor.GREEN) +
            line("Weakness: ${its.weakness.title}", NamedTextColor.RED) + line("Click to see more", NamedTextColor.YELLOW)
        return MenuEntry(picture(job.icon, who.name, lines).withLevel(needed?.let { skills.levelOf(who, it.main) } ?: 1)) { show(it, colony, who) }
    }

    /** As in "Miner, in the Mine". */
    private fun workOf(colony: Colony, who: Colonist, job: Job): String {
        val place = colonies.lifeOf(who).workplace?.let { buildingOf(colony, it) }
        return if (job == Job.NONE) "No job" else if (place == null) job.title else "${job.title}, in the ${shared.builds.title(place)}"
    }

    private fun buildingOf(colony: Colony, id: UUID): Building? = colonies.buildingsOf(colony).find { it.id == id }

    /** Every trade, the one that suits [who] best first. */
    private fun suits(who: Colonist): List<Trade> = allTrades().sortedByDescending { skills.suitOf(who, it.skills) }

    // ---- One of them

    private fun about(colony: Colony, who: Colonist): Map<Int, MenuEntry> {
        val back = BACK to MenuEntry(picture(Material.ARROW, "Back to everybody", emptyList())) { showAll(it, colony) }
        val job = colonies.jobsOf(colony).find { it.first.id == who.id }?.second
            ?: return mapOf(0 to MenuEntry(picture(Material.PAPER, "${who.name} no longer lives here", emptyList())), back)
        val needed = shared.neededNowBy(who)
        val sorted = Skill.entries.sortedBy { if (it == needed?.main) 0 else if (it == needed?.second) 1 else 2 }
        val tool = tool(colony, who)
        return listOfNotNull(
            0 to MenuEntry(picture(job.icon, who.name, workOf(colony, who, job).inLines() + shared.running.flatMap { it.about(who) }.flatMap { it.inLines() })),
            2 to MenuEntry(speed(who, needed)),
            4 to MenuEntry(picture(Material.NAME_TAG, "Good at", suits(who).take(3).flatMap { "${it.title}: ${skills.markOf(who, it.skills)}".inLines() })),
            6 to MenuEntry(home(colony, who, needed)),
            tool?.let { 8 to it },
            shared.running.firstNotNullOfOrNull { it as? ShowsArmour }?.armourOf(who)?.let { 17 to it },
            back,
        ).toMap() + SKILL_SLOTS.zip(sorted).associate { (slot, skill) -> slot to MenuEntry(picture(who, skill, needed)) } +
            CARRIED_SLOTS.zip(carried(colony, who, withTool = tool == null))
    }

    // ---- What it carries

    /** As many as there is room for, and behind the last one the rest. */
    private fun carried(colony: Colony, who: Colonist, withTool: Boolean): List<MenuEntry> {
        val all = thingsOf(who, withTool).ifEmpty { return listOf(MenuEntry(picture(Material.PAPER, "Carries nothing", emptyList()))) }
        val room = CARRIED_SLOTS.count()
        if (all.size <= room) return all
        val more = picture(Material.PAPER, "And ${some(all.size - room + 1, "other kind")}", listOf(line("Click to see everything", NamedTextColor.YELLOW)))
        return all.take(room - 1) + MenuEntry(more) { showCarried(it, colony, who) }
    }

    private fun allCarried(colony: Colony, who: Colonist): Map<Int, MenuEntry> {
        val all = thingsOf(who, withTool = true).take(ON_A_PAGE)
        return all.withIndex().associate { (slot, thing) -> slot to thing } +
            (rowsFor(all.size) to MenuEntry(picture(Material.ARROW, "Back to ${who.name}", emptyList())) { show(it, colony, who) })
    }

    /** What is in its hands and its pockets, the most first. They are pictures, made from the kind and the number: the things stay where they are. */
    private fun thingsOf(who: Colonist, withTool: Boolean): List<MenuEntry> {
        val all = shared.running.mapNotNull { it.carriedBy(who) }
        val counts = HashMap<Material, Int>()
        for (one in all) {
            one.goods.forEach { (type, count) -> counts.merge(type, count, Int::plus) }
            if (withTool) one.tool?.let { counts.merge(it, 1, Int::plus) }
        }
        return counts.entries.sortedWith(compareByDescending<Map.Entry<Material, Int>> { it.value }.thenBy { it.key }).map { (type, count) ->
            MenuEntry(picture(type, "Carries: ${counted(count, type.key.key)}", emptyList()).withLevel(count.coerceAtMost(type.maxStackSize)))
        }
    }

    /** The tool that it works with, the next better kind, and the level for that. Null: its work takes none. */
    private fun tool(colony: Colony, who: Colonist): MenuEntry? {
        val job = colonies.lifeOf(who).job
        val work = shared.running.firstNotNullOfOrNull { it.workOf(who) }
        val isBuilder = job == Job.BUILDER.id
        val kind = work?.kind ?: if (isBuilder) Tool.PICKAXE else if (job == GuardFeature.GUARD.id) (if (shared.isArcher(who)) Tool.BOW else Tool.SWORD) else return null
        val what = if (isBuilder) "tool" else kind.words
        val limit = skills.toolLimitOf(who, kind)
        val world = shared.worldOf(colony)
        val inUse = if (isBuilder) shared.builds.handsOf(who)?.tool else work?.tool
        // The builder has three kinds, and only at work one of them in his hand.
        val store = if (isBuilder) world?.let { shared.storeOf(it, colony) } else null
        val tooGood = if (store == null) listOfNotNull(work?.tooGood) else listOf(Tool.PICKAXE, Tool.AXE, Tool.SHOVEL).mapNotNull { limit.tooGoodIn(store, it, null) }
        val next = if (kind.hasLimit) nextMaterialAfter(limit.level) else null
        val best = bestMaterialAt(limit.level)
        val may = when {
            !kind.hasLimit -> "${who.name} can use any $what."
            best == null -> "${who.name} may use every $what there is."
            best == SIMPLE -> "${who.name} may use a $what of wood, gold, stone or copper."
            else -> "${who.name} may use any $what up to $best."
        }
        val then = next?.let { (material, level) -> "Can use $material from ${skills.neededBy(who)?.main?.title} $level on (now ${limit.level})." }
        val longer = ((skills.toolsLastFor(who, bow = kind == Tool.BOW) - 1) * 100).roundToInt()
        val lasts = if (longer > 0) listOf(line("Tools last $longer% longer.", NamedTextColor.GREEN)) else emptyList()
        val name = inUse?.type?.key?.key?.replace('_', ' ')
        val lines = may.inLines() + lasts + then?.inLines().orEmpty().map { it.color(NamedTextColor.AQUA) } + tooGood.flatMap { "$it.".inLines() }.map { it.color(NamedTextColor.YELLOW) }
        val title = if (name != null) "Works with: $name" else if (isBuilder) "Tools" else "Has no $what now"
        return MenuEntry(picture(inUse?.type ?: PLAIN.getValue(kind), title, lines))
    }

    private fun picture(who: Colonist, skill: Skill, needed: JobSkills?): ItemStack {
        val its = skills.of(who)
        val level = its.levelOf(skill)
        val notes = listOfNotNull(
            line("The main skill for this job", NamedTextColor.AQUA).takeIf { skill == needed?.main },
            line("The second skill for this job", NamedTextColor.AQUA).takeIf { skill == needed?.second },
            line("A gift: ${who.name} learns this faster", NamedTextColor.GREEN).takeIf { skill == its.gift },
            line("A weakness: ${who.name} learns this more slowly", NamedTextColor.RED).takeIf { skill == its.weakness },
        )
        return picture(skill.icon, "${skill.title}: level $level", progress(its, skill, level) + notes + usesOf(skill).flatMap { it.inLines() }).withLevel(level)
    }

    private fun progress(its: Skills, skill: Skill, level: Int): List<Component> {
        if (level >= TOP_LEVEL) return listOf(bar(1.0), line("The highest level there is"))
        val (from, to) = pointsAt(level) to pointsAt(level + 1)
        val part = (((its.points[skill] ?: 0.0) - from) / (to - from)).coerceIn(0.0, 1.0)
        return listOf(bar(part), line("${(part * 100).toInt()}% of the way to level ${level + 1}"))
    }

    private fun bar(part: Double): Component {
        val full = (part * BAR).toInt()
        return line("|".repeat(full), NamedTextColor.GREEN).append(line("|".repeat(BAR - full), NamedTextColor.DARK_GRAY))
    }

    /** What [skill] is good for. */
    private fun usesOf(skill: Skill): List<String> {
        if (skill == Skill.INTELLIGENCE) return listOf("The higher this skill, the faster a colonist learns everything.")
        fun names(which: (JobSkills) -> Skill) = allTrades().filter { which(it.skills) == skill }.joinToString { it.title }.ifEmpty { null }
        val uses = listOfNotNull(names(JobSkills::main)?.let { "Main skill for: $it" }, names(JobSkills::second)?.let { "Second skill for: $it" })
        return uses.ifEmpty { listOf("No job needs this skill.") }
    }

    private fun speed(who: Colonist, needed: JobSkills?): ItemStack {
        val life = colonies.lifeOf(who)
        if (needed == null) return picture(Material.CLOCK, "Speed of work", "${who.name} has no job right now.".inLines())
        val level = skills.levelOf(who, needed.main)
        val factor = shared.workFactorOf(who)
        val all = speedOf(life, factor)
        val full = life.copy(food = Life().food)
        val skill = "${needed.main.title} $level: " + if (shared.isCourier(who)) "walks ${percent(shared.walkFactorOf(who))}" else percent(factor)
        val lines = listOfNotNull(
            skill,
            if (life.job == Job.BUILDER.id) "Digs by ${needed.second.title} ${skills.levelOf(who, needed.second)}: ${percent(shared.diggingFactorOf(who))}" else null,
            "Happiness ${life.happiness.roundToInt()} of ${topOf(life).roundToInt()}: ${percent(speedOf(full.copy(meals = emptyMap())))}",
            if (fasterBy(life) > 0) "Good food: ${percent(1 + fasterBy(life))}" else null,
            if (isHungry(life)) "Hungry: ${percent(speedOf(life) / speedOf(full))}" else null,
            if (all >= FASTEST) "Nobody can work faster than this." else null,
        )
        return picture(Material.CLOCK, "Speed of work: ${(all * 100).roundToInt()}%", lines.flatMap { it.inLines() })
    }

    private fun percent(factor: Double): String {
        val more = ((factor - 1) * 100).roundToInt()
        return if (more > 0) "$more% faster" else if (more < 0) "${-more}% slower" else "neither faster nor slower"
    }

    /** Whether it holds [who] back. */
    private fun home(colony: Colony, who: Colonist, needed: JobSkills?): ItemStack {
        val home = colonies.lifeOf(who).home?.let { buildingOf(colony, it) }
        val limit = skills.limitOf(who)
        val title = if (home == null) "No home" else "Home: ${shared.builds.title(home)}, level ${home.level}"
        val rule = if (limit >= TOP_LEVEL) "In this home there is no limit to what ${who.name} can learn."
        else if (home == null) "Without a home nobody can learn beyond level $limit." else "In this home ${who.name} can learn up to level $limit."
        val stuck = if (limit >= TOP_LEVEL) emptyList() else listOfNotNull(needed?.main, needed?.second).filter { skills.levelOf(who, it) >= limit }
        val held = when {
            limit >= TOP_LEVEL || needed == null -> emptyList()
            stuck.isEmpty() -> "It does not hold ${who.name} back yet.".inLines().map { it.color(NamedTextColor.GREEN) }
            else -> "${stuck.joinToString(" and ") { it.title }} cannot rise any further. ${who.name} needs a better home to learn more.".inLines().map { it.color(NamedTextColor.RED) }
        }
        return picture(Material.RED_BED, title, rule.inLines() + held)
    }

    /** The level is the number at the picture, so that it is seen at a glance. */
    private fun ItemStack.withLevel(level: Int) = apply { amount = level }

    private companion object {
        const val PEOPLE = "People"

        /** Five rows, and the last one leads to other pages. */
        const val ON_A_PAGE = 45
        const val BACK = 36
        const val BAR = 40
        val CARRIED_SLOTS = 38..44
        val PLAIN = mapOf(
            Tool.AXE to Material.WOODEN_AXE, Tool.PICKAXE to Material.WOODEN_PICKAXE, Tool.HOE to Material.WOODEN_HOE, Tool.SHOVEL to Material.WOODEN_SHOVEL,
            Tool.SWORD to Material.WOODEN_SWORD, Tool.BOW to Material.BOW, Tool.FISHING_ROD to Material.FISHING_ROD, Tool.SHEARS to Material.SHEARS,
        )
        val SKILL_SLOTS = (19..25) + (28..31)
    }
}
