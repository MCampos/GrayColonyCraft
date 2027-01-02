package graycolonycraft.school

import graycolonycraft.building.Building
import graycolonycraft.building.some
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Right
import graycolonycraft.colony.Settings
import graycolonycraft.colony.StoreResult
import graycolonycraft.command.SWITCHED_OFF
import graycolonycraft.command.refuse
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Shared
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.Clickable
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import graycolonycraft.skill.ShowsPeople
import graycolonycraft.skill.Skill
import graycolonycraft.skill.icon
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.entity.Player

/** What everybody can read of a School, and the switch for the paper, for who has the right to change settings. Server thread only. */
internal class SchoolPage(private val shared: Shared, private val classes: Classes) {
    private val colonies = shared.colonies

    /** For the page of this [school]. */
    fun entries(school: Building): List<MenuEntry> = listOf(pupils(school), paper(school))

    // ---- The pupils

    private fun pupilsOf(school: Building): List<Pair<Colonist, Pupil>> {
        val children = colonies.colonistsOf(shared.builds.colonyOf(school)).associateBy { it.id }
        return classes.pupilsIn(school).sortedBy { it.seat }.mapNotNull { pupil -> children[pupil.id]?.let { it to pupil } }
    }

    private fun intelligenceOf(who: Colonist) = colonies.skills.levelOf(who, Skill.INTELLIGENCE)

    private fun pupils(school: Building): MenuEntry {
        val all = pupilsOf(school)
        val seats = Classes.seatsOf(school).size
        val free = seats - all.size
        val lines = lesson(school) + all.map { (who, _) -> line("${who.name}: Intelligence ${intelligenceOf(who)}") } +
            line(if (free > 0) "${some(free, "free place")}" else "No free place", if (free > 0) NamedTextColor.GREEN else NamedTextColor.YELLOW)
        val title = "Pupils: ${all.size} of $seats"
        if (all.isEmpty()) return MenuEntry(picture(Material.LECTERN, title, lines))
        // Who may use the doors may look in. More than that the pages of the pupils ask for themselves.
        return MenuEntry(picture(Material.LECTERN, title, lines + line("Click to see them", NamedTextColor.YELLOW)), Right.DOORS) { show(it, school) }
    }

    /** Whether somebody learns now, and if not, why. */
    private fun lesson(school: Building): List<Component> = whyNot(school)?.let { "No lesson now: $it.".inLines().map { one -> one.color(NamedTextColor.YELLOW) } }
        ?: listOf(line("There is a lesson now", NamedTextColor.GREEN))

    private fun whyNot(school: Building): String? {
        val room = classes.roomOf(school) ?: return "the School is not ready"
        room.closed?.let { return it.words }
        if (room.pupils.isEmpty()) return "no child has a place here"
        if (!room.isTeaching(classes.now)) {
            val teacher = colonies.workerOf(school) ?: return "the School has no teacher"
            return shared.people.personOf(teacher)?.calledAway?.let { "${teacher.name} $it" } ?: "${teacher.name} is on the way"
        }
        return if (room.present(classes.now).isEmpty()) "the children are on the way" else null
    }

    private fun show(player: Player, school: Building) {
        val colony = shared.builds.colonyOf(school)
        shared.open(player, ClickMenu(player.server, "Pupils", colony) {
            val now = colonies.buildingsOf(colony).find { it.id == school.id }
            if (now == null) listOf(MenuEntry(picture(Material.PAPER, "This building is no longer there", emptyList())))
            else pupilsOf(now).map { (who, pupil) -> entry(who, pupil) }.ifEmpty { listOf(MenuEntry(picture(Material.PAPER, "There are no pupils now", emptyList()))) }
        })
    }

    private fun entry(who: Colonist, pupil: Pupil): MenuEntry {
        val lines = listOf(line("Intelligence ${intelligenceOf(who)}"), line("Came with Intelligence ${pupil.began}"), line("Click to see more", NamedTextColor.YELLOW))
        return MenuEntry(picture(Skill.INTELLIGENCE.icon, who.name, lines)) { player ->
            val colony = colonies.all().find { it.id == who.colony } ?: return@MenuEntry
            shared.running.firstNotNullOfOrNull { it as? ShowsPeople }?.show(player, colony, who)
        }
    }

    /** For the page of a child. Nothing when there is no School. */
    fun about(who: Colonist): List<String> {
        if (colonies.lifeOf(who).childSince == null) return emptyList()
        val colony = colonies.all().find { it.id == who.colony } ?: return emptyList()
        val schools = classes.schoolsIn(colony).ifEmpty { return emptyList() }
        val pupil = classes.pupil(who.id)
        val school = pupil?.let { classes.schoolOf(it, colony) }
        if (school == null) {
            return listOf(if (schools.all { colonies.workerOf(it) == null }) "Does not go to school: there is no teacher" else "Does not go to school: no place is free")
        }
        val now = intelligenceOf(who)
        val learnt = if (now > pupil.began) ". Intelligence rose there from ${pupil.began} to $now" else ""
        return listOf("Goes to school: ${shared.builds.title(school)}$learnt") + listOfNotNull(whyNot(school)?.let { "No lesson now: $it" })
    }

    // ---- The paper

    private fun paper(school: Building): MenuEntry {
        val on = classes.usesPaper(school)
        val state = if (on) line("ON. Click to switch it off.", NamedTextColor.GREEN) else line("OFF. Click to switch it on.", NamedTextColor.RED)
        val there = classes.paperIn(school)?.let { listOf(line("Paper in the School: $it")) }.orEmpty()
        val about = "With paper the children learn faster. One sheet lasts a child five minutes. Without paper they learn too. A courier brings it when some is left over.".inLines()
        return MenuEntry(picture(if (on) Material.PAPER else Material.BARRIER, "Use paper", listOf(state) + there + about)) { set(it, school, !on) }
    }

    /** To what the picture has offered, whatever has been clicked since. */
    private fun set(player: Player, school: Building, on: Boolean) {
        val colony = colonies.where(player.uniqueId, Right.MANAGE, school.colony) ?: return player.refuse("This is no longer your colony.")
        if (colonies.buildingsOf(colony).none { it.id == school.id }) return player.refuse("This building is no longer there.")
        colonies.setIn(school, Settings.USE_PAPER, if (on) 1 else 0) { result ->
            if (result == StoreResult.STORED) return@setIn
            player.refuse(if (result == StoreResult.SWITCHED_OFF) SWITCHED_OFF else "That could not be saved, so nothing has changed. Please try again later.")
            if (player.isOnline) (player.openInventory.topInventory.holder as? Clickable)?.takeIf { it !is ClickMenu }?.let { shared.open(player, it.again()) }
        }
    }
}
