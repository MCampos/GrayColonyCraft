package graycolonycraft.border

import graycolonycraft.colony.Colony
import graycolonycraft.command.size
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.persistence.PersistentDataType

/** The owner hears how large the land of the colony has become. */
internal object LandNewsFeature : Feature {
    override fun start(shared: Shared): Running = LandNews(shared)
}

/**
 * Tells it once for each level of the Town Hall: as soon as that is finished, or when the owner comes back. For which level he was told the last time is
 * in his own data, so no start tells it again. Server thread only.
 */
internal class LandNews(private val shared: Shared) : Running, Listener {
    private val server = shared.plugin.server
    private val key = NamespacedKey(shared.plugin, "land_told")

    init {
        server.pluginManager.registerEvents(this, shared.plugin)
        shared.colonies.landSettled = { colony -> server.getPlayer(colony.owner)?.let { tell(it, colony) } }
        server.onlinePlayers.forEach(::tell)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun on(event: PlayerJoinEvent) = tell(event.player)

    private fun tell(player: Player) {
        shared.colonies.ownedBy(player.uniqueId)?.let { tell(player, it) }
    }

    private fun tell(player: Player, colony: Colony) {
        val hall = shared.colonies.hallLevelOf(colony)
        // Of another colony that he had before nothing counts.
        val told = player.persistentDataContainer.get(key, PersistentDataType.STRING)?.split(" ")
            ?.takeIf { it.size == 2 && it[0] == colony.id.toString() }?.get(1)?.toIntOrNull() ?: 1
        if (hall <= told) return
        val other = shared.colonies.inTheWayOf(colony)
        // It is not stored yet, or could not be: the next start tries it again.
        if (colony.level < hall && other == null) return
        player.persistentDataContainer.set(key, PersistentDataType.STRING, "${colony.id} $hall")
        val size = colony.claim.size
        val grown = if (colony.level > told) "The land of your colony has grown to $size." else "The land of your colony stays at $size."
        val why = other?.let { " There is no room for more, because the land of the colony \"${it.name}\" is in the way." }.orEmpty()
        player.sendMessage(text(grown + why, if (other == null) NamedTextColor.GREEN else NamedTextColor.YELLOW))
    }

    override fun close() {
        shared.colonies.landSettled = {}
        HandlerList.unregisterAll(this)
    }
}
