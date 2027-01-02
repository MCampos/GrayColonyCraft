package graycolonycraft.friends

import graycolonycraft.colony.Colony
import graycolonycraft.colony.Rank
import graycolonycraft.colony.Right
import graycolonycraft.colony.RightOfRank
import graycolonycraft.colony.StoreResult
import graycolonycraft.command.SWITCHED_OFF
import graycolonycraft.command.refuse
import graycolonycraft.feature.Feature
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.protection.BYPASS
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.inventory.Inventory
import java.util.UUID

/** The owner of a colony says who is his friend: on a page of the Town Hall, and with /colony friends. */
internal object FriendsFeature : Feature {
    override fun start(shared: Shared): Running = FriendsOf(shared)
}

/** What the page and the command have in common. Each change asks anew who may do it. Server thread only. */
internal class FriendsOf(private val shared: Shared) : Running, Listener {
    private val server = shared.plugin.server
    private val friends = shared.colonies.friends
    val known = KnownPlayers(shared.plugin)
    private val page = FriendsPage(shared, this)

    init {
        server.pluginManager.registerEvents(this, shared.plugin)
        server.onlinePlayers.forEach(::tell)
    }

    override fun menu(colony: Colony): List<MenuEntry> = listOf(page.entry(colony))

    override fun close() {
        known.close()
        HandlerList.unregisterAll(this)
    }

    /** [by] gives the player with this [id], who is called [name], a [rank]. */
    fun give(by: Player, colony: Colony, id: UUID, name: String, rank: Rank) {
        friends.whyNot(by.uniqueId, id, rank, colony)?.let { return by.refuse(it) }
        if (friends.rankOf(id, colony) == rank) return by.refuse(if (rank == Rank.NEUTRAL) "$name has no rank in \"${colony.name}\"." else "$name is ${inWords(rank)} already.")
        friends.give(colony, id, name, rank) { result ->
            if (result != StoreResult.STORED) {
                // It is as before, and so is what he may open.
                shutChests(colony)
                return@give server.getPlayer(by.uniqueId)?.refuse(if (result == StoreResult.SWITCHED_OFF) SWITCHED_OFF else "That could not be saved, so nothing has changed for $name.") ?: Unit
            }
            shared.plugin.logger.info("$name ($id) is ${rank.id} in the colony ${colony.id} now, by ${by.name}")
            val words = if (rank == Rank.NEUTRAL) "$name has no rank in \"${colony.name}\" any more." else "$name is now ${inWords(rank)} ${if (rank == Rank.HOSTILE) "to" else "of"} \"${colony.name}\"."
            // The owner hears of it too when an officer has done it.
            for (reader in setOf(by.uniqueId, colony.owner)) server.getPlayer(reader)?.sendMessage(text(words, NamedTextColor.GREEN))
            server.getPlayer(id)?.let(::tell)
        }
        shutChests(colony)
    }

    /** The owner switches what everybody of a rank may do. */
    fun switch(by: Player, colony: Colony, rank: Rank, right: Right, on: Boolean) {
        if (by.uniqueId != colony.owner) return by.refuse(ONLY_OWNER)
        friends.switch(colony, RightOfRank(rank, right), on) { result ->
            if (result == StoreResult.STORED) return@switch
            shutChests(colony)
            server.getPlayer(by.uniqueId)?.refuse(if (result == StoreResult.SWITCHED_OFF) SWITCHED_OFF else "That could not be saved, so nothing has changed.")
        }
        shutChests(colony)
    }

    /** Who looks into a chest of [colony] that he may not open any more sees it close. */
    private fun shutChests(colony: Colony) {
        for (player in server.onlinePlayers) {
            val top: Inventory? = player.openInventory.topInventory
            val at = top?.location ?: continue
            val land = at.world?.let { shared.colonies.at(it.key.toString(), at.blockX, at.blockZ) }
            if (land?.id == colony.id && !friends.may(player.uniqueId, Right.CHESTS, colony) && !player.hasPermission(BYPASS)) player.closeInventory()
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun on(event: PlayerJoinEvent) {
        known.came(event.player)
        tell(event.player)
    }

    /** What [player] has not read yet of any colony, and the name that he has now. */
    private fun tell(player: Player) {
        if (player.hasMetadata("NPC")) return
        for (colony in shared.colonies.all()) {
            val now = friends.memberOf(player.uniqueId, colony) ?: continue
            if (!now.told) {
                val colour = if (now.rank <= Rank.FRIEND) NamedTextColor.GREEN else NamedTextColor.YELLOW
                player.sendMessage(text(newsOf(now.rank, colony), colour))
            }
            friends.told(colony, player.uniqueId, player.name)
        }
    }

    private fun newsOf(rank: Rank, colony: Colony) = when (rank) {
        Rank.OFFICER -> "You are now an officer of the colony \"${colony.name}\". It also goes on while only you are here."
        Rank.FRIEND -> "You are now a friend of the colony \"${colony.name}\"."
        Rank.HOSTILE -> "You are now hostile to the colony \"${colony.name}\", and may use nothing there."
        else -> "You have no rank in the colony \"${colony.name}\" any more."
    }

    companion object {
        const val ONLY_OWNER = "Only the owner can change what a rank may do."

        /** As in "a friend". */
        fun inWords(rank: Rank) = when (rank) {
            Rank.OWNER -> "the owner"
            Rank.OFFICER -> "an officer"
            Rank.FRIEND -> "a friend"
            Rank.NEUTRAL -> "neutral"
            Rank.HOSTILE -> "hostile"
        }
    }
}
