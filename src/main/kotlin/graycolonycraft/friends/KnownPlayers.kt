package graycolonycraft.friends

import org.bukkit.OfflinePlayer
import org.bukkit.Server
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import java.util.UUID
import java.util.logging.Level

/**
 * Who has ever been on this server, by what the server itself has stored: nobody is looked up on the internet. That is one file for each player, so they are read
 * once, beside the server thread; who comes later is added. Else server thread only.
 */
internal class KnownPlayers(private val plugin: Plugin) {
    /** [seen] is when he was here for the last time. */
    class Known(val id: UUID, val name: String, val seen: Long)

    private val all = HashMap<UUID, Known>()

    /** Who may not be read any more when the plugin has stopped. */
    private var closed = false

    init {
        plugin.server.onlinePlayers.forEach(::came)
        plugin.server.scheduler.runTaskAsynchronously(plugin, Runnable { read(plugin.server) })
    }

    private fun read(server: Server) {
        val found = try {
            server.offlinePlayers.mapNotNull(::knownOf)
        } catch (e: Exception) {
            return plugin.logger.log(Level.WARNING, "The players who have been on this server cannot be read: only who is here now can be added as a friend", e)
        }
        // The plugin may have stopped meanwhile.
        if (plugin.isEnabled) plugin.server.scheduler.runTask(plugin, Runnable { if (!closed) found.forEach { all.putIfAbsent(it.id, it) } })
    }

    private fun knownOf(player: OfflinePlayer): Known? = player.name?.let { Known(player.uniqueId, it, player.lastSeen) }

    fun came(player: Player) {
        // An NPC is a player to the server.
        if (!player.hasMetadata("NPC")) all[player.uniqueId] = Known(player.uniqueId, player.name, System.currentTimeMillis())
    }

    /** Who was here last comes first. */
    fun all(): List<Known> = all.values.sortedWith(compareBy({ -it.seen }, { it.name.lowercase() }))

    /** Whoever has this [name] now, in whatever capitals. Of several, as when somebody took a name that was free again, the one who was here last. */
    fun named(name: String): Known? = all.values.filter { it.name.equals(name, ignoreCase = true) }.maxByOrNull { it.seen }

    fun close() {
        closed = true
    }
}
