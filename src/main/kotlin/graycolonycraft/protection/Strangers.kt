package graycolonycraft.protection

import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Right
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import java.util.UUID

/** Players who strike something that they may not break. Each reads why at the first of several quick blows. Server thread only. */
internal class Strangers(private val plugin: Plugin, private val colonies: ColonyService) {
    /** When each player last read it, in ticks of the server. */
    private val told = HashMap<UUID, Int>()

    /** Whether [player] may not change the land of [colony], and has not read that just now. */
    fun mayRead(player: Player, colony: Colony): Boolean {
        if (colonies.friends.may(player.uniqueId, Right.BLOCKS, colony) || player.hasPermission(BYPASS)) return false
        val now = plugin.server.currentTick
        if (told[player.uniqueId]?.let { now - it < AGAIN } == true) return false
        told[player.uniqueId] = now
        return true
    }

    fun forget(player: Player) {
        told -= player.uniqueId
    }

    private companion object {
        /** Three seconds. */
        const val AGAIN = 60
    }
}
