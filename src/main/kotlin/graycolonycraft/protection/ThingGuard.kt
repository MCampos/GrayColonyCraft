package graycolonycraft.protection

import graycolonycraft.colony.Right
import io.papermc.paper.event.entity.EntityBreakByEntityEvent
import io.papermc.paper.event.entity.EntityBreakEvent
import io.papermc.paper.event.entity.ItemTransportingEntityValidateTargetEvent
import org.bukkit.damage.DamageSource
import org.bukkit.entity.ArmorStand
import org.bukkit.entity.ChestBoat
import org.bukkit.entity.Cushion
import org.bukkit.entity.EnderCrystal
import org.bukkit.entity.Enemy
import org.bukkit.entity.Entity
import org.bukkit.entity.Hanging
import org.bukkit.entity.Minecart
import org.bukkit.entity.Player
import org.bukkit.entity.minecart.HopperMinecart
import org.bukkit.entity.minecart.RideableMinecart
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityPlaceEvent
import org.bukkit.event.hanging.HangingBreakByEntityEvent
import org.bukkit.event.hanging.HangingBreakEvent
import org.bukkit.event.hanging.HangingPlaceEvent
import org.bukkit.event.inventory.InventoryMoveItemEvent
import org.bukkit.event.player.PlayerFishEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.vehicle.VehicleDamageEvent
import org.bukkit.event.vehicle.VehicleEntityCollisionEvent
import org.bukkit.inventory.InventoryHolder
import org.bukkit.tag.DamageTypeTags

/** What stands or hangs on somebody's land like a block. Not the empty boat or minecart that a visitor came in. */
private fun isThing(entity: Entity) = when (entity) {
    is Hanging, is ArmorStand, is Cushion, is EnderCrystal, is ChestBoat -> true
    is Minecart -> entity !is RideableMinecart
    else -> false
}

/** What is no thing but belongs to the land it is on: animals, colonists, boats. Not a player, and not a monster. */
private fun isAround(entity: Entity) = entity !is Enemy && (entity !is Player || entity.hasMetadata("NPC"))

private fun isExplosion(source: DamageSource) = DamageTypeTags.IS_EXPLOSION.isTagged(source.damageType)

/** Keeps the things on a claim, and what lies in its containers, from everybody whom the owner has not allowed it. */
internal class ThingGuard(private val claims: Claims) : Listener {
    /** The colony that [thing] stands in; null when it is no thing or on nobody's land. */
    private fun landOf(thing: Entity) = if (isThing(thing)) claims.of(thing.location) else null

    /** Also hears of `PlayerInteractAtEntityEvent`, the one that the game fires. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: PlayerInteractEntityEvent) {
        val thing = event.rightClicked
        val right = if (thing is InventoryHolder) Right.CHESTS else Right.BLOCKS
        if (claims.refuses(event.player, landOf(thing), right) || keepsFrom(event.player, thing)) event.isCancelled = true
    }

    /** Who is hostile to a colony does nothing to whatever is on its land. */
    private fun keepsFrom(by: Entity, one: Entity) = isAround(one) && claims.isHostile(by, claims.of(one.location))

    /** What holds things takes the right to open chests as well: it would drop them. */
    private fun mayNotMove(thing: Entity, by: Entity?, otherwise: Boolean = false): Boolean {
        val land = landOf(thing) ?: return false
        return claims.refuses(by, land, otherwise = otherwise) || thing is InventoryHolder && claims.refuses(by, land, Right.CHESTS, otherwise)
    }

    /** [by] is null when nothing alive or thrown did it. Then only an explosion is refused, of a bed for one. */
    private fun mayNotHurt(thing: Entity, by: Entity?, explosion: Boolean) =
        (by != null || explosion) && mayNotMove(thing, by, otherwise = true) || by != null && keepsFrom(by, thing)

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: EntityDamageEvent) {
        val by = (event as? EntityDamageByEntityEvent)?.damager
        // Not by its cause: an explosion that nobody and no block is behind comes as "custom".
        if (mayNotHurt(event.entity, by, isExplosion(event.damageSource))) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: HangingBreakEvent) {
        val by = (event as? HangingBreakByEntityEvent)?.remover
        if (mayNotHurt(event.entity, by, event.cause == HangingBreakEvent.RemoveCause.EXPLOSION)) event.isCancelled = true
    }

    /** A cushion. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: EntityBreakEvent) {
        val by = (event as? EntityBreakByEntityEvent)?.remover
        if (mayNotHurt(event.entity, by, event.cause == EntityBreakEvent.RemoveCause.EXPLOSION)) event.isCancelled = true
    }

    /** Without damage it is not destroyed either. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: VehicleDamageEvent) {
        if (mayNotHurt(event.vehicle, event.attacker, isExplosion(event.damageSource))) event.isCancelled = true
    }

    /** Pushed out of the claim, a chest would be free for all. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: VehicleEntityCollisionEvent) {
        if (mayNotMove(event.vehicle, event.entity)) event.isCancelled = true
    }

    /** The same with a fishing rod. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: PlayerFishEvent) {
        val caught = event.caught ?: return
        if (mayNotMove(caught, event.player) || keepsFrom(event.player, caught)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: HangingPlaceEvent) {
        if (claims.refuses(event.player, landOf(event.entity))) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: EntityPlaceEvent) {
        if (mayNotMove(event.entity, event.player)) event.isCancelled = true
    }

    /**
     * Hoppers, droppers and crafters, very often. Those outside neither take nor put anything inside; those inside go on. A
     * minecart with a hopper counts by where it was put down: otherwise a stranger's would drive in and come back full.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: InventoryMoveItemEvent) {
        val lands = listOfNotNull(event.source.location?.let(claims::of), event.destination.location?.let(claims::of))
        if (lands.isEmpty()) return
        val cart = event.initiator.getHolder(false) as? HopperMinecart
        val home = (cart?.origin ?: event.initiator.location)?.let(claims::of)
        if (lands.any { it.id != home?.id }) event.isCancelled = true
    }

    /** A copper golem carries from chest to chest. It counts by where it was made. */
    @EventHandler(priority = EventPriority.HIGH)
    fun on(event: ItemTransportingEntityValidateTargetEvent) {
        val home = claims.of(event.entity.origin ?: event.entity.location)
        if (claims.of(event.block)?.id != home?.id) event.isAllowed = false
    }
}
