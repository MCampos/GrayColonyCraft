package graycolonycraft.protection

import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Location
import org.bukkit.block.Block
import org.bukkit.entity.Entity
import org.bukkit.entity.FallingBlock
import org.bukkit.entity.LightningStrike
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.entity.TNTPrimed
import org.bukkit.entity.Wither
import org.bukkit.plugin.Plugin
import org.bukkit.projectiles.BlockProjectileSource
import java.util.UUID

/** With it a player may change the land of every colony. */
const val BYPASS = "graycolonycraft.protection.bypass"

/** Guards the claims. Without [colonies] nobody knows where they are; then this only says so in the log. */
fun protectClaims(plugin: Plugin, colonies: ColonyService?) {
    if (colonies == null) {
        return plugin.logger.warning("The land of the colonies is not protected: the colony database cannot be used")
    }
    val claims = Claims(plugin, colonies)
    listOf(PlayerGuard(claims), NatureGuard(claims), ThingGuard(claims)).forEach { plugin.server.pluginManager.registerEvents(it, plugin) }
}

/** Whose land a place is, and who may change it. Server thread only. */
internal class Claims(private val plugin: Plugin, private val colonies: ColonyService) {
    /** When each player last read whose land it is, in ticks of the server. */
    private val told = mutableMapOf<UUID, Int>()

    fun of(block: Block): Colony? = colonies.at(block.world.key.toString(), block.x, block.z)

    fun of(place: Location): Colony? = colonies.at(place.world.key.toString(), place.blockX, place.blockZ)

    /** The colony on whose land [to] is, when [from] is not on it: something comes in from outside. */
    fun entered(from: Block, to: Block): Colony? {
        // A claim is made of whole chunks. Most of what flows and moves ends here.
        if (from.x shr 4 == to.x shr 4 && from.z shr 4 == to.z shr 4) return null
        return of(to)?.takeIf { of(from)?.id != it.id }
    }

    /**
     * Whether [doer] may not change [land]; a player is told. [otherwise] is the answer when nobody is behind it, or a mob that
     * acts by itself. Never on nobody's land.
     */
    fun refuses(doer: Entity?, land: Colony?, otherwise: Boolean = false): Boolean {
        if (land == null) return false
        val behind = doer?.let(::behind)
        val may = when (behind) {
            is Player -> behind.uniqueId == land.owner || behind.hasPermission(BYPASS)
            is Projectile -> {
                val shooter = behind.shooter
                // The id is all that is left when the shooter is not on the server any more.
                if (shooter is BlockProjectileSource) of(shooter.block)?.id == land.id else behind.ownerUniqueId == land.owner
            }
            is FallingBlock -> behind.origin?.let { of(it)?.id == land.id } ?: !otherwise
            is Wither -> false
            else -> !otherwise
        }
        if (!may && behind is Player) tell(behind, land)
        return !may
    }

    /** The player who is behind what [doer] does. When there is none, [doer]. */
    private fun behind(doer: Entity): Entity = when (doer) {
        is Player -> doer
        is Projectile -> doer.shooter as? Player ?: doer
        is TNTPrimed -> doer.source?.let(::behind) ?: doer
        is LightningStrike -> doer.causingPlayer ?: doer
        else -> doer.passengers.find { it is Player } ?: doer
    }

    private fun tell(player: Player, land: Colony) {
        // An NPC is a player to the server, and nobody reads it.
        if (player.hasMetadata("NPC")) return
        val now = plugin.server.currentTick
        if (told[player.uniqueId]?.let { now - it < TOLD_TICKS } == true) return
        told[player.uniqueId] = now
        player.sendActionBar(text("This land belongs to the colony \"${land.name}\"", NamedTextColor.RED))
    }

    fun forget(player: Player) {
        told.remove(player.uniqueId)
    }

    private companion object {
        const val TOLD_TICKS = 20
    }
}
