package graycolonycraft.life

import graycolonycraft.feature.isShotByColonist
import graycolonycraft.npc.Population
import io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent
import org.bukkit.entity.Entity
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityCombustByEntityEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent

/**
 * Whatever a colonist does, it hurts, burns and pushes nobody who is no foe, see [isFoe]: also not with the sweep of its sword, and not with an
 * arrow that finds somebody else, whether or not the one who shot it is still there. The one exception is a strike with [leaves]; also then the animal
 * is not pushed and does not burn.
 */
internal class Restraint(private val people: Population, private val leaves: Leaves) : Listener {
    private fun isOurs(by: Entity?) = by != null && (people.whoIs(by) != null || isShotByColonist(by))

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun on(event: EntityDamageByEntityEvent) {
        if ((isOurs(event.damager) || isOurs(event.damageSource.causingEntity)) && !isFoe(event.entity) && !hasLeave(event)) event.isCancelled = true
    }

    /** With its own hand: not with an arrow, and not with the sweep of a sword. */
    private fun hasLeave(event: EntityDamageByEntityEvent): Boolean =
        event.cause == EntityDamageEvent.DamageCause.ENTITY_ATTACK && people.whoIs(event.damager)?.let { leaves.has(it, event.entity) } == true

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun on(event: EntityCombustByEntityEvent) {
        if (isOurs(event.combuster) && !isFoe(event.entity)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun on(event: EntityPushedByEntityAttackEvent) {
        if (isOurs(event.pushedBy) && !isFoe(event.entity)) event.isCancelled = true
    }
}
