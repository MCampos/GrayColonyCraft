package graycolonycraft.farm

import graycolonycraft.building.BELOW
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Building
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.building.Part
import graycolonycraft.building.Payer
import graycolonycraft.building.Site
import graycolonycraft.building.Step
import graycolonycraft.building.Store
import graycolonycraft.building.Tool
import graycolonycraft.building.blockAt
import graycolonycraft.building.isFree
import graycolonycraft.building.isUsable
import graycolonycraft.building.manyOf
import graycolonycraft.building.place
import graycolonycraft.building.placeFor
import graycolonycraft.building.whyNotTakeAway
import graycolonycraft.colony.BlockPosition
import graycolonycraft.composter.BoneMeal
import graycolonycraft.composter.Portions
import graycolonycraft.feature.Labourer
import graycolonycraft.feature.Lately
import graycolonycraft.feature.Waits
import graycolonycraft.feature.Workshop
import graycolonycraft.skill.Act
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.data.Ageable
import org.bukkit.entity.Player
import org.bukkit.event.block.BlockGrowEvent

/** What grows on a farm: its [block], and the [seed] that it comes from. The first one goes first. */
internal enum class Crop(val block: Material, val seed: Material) {
    WHEAT(Material.WHEAT, Material.WHEAT_SEEDS),
    CARROTS(Material.CARROTS, Material.CARROT),
    POTATOES(Material.POTATOES, Material.POTATO),
    BEETROOT(Material.BEETROOTS, Material.BEETROOT_SEEDS),
}

private val EARTH = setOf("dirt", "grass_block", "farmland")

/** Where the crops of a farm stand: above each block of earth in the [design] that has nothing over it. All of it is inside the box. */
internal fun fieldOf(design: Blueprint): List<Cell> =
    design.parts.filterValues { it.block in EARTH }.keys.map { it + Cell(0, 1, 0) }.filter { it.y < design.height && it !in design.parts }

/** Where the water of a farm is. */
internal fun waterOf(design: Blueprint): Set<Cell> = design.parts.filterValues { it.block == "water" }.keys

/** By how many stages in a day of the game a farmer brings its crops on, on top of what grows by itself. Wheat takes seven, and three wheat a bread. */
internal fun tendingsADay(level: Int, withHoe: Boolean): Int = (if (withHoe) 100 else 75) + 20 * (level - 1)

/**
 * The farmer of one farm. It harvests what is ripe, sows what is empty, turns wheat into bread, and in between tends what still grows. How often
 * is up to [tendings], for the level of the farm and with a hoe or without. [wheatFor] says how much wheat others need as it is. What comes next follows from the field and
 * its hands alone, so it takes a field as it finds it. It stands beside the farm: there it tramples nothing and needs no gate. Server thread only.
 */
internal class Farmer(
    at: Workshop,
    private val tendings: (Int, Boolean) -> Int = ::tendingsADay,
    private val boneMeal: BoneMeal? = null,
    private val wheatFor: (Building) -> Int = { 0 },
) : Labourer(at) {
    override val tool = Tool.HOE

    override var doing = "the farmer checks the field"
        private set

    /** So many places are empty because there are no seeds. */
    var lacking = 0
        private set

    /** A courier brings them. */
    private var awaitsSeeds = false

    /** Where it worked last, and what it has harvested there: the same is sown again. */
    private var last: BlockPosition? = null
    private var harvested: Crop? = null

    /** The crop that it tended last, and the tick from which on it tends the next one. */
    private var tended: BlockPosition? = null
    private var nextTending: Int? = null

    private val portions = Portions { at.plugin.server.currentTick }

    /** The crop that gets the next piece of bone meal, those that something has kept from it, with until when, and until when it does not look for any. */
    private var fed: BlockPosition? = null
    private val unfed = HashMap<BlockPosition, Int>()
    private var noneUntil = 0

    /** It has begun to put its things away, and goes on until its hands are empty. */
    private var bringing = false

    /** Where it has sown. Who pulls the young crops out again and again teaches it nothing. */
    private val sown = Lately<BlockPosition>(SOWN_TICKS)

    /** Where its work was refused, and until when it stays away. */
    private val leftAlone = HashMap<BlockPosition, Int>()
    private var field: Pair<Blueprint, List<BlockPosition>>? = null

    override fun work(world: World, owner: Player) {
        val design = at.building.blueprint ?: throw Waits("this version of the plugin does not know the building", ticks = Waits.SLOW)
        val now = at.plugin.server.currentTick
        leftAlone.values.removeIf { it <= now }
        val field = fieldIn(design)
        val empty = field.filter { it !in leftAlone && isEmpty(world, it) }
        val ripe = field.filter { it !in leftAlone && isRipe(world, it) }
        val growing = field.filter { it !in leftAlone && it !in ripe && cropAt(world, it) != null }
        // Then it misses nothing, whatever else it does.
        if (growing.isEmpty()) nextTending = null
        val barrel = barrel(world)
        lacking = 0
        awaitsSeeds = false

        // What it cannot put anywhere does not keep it from work.
        val feeds = usesBoneMeal(growing)
        val load = hands.contents.filterKeys { !isStuck(world, barrel, it) && !(feeds && it == BoneMeal.ITEM) }.values.sum()
        if (load >= FULL) return putAway(world, barrel, field.size * SOWINGS)
        val ice = waterOf(design).map(at.building.site::at).find { it !in leftAlone && world.blockAt(it).type == Material.ICE }
        if (ice != null) return workAt(world, design, ice) { thaw(world, owner, it) }
        if (empty.isNotEmpty() && seedInHands() != null) return workAt(world, design, nearest(empty)) { sow(world, owner, it) }
        if (ripe.isNotEmpty()) return workAt(world, design, nearest(ripe)) { harvest(world, owner, it, barrel, field.size) }
        if (empty.isNotEmpty()) {
            // Its own seeds first, then those that the colony has elsewhere, at last those in the hands of a courier.
            val seeds = Crop.entries.map { it.seed.key.key }
            for (store in listOf(barrel, store(world))) {
                val seed = seeds.find { store.count(it) > 0 } ?: continue
                val count = minOf(empty.size, store.count(seed))
                awaitsSeeds = isBrought(store, seed, count)
                if (awaitsSeeds) break
                doing = "the farmer fetches seeds"
                fetch(world, store, seed, count)
                return
            }
            awaitsSeeds = awaitsSeeds || seeds.any { at.stores.carrier.brings(at.building, it, empty.size) }
            if (!awaitsSeeds) lacking = empty.size
        }
        if (feeds && feed(world, design, growing)) return
        bringing = load > 0 && (bringing || isWorthTheWay(barrel, load))
        if (bringing) return putAway(world, barrel, field.size * SOWINGS)
        if (growing.isEmpty()) throw nothingToDo(field.any { cropAt(world, it) != null }, barrel, LOOK_AGAIN)
        val due = nextTending ?: (now + betweenTendings()).also { nextTending = it }
        if (due > now) throw nothingToDo(true, barrel, minOf(LOOK_AGAIN, due - now))
        workAt(world, design, afterLastTended(field, growing)) { tend(world, it, due) }
    }

    private fun nothingToDo(grows: Boolean, barrel: Store, ticks: Int): Waits = when {
        awaitsSeeds && !grows -> awaits("seeds", ticks)
        lacking > 0 && !grows ->
            Waits("more seeds are needed in ${barrel.name}", told = true, ticks = ticks, advice = ". Wheat seeds, carrots, potatoes or beetroot seeds will do", brief = "no seeds", todo = "Put seeds into $house")
        leftAlone.isNotEmpty() ->
            Waits("another plugin or a protected area does not allow work on ${leftAlone.size} of the blocks of the field", told = true, ticks = ticks)
        lacking > 0 -> Waits("the crops are growing, but the field needs $lacking more seeds", ticks = ticks)
        grows -> Waits("the crops are growing", ticks = ticks, brief = "crops are growing")
        else -> Waits("there is no soil in the field to plant on", told = true, ticks = ticks)
    }

    // ---- The field

    private fun fieldIn(design: Blueprint): List<BlockPosition> =
        field?.takeIf { it.first === design }?.second ?: fieldOf(design).map(at.building.site::at).also { field = design to it }

    private fun cropAt(world: World, place: BlockPosition): Crop? = world.blockAt(place).type.let { type -> Crop.entries.find { it.block == type } }

    private fun isRipe(world: World, place: BlockPosition): Boolean =
        cropAt(world, place) != null && (world.blockAt(place).blockData as? Ageable)?.let { it.age == it.maximumAge } == true

    /** It can sow here, if need be after it has tilled the earth and pulled out the grass. Any other block, there or in place of the earth, stays. */
    private fun isEmpty(world: World, place: BlockPosition): Boolean {
        val over = world.blockAt(place)
        return over.isFree() && !Tag.FIRE.isTagged(over.type) && earthOf(world, place).type.key.key in EARTH
    }

    private fun earthOf(world: World, place: BlockPosition) = world.blockAt(place.copy(y = place.y - 1))

    /** The one where it worked last comes first, so it also keeps to one while it walks there. */
    private fun nearest(places: List<BlockPosition>): BlockPosition {
        val from = last ?: return places.first()
        return places.minBy { (it.x - from.x) * (it.x - from.x) + (it.z - from.z) * (it.z - from.z) }
    }

    private fun workAt(world: World, design: Blueprint, place: BlockPosition, work: (BlockPosition) -> Unit) {
        if (place != last) harvested = null
        last = place
        if (isAt(world, place) { from -> world.placeFor(place, at.building.site, design, from) }) work(place)
    }

    /** [sowing] is for how many places it keeps seeds in its hands when there is no room for them. */
    private fun harvest(world: World, owner: Player, place: BlockPosition, barrel: Store, sowing: Int) {
        doing = "the farmer harvests"
        val block = world.blockAt(place)
        val crop = cropAt(world, place)
        val ticks = maxOf(ticksFor(block), STEP)
        val before = hands.contents.toMap()
        if (!takeAway(block, owner)) return leaveAlone(place)
        for ((type, count) in hands.contents.toMap()) {
            // Of what this crop has brought, never of what it had before. It stays in the field and rots.
            val over = count - maxOf(before[type] ?: 0, sowing)
            if (over > 0 && isStuck(world, barrel, type)) hands.take(type, over, place)
        }
        harvested = crop
        sown.forget(place)
        learns(Act.CROP_HARVESTED)
        wentWell()
        pause(ticks)
    }

    /** Breaks the ice where the water of the farm has frozen, before the plugin kept it from that. As in the game, water is left. */
    private fun thaw(world: World, owner: Player, place: BlockPosition) {
        doing = "the farmer breaks the ice on the water"
        val ice = world.blockAt(place)
        if (!breaks(ice)) return
        var refused: String? = null
        if (!goesOnAfter { refused = whyNotTakeAway(listOf(ice), owner) }) return
        if (refused == null) ice.type = Material.WATER else leaveAlone(place)
    }

    /** One step of it: pull out the grass, till, or sow. */
    private fun sow(world: World, owner: Player, place: BlockPosition) {
        doing = "the farmer sows"
        pause(STEP)
        val over = world.blockAt(place)
        if (!over.isEmpty) return if (takeAway(over, owner)) Unit else leaveAlone(place)
        swingAt(world, place)
        val earth = earthOf(world, place)
        if (earth.type != Material.FARMLAND) {
            // The game fires the same event when a player tills, with the hoe in it.
            put(world, owner, place.copy(y = place.y - 1), Material.FARMLAND, "wooden_hoe", null)
            if (earth.type != Material.FARMLAND) leaveAlone(place) else wear(earth)
            return
        }
        val crop = harvested?.takeIf { hands.count(it.seed) > 0 } ?: seedInHands() ?: return
        put(world, owner, place, crop.block, crop.seed.key.key, hands)
        // It is refused, or it has broken off again and its seed lies there.
        if (world.blockAt(place).type != crop.block) return leaveAlone(place)
        wentWell()
        if (sown.isNew(place, at.plugin.server.currentTick)) learns(Act.CROP_PLANTED)
    }

    private fun betweenTendings(): Int = DAY / tendings(at.building.level, hands.tool?.isUsable == true)

    /** All get their turn, in the order of the [field]. So it also keeps to one while it walks there. */
    private fun afterLastTended(field: List<BlockPosition>, growing: List<BlockPosition>): BlockPosition {
        val last = field.indexOf(tended)
        return growing.find { field.indexOf(it) > last } ?: growing.first()
    }

    /**
     * Brings a crop on by one stage, as the game does when it grows. The hoe does not wear. Refused, it was the turn of this one all the same.
     * It was [due]: what it has missed, asleep for one, it makes up for, but not more than that of half a day.
     */
    private fun tend(world: World, place: BlockPosition, due: Int) {
        doing = "the farmer tends the crops"
        pause(STEP)
        tended = place
        nextTending = maxOf(due, at.plugin.server.currentTick - DAY / 2) + betweenTendings()
        swingAt(world, place)
        val block = world.blockAt(place)
        val before = block.blockData.clone()
        val event = BlockGrowEvent(block, block.state.apply { blockData = (before.clone() as Ageable).apply { age += 1 } })
        if (!goesOnAfter { at.plugin.server.pluginManager.callEvent(event) } || event.isCancelled || block.blockData != before) return
        block.blockData = event.newState.blockData
        if (block.blockData != before) learns(Act.CROP_TENDED)
    }

    /** The owner wants it, and it is time for a piece on one of those that are [growing]. */
    private fun usesBoneMeal(growing: List<BlockPosition>): Boolean {
        if (boneMeal?.isOn(at.building) != true) {
            portions.end()
            return false
        }
        return portions.ready > 0 && growing.isNotEmpty()
    }

    /** One step of it: get some, or use one piece on the youngest crop, where least of it is wasted. False: there is none. */
    private fun feed(world: World, design: Blueprint, growing: List<BlockPosition>): Boolean {
        val now = at.plugin.server.currentTick
        unfed.values.removeIf { it <= now }
        val open = growing.filter { it !in unfed }.ifEmpty { return false }
        if (hands.count(BoneMeal.ITEM) == 0) {
            if (now < noneUntil) return false
            val place = boneMeal!!.placeFor(world, at.building)
            if (place == null) {
                noneUntil = now + LOOK_AGAIN
                return false
            }
            doing = "the farmer fetches bone meal"
            if (!isAt(world, place)) return true
            swingAt(world, place.chest)
            hands.takeOutOf(place, BoneMeal.ITEM.key.key, minOf(portions.ready, place.count(BoneMeal.ITEM.key.key)))
            return true
        }
        // Beetroot gets less out of it than the others.
        val next = fed?.takeIf { it in open }
            ?: open.minWith(compareBy({ cropAt(world, it) == Crop.BEETROOT }, { (world.blockAt(it).blockData as? Ageable)?.age ?: 0 })).also { fed = it }
        doing = "the farmer uses bone meal"
        workAt(world, design, next) { place ->
            pause(STEP)
            swingAt(world, place)
            fed = null
            if (!hands.take(BoneMeal.ITEM, 1, place)) return@workAt
            var done = false
            if (!goesOnAfter { done = boneMeal!!.giveTo(world.blockAt(place)) }) {
                if (!done) boneMeal!!.leaveAt(world.blockAt(place))
                return@workAt
            }
            if (done) return@workAt portions.isUsed()
            hands.addKnown(BoneMeal.ITEM, 1, place, inOneGo = true)
            unfed[place] = now + LEFT_ALONE
        }
        return true
    }

    private fun put(world: World, owner: Player, place: BlockPosition, block: Material, item: String, payer: Payer?) {
        world.place(Site(place, Look.SOUTH), Step(mapOf(Cell(0, 0, 0) to Part(block.key.key)), item, BELOW), owner, payer)
    }

    private fun leaveAlone(place: BlockPosition) {
        leftAlone[place] = at.plugin.server.currentTick + LEFT_ALONE
    }

    // ---- The things

    private fun seedInHands(): Crop? = Crop.entries.find { hands.count(it.seed) > 0 }

    /** All of the farm's own ones, and only those. */
    private fun barrel(world: World): Store {
        val barrel = at.stores.ownOf(world, at.building, "the barrel of the farm") ?: throw Waits("the farm has no barrel", ticks = Waits.SLOW)
        barrel.whyNot?.let { throw Waits(it, told = true) }
        return barrel
    }

    /** Whether nobody has room for [type], and it is nothing to eat. Then it stays in the hands, and the work goes on. */
    private fun isStuck(world: World, barrel: Store, type: Material): Boolean =
        type !in FOOD && !(type == Material.WHEAT && bakery(barrel) != null) && !barrel.hasRoom(type) && !store(world).hasRoom(type)

    /** Not for a single ear: the crops do not get ripe all at once. The [load] is what it can put somewhere. */
    private fun isWorthTheWay(barrel: Store, load: Int): Boolean {
        val seeds = Crop.entries.map { it.seed }
        return bakery(barrel) != null || load >= ENOUGH || hands.contents.keys.any { it != Material.WHEAT && it !in seeds }
    }

    /** First the seeds for [sowing] places go into the [barrel], and there it makes the bread too. Then comes the rest. */
    private fun putAway(world: World, barrel: Store, sowing: Int) {
        val kept = Crop.entries.map { it.seed }.associateWith { minOf(hands.count(it), sowing - barrel.count(it.key.key)) }.filterValues { it > 0 }
        val place = barrel.into.find { kept.keys.any(it::hasRoom) } ?: bakery(barrel) ?: return bringHome(world, barrel, sowing)
        doing = "the farmer sorts the harvest"
        if (!isAt(world, place)) return
        swingAt(world, place.chest)
        kept.forEach { (seed, count) -> hands.putInto(place, seed, count) }
        bake(barrel, place)
        wentWell()
        pause(STEP)
    }

    /** Into the [barrel], and to the warehouse when that is full. Food goes where the colonists eat, unless they come to the [barrel] for it. */
    private fun bringHome(world: World, barrel: Store, sowing: Int) {
        doing = "the farmer brings the harvest"
        val store = store(world)
        val own = barrel.from.map { it.chest }
        val kitchen = at.stores.ofColony(world, at.colony)?.takeIf { eaters -> eaters.whyNot == null && eaters.from.none { it.chest in own } }
        val food = FOOD.filter { hands.count(it) > 0 }
        val place = kitchen?.into?.find { food.any(it::hasRoom) }
        if (place == null) {
            val tooMany = Crop.entries.map { it.seed }.find { barrel.count(it.key.key) > sowing }
            if (tooMany != null && hands.contents.keys.none(store::hasRoom)) {
                val seeds = manyOf(tooMany.key.key)
                // With a warehouse, full or not in use now, the name of the store says so.
                val advice = ". Take some of them out" + if (store.name == at.stores.ownOf(world, at.building)?.name) ", or build a Warehouse" else ""
                throw full(store, "${store.name} is full, with more $seeds than the farm needs", advice)
            }
            deliver(world, store)
            return
        }
        if (!isAt(world, place)) return
        swingAt(world, place.chest)
        food.forEach { hands.putInto(place, it) }
        wentWell()
    }

    /** So much of the wheat in the [barrel] stays wheat, because others need it. Reckoned again every [LOOK_AGAIN] ticks. */
    private fun wheatToLeave(): Int {
        val now = at.plugin.server.currentTick
        if (leftAt == 0 || now - leftAt >= LOOK_AGAIN) {
            leftAt = now
            left = wheatFor(at.building)
        }
        return left
    }

    private var left = 0
    private var leftAt = 0

    /** One of the farm's barrels where it can make a bread, with what the last one has left over there. */
    private fun bakery(barrel: Store): Store? {
        val wheat = hands.count(Material.WHEAT)
        if (wheat == 0) return null
        val over = maxOf(0, barrel.count("wheat") - wheatToLeave())
        return barrel.from.find { wheat + minOf(over, it.count("wheat")) >= WHEAT_FOR_BREAD }
    }

    /**
     * Out of all the wheat in its hands, but for what the [barrel] still lacks for others. What does not make a whole bread stays in [place], one
     * container of it, for the next one.
     */
    private fun bake(barrel: Store, place: Store) {
        val there = barrel.count("wheat")
        val leaves = if (place.hasRoom(Material.WHEAT)) minOf(hands.count(Material.WHEAT), maxOf(0, wheatToLeave() - there)) else 0
        val free = hands.count(Material.WHEAT) - leaves
        val lacking = (WHEAT_FOR_BREAD - free % WHEAT_FOR_BREAD) % WHEAT_FOR_BREAD
        val more = if (lacking > 0 && there - lacking >= wheatToLeave() && place.take("wheat", lacking)) lacking else 0
        hands.add(Material.WHEAT, more, place.chest, inOneGo = true)
        val breads = (free + more) / WHEAT_FOR_BREAD
        if (breads > 0) hands.make(mapOf(Material.WHEAT to breads * WHEAT_FOR_BREAD), Material.BREAD, breads)
        hands.putInto(place, Material.WHEAT)
    }

    private companion object {
        const val WHEAT_FOR_BREAD = 3
        val FOOD = listOf(Material.BREAD, Material.CARROT, Material.POTATO, Material.BEETROOT)

        /** With so many items in its hands it goes home at once, and with so many when there is nothing else to do. */
        const val FULL = 256
        const val ENOUGH = 16

        /** For so many sowings of the whole field it keeps seeds of each kind at the farm. */
        const val SOWINGS = 2

        // In ticks.
        const val STEP = 10
        const val LOOK_AGAIN = 100
        const val LEFT_ALONE = 20 * 600
        const val SOWN_TICKS = 20 * 300

        /** Of the game. */
        const val DAY = 24000
    }
}
