package graycolonycraft.courier

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Carrier
import graycolonycraft.building.Tool
import graycolonycraft.building.isOwnersBox
import graycolonycraft.building.plain
import graycolonycraft.building.worth
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.courier.Courier.Companion.MINUTE
import graycolonycraft.feature.Goods
import graycolonycraft.feature.Shared
import graycolonycraft.skill.TOP_LEVEL
import graycolonycraft.skill.fits
import graycolonycraft.skill.levelFor
import graycolonycraft.skill.tierOf
import graycolonycraft.warehouse.WAREHOUSE
import graycolonycraft.warehouse.warehousesOf
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.inventory.ItemStack
import java.util.UUID

/**
 * All couriers, and what each of them carries next. What one is on is counted off for the others at both ends, so no two go for the same things. Who
 * lacks something leaves it to them for a while, see [Carrier]. Nothing of it is stored. Server thread only.
 */
internal class Couriers(private val shared: Shared) : Carrier {
    /** By the id of the hut. */
    private val all = LinkedHashMap<UUID, Courier>()

    /** By the id of the colony. */
    private val surveys = HashMap<UUID, Survey>()

    /** Somebody in [to] lacks something [since] then. */
    private class Want(val to: Building, var since: Int) {
        var asked = since
        var count = 0
        var kind: Tool? = null
        var worth = 0.0

        /** Who wants a tool may use those that are allowed at this level. */
        var level = TOP_LEVEL

        /** Nobody has brought it, so he goes himself. */
        var goesHimself = false
    }

    /** By the id of the building and the item, or the kind of tool with the tier: several may work there, and may use others. */
    private val wants = HashMap<Pair<UUID, String>, Want>()

    private class Brought(val count: Int, val until: Int)

    /** What a hut has got lately. It is not fetched there again at once, whoever asks for it. */
    private val brought = HashMap<Pair<UUID, Material>, Brought>()

    /** What was not there when a courier came for it, and until when nobody goes there for it. */
    private val inVain = HashMap<Pair<UUID, Material>, Int>()

    /** From where to where a courier has brought something, see [endOf], and until when that counts. */
    private val ways = HashMap<Triple<UUID, UUID, Material>, Int>()

    private val now: Int get() = shared.plugin.server.currentTick

    fun add(courier: Courier) {
        val there = shared.colonies.all().flatMap(shared.colonies::buildingsOf).map { it.id }.toSet()
        all.keys.retainAll(there)
        all[courier.hut.id] = courier
    }

    private fun of(colony: Colony) = all.values.filter { it.colony.id == colony.id && it.isAble }

    /** A courier of [colony] has worked within the last minute. */
    fun isCarried(colony: Colony): Boolean = all.values.any { it.colony.id == colony.id && it.isAble }

    /** What they have in their hands and where it goes: without a way to the Warehouse. Not of one who does not get on, or somebody would wait for ever. */
    fun onTheWay(colony: Colony): List<Goods.Load> =
        of(colony).mapNotNull { it.loadFor(it.errand?.to ?: shared.colonies.warehousesOf(colony).firstOrNull() ?: return@mapNotNull null) }

    /** What [who] does as a courier, for the menu of the Town Hall. Null: he is none. */
    fun lineOf(who: Colonist): String? = all.values.find { it.isColonist(who) }?.state?.removePrefix("the courier ")?.replaceFirstChar(Char::uppercase)

    private fun colonyOf(building: Building) = shared.colonies.all().find { it.id == building.colony }

    private fun worldOf(colony: Colony) = shared.plugin.server.worlds.find { it.key.toString() == colony.centre.world }

    /** Not older than [atMost]. However many ask, there is one for all. */
    private fun survey(colony: Colony, world: World, atMost: Int = AGAIN): Survey? {
        surveys[colony.id]?.takeIf { now - it.at < atMost }?.let { return it }
        return shared.colonies.warehousesOf(colony).ifEmpty { null }?.let { Survey(shared, world, colony, it, now) }?.also { surveys[colony.id] = it; forgetUsedUp(colony, it) }
    }

    // ---- What somebody lacks

    override fun brings(building: Building, item: String, count: Int): Boolean {
        val type = plain(item).type
        return waits(building, item, { it.count = count }, { type in it.items }, { it.has(type) > 0 }) { survey ->
            val to = survey.all.find { it.building.id == building.id }
            to?.hasRoom(type) == true && survey.all.any { !isSameEnd(it.building, building) && (it.spare[type] ?: 0) > 0 }
        }
    }

    override fun bringsTool(building: Building, kind: Tool, worth: Double, level: Int): Boolean =
        waits(
            building, "${kind.name} ${tierOf(level)}", { it.kind = kind; it.worth = worth; it.level = level },
            { errand -> errand.tool?.let { kind.fits(it, level) } == true }, { it.carries(kind, level) },
        ) { survey ->
            survey.all.find { it.building.id == building.id }?.let { it.empty > 0 } == true && survey.toolsFor(building, kind, worth, level).isNotEmpty()
        }

    /** Those in [to] who want such a [tool]. */
    private fun wantsFor(to: Building, tool: Material): Set<Want> =
        wants.values.filter { it.to.id == to.id && it.kind?.all?.isTagged(tool) == true && levelFor(tool) <= it.level }.toSet()

    /**
     * Whether somebody in [building] goes on waiting for [what]: a minute until a courier has come to it, and another one for its way. He [goesFor] it, or
     * [has] it in his hands, also when that is to go to the Warehouse: from there it comes at once. Nobody else can fetch it then, so that is waited for
     * in any case. Not when no courier [canBring] it.
     */
    private fun waits(
        building: Building,
        what: String,
        tell: (Want) -> Unit,
        goesFor: (Errand) -> Boolean,
        has: (Courier) -> Boolean,
        canBring: (Survey) -> Boolean,
    ): Boolean {
        val colony = colonyOf(building) ?: return false
        val couriers = of(colony)
        wants.values.removeIf { now - it.asked > FORGOTTEN }
        if (couriers.isEmpty()) {
            // He goes himself now. Who gets on again a moment later must not bring it too.
            wants.remove(building.id to what)
            return false
        }
        val known = wants[building.id to what]
        val isOnItsWay = couriers.any { courier ->
            val errand = courier.errand ?: return@any false
            val isForHim = isSameEnd(errand.to, building)
            (isForHim || errand.to.type == WAREHOUSE) && has(courier) || isForHim && !errand.isLoaded && goesFor(errand)
        }
        val world = worldOf(colony) ?: return false
        // It may have come there just now.
        val isThere = listOf(AGAIN, SOON).any { survey(colony, world, it)?.let(canBring) == true }
        if (!isThere && !isOnItsWay) return false
        val want = known ?: Want(building, now).also { wants[building.id to what] = it }
        want.asked = now
        tell(want)
        if (now - want.since > if (isOnItsWay) 2 * MINUTE else MINUTE) want.goesHimself = true
        return !want.goesHimself || !isThere
    }

    /** Who comes to [to] stands still for so many [ticks]. They do not count for those who wait there. */
    fun waitLonger(to: Building, ticks: Int) = wants.values.filter { it.to.id == to.id }.forEach { it.since = minOf(now, it.since + ticks) }

    /** [now] is at another place. Who lacks something there asks again. */
    fun hasMoved(now: Building) {
        surveys.remove(now.colony)
        wants.values.removeIf { it.to.id == now.id }
        all.values.filter { it.colony.id == now.colony }.forEach { it.hasMoved(now) }
    }

    // ---- What becomes of an errand

    /** So much of [type] is now where the [errand] has brought it. The answer is how many stacks of it were worth the way: none when it only goes back. */
    fun hasCome(errand: Errand, type: Material, count: Int): Int {
        val stacks = errand.hasCome(type, count)
        noteCome(errand, type, count)
        if (errand.isLeftover || !isOnward(errand, type)) return 0
        return stacks
    }

    /** False: the same kind has come the other way lately, so it is carried to and fro. */
    private fun isOnward(errand: Errand, type: Material): Boolean {
        ways.values.removeIf { it <= now }
        if (Triple(endOf(errand.to), endOf(errand.from), type) in ways) return false
        ways[Triple(endOf(errand.from), endOf(errand.to), type)] = now + DAY
        return true
    }

    /** All Warehouses of a colony are one end of a way: out of one of them and back into another is to and fro too. */
    private fun endOf(building: Building): UUID = if (building.type == WAREHOUSE) building.colony else building.id

    private fun isBuilders(building: Building) = building.type == Blueprints.BUILDERS_HUT.name

    /** What comes to one of the Builder's Huts is there for all builders: nothing is carried from one to another, and nothing comes twice because another one builds now. */
    private fun isSameEnd(one: Building, other: Building) = one.id == other.id || isBuilders(one) && isBuilders(other) && one.colony == other.colony

    private fun noteCome(errand: Errand, type: Material, count: Int) {
        wants.entries.removeIf { (what, want) -> what.second == type.key.key && isSameEnd(want.to, errand.to) }
        wants.values.removeAll(wantsFor(errand.to, type))
        // What is over in the Builder's Hut may go at once: an order may have been cancelled. Out of the owner's box nobody takes anything.
        if (errand.to.type == WAREHOUSE || isBuilders(errand.to) || errand.to.isOwnersBox) return
        brought.values.removeIf { it.until <= now }
        brought[errand.to.id to type] = Brought(count + keptOf(errand.to, type), now + DAY)
    }

    /**
     * What is used up in a hut no longer stays there. Else what its worker makes of the same kind for the minimum stock would lie there too, and with each load
     * that comes more of it. Only of what is kept in store: nobody fetches that himself.
     */
    private fun forgetUsedUp(colony: Colony, survey: Survey) {
        val kinds = shared.minimum.of(colony).keys.ifEmpty { return }
        for (place in survey.huts) for (type in kinds) {
            val all = brought[place.building.id to type] ?: continue
            val there = place.count(type)
            if (there < all.count) brought[place.building.id to type] = Brought(there, all.until)
        }
    }

    fun keptOf(hut: Building, type: Material) = brought[hut.id to type]?.takeIf { it.until > now }?.count ?: 0

    /** What has not come is not waited for any longer. */
    fun isOver(errand: Errand) {
        surveys.remove(errand.from.colony)
        for (type in errand.items.keys - errand.arrived) wants[errand.to.id to type.key.key]?.goesHimself = true
        errand.tool?.type?.takeIf { it !in errand.arrived }?.let { wantsFor(errand.to, it) }?.forEach { it.goesHimself = true }
        if (errand.arrived.isNotEmpty()) return
        inVain.values.removeIf { it <= now }
        for (type in errand.items.keys + listOfNotNull(errand.tool?.type)) inVain[errand.from.id to type] = now + MINUTE / 2
    }

    /**
     * [courier] is at a container and takes no more than is lacking now, with what it has already: whoever waited may have fetched it himself meanwhile,
     * or another courier is on it. False: it is not wanted any more at all.
     */
    fun isStillWanted(errand: Errand, world: World, courier: Courier): Boolean {
        if (errand.to.type == WAREHOUSE) return true
        val choice = survey(courier.colony, world, SOON)?.let { Choice(it, courier) } ?: return true
        errand.items.replaceAll { type, count -> minOf(count, maxOf(0, choice.lacking(errand.to, type) - promised(errand.to, type, choice.others))) }
        errand.items.values.removeIf { it == 0 }
        errand.tool = errand.tool?.takeIf { courier.hasTool || choice.isWanted(errand.to, it) }
        return errand.items.isNotEmpty() || errand.tool != null
    }

    // ---- What comes next

    private fun othersThan(courier: Courier) = of(courier.colony).filter { it !== courier && it.errand != null }

    /** What the [others] bring to [to]. */
    private fun promised(to: Building, type: Material, others: List<Courier>): Int = others
        .filter { isSameEnd(it.errand!!.to, to) }.sumOf { if (it.errand!!.isLoaded) it.has(type) else maxOf(it.has(type), it.errand!!.items[type] ?: 0) }

    /** The next errand for [courier]: first what somebody waits for, then what the owner has ordered for himself, then a building that is almost full, then the rest, the nearest first. */
    fun next(courier: Courier, world: World): Errand? = survey(courier.colony, world)?.let { Choice(it, courier).next() }

    private inner class Choice(private val survey: Survey, private val courier: Courier) {
        private val houses = survey.houses
        private val here: Location = courier.place ?: courier.hut.corner.run { Location(null, x.toDouble(), y.toDouble(), z.toDouble()) }

        /** They do not change while this one chooses. */
        val others: List<Courier> = othersThan(courier)
        private val waiting = wants.values.filter { it.to.colony == courier.colony.id && !it.goesHimself && now - it.asked <= FORGOTTEN }

        fun next(): Errand? {
            if (houses.isEmpty()) return null
            val full = (survey.huts + survey.builders).sortedBy { it.awayFrom(here) }.partition { it.isAlmostFull }
            return bring(survey.urgent.filterNot(::goesHimself), isOneByOne = true) ?: tool()
                ?: bring(waiting.mapNotNull(::lackOf) + survey.asked)
                ?: bring(survey.later, LEFT_FREE)
                ?: bring(survey.wishes)
                ?: clear(full.first)
                ?: bring(survey.stocks)
                ?: clear(full.second)
        }

        /** As [next] sees it. */
        fun lacking(to: Building, type: Material): Int {
            fun List<Lack>.here() = filter { isSameEnd(it.to, to) && it.type == type }
            val forBuildings = (survey.urgent.filterNot(::goesHimself) + survey.later).here().sumOf { it.count }
            return maxOf(forBuildings, (waiting.mapNotNull(::lackOf) + survey.asked + survey.wishes + survey.stocks).here().maxOfOrNull { it.count } ?: 0)
        }

        fun isWanted(to: Building, tool: ItemStack) = waiting.any { it.to.id == to.id && it.kind?.fits(tool, it.level) == true && tool.worth > it.worth }

        /** The builder has waited long enough, and is on his way. */
        private fun goesHimself(lack: Lack) = wants[lack.to.id to lack.type.key.key]?.goesHimself == true

        /** With as much as the hut has at hand, when it has a stock of it. */
        private fun lackOf(want: Want): Lack? {
            val type = wants.entries.first { it.value === want }.key.second.takeIf { want.kind == null }?.let(Material::matchMaterial) ?: return null
            return Lack(want.to, type, maxOf(want.count, survey.stocks.find { it.to.id == want.to.id && it.type == type }?.count ?: 0))
        }

        /** What may be taken there: not what another one goes for, nor, unless the hut is almost full, what it has just got. */
        private fun free(place: Place, type: Material): Int {
            val spare = place.spare[type] ?: return 0
            if ((inVain[place.building.id to type] ?: 0) > now) return 0
            val gone = others.map { it.errand!! }.filter { !it.isLoaded && it.from.id == place.building.id }.sumOf { it.items[type] ?: 0 }
            val stays = if (place.isAlmostFull) 0 else keptOf(place.building, type)
            return (if (stays == 0) spare else minOf(spare, place.count(type) - stays)) - gone
        }

        private fun nearestTo(place: Place, which: (Place) -> Boolean): Place? = houses.filter(which).minByOrNull { it.awayFrom(place) }

        /**
         * The first of [lacks] that somebody has, with whatever else the same place has for the same building. [leftFree] slots stay empty there. What others
         * bring is off for each of them, or [isOneByOne] for the first ones until it is used up: then several builders lack the same.
         */
        private fun bring(lacks: List<Lack>, leftFree: Int = 0, isOneByOne: Boolean = false): Errand? {
            val onTheWay = HashMap<Pair<UUID, Material>, Int>()
            val open = lacks.map { lack ->
                val key = endOf(if (isBuilders(lack.to)) survey.builders.first().building else lack.to) to lack.type
                val coming = onTheWay.getOrPut(key) { promised(lack.to, lack.type, others) }
                if (isOneByOne) onTheWay[key] = maxOf(0, coming - lack.count)
                Lack(lack.to, lack.type, lack.count - coming)
            }.filter { it.count > 0 }
            return open.firstNotNullOfOrNull { lack ->
                val to = survey.all.find { it.building.id == lack.to.id } ?: return@firstNotNullOfOrNull null
                val from = survey.giversOf(lack.type).filter { !isSameEnd(it.building, to.building) && free(it, lack.type) > 0 }.minWithOrNull(compareBy({ it !in houses }, { it.awayFrom(here) }))
                    ?: return@firstNotNullOfOrNull null
                val isRoom = to.hasRoom(lack.type) && (leftFree == 0 || to.empty > leftFree)
                // The builder can fetch it out of the Warehouse.
                val isForHouse = to in survey.builders && from !in houses && leftFree == 0
                val goal = if (isRoom) to else (if (isForHouse) nearestTo(from) { it.hasRoom(lack.type) } else null) ?: return@firstNotNullOfOrNull null
                val slots = if (leftFree == 0) courier.slots else minOf(courier.slots, to.empty - leftFree)
                val items = pack(open.filter { it.to.id == lack.to.id }.map { it.type to minOf(it.count, free(from, it.type)) }, slots).let { if (to in survey.boxes) to.fitting(it) else it }
                items.takeIf { it.isNotEmpty() }?.let { Errand(from.building, goal.building, it) }
            }
        }

        /** As much of [things], the first first, as fits into so many [slots]. */
        private fun pack(things: List<Pair<Material, Int>>, slots: Int): MutableMap<Material, Int> {
            var left = slots
            val all = LinkedHashMap<Material, Int>()
            for ((type, count) in things) {
                val some = minOf(count, left * type.maxStackSize)
                if (some <= 0 || type in all) continue
                all[type] = some
                left -= (some + type.maxStackSize - 1) / type.maxStackSize
            }
            return all
        }

        private fun isTaken(place: Place, tool: ItemStack): Boolean {
            if ((inVain[place.building.id to tool.type] ?: 0) > now) return true
            val gone = others.count { it.errand!!.run { !isLoaded && from.id == place.building.id && this.tool?.isSimilar(tool) == true } }
            return place.tools.count(tool::isSimilar) <= gone
        }

        private fun tool(): Errand? = waiting.filter { it.kind != null }.sortedBy { it.since }.firstNotNullOfOrNull { want ->
            val kind = want.kind!!
            if (others.any { it.errand!!.to.id == want.to.id && it.errand!!.tool?.let { tool -> kind.fits(tool, want.level) } == true }) return@firstNotNullOfOrNull null
            if (survey.all.none { it.building.id == want.to.id && it.empty > 0 }) return@firstNotNullOfOrNull null
            survey.toolsFor(want.to, kind, want.worth, want.level).find { (place, tool) -> !isTaken(place, tool) }
                ?.let { (place, tool) -> Errand(place.building, want.to, mutableMapOf(), tool) }
        }

        /** To the nearest Warehouse with room what one of [places] has over. What is hardly worth the way comes last. */
        private fun clear(places: List<Place>): Errand? {
            val errands = places.mapNotNull { place ->
                val things = place.spare.keys.map { it to free(place, it) }.filter { (type, count) -> count > 0 && houses.any { it.hasRoom(type) } }.sortedByDescending { it.second }
                val tool = place.tools.find { place !in survey.builders && houses.any { house -> house.empty > 0 } && survey.isForWarehouse(place, it) && !isTaken(place, it) }
                val goal = nearestTo(place) { if (tool != null) it.empty > 0 else things.isNotEmpty() && it.hasRoom(things.first().first) } ?: return@mapNotNull null
                Errand(place.building, goal.building, pack(things.filter { (type, _) -> goal.hasRoom(type) }, courier.slots), tool)
            }
            return errands.find { it.tool != null || it.items.values.sum() >= WORTH_IT } ?: errands.firstOrNull()
        }
    }

    private companion object {
        /** In ticks. Who works with a tool asks every 100. */
        const val AGAIN = 100
        const val SOON = 20
        const val FORGOTTEN = 200
        const val DAY = 24000

        /** So many slots of the Builder's Hut stay empty for what the builder needs now. */
        const val LEFT_FREE = 9
        const val WORTH_IT = 16
    }
}
