package graycolonycraft.colony

import net.kyori.adventure.text.Component
import org.bukkit.Server
import org.bukkit.entity.Player

// Who of a colony is on the server just now. Server thread only.

/**
 * In whose name [colony] works now: its owner, or while he is away an officer. Null: none of them is on the server, and everything pauses. It is asked at every look
 * of every worker: with the owner there it is one look into the list of players, and else one more for each officer.
 */
internal fun ColonyService.runnerOf(colony: Colony, server: Server): Player? =
    server.getPlayer(colony.owner) ?: friends.officersOf(colony).firstNotNullOfOrNull(server::getPlayer)

/** Everybody who keeps [colony] running by being there. */
internal fun ColonyService.runnersOf(colony: Colony, server: Server): List<Player> =
    (listOf(colony.owner) + friends.officersOf(colony)).mapNotNull(server::getPlayer)

/** Whether [colony] pauses when this [player] has left, who may still be in the list. */
internal fun ColonyService.restsWithout(player: Player, colony: Colony): Boolean =
    friends.runs(player.uniqueId, colony) && runnersOf(colony, player.server).none { it.uniqueId != player.uniqueId }

/** Who gets the messages of [colony]. */
internal fun ColonyService.hearersOf(colony: Colony, server: Server): List<Player> =
    server.onlinePlayers.filter { friends.may(it.uniqueId, Right.MESSAGES, colony) }

/** A [message] of [colony], and [also] to this player, who has asked for what it is about. False: nobody has read it. */
internal fun ColonyService.tell(colony: Colony, server: Server, message: Component, also: Player? = null): Boolean {
    val all = (hearersOf(colony, server) + listOfNotNull(also)).distinctBy { it.uniqueId }
    all.forEach { it.sendMessage(message) }
    return all.isNotEmpty()
}
