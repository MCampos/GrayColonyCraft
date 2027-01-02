package graycolonycraft.npc

import graycolonycraft.building.Body
import graycolonycraft.building.hurts
import graycolonycraft.building.hurtsUpTo
import graycolonycraft.building.leadsOutTo
import net.citizensnpcs.api.CitizensAPI
import net.citizensnpcs.api.ai.PathfinderType
import net.citizensnpcs.api.event.SpawnReason
import net.citizensnpcs.api.npc.NPC
import net.citizensnpcs.api.trait.trait.Equipment
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.attribute.Attribute
import org.bukkit.block.data.type.Bed
import org.bukkit.entity.Entity
import org.bukkit.entity.EntityType
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import java.util.UUID
import java.util.logging.Level
import kotlin.math.abs

/** The name of the plugin that this package needs. Nothing else here may be touched while it does not run. */
const val CITIZENS = "Citizens"

/**
 * An NPC with a player's body. All calls to Citizens are in this file. It is in the temporary registry: Citizens keeps
 * that in memory only, and empties it when it stops or reloads. It has [name], 16 characters at most, above its head. The client dresses it
 * in one of its own skins, always the same one for the same [id].
 */
class CitizensBody internal constructor(
    private val holds: ChunkHolds,
    private val failed: FailedWalks,
    private val roads: Roads,
    name: String,
    id: UUID,
    place: Location,
) : Body {
    private val npc: NPC = newNpc(name, id)

    init {
        try {
            // Before it has an entity: that looks up its skin at once.
            val skin = CitizensAPI.getTraitFactory().getTraitClass("skintrait")
            skin.getMethod("setSkinName", String::class.java).invoke(npc.getOrAddTrait(skin), SKIN)
            npc.isProtected = true
            mapOf(
                NPC.Metadata.SHOULD_SAVE to false,
                NPC.Metadata.PICKUP_ITEMS to false,
                NPC.Metadata.DROPS_ITEMS to false,
                NPC.Metadata.COLLIDABLE to false,
                NPC.Metadata.KEEP_CHUNK_LOADED to false,
                NPC.Metadata.NAMEPLATE_VISIBLE to true,
                NPC.Metadata.REMOVE_FROM_PLAYERLIST to true,
                NPC.Metadata.REMOVE_FROM_TABLIST to true,
            ).forEach { (key, value) -> npc.data().set(key, value) }
            // Citizens may be set to move an NPC that is stuck. That is the builder's decision, and it counts it.
            // The game's own pathfinder looks at loaded chunks only.
            npc.navigator.defaultParameters.stuckAction(null).distanceMargin(MARGIN).pathfinderType(PathfinderType.MINECRAFT)
                .avoidWater(false)
            // Without it only water animals swim, and everybody else sinks and drowns.
            npc.data().set(NPC.Metadata.SWIM, true)
            npc.spawn(place, SpawnReason.PLUGIN)
        } catch (e: Throwable) {
            remove()
            throw e
        }
    }

    override val location: Location? get() = if (npc.isSpawned) npc.entity.location else null

    override val walking: Boolean get() = npc.navigator.isNavigating

    override val onGround: Boolean get() = !npc.isSpawned || npc.entity.isOnGround

    private val wading = Wading()
    private val escape = Escape()
    private var flees = false

    override fun flees(yes: Boolean) {
        flees = yes
    }

    private var pace = 1f

    override fun hurries(times: Double) {
        pace = times.toFloat()
    }

    /**
     * The game's paths end up to one block short, so the last block is walked straight on, unless it is only a stroll or something on it hurts.
     * Everything about where a colonist walks is decided here and in [WayCosts].
     */
    override fun walkTo(place: Location, slowly: Boolean) {
        if (!escape.goesOn(npc.entity.location.hurts(), walking)) walk(place, slowly, leaves = false)
    }

    /** Where the last walk leads, and whether it is only a stroll. */
    private var walk: Pair<Location, Boolean>? = null

    /** The [walk] that [attend] has broken off. */
    private var brokenOff: Pair<Location, Boolean>? = null

    /** What it looked at before [attend]. Null: straight ahead. */
    private var gaze: Location? = null
    private var attends = false
    private var lies = false

    override fun attend(face: Location) {
        if (lies || !npc.isSpawned) return
        if (walking) {
            brokenOff = walk
            npc.navigator.cancelNavigation()
        }
        attends = true
        turnTo(face)
    }

    override fun goOn() {
        if (!attends) return
        attends = false
        val last = brokenOff
        brokenOff = null
        if (!npc.isSpawned || walking) return
        if (last != null) return walk(last.first, last.second, leaves = false, goesOn = true)
        gaze?.let(::turnTo) ?: lookAhead()
    }

    override fun leaveTo(place: Location) {
        escape.begin()
        walk(place, slowly = false, leaves = true)
    }

    /** [goesOn]: it is the walk that was broken off, which has not failed by that. */
    private fun walk(place: Location, slowly: Boolean, leaves: Boolean, goesOn: Boolean = false) {
        walk = place.clone() to slowly
        brokenOff = null
        gaze = null
        holds.hold(place)
        val here = npc.entity.location
        // A new way begins in the middle of its block. In water it is so slow that after a foe, with a new way each time, it would hardly get on.
        if (walking && !leaves && npc.entity.isInWater && wading.leadsTo(place, here)) return
        val next = wading.next(here, place, walking || goesOn, flees)
        if (slowly) wading.forget()
        // Nobody strolls through water, but who is in it gets out.
        val water = if (slowly && !npc.entity.isInWater) WayCosts.NEVER else next
        // First: the end of a walk gives water the price again that it had at its beginning.
        npc.navigator.cancelNavigation()
        costs?.set(npc.entity.javaClass.getMethod("getHandle").invoke(npc.entity), water, leaves)
        val near = !slowly && abs(here.x - place.x) + abs(here.z - place.z) < LAST_BLOCK && (if (leaves) here.leadsOutTo(place) else !here.hurtsUpTo(place))
        npc.navigator.defaultParameters.speedModifier(if (slowly) SLOW else if (near) 1f else wading.paceOf(pace))
        val body = being
        // Who strolls, gets out of what hurts, makes the last step or tries again with care takes no notice of roads.
        if (body != null && (slowly || leaves || near || wading.isCareful)) roads.leave(body)
        else if (body != null) roads.follow(body, pace) { walking && npc.entity == body }
        if (slowly) return npc.navigator.setTarget(place)
        if (near) npc.navigator.setStraightLineTarget(place) else npc.navigator.setTarget(place)
    }

    override fun putAt(place: Location) {
        npc.navigator.cancelNavigation()
        // On a ladder it is put back while it attends, and still has its way to go.
        if (!attends) brokenOff = null
        lies = false
        wading.forget()
        moved = Bukkit.getCurrentTick()
        wake()
        npc.teleport(place, TeleportCause.PLUGIN)
        // Also when it was falling.
        npc.entity?.fallDistance = 0f
    }

    override fun hasFailedToWalk(from: Location, to: Location) = failed.add(npc.name, from, to)

    /** When it was last put somewhere. */
    private var moved = 0

    override val being: LivingEntity? get() = if (npc.isSpawned) npc.entity as? LivingEntity else null

    /** For Citizens it is not spawned any more when it is dead. */
    override fun isSeenAs(entity: Entity): Boolean = npc.entity == entity

    override val settledFor: Int get() = minOf(being?.ticksLived ?: 0, Bukkit.getCurrentTick() - moved)

    /** Unprotected, it can also be the target of mobs. */
    override fun mayBeHurt(yes: Boolean) {
        if (npc.isProtected == yes) npc.isProtected = !yes
    }

    override fun workAt(block: Location) {
        lookAt(block)
        (npc.entity as LivingEntity).swingMainHand()
    }

    /**
     * Citizens turns the head there within some ticks, also when [block] is behind it, but not while it walks. It takes the angle from the
     * feet and not from the eyes (measured: 63 degrees too high for a block beside it), so the goal is lower by the height of the eyes.
     */
    override fun lookAt(block: Location) {
        gaze = block.clone()
        turnTo(block)
    }

    private fun turnTo(block: Location) {
        val height = (npc.entity as? LivingEntity)?.eyeHeight ?: 0.0
        npc.faceLocation(block.clone().subtract(0.0, height, 0.0))
    }

    override fun lookAhead() {
        gaze = null
        if (!npc.isSpawned || walking) return
        val eyes = (npc.entity as LivingEntity).eyeLocation.apply { pitch = 0f }
        turnTo(eyes.add(eyes.direction.multiply(FAR)))
    }

    /** Citizens takes the entity away and makes another one for the same NPC, at the same place. It lies down again if it slept in a bed. */
    override fun rename(name: String) {
        val bed = location?.takeIf { wake() }
        npc.name = name
        if (bed != null && npc.isSpawned) sleepIn(bed)
    }

    override fun sleepIn(bed: Location) {
        npc.navigator.cancelNavigation()
        lies = true
        // Otherwise the players would have to wait for it, or it would skip the night for them.
        val player = npc.entity as Player
        player.isSleepingIgnored = true
        // The trait of Citizens knows a bed by a block state that beds do not have any more, and then only changes the pose. That is for the floor.
        if (bed.block.blockData !is Bed || !player.sleep(bed, true)) pose(bed)
    }

    override fun getUp() {
        lies = false
        wake()
        if (npc.isSpawned) pose(null)
    }

    /**
     * Whether it slept in a bed. The game frees the bed only this way, not when the entity goes. Lying down there has given the body a respawn point
     * beside the bed, false or not; nothing uses it, because nobody respawns a colonist.
     */
    private fun wake(): Boolean {
        val player = (npc.entity as? Player)?.takeIf { it.isSleeping } ?: return false
        player.wakeup(false)
        return true
    }

    /** The trait is not in the API of Citizens, as that of the skin is not. */
    private fun pose(bed: Location?) {
        val trait = CitizensAPI.getTraitFactory().getTraitClass("sleeptrait")
        trait.getMethod("setSleeping", Location::class.java).invoke(npc.getOrAddTrait(trait), bed)
    }

    override fun hold(item: ItemStack?) = npc.getOrAddTrait(Equipment::class.java).set(Equipment.EquipmentSlot.HAND, item)

    override fun wear(armour: Map<EquipmentSlot, ItemStack>) {
        val equipment = npc.getOrAddTrait(Equipment::class.java)
        for (slot in Equipment.EquipmentSlot.entries.filter { it.toBukkit() in ARMOUR }) equipment.set(slot, armour[slot.toBukkit()])
    }

    /** A new entity, as after [rename], has the usual size again. */
    override fun resize(size: Double) {
        val scale = (npc.entity as? LivingEntity)?.getAttribute(Attribute.SCALE) ?: return
        if (scale.baseValue != size) scale.baseValue = size
    }

    /** Another plugin can refuse the event of it. Then Citizens forgets the NPC but leaves its entity in the world. */
    override fun remove() {
        try {
            wake()
            npc.destroy()
        } finally {
            npc.entity?.remove()
        }
    }

    companion object {
        /** Looked up once. Null, with an error in the log: colonists walk as the game's pathfinder does by itself, also over fire. */
        private val costs: WayCosts? by lazy {
            try {
                val bridge = CitizensAPI.getPlugin().javaClass.classLoader.loadClass("net.citizensnpcs.util.NMS").getDeclaredField("BRIDGE")
                    .apply { isAccessible = true }.get(null).javaClass
                WayCosts(bridge.classLoader.loadClass("${bridge.packageName}.MobAI"))
            } catch (e: Exception) {
                noCosts(e)
            } catch (e: LinkageError) {
                noCosts(e)
            }
        }

        private fun noCosts(cause: Throwable): WayCosts? {
            val logger = JavaPlugin.getProvidingPlugin(CitizensBody::class.java).logger
            logger.log(Level.SEVERE, "This version of Citizens does not fit: colonists do not keep away from fire, magma and water on their ways", cause)
            return null
        }

        /** At the start, so that it is known at once when it does not fit. */
        fun findCosts() {
            costs
        }

        /**
         * Not shown. Citizens would ask Mojang for the player with the name of the skin, or without one with the name of the NPC, and dress
         * the NPC in that stranger's skin; it leaves out names that begin with "cit-" (Skin.fetch and fetchForced).
         */
        private const val SKIN = "cit-colonist"
        private val ARMOUR = setOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)
        private const val SLOW = 0.6f
        private const val MARGIN = 0.3
        private const val FAR = 16.0

        /** Along x and z together. The next block across a corner is 2 away: there the site can be in between. */
        private const val LAST_BLOCK = 1.95

        /** The number of an NPC must be free, and only the registry knows the next one. So it makes one for its number first. */
        private fun newNpc(name: String, id: UUID): NPC {
            val registry = CitizensAPI.getTemporaryNPCRegistry()
            val first = registry.createNPC(EntityType.PLAYER, SKIN)
            first.destroy()
            return registry.createNPC(EntityType.PLAYER, id, first.id, name)
        }
    }
}
