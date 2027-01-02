package graycolonycraft.road

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.BuildJob
import graycolonycraft.building.Cell
import graycolonycraft.building.at
import graycolonycraft.building.blockAt
import graycolonycraft.building.describe
import graycolonycraft.building.hasLoaded
import graycolonycraft.building.isFree
import graycolonycraft.building.isOf
import graycolonycraft.building.titleOf
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.StoreResult
import graycolonycraft.repair.stepsLeft
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.plugin.Plugin
import java.time.Instant
import java.util.UUID

private const val NOT_SAVED = "This could not be saved, so nothing happens. Please try again later."
private const val DATABASE_OFF = "Nothing is built: the colony database cannot be used. Please tell an administrator."

/** What a road costs: how many of each item, without what is there already. */
internal class RoadCost(val items: Map<String, Int>, val needsShovel: Boolean)

/**
 * The roads that are laid, mended and taken up. To the builders a road is one order among the buildings: [inTurn] gives a [Building] with the id of the road, whose
 * blueprint is the one short [Stretch] that somebody is at. When that is done the next one takes its place, under the same id. What is there in the world is the only
 * measure of progress, so after a restart each stretch is looked at once more. A finished road costs nothing. Server thread only.
 */
internal class Roadworks internal constructor(private val plugin: Plugin, private val colonies: ColonyService, private val builds: Builds) {
    private val roads get() = colonies.roads

    private class Work(val road: Road, val plan: RoadPlan) {
        val isDone = BooleanArray(plan.stretches.size)
        var now = 0

        /** The same object each time, because what is known of a building is known of this one. */
        val buildings = plan.stretches.map {
            Building(
                id = road.id, colony = road.colony, type = RoadPlan.TYPE, level = 1, corner = it.site.corner, look = it.site.look,
                state = if (road.state == RoadState.MENDING) BuildingState.UNDER_REPAIR else BuildingState.UNDER_CONSTRUCTION,
                createdAt = road.createdAt, orderedAt = road.orderedAt, own = it.blueprint,
            )
        }
        var later: List<String> = emptyList()
        var laterFor = -1
        var laterAt = 0
    }

    /** By the id of the road, while there is something to do. */
    private val works = HashMap<UUID, Work>()

    /** Orders on their way to the storage. */
    private val rising = HashSet<UUID>()

    /** What is stored when the blocks are on the disk for sure, and the ticks until then. After a crash before that the next start does the work again. */
    private class Unwritten(var ticks: Long, val store: () -> Unit)
    private val unwritten = HashMap<UUID, Unwritten>()

    /** Taken up, and forgotten as soon as that is on the disk. */
    private val leaving = HashSet<UUID>()

    /** Those that the owner knows of. */
    fun of(colony: Colony): List<Road> = roads.of(colony).filter { it.id !in leaving }

    private fun worldOf(road: Road) = plugin.server.worlds.find { it.key.toString() == road.world }
    fun colonyOf(road: Road) = colonies.all().single { it.id == road.colony }

    /** What the builders have to do at the roads of [colony]. */
    fun inTurn(colony: Colony): List<Building> =
        of(colony).filter { it.isUnfinished }.mapNotNull { road -> workOf(road).let { it.buildings.getOrNull(it.now) } }

    private fun workOf(road: Road): Work = works[road.id]?.takeIf { it.road === road } ?: Work(road, planOf(road)).also { works[road.id] = it }

    private fun planOf(road: Road) = RoadPlan(road, aroundOf(road))

    private fun aroundOf(road: Road): Around = around(colonyOf(road), road.id)

    private fun around(colony: Colony, but: UUID?) =
        Around(of(colony).filter { it.id != but && it.state != RoadState.TAKING_UP }, colonies.buildingsOf(colony).mapNotNull(::groundOf))

    private fun groundOf(building: Building): Around.Ground? {
        val design = building.design ?: return null
        val one = building.site.at(Cell(0, 0, 0))
        val two = building.site.at(Cell(design.width - 1, 0, design.depth - 1))
        return Around.Ground(one.world, minOf(one.x, two.x)..maxOf(one.x, two.x), minOf(one.z, two.z)..maxOf(one.z, two.z))
    }

    // ---- At work

    fun stretchOf(building: Building): Stretch = works.getValue(building.id).let { it.plan.stretches[it.now] }

    fun bedOf(building: Building): RoadBed {
        val work = works.getValue(building.id)
        val colony = colonyOf(work.road)
        return RoadBed(stretchOf(building), work.road.state, goesOn = work.isDone.indices.any { it != work.now && !work.isDone[it] }) { log ->
            colony.claim.containsBlock(work.road.world, log.x, log.z) && work.plan.around.buildings.none { it.world == work.road.world && it.has(Flat(log.x, log.z)) }
        }
    }

    /** What the rest of the road needs after this stretch, so that the builder takes it along, and everybody can bring it. Some seconds old at most. */
    fun later(building: Building): List<String> {
        val work = works[building.id]?.takeIf { it.buildings.getOrNull(it.now) === building } ?: return emptyList()
        val tick = plugin.server.currentTick
        if (work.laterFor == work.now && tick - work.laterAt < KEEPS) return work.later
        val world = worldOf(work.road) ?: return emptyList()
        work.laterFor = work.now
        work.laterAt = tick
        work.later = work.plan.stretches.filterIndexed { i, _ -> i != work.now && !work.isDone[i] }.flatMap { itemsOf(world, it, work.road.state == RoadState.MENDING) }
        return work.later
    }

    /** Of what is not loaded nobody can tell what is there: a repair counts nothing there, all else everything. */
    private fun itemsOf(world: World, stretch: Stretch, isRepair: Boolean): List<String> {
        if (world.hasLoaded(stretch.site, stretch.blueprint)) return world.stepsLeft(stretch.site, stretch.blueprint, isRepair).map { it.item }
        return if (isRepair) emptyList() else stretch.blueprint.steps.map { it.item }
    }

    /** How much of the whole road is done, and of how much. */
    fun progress(building: Building, job: BuildJob?): Pair<Int?, Int> {
        val work = works[building.id] ?: return null to 1
        val all = work.plan.stretches.sumOf { it.size }
        val before = work.plan.stretches.filterIndexed { i, _ -> work.isDone[i] }.sumOf { it.size }
        val done = job?.done ?: return (if (before == 0) null else before) to all
        val stretch = stretchOf(building)
        val world = worldOf(work.road)?.takeIf { stretch.shaped.isNotEmpty() && it.hasLoaded(stretch.site, stretch.blueprint) }
        return before + done + (world?.let { w -> stretch.shaped.count { w.getBlockAt(it.x, it.y, it.z).isOf(ANY_SURFACE) } } ?: 0) to all
    }

    /** Whether all of it is inside the land of its colony. */
    fun isOnLand(building: Building): Boolean {
        val road = roads.find(building.id) ?: return false
        val claim = colonyOf(road).claim
        return stretchOf(building).run { blueprint.cells.map(site::at) }.all { claim.containsBlock(it.world, it.x, it.z) }
    }

    /** Before the builders look for something to do: what has changed around a road, and which stretch somebody can work at. */
    fun look(colony: Colony) {
        for (road in of(colony).filter { it.isUnfinished && it.id !in rising }) {
            val work = workOf(road)
            val isNew = aroundOf(road) != work.plan.around
            val now = if (isNew) Work(road, planOf(road)).also { works[road.id] = it } else work
            if (now.plan.stretches.isEmpty()) {
                isDone(road)
                continue
            }
            val world = worldOf(road) ?: continue
            val before = now.now
            if (!world.hasLoaded(now.plan.stretches[before].site, now.plan.stretches[before].blueprint)) now.now = next(now, world) ?: before
            if (isNew || before != now.now) builds.goOn(now.buildings[now.now], stocked = false)
        }
    }

    /** The first that is not done, and rather one that is loaded. */
    private fun next(work: Work, world: World?): Int? {
        val open = work.isDone.indices.filter { !work.isDone[it] }
        return open.find { i -> world?.hasLoaded(work.plan.stretches[i].site, work.plan.stretches[i].blueprint) == true } ?: open.firstOrNull()
    }

    /** The builder has done all at [building]. */
    fun stretchDone(building: Building) {
        val work = works[building.id]?.takeIf { it.buildings.getOrNull(it.now) === building } ?: return
        work.isDone[work.now] = true
        val next = next(work, worldOf(work.road)) ?: return isDone(work.road)
        work.now = next
        builds.goOn(work.buildings[next], stocked = true)
    }

    private fun isDone(road: Road) {
        val colony = colonyOf(road)
        val title = titleOf(road)
        builds.dropJob(road.id)
        works -= road.id
        if (road.state == RoadState.TAKING_UP) {
            leaving += road.id
            unwritten[road.id] = Unwritten(builds.ticksUntilWritten()) { forget(road) }
        } else {
            val now = road.copy(state = RoadState.FINISHED, builtKind = null)
            roads.set(now)
            unwritten[road.id] = Unwritten(builds.ticksUntilWritten()) { roads.store(now) }
        }
        val what = when (road.state) {
            RoadState.TAKING_UP -> "taken up"
            RoadState.MENDING -> "mended"
            else -> "finished"
        }
        plugin.logger.info("The road ${road.id} of the colony ${colony.id} is $what")
        builds.tell(colony, "$title is $what.", NamedTextColor.GREEN)
        builds.orders.look(colony)
    }

    private fun forget(road: Road): Unit = roads.remove(road) { result ->
        if (result == StoreResult.FAILED) unwritten[road.id] = Unwritten(builds.ticksUntilWritten()) { forget(road) } else leaving -= road.id
    }

    /** Once in each tick. While saving is off the server writes nothing, so that does not count. */
    fun tick() {
        if (unwritten.isEmpty()) return
        for ((id, one) in unwritten.toList()) {
            if (roads.find(id)?.let(::worldOf)?.isAutoSave == true) one.ticks--
            if (one.ticks > 0) continue
            unwritten -= id
            one.store()
        }
    }

    // ---- Orders

    fun titleOf(road: Road) = "Road ${roads.numberOf(road)}"

    /** Where a road through [points] would go. It changes nothing. */
    fun survey(colony: Colony, world: World, points: List<Spot>, width: Int): Course {
        val now = colonies.now(colony)
        val all = of(now)
        if (all.size >= RoadLimits.ROADS) return Course.Not("Your colony has ${all.size} roads. There can be no more.")
        return courseOf(points, width, landOf(now, world))
    }

    private fun landOf(colony: Colony, world: World): Land {
        val name = world.key.toString()
        val grounds = colonies.buildingsOf(colony).mapNotNull { one -> groundOf(one)?.takeIf { it.world == name }?.let { it to one } }
        val going = of(colony).filter { it.state == RoadState.TAKING_UP && it.world == name }
        return RealLand(
            world, around(colony, null),
            { at -> grounds.find { it.first.has(at) }?.second?.let { "the ${colonies.titleOf(it)}" } ?: going.find { at in it.shape.surface }?.let { "${titleOf(it)}, which is being taken up," } },
        ) { at -> (-1..1).all { x -> (-1..1).all { z -> colony.claim.containsBlock(name, at.x + x, at.z + z) } } }
    }

    /** What it takes to lay a road over these [points]. */
    fun costOf(colony: Colony, world: World, points: List<RoadPoint>, width: Int, kind: RoadKind): RoadCost {
        return costOf(draft(colony, world, points, width, kind), world, around(colony, null))
    }

    /** What it would be made of, to show it. */
    fun planOf(colony: Colony, world: World, points: List<RoadPoint>, width: Int, kind: RoadKind) = RoadPlan(draft(colony, world, points, width, kind), around(colony, null))

    /** It is later than all others, as an order is. */
    private fun draft(colony: Colony, world: World, points: List<RoadPoint>, width: Int, kind: RoadKind) =
        Road(UUID.randomUUID(), colony.id, world.key.toString(), kind, null, width, RoadState.LAYING, points, Instant.MAX)

    private fun costOf(road: Road, world: World, around: Around): RoadCost {
        val items = LinkedHashMap<String, Int>()
        val plan = RoadPlan(road, around)
        for (stretch in plan.stretches) {
            itemsOf(world, stretch, road.state == RoadState.MENDING).forEach { items.merge(it, 1, Int::plus) }
            if (!world.hasLoaded(stretch.site, stretch.blueprint)) continue
            val dirt = RoadBed(stretch, road.state, goesOn = false, confirms = false) { true }.look(world).dirtNeeded
            if (dirt > 0) items.merge("dirt", dirt, Int::plus)
        }
        return RoadCost(items, plan.stretches.any { it.shaped.isNotEmpty() })
    }

    /** [refused] hears why not, or [started] of the new road when it is stored. */
    fun order(colony: Colony, world: World, points: List<RoadPoint>, width: Int, kind: RoadKind, refused: (String) -> Unit, started: (Road) -> Unit) {
        if (!builds.knowsAll()) return refused(DATABASE_OFF)
        if (of(colony).size >= RoadLimits.ROADS) return refused("Your colony has ${RoadLimits.ROADS} roads. There can be no more.")
        val now = builds.timeOfOrder()
        val road = draft(colony, world, points, width, kind).copy(createdAt = now, orderedAt = now)
        rising += road.id
        roads.add(road) { result ->
            rising -= road.id
            if (result != StoreResult.STORED) return@add refused(if (result == StoreResult.FAILED) NOT_SAVED else DATABASE_OFF)
            plugin.logger.info("The road ${road.id} of the colony ${colony.id} is ordered: ${road.shape.length} blocks, ${kind.id}")
            begin(road)
            started(road)
        }
    }

    private fun begin(road: Road) {
        val colony = colonyOf(road)
        workOf(road).let { work -> work.buildings.getOrNull(work.now) }?.let { builds.goOn(it, stocked = false) }
        builds.orders.look(colony)
    }

    /** Why nothing new can be ordered for [road], or null. */
    private fun whyNotNow(road: Road): String? {
        val now = roads.find(road.id)?.takeIf { it.id !in leaving } ?: return "This road is no longer there."
        if (!builds.knowsAll()) return DATABASE_OFF
        if (road.id in rising) return "An order for ${titleOf(now)} is just being saved. Please try again."
        if (now.isUnfinished) return "The builders are not done with ${titleOf(now)} yet."
        return null
    }

    private fun isLoaded(road: Road, world: World) = planOf(road).stretches.all { world.hasLoaded(it.site, it.blueprint) }

    /** Why [road] cannot get the better [kind] now, or null. */
    fun whyNotBetter(road: Road, kind: RoadKind): String? {
        whyNotNow(road)?.let { return it }
        if (kind <= road.kind) return "${titleOf(road)} is ${road.kind.title.lowercase()} already, which is as good."
        val world = worldOf(road)?.takeIf { isLoaded(road, it) } ?: return FAR_AWAY
        for (stretch in planOf(road.copy(state = RoadState.LAYING, kind = kind, builtKind = road.kind)).stretches) for (at in stretch.surface) {
            val block = world.getBlockAt(at.x, at.y, at.z)
            if (!block.isFree() && !block.isOf(ANY_SURFACE) && block.type !in shapeable) return "${block.describe().replaceFirstChar(Char::uppercase)} is in the way."
        }
        return null
    }

    fun costOfBetter(road: Road, kind: RoadKind): RoadCost? =
        worldOf(road)?.let { costOf(road.copy(state = RoadState.LAYING, kind = kind, builtKind = road.kind), it, aroundOf(road)) }

    fun better(road: Road, kind: RoadKind, refused: (String) -> Unit, started: (Road) -> Unit) {
        whyNotBetter(road, kind)?.let { return refused(it) }
        change(road.copy(state = RoadState.LAYING, kind = kind, builtKind = road.kind, orderedAt = builds.timeOfOrder()), refused, started)
    }

    fun whyNotTakeUp(road: Road): String? = whyNotNow(road)

    fun takeUp(road: Road, refused: (String) -> Unit, started: (Road) -> Unit) {
        whyNotTakeUp(road)?.let { return refused(it) }
        change(road.copy(state = RoadState.TAKING_UP, orderedAt = builds.timeOfOrder()), refused, started)
    }

    /** How many blocks of the finished [road] are missing. Null: not all of it is loaded. It goes over the whole road: for one road at a time. */
    fun missingAt(road: Road): Int? {
        val world = worldOf(road) ?: return null
        val plan = planOf(road.copy(state = RoadState.MENDING))
        return plan.stretches.sumOf { stretch ->
            if (!world.hasLoaded(stretch.site, stretch.blueprint)) return null
            world.stepsLeft(stretch.site, stretch.blueprint, isRepair = true).size +
                stretch.shaped.count { at -> world.getBlockAt(at.x, at.y, at.z).let { it.type in shapeable || it.isFree() } }
        }
    }

    fun whyNotMend(road: Road): String? {
        whyNotNow(road)?.let { return it }
        // After a crash the world may be older than the road. What has not been dug by then is no gap, and would stay.
        unwritten[road.id]?.let { return "The builder was at ${titleOf(road)} just now, and the server has not saved that yet. Please try again in ${it.ticks / (20 * 60) + 1} minutes." }
        return when (missingAt(road)) {
            null -> FAR_AWAY
            0 -> "Nothing is missing at ${titleOf(road)}."
            else -> null
        }
    }

    fun mend(road: Road, refused: (String) -> Unit, started: (Road) -> Unit) {
        whyNotMend(road)?.let { return refused(it) }
        change(road.copy(state = RoadState.MENDING, orderedAt = builds.timeOfRepair(colonyOf(road))), refused, started)
    }

    private fun change(ordered: Road, refused: (String) -> Unit, started: (Road) -> Unit) {
        rising += ordered.id
        // That it was finished as it is now must not be stored after this.
        val waiting = unwritten.remove(ordered.id)
        roads.replace(ordered) { result ->
            rising -= ordered.id
            if (result == StoreResult.STORED) {
                begin(ordered)
                started(ordered)
            } else {
                waiting?.let { unwritten[ordered.id] = it }
                refused(if (result == StoreResult.FAILED) NOT_SAVED else DATABASE_OFF)
            }
        }
    }

    /** Ends the work that [building] is a part of. Every block stays as it is. The answer is why not, or null. */
    fun cancel(building: Building, by: UUID): String? {
        val road = roads.find(building.id)?.takeIf { it.isUnfinished } ?: return "Nobody works at this road any more."
        if (!rising.add(road.id)) return "An order for ${titleOf(road)} is just being saved. Please try again."
        val colony = colonyOf(road)
        val title = titleOf(road)
        builds.dropJob(road.id)
        fun answer(result: StoreResult, said: String) {
            rising -= road.id
            if (result == StoreResult.STORED) {
                works -= road.id
                builds.tell(colony, said, NamedTextColor.RED, by)
            } else {
                begin(road)
                builds.tell(colony, if (result == StoreResult.FAILED) "This could not be saved, so the work at $title goes on. Please try again later." else DATABASE_OFF, NamedTextColor.RED, by)
            }
        }
        if (road.state == RoadState.TAKING_UP || road.state == RoadState.LAYING && road.builtKind == null) {
            roads.remove(road) { answer(it, "$title is no road any more: you canceled it. The blocks that still lie there stay, and they are yours.") }
        } else {
            val now = road.copy(state = RoadState.FINISHED, kind = road.builtKind ?: road.kind, builtKind = null)
            roads.replace(now) { answer(it, "The work at $title stopped: you canceled it. The blocks that are already placed stay there.") }
        }
        builds.orders.look(colony)
        return null
    }

    /** Whether [block] is one of a road: then a building that comes there can have it taken away. What somebody has put in its place is not. */
    fun owns(colony: Colony, block: Block): Boolean {
        val at = Spot(block.x, block.y, block.z)
        return of(colony).any { it.world == block.world.key.toString() && it.shape.hasBlockAt(at) && block.isOf(if (at in it.shape.torches) TORCH else if (it.shape.isBridgeAt(at)) ANY_BRIDGE else ANY_SURFACE) }
    }

    private companion object {
        const val FAR_AWAY = "Not all of this road is loaded. Please go to the middle of it and try again."

        /** In ticks, as for what a building that waits still needs. */
        const val KEEPS = 100
    }
}
