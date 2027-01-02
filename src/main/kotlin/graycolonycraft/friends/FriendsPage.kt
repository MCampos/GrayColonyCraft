package graycolonycraft.friends

import graycolonycraft.colony.Colony
import graycolonycraft.colony.Rank
import graycolonycraft.colony.Right
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Shared
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import graycolonycraft.placing.turnPage
import graycolonycraft.skill.PageMenu
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.entity.Player
import java.util.UUID

/** No heads: for those the client or the server would ask for a skin. */
private val ICONS = mapOf(
    Rank.OWNER to Material.GOLDEN_HELMET, Rank.OFFICER to Material.IRON_HELMET, Rank.FRIEND to Material.LEATHER_HELMET, Rank.NEUTRAL to Material.PAPER,
    Rank.HOSTILE to Material.IRON_SWORD,
)
private val RIGHT_ICONS = mapOf(
    Right.DOORS to Material.OAK_DOOR, Right.CHESTS to Material.CHEST, Right.BLOCKS to Material.BRICKS, Right.BUILD to Material.ANVIL,
    Right.MANAGE to Material.COMPARATOR, Right.MESSAGES to Material.BELL, Right.FRIENDS to Material.NAME_TAG,
)

/** The pages "Friends" of a Town Hall. Everybody can read them; who may change something is asked at each click. Server thread only. */
internal class FriendsPage(private val shared: Shared, private val of: FriendsOf) {
    private val friends = shared.colonies.friends
    private val server = shared.plugin.server

    fun entry(colony: Colony): MenuEntry {
        val lines = listOf(line("With a rank: ${friends.listOf(colony).size}")) + "Who may open your chests, build and give orders here.".inLines() + yellow("Click to see and to change it")
        return MenuEntry(picture(Material.GOLDEN_APPLE, TITLE, lines), Right.FRIENDS) { open(it, colony) }
    }

    private fun yellow(words: String) = line(words, NamedTextColor.YELLOW)

    fun open(player: Player, colony: Colony) {
        var shown = 0
        shared.open(player, ClickMenu(server, TITLE, colony) {
            val all = friends.listOf(colony)
            val pages = all.chunked(A_PAGE).ifEmpty { listOf(emptyList()) }
            shown = shown.coerceIn(pages.indices)
            val add = MenuEntry(picture(Material.LIME_DYE, "Add a player", "Choose somebody who has been on this server.".inLines() + yellow("Click to choose")), Right.FRIENDS) { add(it, colony) }
            val rights = MenuEntry(picture(Material.COMPARATOR, "What each rank may do", "Only the owner can change it.".inLines() + yellow("Click to see")), Right.FRIENDS) { rights(it, colony) }
            val owner = MenuEntry(picture(ICONS.getValue(Rank.OWNER), server.getOfflinePlayer(colony.owner).name ?: "unknown", listOf(line(Rank.OWNER.title), line("May do everything"))))
            listOf(add, rights, owner) + pages[shown].map { (id, member) ->
                val lines = listOf(line(member.rank.title, colourOf(member.rank)), yellow("Click to change it"))
                MenuEntry(picture(ICONS.getValue(member.rank), member.name, lines), Right.FRIENDS) { ranks(it, colony, id, member.name) }
            } + if (pages.size > 1) listOf(turning(shown, pages.size) { shown = it }) else emptyList()
        })
    }

    private fun turning(page: Int, pages: Int, turn: (Int) -> Unit) = turnPage(page, pages, turn).let { MenuEntry(it.picture, Right.FRIENDS, it.click) }

    private fun colourOf(rank: Rank) = when {
        rank <= Rank.FRIEND -> NamedTextColor.GREEN
        rank == Rank.NEUTRAL -> NamedTextColor.GRAY
        else -> NamedTextColor.RED
    }

    private fun back(colony: Colony) = MenuEntry(picture(Material.ARROW, "Back", emptyList()), Right.FRIENDS) { open(it, colony) }

    /** Everybody without a rank, who was here last first. */
    private fun add(player: Player, colony: Colony) {
        var shown = 0
        shared.open(player, ClickMenu(server, "Add a player", colony) {
            val listed = friends.listOf(colony).mapTo(HashSet()) { it.id }
            val pages = of.known.all().filter { it.id != colony.owner && it.id !in listed }.chunked(A_PAGE).ifEmpty { listOf(emptyList()) }
            shown = shown.coerceIn(pages.indices)
            val help = "Who was here last comes first. You can also type /colony friends add and the name.".inLines()
            val nobody = MenuEntry(picture(Material.PAPER, "Nobody else has been on this server", emptyList()))
            listOf(back(colony), MenuEntry(picture(Material.BOOK, "Who can be added", help))) + pages[shown].map { one ->
                val here = if (server.getPlayer(one.id) != null) listOf(line("Here now", NamedTextColor.GREEN)) else emptyList()
                MenuEntry(picture(Material.PAPER, one.name, here + yellow("Click to choose a rank")), Right.FRIENDS) { ranks(it, colony, one.id, one.name) }
            }.ifEmpty { listOf(nobody) } + if (pages.size > 1) listOf(turning(shown, pages.size) { shown = it }) else emptyList()
        })
    }

    /** The rank of one player. */
    private fun ranks(player: Player, colony: Colony, id: UUID, name: String) = shared.open(player, ClickMenu(server, name, colony) {
        val now = friends.rankOf(id, colony)
        listOf(back(colony)) + Rank.GIVEN.map { rank ->
            val why = friends.whyNot(player.uniqueId, id, rank, colony)
            val about = if (rank == Rank.NEUTRAL) "As everybody else. Takes the rank away." else "May: ${mayOf(colony, rank)}"
            val last = when {
                rank == now -> line("This is the rank now", NamedTextColor.GREEN)
                why != null -> line(why, NamedTextColor.RED)
                else -> yellow("Click to choose it")
            }
            MenuEntry(picture(ICONS.getValue(rank), rank.title, about.inLines() + last), Right.FRIENDS) { by ->
                if (friends.rankOf(id, colony) != rank) of.give(by, colony, id, name, rank)
            }
        }
    })

    private fun mayOf(colony: Colony, rank: Rank) = Right.entries.filter { friends.allows(colony, rank, it) }.joinToString { it.title.lowercase() }.ifEmpty { "nothing" }

    /** A row for each rank, and in it a switch for each right. */
    private fun rights(player: Player, colony: Colony) = shared.open(player, PageMenu(server, "What each rank may do", colony) {
        val switches = Rank.GIVEN.flatMapIndexed { row, rank ->
            listOf(row * ROW to MenuEntry(picture(ICONS.getValue(rank), rank.title, aboutOf(rank).inLines()))) +
                Right.entries.mapIndexed { i, right -> row * ROW + 2 + i to switch(colony, rank, right) }
        }
        switches.toMap() + (Rank.GIVEN.size * ROW to back(colony))
    })

    private fun aboutOf(rank: Rank) = when (rank) {
        Rank.OFFICER -> "The colony also goes on while only an officer is on the server."
        Rank.NEUTRAL -> "Everybody without another rank."
        Rank.HOSTILE -> "Guards do not fight players."
        else -> "Helps in the colony."
    }

    private fun switch(colony: Colony, rank: Rank, right: Right): MenuEntry {
        if (!rank.canHave(right)) return MenuEntry(picture(Material.BARRIER, right.title, listOf(line("${rank.title}: never"))))
        val on = friends.allows(colony, rank, right)
        val state = if (on) line("${rank.title}: yes. Click for no.", NamedTextColor.GREEN) else line("${rank.title}: no. Click for yes.", NamedTextColor.RED)
        // What is off is seen without reading.
        val icon = if (on) RIGHT_ICONS.getValue(right) else Material.RED_STAINED_GLASS_PANE
        val more = if (right == Right.FRIENDS) "Up to the rank of a friend.".inLines() else emptyList()
        return MenuEntry(picture(icon, right.title, more + state), Right.FRIENDS) { by -> of.switch(by, colony, rank, right, !on) }
    }

    internal companion object {
        const val TITLE = "Friends"
        const val ROW = 9

        /** With what stands before them and the arrow it is a full menu. */
        const val A_PAGE = 45
    }
}
