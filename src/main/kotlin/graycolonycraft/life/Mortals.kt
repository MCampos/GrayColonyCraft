package graycolonycraft.life

import graycolonycraft.building.Body
import graycolonycraft.building.Hands
import graycolonycraft.building.Job
import graycolonycraft.building.jobsOf
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.StoreResult
import graycolonycraft.colony.runnerOf
import graycolonycraft.colony.tell
import graycolonycraft.feature.Activity
import graycolonycraft.feature.LeftBehind
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.food.harmOf
import graycolonycraft.food.healingOf
import graycolonycraft.food.isHungry
import io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Difficulty
import org.bukkit.Location
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityCombustByEntityEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.entity.EntityPotionEffectEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerFishEvent
import java.util.UUID
import java.util.logging.Level
import kotlin.math.roundToInt

/**
 * The health of the colonists, and their death. A blow that would kill is refused, and the death is stored first. Only when it is stored
 * the colonist goes, and in that same moment what it carries lies there. So in the world and in the database it is always either alive or
 * dead, and whatever goes wrong before, it lives on. Server thread only.
 */
internal class Mortals(private val shared: Shared) : Running, Listener, Activity {
    private class Condition(var health: Double) {
        /** The entity that has this [health]. Another one is new and has all of it. */
        var entity = 0

        /** What it runs away from, and until when. */
        var danger: Location? = null
        var runsUntil = 0
        var goal: Location? = null

        /** Its death is on the way to the storage. */
        var isDying = false

        /** Its death could not be stored. It cannot be hurt until then, and the log is not flooded. */
        var sparedUntil = 0
    }

    private val plugin = shared.plugin
    private val server = plugin.server

    /** By the id of the colonist. Not stored: after a start everybody is well. */
    private val conditions = HashMap<UUID, Condition>()
    private var looks = 0
    private var failed = false

    override val activities = listOf(this)
    override val what = "runs from danger"
    override val priority = Activity.SLEEP + 100

    init {
        server.pluginManager.registerEvents(this, plugin)
        server.scheduler.runTaskTimer(plugin, Runnable(::look), LOOK_TICKS, LOOK_TICKS)
    }

    // ---- Every second

    private fun look() {
        looks++
        LeftBehind.drop(shared)
        val all = shared.colonies.all().flatMap { colony -> shared.colonies.colonistsOf(colony).map { colony to it } }
        conditions.keys.retainAll(all.map { it.second.id }.toSet())
        for ((colony, who) in all) {
            try {
                look(colony, who)
            } catch (e: Exception) {
                fails(e)
            } catch (e: LinkageError) {
                // Another version of Citizens than the one this was compiled against.
                fails(e)
            }
        }
    }

    private fun fails(cause: Throwable) {
        if (!failed) plugin.logger.log(Level.SEVERE, "The health of a colonist cannot be looked after. Further errors are not logged", cause)
        failed = true
    }

    private fun look(colony: Colony, who: Colonist) {
        val body = shared.people.personOf(who)?.body ?: return
        val being = body.being?.takeUnless { it.isDead } ?: return
        val condition = conditionOf(who, being)
        val may = mayBeHurt(colony, body, condition)
        body.mayBeHurt(may)
        if (looks % HEAL_LOOKS == 0 && !isHungry(shared.colonies.lifeOf(who)) && !condition.isDying) {
            being.health = (being.health + healingOf(shared.colonies.lifeOf(who))).coerceAtMost(mostOf(being))
        }
        condition.health = being.health
        if (may && being.world.difficulty != Difficulty.PEACEFUL) callMobs(being)
    }

    /** Only while the owner is there, and not in the first moments after it came, was put somewhere or got another body. */
    private fun mayBeHurt(colony: Colony, body: Body, condition: Condition) = shared.colonies.runnerOf(colony, server) != null && !condition.isDying &&
        body.settledFor >= SAFE_TICKS && server.currentTick >= condition.sparedUntil

    private fun conditionOf(who: Colonist, being: LivingEntity): Condition {
        val condition = conditions.getOrPut(who.id) { Condition(being.health).also { it.entity = being.entityId } }
        if (condition.entity != being.entityId) {
            condition.entity = being.entityId
            being.health = condition.health.coerceIn(1.0, mostOf(being))
        }
        return condition
    }

    private fun mostOf(being: LivingEntity) = being.getAttribute(Attribute.MAX_HEALTH)?.value ?: FULL

    /** The colonists are not in the game's list of players, where mobs look for somebody. */
    private fun callMobs(being: LivingEntity) {
        being.world.getNearbyEntities(being.location, SEEN, SEEN / 2, SEEN) { it is Mob && it.target == null && isHostile(it) }
            .forEach { if ((it as Mob).hasLineOfSight(being)) it.target = being }
    }

    // ---- Harm

    private fun colonyOf(who: Colonist) = shared.colonies.all().find { it.id == who.colony }

    /** Before the game counts it, and after everybody else who may refuse it. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun on(event: EntityDamageEvent) {
        val who = shared.people.whoIs(event.entity) ?: return
        val being = event.entity as LivingEntity
        val body = shared.people.personOf(who)?.body ?: return
        val colony = colonyOf(who) ?: return
        val condition = conditionOf(who, being)
        if (!canHarm(event) || !mayBeHurt(colony, body, condition)) {
            event.isCancelled = true
            return
        }
        val damager = (event as? EntityDamageByEntityEvent)?.damager
        if (damager != null || isPlace(event.cause)) {
            condition.danger = damager?.location ?: being.location
            condition.runsUntil = server.currentTick + RUN_TICKS
        }
        event.damage *= harmOf(shared.colonies.lifeOf(who))
        if (event.finalDamage < being.health) {
            condition.health = being.health - event.finalDamage
            return
        }
        event.isCancelled = true
        condition.health = 1.0
        being.health = 1.0
        die(colony, who, being.location, describe(event))
    }

    /** Another plugin has killed it without a blow. The game's own drops and message are not ours. */
    @EventHandler(priority = EventPriority.LOWEST)
    fun on(event: EntityDeathEvent) {
        val who = shared.people.whoIs(event.entity) ?: return
        event.drops.clear()
        event.droppedExp = 0
        (event as? PlayerDeathEvent)?.deathMessage(null)
        val condition = conditions.getOrPut(who.id) { Condition(1.0) }
        condition.health = 1.0
        if (!condition.isDying) colonyOf(who)?.let { die(it, who, event.entity.location, "died") }
    }

    /** The arrow or the sword of a player that sets on fire. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: EntityCombustByEntityEvent) {
        if (shared.people.whoIs(event.entity) != null && !canHarm(event.combuster)) event.isCancelled = true
    }

    /** The potion of a player, which hurts later, when nobody can tell any more whose it was. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: EntityPotionEffectEvent) {
        val by = event.source ?: return
        if (shared.people.whoIs(event.entity) != null && !canHarm(by)) event.isCancelled = true
    }

    /** Pushed over an edge it would be hurt too. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: EntityPushedByEntityAttackEvent) {
        if (shared.people.whoIs(event.entity) != null && !canHarm(event.pushedBy)) event.isCancelled = true
    }

    /** The same with a fishing rod. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: PlayerFishEvent) {
        if (event.caught?.let(shared.people::whoIs) != null) event.isCancelled = true
    }

    // ---- Death

    private fun die(colony: Colony, who: Colonist, place: Location, how: String) {
        val condition = conditions.getValue(who.id)
        condition.isDying = true
        val title = shared.colonies.jobsOf(colony).find { it.first.id == who.id }?.second?.takeIf { it != Job.NONE }?.title?.lowercase() ?: "colonist"
        var left = false
        shared.colonies.lose(who, leaving = { left = leaveThings(who, place) }) { result ->
            condition.isDying = false
            if (result == StoreResult.STORED) {
                conditions -= who.id
                gone(colony, who, place, "Your $title ${who.name} $how at ${place.blockX}, ${place.blockY}, ${place.blockZ}." + if (left) " Everything ${who.name} was carrying is there." else "")
            } else {
                condition.sparedUntil = server.currentTick + SPARED_TICKS
                // Killed without a blow, its body is dead already, and nobody else takes that for gone. It gets another one, as always.
                shared.people.personOf(who)?.run { if (body?.being?.isDead != false) vanish() }
                plugin.logger.warning("The colonist ${who.name} of the colony ${colony.id} $how, but that could not be stored. So ${who.name} lives on")
            }
        }
    }

    /**
     * What [who] has in its hands is out of them and lies at [place]. Until this moment they were its own: when the server stops before, they are
     * stored as always, and whoever does the work next has them. False: it had nothing.
     */
    private fun leaveThings(who: Colonist, place: Location): Boolean {
        val all = Hands()
        val sources = listOf({ shared.builds.lost(who) }) + shared.running.map { feature -> { feature.lost(who) } }
        for (source in sources) {
            try {
                source()?.let(all::addAll)
            } catch (e: Exception) {
                plugin.logger.log(Level.SEVERE, "What the colonist ${who.name} did cannot be ended as it should be", e)
            }
        }
        if (all.isEmpty && all.tool == null) return false
        val lies = LeftBehind.dropOrLeave(plugin, place, who.id, all)
        // The tool is out of the data of its work in the same tick and the same saving in which it lies there.
        shared.running.forEach { it.keepTools() }
        // All the rest too: the place where he has picked something up, and the one where it lies now, are on the disk together.
        if (lies) place.world.save()
        return true
    }

    private fun gone(colony: Colony, who: Colonist, place: Location, message: String) {
        shared.people.forget(who)
        plugin.logger.info("The colonist ${who.name} of the colony ${colony.id} is dead. The owner was told: $message")
        shared.colonies.tell(colony, server, text(message, NamedTextColor.RED))
        if (!place.isWorldLoaded || !place.world.isChunkLoaded(place.blockX shr 4, place.blockZ shr 4)) return
        place.world.playSound(place, Sound.ENTITY_PLAYER_DEATH, 1f, 1f)
        place.world.spawnParticle(Particle.POOF, place.clone().add(0.0, 1.0, 0.0), 20, 0.3, 0.6, 0.3, 0.02)
    }

    // ---- Running away

    override fun wants(who: Colonist, colony: Colony, world: World): Boolean =
        conditions[who.id]?.run { danger?.world == world && server.currentTick < runsUntil } == true

    override fun look(who: Colonist, body: Body?, world: World): Boolean {
        val condition = conditions[who.id] ?: return false
        val here = body?.location ?: return true
        if (condition.goal != null && body.walking) return true
        val goal = awayFrom(condition.danger ?: return false, here) ?: return false
        condition.goal = goal
        body.walkTo(goal)
        return true
    }

    override fun end(who: Colonist, body: Body?) {
        conditions[who.id]?.run {
            goal = null
            danger = null
        }
    }

    // ---- For the owner

    override fun about(colonist: Colonist): List<String> {
        val health = conditions[colonist.id]?.health?.roundToInt() ?: return emptyList()
        return if (health >= FULL) emptyList() else listOf("Health: $health of ${FULL.toInt()}")
    }

    private companion object {
        const val FULL = 20.0

        // In ticks.
        const val LOOK_TICKS = 20L
        const val SAFE_TICKS = 60
        const val SPARED_TICKS = 200
        const val RUN_TICKS = 100

        /** One point of health in so many looks. */
        const val HEAL_LOOKS = 4

        // In blocks.
        const val SEEN = 16.0
    }
}
