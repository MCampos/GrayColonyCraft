package graycolonycraft.mine

import graycolonycraft.building.Building
import graycolonycraft.colony.Colony
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Shared
import graycolonycraft.lumber.isLoadedAround
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.inLines
import graycolonycraft.placing.picture
import org.bukkit.Material

/** Shows the owner each tunnel of his mines, how long it is and why it ends. A click on one that has ended lets the miner try again. */
internal class TunnelMenu(private val shared: Shared) {
    private val server = shared.plugin.server

    fun entries(colony: Colony, minerOf: (Building) -> Miner?): List<MenuEntry> {
        if (minesOf(colony).isEmpty()) return emptyList()
        return listOf(entry(colony, "Shows each tunnel of the mines, how long it is and why it ends.") { page(minesOf(colony), minerOf) })
    }

    /** The same for one [mine]. */
    fun entriesOf(mine: Building, minerOf: (Building) -> Miner?): List<MenuEntry> {
        val colony = shared.colonies.all().find { it.id == mine.colony } ?: return emptyList()
        fun now() = minesOf(colony).filter { it.id == mine.id }
        return if (now().isEmpty()) emptyList() else listOf(entry(colony, "Shows each tunnel of this mine, how long it is and why it ends.") { page(now(), minerOf) })
    }

    private fun entry(colony: Colony, words: String, page: () -> List<MenuEntry>) =
        MenuEntry(picture(Material.OAK_FENCE, "Mine tunnels", words.inLines())) { player -> shared.open(player, ClickMenu(server, "Mine tunnels", colony, entries = page)) }

    private fun minesOf(colony: Colony) = shared.colonies.buildingsOf(colony).filter { it.type == MineFeature.TYPE && it.isInUse }

    private fun page(mines: List<Building>, minerOf: (Building) -> Miner?): List<MenuEntry> {
        val shown = mines.flatMap { mine ->
            val world = server.worlds.find { it.key.toString() == mine.corner.world } ?: return@flatMap emptyList()
            val shaft = Shaft(world, mine.site)
            val ladder = shaft.ladder(0)
            // The page loads nothing.
            if (!world.isLoadedAround(ladder.x, ladder.z, 4)) emptyList() else shaft.tunnels(mine.workingLevel).map { entry(mine, it, minerOf(mine)) }
        }
        return shown.ifEmpty { listOf(MenuEntry(picture(Material.LADDER, "No tunnels yet", "The miner digs them once the shaft is as deep as it can go.".inLines()))) }
    }

    private fun entry(mine: Building, tunnel: Tunnel, miner: Miner?): MenuEntry {
        val told = tunnel.told
        val name = "${tunnel.way.replaceFirstChar(Char::uppercase)}, at height ${mine.corner.y - tunnel.depth}"
        val hasEnded = told.hasEnded(mine.workingLevel)
        val waits = miner?.whySkipped(tunnel)
        val state = when {
            told.isFinished -> "It is finished."
            hasEnded -> "It ends there: ${told.why}." + waits?.let { " The miner will come back to it: $it." }.orEmpty()
            waits != null -> "The miner has left it for now: $waits."
            told.length == 0 -> "Not begun yet."
            else -> "The miner will dig on when possible."
        }
        val lines = listOf("${shared.builds.title(mine)} at ${mine.corner.x}, ${mine.corner.y}, ${mine.corner.z}", "${told.length} of ${Tunnel.LONGEST} blocks long", state) +
            listOfNotNull(miner?.lacking?.takeIf { !told.isOver(mine.workingLevel) }?.let { "$it." }, "Click to make the miner look again.".takeIf { hasEnded })
        val icon = if (told.isFinished) Material.TORCH else if (hasEnded) Material.COBBLESTONE else Material.IRON_PICKAXE
        return MenuEntry(picture(icon, name, lines.flatMap { it.inLines() }), click = if (hasEnded) { _ -> looksAgain(tunnel, miner) } else null)
    }

    /** The menu was drawn a while ago. */
    private fun looksAgain(tunnel: Tunnel, miner: Miner?) {
        val ladder = tunnel.shaft.ladder(0)
        if (!ladder.world.isLoadedAround(ladder.x, ladder.z, 4)) return
        miner?.looksAgain(tunnel) ?: run { tunnel.told = Tunnel.Told(tunnel.told.length) }
    }
}
