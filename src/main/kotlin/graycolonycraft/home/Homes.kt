package graycolonycraft.home

import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.feature.Activity
import graycolonycraft.feature.Day
import graycolonycraft.feature.Running
import org.bukkit.World
import org.bukkit.plugin.Plugin
import java.util.UUID
import java.util.logging.Level

/** Who lives where, and the nights. The buildings of one [type] are the homes. Server thread only. */
internal class Homes(
    private val plugin: Plugin,
    private val colonies: ColonyService,
    private val type: String = HomeFeature.RESIDENCE,
    private val doors: Doors = Doors(),
) : Running, Activity {
    override val activities = listOf(this)
    override val what = "sleeps"
    override val priority = Activity.SLEEP
    override val isInside get() = true

    /** By the id of the building. */
    private val houses = HashMap<UUID, House>()

    /** By the id of the colonist. Not stored: after a start they are given out again. */
    private val chosen = HashMap<UUID, BedPlace>()
    private val nights = HashMap<UUID, Night>()

    init {
        plugin.server.scheduler.runTaskTimer(plugin, Runnable(::look), LOOK_TICKS, LOOK_TICKS)
    }

    private fun look() {
        colonies.all().forEach(::giveHomes)
        val lying = nights.values.filter { it.liesInBed }.map { it.bed }.toSet()
        for (house in colonies.all().flatMap(::housesOf)) {
            val world = worldOf(house.building)?.takeIf(house::isLoaded) ?: continue
            (house.beds - lying).forEach { house.clearMark(world, it) }
        }
        doors.look()
    }

    private fun worldOf(building: Building) = plugin.server.worlds.find { it.key.toString() == building.corner.world }

    private fun colonyOf(id: UUID) = colonies.all().find { it.id == id }

    private fun housesOf(colony: Colony): List<House> = colonies.buildingsOf(colony).filter { it.type == type }.mapNotNull(::houseIn)

    private fun houseIn(building: Building): House? {
        val design = homeDesignOf(building) ?: return null
        return houses[building.id]?.takeIf { it.design === design && it.building.isAtPlaceOf(building) } ?: House(building, design).also { houses[building.id] = it }
    }

    /** The oldest first. Who has a home keeps it as long as there is a bed for him, also while it is not in use for a time. */
    private fun giveHomes(colony: Colony) {
        val left = housesOf(colony).associateTo(LinkedHashMap()) { it.building.id to it.beds.size }
        val homeless = colonies.colonistsOf(colony).filter { who ->
            val home = colonies.lifeOf(who).home ?: return@filter true
            val beds = left[home] ?: return@filter colonies.buildingsOf(colony).none { it.id == home && it.type == type }
            if (beds > 0) left[home] = beds - 1
            beds == 0
        }
        for (who in homeless) {
            val home = left.entries.find { it.value > 0 }?.also { it.setValue(it.value - 1) }?.key
            colonies.change(who) { it.copy(home = home) }
        }
    }

    private fun houseOf(who: Colonist): House? {
        val home = colonies.lifeOf(who).home ?: return null
        val colony = colonyOf(who.colony) ?: return null
        return colonies.buildingsOf(colony).find { it.id == home && it.type == type }?.let(::houseIn)
    }

    /** The same one every night, as long as it is there. */
    private fun bedOf(who: Colonist, house: House): BedPlace? {
        chosen[who.id]?.takeIf { it in house.beds }?.let { return it }
        val colony = colonyOf(who.colony) ?: return null
        val others = colonies.colonistsOf(colony).filter { it.id != who.id && colonies.lifeOf(it).home == house.building.id }.mapNotNull { chosen[it.id] }
        return (house.beds - others.toSet()).firstOrNull()?.also { chosen[who.id] = it }
    }

    // ---- The night

    override fun wants(who: Colonist, colony: Colony, world: World) = Day.isNight(world) && houseOf(who) != null

    override fun look(who: Colonist, body: Body?, world: World): Boolean {
        // Nobody sees it sleep.
        if (body == null) return true
        val house = houseOf(who)?.takeIf { it.isLoaded(world) }
        val bed = house?.let { bedOf(who, it) }
        if (house == null || bed == null) {
            // It may lie in the bed of the home that it had before.
            end(who, body)
            return false
        }
        val last = nights[who.id]
        if (last != null && last.body === body) {
            if (last.bed == bed) return last.look()
            last.end()
        }
        return Night(body, house, bed, world, doors).also { nights[who.id] = it }.look()
    }

    override fun end(who: Colonist, body: Body?) = end(who, body, null)

    override fun end(who: Colonist, body: Body?, next: Activity?) {
        val night = nights.remove(who.id) ?: return
        if (night.body === body) night.end(stays = next?.isInside == true) else doors.forget(night.body)
    }

    // ---- For the owner

    override fun stateOf(building: Building): String? {
        if (building.type != type) return null
        val house = houseIn(building) ?: return null
        val colony = colonyOf(building.colony) ?: return null
        return "${colonies.colonistsOf(colony).count { colonies.lifeOf(it).home == building.id }} of ${house.beds.size} beds taken"
    }

    override fun info(colony: Colony): List<String> {
        val people = colonies.colonistsOf(colony).size
        val beds = colonies.bedsOf(colony, type).all
        val missing = people - beds
        val advice = "Craft a Residence, a chest with eight wool around it, and use it in your claim."
        return listOf("Beds: $beds for $people colonists" + if (missing > 0) ", $missing missing. $advice" else "")
    }

    override fun about(colonist: Colonist): List<String> {
        val house = houseOf(colonist) ?: return listOf("Has no bed")
        val at = house.building.corner
        return listOfNotNull("Lives at ${at.x}, ${at.y}, ${at.z}", nights[colonist.id]?.state)
    }

    /** Nobody stays in a bed, and no bed stays occupied. */
    override fun close() {
        for (night in nights.values) {
            try {
                night.end()
            } catch (e: Exception) {
                failed(e)
            } catch (e: LinkageError) {
                failed(e)
            }
        }
        nights.clear()
        doors.close()
    }

    private fun failed(cause: Throwable) = plugin.logger.log(Level.WARNING, "A colonist did not get up at the end", cause)

    private companion object {
        const val LOOK_TICKS = 20L
    }
}
