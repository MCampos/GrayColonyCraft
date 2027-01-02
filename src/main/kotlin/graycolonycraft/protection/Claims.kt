package graycolonycraft.protection

import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Rank
import graycolonycraft.colony.Right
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

/** Whether [player] is hostile to [colony], so that he reads no sign and no page there. */
internal fun ColonyService.keepsOut(player: Player, colony: Colony): Boolean = friends.rankOf(player.uniqueId, colony) == Rank.HOSTILE && !player.hasPermission(BYPASS)

/**
 * While the people of a colony work they place and break blocks as the game does it for a player: in the name of whoever keeps the colony running. What he may
 * there himself is no question then. Server thread only.
 */
internal object OwnWork {
    /** The id of the colony whose people are at work in this very moment. */
    var colony: UUID? = null
        private set

    fun <T> of(colony: UUID, work: () -> T): T {
        val before = this.colony
        this.colony = colony
        try {
            return work()
        } finally {
            this.colony = before
        }
    }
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
     * Whether [doer] may not do on [land] what takes this [right]; a player is told. [otherwise] is the answer when nobody is behind it, or a mob that
     * acts by itself. Never on nobody's land.
     */
    fun refuses(doer: Entity?, land: Colony?, right: Right = Right.BLOCKS, otherwise: Boolean = false): Boolean {
        if (land == null) return false
        val behind = doer?.let(::behind)
        val may = when (behind) {
            is Player -> may(behind, land, right)
            is Projectile -> {
                val shooter = behind.shooter
                // The id is all that is left when the shooter is not on the server any more.
                if (shooter is BlockProjectileSource) of(shooter.block)?.id == land.id else behind.ownerUniqueId?.let { colonies.friends.may(it, right, land) } == true
            }
            is FallingBlock -> behind.origin?.let { of(it)?.id == land.id } ?: !otherwise
            is Wither -> false
            else -> !otherwise
        }
        if (!may && behind is Player) tell(behind, land)
        return !may
    }

    private fun may(player: Player, land: Colony, right: Right): Boolean {
        // What a colony does by itself has nothing to do with what the player may in whose name it is done, not even an admin: all on its own land, and nothing on
        // another one.
        OwnWork.colony?.let { return it == land.id }
        return colonies.friends.may(player.uniqueId, right, land) || player.hasPermission(BYPASS)
    }

    /**
     * Whether a player is behind [doer] who may not even go in and out of [land] and use what everybody may. A colonist opens a gate as a player too, and nothing
     * that is switched is for him.
     */
    fun shutsOut(doer: Entity, land: Colony?): Boolean {
        if (land == null) return false
        val player = behind(doer) as? Player ?: return false
        return !player.hasMetadata("NPC") && refuses(player, land, Right.DOORS)
    }

    /** The same for what even who may open no door can look at, and for the animals and colonists: only who is hostile is kept from them. */
    fun isHostile(doer: Entity, land: Colony?): Boolean {
        if (land == null) return false
        val player = behind(doer) as? Player ?: return false
        if (player.hasMetadata("NPC") || !colonies.keepsOut(player, land)) return false
        tell(player, land)
        return true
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
