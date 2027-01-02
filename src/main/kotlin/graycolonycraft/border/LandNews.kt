package graycolonycraft.border

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Site
import graycolonycraft.colony.Colony
import graycolonycraft.colony.hearersOf
import graycolonycraft.command.size
import graycolonycraft.command.squares
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.guard.GuardFeature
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
import kotlin.math.min

/** The owner hears how large the land of the colony has become. */
internal object LandNewsFeature : Feature {
    override fun start(shared: Shared): Running = LandNews(shared)
}

/**
 * Tells it once for each level of the Town Hall, and when towers have won land: as soon as that is finished, or when the owner comes back. Others who get the messages
 * of the colony read it when they are there. What he was told the last time is in his own data, so no start tells it again. Server thread only.
 */
internal class LandNews(private val shared: Shared) : Running, Listener {
    private val server = shared.plugin.server
    private val key = NamespacedKey(shared.plugin, "land_told")

    init {
        server.pluginManager.registerEvents(this, shared.plugin)
        shared.colonies.landSettled = { before, byHall ->
            val colony = shared.colonies.now(before)
            val hall = shared.colonies.hallLevelOf(colony)
            for (player in shared.colonies.hearersOf(colony, server)) {
                if (player.uniqueId == colony.owner) tell(player, colony) else tell(player, colony, Told(if (byHall) hall - 1 else hall, before.won.chunks.size))
            }
        }
        server.onlinePlayers.forEach(::tell)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun on(event: PlayerJoinEvent) = tell(event.player)

    private fun tell(player: Player) {
        shared.colonies.ownedBy(player.uniqueId)?.let { tell(player, it) }
    }

    /** At which level of the Town Hall it was, and how many chunks towers had won by then. */
    private data class Told(val hall: Int, val won: Int)

    private fun tell(player: Player, colony: Colony) {
        // Of another colony that he had before nothing counts. From before towers won land there is no second number.
        val last = player.persistentDataContainer.get(key, PersistentDataType.STRING)?.split(" ")?.takeIf { it.size in 2..3 && it[0] == colony.id.toString() }
        val told = Told(last?.get(1)?.toIntOrNull() ?: 1, last?.getOrNull(2)?.toIntOrNull() ?: 0)
        val now = tell(player, colony, told)
        if (now != told) player.persistentDataContainer.set(key, PersistentDataType.STRING, "${colony.id} ${now.hall} ${now.won}")
    }

    /** What is new since he was [told] the last time. The answer is what he knows now. */
    private fun tell(player: Player, colony: Colony, told: Told): Told {
        val hall = if (tellOfHall(player, colony, told.hall)) shared.colonies.hallLevelOf(colony) else told.hall
        val won = colony.won.chunks.size
        if (won <= told.won) return Told(hall, told.won)
        // The square may have grown over some of it meanwhile.
        val new = min(won - told.won, colony.claim.outer.size)
        if (new > 0) player.sendMessage(text("Your Guard Towers have added ${squares(new)} to the land of your colony.", NamedTextColor.GREEN))
        return Told(hall, won)
    }

    /** What the builder's work on a tower of this [design] at [site] will bring. */
    override fun promise(site: Site, design: Blueprint, colony: Colony): String? {
        if (design.name != GuardFeature.TYPE) return null
        val new = shared.colonies.landByTower(colony, site, design)
        return if (new == 0) "It adds no land to your colony here." else "When it is finished, it adds ${squares(new)} to the land of your colony."
    }

    private fun tellOfHall(player: Player, colony: Colony, told: Int): Boolean {
        val hall = shared.colonies.hallLevelOf(colony)
        if (hall <= told) return false
        val other = shared.colonies.inTheWayOf(colony)
        // It is not stored yet, or could not be: the next start tries it again.
        if (colony.level < hall && other == null) return false
        val size = colony.claim.size
        val grown = if (colony.level > told) "The land of your colony has grown to $size." else "The land of your colony stays at $size."
        val why = other?.let { " There is no room for more, because the land of the colony \"${it.name}\" is in the way." }.orEmpty()
        player.sendMessage(text(grown + why, if (other == null) NamedTextColor.GREEN else NamedTextColor.YELLOW))
        return true
    }

    override fun close() {
        shared.colonies.landSettled = { _, _ -> }
        HandlerList.unregisterAll(this)
    }
}
