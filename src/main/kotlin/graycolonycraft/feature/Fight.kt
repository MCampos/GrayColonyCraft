package graycolonycraft.feature

import org.bukkit.NamespacedKey
import org.bukkit.Sound
import org.bukkit.entity.AbstractArrow
import org.bukkit.entity.Arrow
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.util.Vector

// One shot of a colonist. The game counts the damage, as for the arrow of a player.

/** Worlds have it: never change it. */
private val SHOT = NamespacedKey("graycolonycraft", "shot")

/** Of a bow that is fully drawn, in blocks a tick. */
private const val SPEED = 3.0

/** What the game pulls an arrow down by, in blocks a tick, in each tick. */
private const val FALL = 0.05

/** Shoots an arrow out of [bow] at [target]. The enchantments of the bow that count when it hits do. Nobody can pick the arrow up. */
internal fun LivingEntity.shoot(target: LivingEntity, bow: ItemStack) {
    launchProjectile(Arrow::class.java, aim(eyeLocation.toVector(), target.location.toVector().setY(target.location.y + target.height * 0.6))) {
        it.persistentDataContainer.set(SHOT, PersistentDataType.BYTE, 1)
        it.pickupStatus = AbstractArrow.PickupStatus.DISALLOWED
        it.setWeapon(bow.clone())
    }
    world.playSound(location, Sound.ENTITY_ARROW_SHOOT, 1f, 1f)
}

/** How an arrow has to set off [from] here to come [to] there. */
internal fun aim(from: Vector, to: Vector): Vector {
    val way = to.clone().subtract(from)
    val ticks = way.length() / SPEED
    return way.setY(way.y + FALL * ticks * ticks / 2).normalize().multiply(SPEED)
}

internal fun isShotByColonist(what: Entity): Boolean = what is AbstractArrow && what.persistentDataContainer.has(SHOT)
