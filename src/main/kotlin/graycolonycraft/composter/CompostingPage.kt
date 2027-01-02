package graycolonycraft.composter

import graycolonycraft.building.Building
import graycolonycraft.building.counted
import graycolonycraft.craft.UseUpPage
import graycolonycraft.craft.words
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Shared
import graycolonycraft.food.item
import graycolonycraft.food.worldOf
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.kindsTitle
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import graycolonycraft.placing.turnPage
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.entity.Player

/** The page of a Composter about what is over, with a page of all kinds behind it, where the owner strikes out what it has to leave alone. */
internal class CompostingPage(private val shared: Shared, private val composting: Composting) : UseUpPage(shared, composting) {
    override fun summary(hut: Building) = "Makes bone meal and keeps ${composting.above(hut)} of each kind"

    override val about = "The gardener makes the bone meal that somebody needs out of plants that are left over. Switched on, he makes more when nobody needs any."

    /** What it could take for what nobody has asked for. Null: nobody can see that now. */
    private fun open(hut: Building): Map<Material, Int>? {
        val colony = shared.builds.colonyOf(hut)
        return shared.worldOf(colony)?.let { composting.open(shared.goods.Tally(it, colony), hut, isAsked = false) }
    }

    override fun now(hut: Building): String {
        val there = open(hut)?.entries?.sortedByDescending { it.value } ?: return UNKNOWN
        if (there.isEmpty()) return NOTHING
        val first = counted(there.take(KINDS).associate { it.key.item to it.value })
        val more = there.size - KINDS
        return (if (composting.isOn(hut)) "To use up now: " else "He would use up now: ") + first + if (more > 0) " and $more more ${if (more == 1) "kind" else "kinds"}" else ""
    }

    override val example = Material.WHEAT_SEEDS

    override fun stays(hut: Building) = "So many seeds, saplings, leaves and plants of each kind always stay in the colony."

    override fun more(hut: Building): List<MenuEntry> {
        val out = COMPOSTED.count { !composting.takes(hut, it) }
        val state = if (out == 0) line("All kinds may be used", NamedTextColor.GREEN) else line("$out of ${COMPOSTED.size} kinds are left alone", NamedTextColor.YELLOW)
        return listOf(MenuEntry(picture(Material.OAK_SAPLING, "Choose the kinds", listOf(state, line("Click to see and to change it", NamedTextColor.YELLOW)))) { openKinds(it, hut) })
    }

    private fun openKinds(player: Player, hut: Building) {
        val colony = shared.builds.colonyOf(hut)
        val there = open(hut).orEmpty()
        // The order stays as it is now, so that nothing moves away under the hand.
        val pages = COMPOSTED.sortedByDescending { there[it] ?: 0 }.chunked(A_PAGE)
        var shown = 0
        shared.open(player, ClickMenu(player.server, kindsTitle(shared.builds.title(hut)), colony.owner) {
            val now = open(hut)
            val head = "Click on a kind to leave it alone, or to use it again. No food is ever used.".inLines()
            listOf(MenuEntry(picture(Material.COMPOSTER, "What becomes bone meal", head)) { open(it, hut) }) + pages[shown].map { kind(hut, it, now) } + turnPage(shown, pages.size) { shown = it }
        })
    }

    private fun kind(hut: Building, type: Material, there: Map<Material, Int>?): MenuEntry {
        val isOn = composting.takes(hut, type)
        val last = Composting.lastOf(type)
        val lines = listOf(if (isOn) line("ON", NamedTextColor.GREEN) else line("OFF", NamedTextColor.RED)) +
            (if (isOn) listOf(line(if (there == null) UNKNOWN else "Too many now: ${there[type] ?: 0}")) else emptyList()) +
            (if (last > 0) listOf(line("The last $last always stay")) else emptyList()) +
            line(if (isOn) "Click to leave it alone" else "Click to use it", NamedTextColor.YELLOW)
        return MenuEntry(picture(type, type.words.replaceFirstChar(Char::uppercase), lines)) { player -> composting.setTakes(hut, type, !isOn) { name, value -> set(player, hut, name, value) } }
    }

    private companion object {
        /** So many kinds the first page names. */
        const val KINDS = 3

        /** With the head and the arrow it is a full menu. */
        const val A_PAGE = 52
    }
}
