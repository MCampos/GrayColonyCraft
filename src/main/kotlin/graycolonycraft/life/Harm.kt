package graycolonycraft.life

import org.bukkit.entity.AreaEffectCloud
import org.bukkit.entity.Enderman
import org.bukkit.entity.Enemy
import org.bukkit.entity.Entity
import org.bukkit.entity.EvokerFangs
import org.bukkit.entity.LightningStrike
import org.bukkit.entity.Mob
import org.bukkit.entity.PigZombie
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.entity.Spider
import org.bukkit.entity.Tameable
import org.bukkit.entity.ZombieVillager
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityDamageEvent.DamageCause

// What can hurt a colonist, and what the owner reads about it.

/**
 * These never do. A body that is put somewhere can be in a block, and a block can be built where it stands. An explosion that nobody is behind can
 * be a bed or an anchor of a player.
 */
private val harmless = setOf(
    DamageCause.SUFFOCATION, DamageCause.CRAMMING, DamageCause.FLY_INTO_WALL, DamageCause.STARVATION, DamageCause.BLOCK_EXPLOSION,
)

/** Of these the place is dangerous. */
private val places = setOf(
    DamageCause.FIRE, DamageCause.LAVA, DamageCause.HOT_FLOOR, DamageCause.CAMPFIRE, DamageCause.CONTACT, DamageCause.DROWNING, DamageCause.FREEZE,
)

/**
 * Whether [by] can hurt a colonist: a mob that acts by itself and what it throws. Never a player, his animals, arrows and explosives, and
 * nothing that falls or comes out of a dispenser: whose that is nobody can tell.
 */
internal fun canHarm(by: Entity): Boolean = when (by) {
    is Player -> false
    is Projectile -> (by.shooter as? Entity)?.let(::canHarm) ?: false
    is AreaEffectCloud -> (by.source as? Entity)?.let(::canHarm) ?: false
    is EvokerFangs -> by.owner?.let(::canHarm) ?: true
    is LightningStrike -> by.causingPlayer == null
    is Tameable -> !by.isTamed
    is Mob -> by.passengers.none { it is Player }
    else -> false
}

internal fun canHarm(event: EntityDamageEvent): Boolean = event.cause !in harmless &&
    (event as? EntityDamageByEntityEvent)?.damager?.let(::canHarm) != false && event.damageSource.causingEntity?.let(::canHarm) != false

/** Whether [mob] goes for players without a reason, just now. */
internal fun isHostile(mob: Mob): Boolean = mob is Enemy && mob !is Enderman && mob !is PigZombie && !(mob is Spider && mob.world.isDayTime) &&
    !mob.hasMetadata("NPC")

/**
 * Whether a colonist may fight [who]: a monster, and nobody's. One with a name, on a lead, that carries a player or that somebody heals into a
 * villager belongs to a player.
 */
internal fun isFoe(who: Entity): Boolean = who is Mob && isHostile(who) && who.customName() == null && !who.isLeashed &&
    (who as? Tameable)?.isTamed != true && who.passengers.none { it is Player } && (who as? ZombieVillager)?.isConverting != true

/** Whether it helps to walk away from where it stands. */
internal fun isPlace(cause: DamageCause): Boolean = cause in places

private fun nameOf(killer: Entity): String = withArticle((killer as? Projectile)?.shooter as? Entity ?: killer)

/** As in "a zombie" and "an enderman". */
internal fun withArticle(who: Entity): String {
    val name = who.type.key.key.replace('_', ' ')
    return (if (name.first() in "aeiou") "an " else "a ") + name
}

/** As in "Ada was killed by a zombie". */
internal fun describe(event: EntityDamageEvent): String {
    if (event is EntityDamageByEntityEvent && event.damager !is LightningStrike) return "was killed by ${nameOf(event.damager)}"
    return when (event.cause) {
        DamageCause.FALL -> "died in a fall"
        DamageCause.LAVA -> "died in lava"
        DamageCause.FIRE, DamageCause.FIRE_TICK, DamageCause.CAMPFIRE, DamageCause.HOT_FLOOR -> "burned to death"
        DamageCause.DROWNING -> "drowned"
        DamageCause.FREEZE -> "froze to death"
        DamageCause.POISON, DamageCause.MAGIC, DamageCause.WITHER -> "was poisoned"
        DamageCause.LIGHTNING -> "was struck by lightning"
        DamageCause.VOID -> "fell out of the world"
        else -> "died of their injuries"
    }
}
