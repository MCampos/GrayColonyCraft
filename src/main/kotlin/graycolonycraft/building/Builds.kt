package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.StoreResult
import graycolonycraft.colony.runnerOf
import graycolonycraft.colony.tell
import graycolonycraft.feature.Features
import graycolonycraft.protection.OwnWork
import graycolonycraft.repair.damageOf
import graycolonycraft.repair.stepsLeft
import graycolonycraft.repair.wordsOfOthers
import graycolonycraft.road.Roadworks
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.entity.Player
import org.bukkit.event.HandlerList
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

private const val DATABASE_OFF = "Nothing is built: the colony database cannot be used. Please tell an administrator."

/**
 * Breaking the [core], a chest or a lectern, could now make two out of one: the next start may find the building after all, and put one
 * there again.
 */
fun staysShut(core: String) = "Its $core stays, and cannot be broken until the server has restarted: only then is it known " +
    "whether a building belongs to it."

/** Room for the queue, because the server writes only a few chunks in each tick. */
private const val QUEUE_TICKS = 20 * 60

/** So often it is looked who builds what, and whether he gets on. */
private const val LOOK_TICKS = 20L

/** So many blocks in the way are named in one message. */
private const val SHOWN = 5

/**
 * [done] of [all] steps of a [building] stand; null: nobody knows it yet. [waits] is why nothing is built just now, and with [needsOwner] that does not
 * end by itself. [lacks] is the item that is missing for the next step, and how many of it are. [doing] is what the builder does before the first
 * step, as in "clears the ground, 40 of 120 blocks".
 */
internal class Progress(
    val building: Building,
    val done: Int?,
    val all: Int?,
    val waits: String?,
    val lacks: Pair<String, Int>?,
    val needsOwner: Boolean,
    val doing: String?,
    /** Who is at it. Null: it waits for a builder. */
    val post: BuildPost? = null,
)

/**
 * The buildings going up on the running server. Which there are is in [colonies]; this holds the work on them. Each builder of a colony
 * works at one at a time, see [inTurn] and [Orders]. The first Builder's Hut is paid out of its own chest, every other building out of what the builder who is
 * at it can take: first from the chests of his own hut. Server thread only.
 */
class Builds internal constructor(
    private val plugin: Plugin,
    private val colonies: ColonyService,
    /** How often the server writes a changed chunk to the disk, in ticks. */
    private val autosaveTicks: () -> Int,
    private val stores: Stores = Stores(colonies),
    private val newBuilder: (World, Site, Blueprint) -> Builder,
) {
    /**
     * Finished buildings whose blocks may not be on the disk yet, with the ticks still to wait. The database has them under
     * construction, so that after a stop or a crash the next start looks at them again and builds what has been lost.
     */
    private val unwritten = mutableMapOf<Building, Long>()

    /** Places that are taken down, or left as they are, with the ticks until that is on the disk. Only then the database forgets them. */
    private val leaving = mutableMapOf<Building, Long>()

    internal val roadworks = Roadworks(plugin, colonies, this)

    /** The core that is taken away at this moment. */
    private var coreGoing: Block? = null

    /** By the id of the building. */
    private val jobs = mutableMapOf<UUID, BuildJob>()
    private val missing: MissingCounts = MissingCounts(plugin.server, colonies, jobs, ::inTurn, { building, turn -> orders.waits(building, colonyOf(building), turn) }, { if (it.isRoad) roadworks.later(it) else emptyList() }).also { plugin.server.pluginManager.registerEvents(it, plugin) }
    private val watch = GroundWatch(::watchAgain, ::cameIn).also { plugin.server.pluginManager.registerEvents(it, plugin) }

    init {
        plugin.server.worlds.forEach(::watchAgain)
    }

    /** Why nobody works on an unfinished building, by its id. */
    private val idle = mutableMapOf<UUID, String>()

    /** The ids of buildings whose removal is on its way to the storage. */
    private val cancelled = mutableSetOf<UUID>()

    /** The orders of a next level or a repair that are on their way to the storage, by the ids of the buildings. */
    private val rising = mutableMapOf<UUID, Building>()

    /** Who works at which of them. */
    internal val orders: Orders = Orders(plugin.server, colonies, jobs, ::inTurn, ::lacking, ::neededAt) { post -> worldOf(post.colony)?.let { loads.of(it, post) } }

    private val loads: Loads = Loads(plugin, colonies, stores, ::builderOf, { orders }) { colony, message ->
        plugin.logger.info("The owner of the colony ${colony.id} was told: $message")
        tell(colony, message, NamedTextColor.YELLOW)
    }

    /** For whom a builder is asked for just now, see [builderOf]. */
    private var asked: BuildPost? = null

    /** The builder of [post], for a building at [site]. Whoever makes him asks [handsAt] and [builderAt] about that site, and gets what belongs to this post. */
    private fun builderOf(world: World, site: Site, blueprint: Blueprint, post: BuildPost): Builder {
        val before = asked
        asked = post
        try {
            return newBuilder(world, site, blueprint)
        } finally {
            asked = before
        }
    }

    /** Who builds at [site], or would: the one who is at it, or who works in the Builder's Hut there, or else the first one. */
    private fun postAt(site: Site): BuildPost? {
        asked?.let { return it }
        val colony = site.corner.run { colonies.at(site.world, x, z) } ?: return null
        val building = colonies.buildingsOf(colony).find { it.corner == site.corner } ?: roadworks.inTurn(colony).find { it.corner == site.corner }
        return building?.let { orders.holderOf(it, colony) } ?: orders.postsOf(colony).find { it.hut != null && it.hut.id == building?.id } ?: orders.manned(colony).first()
    }

    /** What the builder carries who builds at [site] in [world]. Null: no colony is there. */
    fun handsAt(world: World, site: Site): Hands? = postAt(site)?.let { loads.of(world, it) }

    /** Who builds at [site]. Null: nobody. */
    fun builderAt(site: Site): Colonist? = postAt(site)?.worker

    /** Where [who] builds. Null: that is not its work. */
    internal fun postOf(who: Colonist): BuildPost? =
        colonies.all().find { it.id == who.colony }?.takeIf { colonies.lifeOf(who).job == Job.BUILDER.id }?.let(orders::postsOf)?.find { it.worker?.id == who.id }

    /** What [who] carries as a builder. Null: it is none, or its world is not loaded. */
    internal fun handsOf(who: Colonist): Hands? = postOf(who)?.let { post -> worldOf(post.colony)?.let { loads.of(it, post) } }

    /** What all builders of [colony] carry, also what nobody has in his hands any more, see [Loads]. */
    internal fun allHands(world: World, colony: Colony): List<Hands> = loads.of(world, colony).map { it.second }

    /** What all builders of [colony] carry, to be dealt out to its orders. [world] is the one that the colony is in. */
    internal fun carried(world: World, colony: Colony) = DealtOut(loads.of(world, colony))

    private fun worldOf(colony: Colony) = plugin.server.worlds.find { it.key.toString() == colony.centre.world }

    /** As [graycolonycraft.feature.Running.lost], for a builder. Its building goes on with the next one. */
    fun lost(who: Colonist): Hands? {
        val post = postOf(who) ?: return null
        letGo(post)
        return loads.lost(post)
    }

    /** As [graycolonycraft.feature.Running.handsOver]. */
    internal fun handsOver(who: Colonist) {
        val post = postOf(who) ?: return
        letGo(post)
        loads.handsOver(post)
    }

    /** Nothing moves the builder of [post] any more, whatever he was asked for. Those that wait for a builder may have asked for him too. */
    private fun letGo(post: BuildPost) {
        orders.of(post.colony).filter { it.post == null || it.post.id == post.id }.forEach { jobs[it.building.id]?.changeBuilder() }
    }

    /** What somebody does in a finished building, or what he waits for; null when nobody works there. For [state]. */
    var workIn: (Building) -> String? = { null }

    /** Why the finished new place of a building that moves has not taken over yet; null when nobody knows. For [state]. */
    internal var whyNotMoved: (Building) -> String? = { null }

    /** Whether the blocks of the finished [building] are on the disk for sure, and nothing is ordered for it just now. */
    internal fun isWritten(building: Building): Boolean = building.id !in rising && unwritten.keys.none { it.id == building.id }

    /** In how many minutes the blocks of [building] are on the disk, see [isWritten]. Null: nothing of it waits for that. */
    internal fun minutesUntilWritten(building: Building): Int? =
        unwritten.entries.filter { (it, _) -> it.id == building.id }.maxOfOrNull { (_, ticks) -> (maxOf(ticks, 1L) + 20 * 60 - 1) / (20 * 60) }?.toInt()

    /** A building of [colony] is at another place. Its builders let go of what they are at, and ask anew where things are. */
    internal fun hasMoved(colony: Colony) {
        for (post in orders.postsOf(colony)) {
            letGo(post)
            loads.handsOver(post)
        }
    }

    /**
     * The unfinished buildings in the order in which the builder takes them: as they were ordered, so what it is at stays first until it is finished or
     * given up. Only a Builder's Hut that is not in use yet goes before all others, because it pays for them. Last what this version does not know.
     */
    internal fun inTurn(colony: Colony): List<Building> =
        (colonies.buildingsOf(colony).filter(::isUnfinished) + roadworks.inTurn(colony)).sortedWith(compareBy<Building>(::rankOf, Building::orderedAt))

    private fun rankOf(building: Building) = if (isFirstHut(building)) 0 else if (building.isRoad || building.type in Features.designs) 1 else 2

    private var lastOrder: Instant = colonies.all().flatMap { colony -> colonies.buildingsOf(colony).map { it.orderedAt } + colonies.roads.of(colony).map { it.orderedAt } }.maxOrNull() ?: Instant.EPOCH

    /** When an order counts as given that is given now: after all others, also when two come at once or somebody has set the clock back. */
    internal fun timeOfOrder(): Instant =
        maxOf(Instant.now().truncatedTo(ChronoUnit.MILLIS), lastOrder.truncatedTo(ChronoUnit.MILLIS).plusMillis(1)).also { lastOrder = it }

    /**
     * When a repair counts as ordered that is ordered now: after the building that the builder is at and the repairs that follow it, before all other
     * orders. Those are a millisecond apart, so there is room for some hundred.
     */
    internal fun timeOfRepair(colony: Colony): Instant {
        val turn = inTurn(colony)
        // One that is not stored yet was ordered before this one.
        rising.values.filter { it.colony == colony.id && it.state == BuildingState.UNDER_REPAIR }.maxOfOrNull { it.orderedAt }?.let { return it.plus(1, ChronoUnit.MICROS) }
        val before = turn.take(1) + turn.drop(1).takeWhile { it.state == BuildingState.UNDER_REPAIR }
        // Who is first by its rank says nothing about the time: a new Builder's Hut may have been ordered after all that waits for it.
        before.lastOrNull { rankOf(it) == 1 }?.let { return it.orderedAt.plus(1, ChronoUnit.MICROS) }
        return turn.find { rankOf(it) == 1 }?.orderedAt?.minus(500, ChronoUnit.MICROS) ?: timeOfOrder()
    }

    /** The unfinished building that a builder is at, the first of them, or else the one that comes first. */
    fun current(colony: Colony): Building? = orders.of(colony).firstOrNull()?.building

    /** Who is at [building], where the owner has several builders and could not know. */
    private fun builderOf(building: Building): Colonist? {
        val colony = colonyOf(building)
        return if (orders.postsOf(colony).size == 1) null else orders.holderOf(building, colony)?.worker
    }

    /** Whether [colony] has a Builder's Hut in use, which pays for the next buildings. */
    internal fun hasHut(colony: Colony) = payingHut(colony) != null

    /** The unfinished buildings of [colony] and how far they are: first those that a builder is at, then the others in the order in which one takes them. */
    internal fun progress(colony: Colony): List<Progress> = orders.of(colony).map { (building, post) ->
        val job = jobs[building.id]
        val (done, all) = if (building.isRoad) roadworks.progress(building, job) else job?.done to job?.blueprint?.steps?.size
        Progress(building, done, all, job?.waiting ?: idle[building.id], job?.lacks, job?.needsOwner ?: (building.id in idle), job?.doing, post)
    }

    /** What the builder of [post] does while he builds nothing: he brings back what is left. Null: he does nothing. */
    internal fun bringsBack(post: BuildPost): String? = loads.stateOf(post)

    /** Whether somebody builds from that hut: then the tools in it are his. */
    internal fun hasBuilder(hut: Building) = isBuildersHut(hut) && colonies.workerOf(hut) != null

    /** What tools the builders of [colony] lack for the ground that they are at, and work without. */
    internal fun lackingTools(colony: Colony): List<LackingTool> = orders.of(colony).flatMap { (building, post) ->
        val hut = (post ?: return@flatMap emptyList()).hut ?: return@flatMap emptyList()
        jobs[building.id]?.lackingTools().orEmpty().map { (kind, why) -> LackingTool(hut, kind, why.first, why.second) }
    }

    /** A Builder's Hut that is not in use yet while there is no other one. It pays for itself, and goes before all else. */
    internal fun isFirstHut(building: Building) = isBuildersHut(building) && !building.isInUse && payingHut(colonyOf(building)) == null

    private fun isBuildersHut(building: Building) = building.type == Blueprints.BUILDERS_HUT.name

    /** Whether the builder has something to do there: it goes up, it is mended, or it is taken down, see [takeDown]. */
    fun isUnfinished(building: Building) = building.state != BuildingState.FINISHED && (building.state != BuildingState.TAKEN_DOWN || building.id in jobs)

    /** Goes on with every stored building that is not finished. Once, at the start of the plugin. */
    fun resume() {
        colonies.all().forEach { colony ->
            inTurn(colony).forEach { resume(it, colony) }
            orders.look(colony)
        }
        plugin.server.scheduler.runTaskTimer(plugin, Runnable(::storeWritten), 1, 1)
        plugin.server.scheduler.runTaskTimer(plugin, Runnable(missing::tick), 1, 1)
        plugin.server.scheduler.runTaskTimer(plugin, Runnable {
            colonies.all().forEach {
                roadworks.look(it)
                orders.look(it)
            }
        }, 1, LOOK_TICKS)
        loads.start()
    }

    private fun storeWritten() {
        forgetLeft()
        roadworks.tick()
        if (unwritten.isEmpty()) return
        // Each tick is looked at: while saving is off or the world is not loaded the server writes nothing, so that does not count.
        unwritten.replaceAll { building, ticks -> if (worldOf(building)?.isAutoSave == true) ticks - 1 else ticks }
        val written = unwritten.filterValues { it <= 0 }.keys
        written.forEach(colonies::storeFinished)
        unwritten -= written
    }

    private fun forgetLeft() {
        if (leaving.isEmpty()) return
        leaving.replaceAll { building, ticks -> if (worldOf(building)?.isAutoSave == true) ticks - 1 else ticks }
        for (building in leaving.filterValues { it <= 0 }.keys) {
            // Tried again when it fails, and nothing else may happen to it meanwhile.
            leaving[building] = Long.MAX_VALUE
            colonies.remove(building) { result ->
                if (result == StoreResult.FAILED) {
                    leaving[building] = ticksUntilWritten()
                    return@remove
                }
                leaving -= building
                worldOf(building)?.let { Groundwork.forget(it, building.id); it.persistentDataContainer.remove(goingUp(building)); it.persistentDataContainer.remove(higherAt(building)) }
                holdBack(building, false)
                if (result == StoreResult.STORED) plugin.logger.info("The place of the ${building.type} ${building.id} at ${building.corner} is free again")
            }
        }
    }

    private fun isLeft(building: Building) = leaving.keys.any { it.id == building.id }

    /** In the data of the world while a place is taken down that was going up to a next level: then blocks of the levels below may be there too. */
    private fun goingUp(building: Building) = NamespacedKey("graycolonycraft", "called_off_${building.id}")

    /**
     * In the data of the world when an upgrade was cancelled at this place: the level to which it was going up, and the cells in which blocks of that one stand.
     * What the owner puts into other cells later is his.
     */
    private fun higherAt(building: Building) = building.corner.run { NamespacedKey("graycolonycraft", "cancelled_${x}_${y}_$z") }

    /** The upgrade of [building] to its level ends here. */
    private fun rememberHigher(building: Building) {
        val world = worldOf(building) ?: return
        val lower = Blueprints.of(building.type, building.level - 1, building.style) ?: return
        val cells = building.blueprint?.parts.orEmpty().filter { (cell, part) -> world.blockAt(building.site.at(cell)).run { isOf(part) && !isOf(lower.parts[cell]) } }.keys
        world.persistentDataContainer.set(higherAt(building), PersistentDataType.INTEGER_ARRAY, (listOf(building.level) + cells.flatMap { listOf(it.x, it.y, it.z) }).toIntArray())
    }

    /** What [rememberHigher] has written, when [building] still has the level below. */
    private fun higherIn(building: Building): OtherLevel? {
        val numbers = worldOf(building)?.persistentDataContainer?.get(higherAt(building), PersistentDataType.INTEGER_ARRAY)?.toList() ?: return null
        val design = numbers.firstOrNull()?.takeIf { it == building.level + 1 }?.let { Blueprints.of(building.type, it, building.style) } ?: return null
        return OtherLevel(design, numbers.drop(1).chunked(3).filter { it.size == 3 }.mapTo(HashSet()) { (x, y, z) -> Cell(x, y, z) })
    }

    /** In the data of the world for as long as an old place has to stay, because the new one was damaged when it took over. */
    private fun heldBack(building: Building) = NamespacedKey("graycolonycraft", "held_back_${building.id}")

    internal fun isHeldBack(building: Building): Boolean = worldOf(building)?.persistentDataContainer?.has(heldBack(building)) == true

    internal fun holdBack(building: Building, yes: Boolean) {
        val data = worldOf(building)?.persistentDataContainer ?: return
        if (yes) data.set(heldBack(building), PersistentDataType.BYTE, 1) else data.remove(heldBack(building))
    }

    /** A builder takes away what stands at [building], after all that is ordered already. Its place must be loaded. Call it as often as you like. */
    internal fun takeDown(building: Building) {
        if (building.id in jobs || building.id in rising || isLeft(building)) return
        val colony = colonyOf(building)
        val blueprint = building.blueprint ?: return
        jobs[building.id] = newJob(building, colony, blueprint).also { it.start() }
        orders.look(colony)
        plugin.logger.info("${name(building, colony)} is taken down")
    }

    private fun takingDown(building: Building, blueprint: Blueprint): TakingDown {
        val wasGoingUp = worldOf(building)?.persistentDataContainer?.has(goingUp(building)) == true
        val lower = if (wasGoingUp) listOfNotNull(Blueprints.of(building.type, building.level - 1, building.style)) else emptyList()
        return TakingDown(building.site, blueprint, lower.map { OtherLevel(it) } + listOfNotNull(higherIn(building))) { block, work ->
            unmark(block)
            coreGoing = block
            try {
                work()
            } finally {
                coreGoing = null
                if (block.isOf(blueprint.core!!.parts.values.first())) BuildingItem.markBlock(block, blueprint)
            }
        }
    }

    /** The builder is not at the place [building] any more. What still stands there are ordinary blocks, and nobody's building. */
    private fun leavePlace(building: Building) {
        jobs.remove(building.id)?.stop()
        idle.remove(building.id)
        val core = coreOf(building)
        worldOf(building)?.let { world -> core?.let(world::blockAt) }?.takeIf { BuildingItem.blueprintOf(it) != null }?.let(::unmark)
        leaving[building] = ticksUntilWritten()
        orders.look(colonyOf(building))
    }

    /**
     * The move to the new place [building] ends, and the building stays where it is. What stands at the new place is taken down, and what lies there
     * goes to the building. The answer is the reason when that cannot be done, otherwise null.
     */
    internal fun callOff(building: Building): String? {
        val colony = colonyOf(building)
        val now = colonies.buildingsOf(colony).find { it.id == building.id && it.replaces != null } ?: return "Nothing is moving there any more."
        if (now.state == BuildingState.TAKEN_DOWN) return leaveRest(now, colony)
        if (now.id in rising) return "An order for the ${title(now)} is just being saved. Please try again."
        val title = title(now)
        val moving = colonies.buildingsOf(colony).find { it.id == now.replaces }?.let(::title) ?: title
        val off = now.copy(state = BuildingState.TAKEN_DOWN, orderedAt = timeOfOrder())
        rising[now.id] = off
        val wasAtWork = jobs.remove(now.id)?.also { it.stop() } != null
        val waiting = unwritten.filterKeys { it.id == now.id }
        unwritten -= waiting.keys
        if (now.isUpgraded) {
            worldOf(now)?.let {
                it.persistentDataContainer.set(goingUp(now), PersistentDataType.BYTE, 1)
                // On the disk before the database knows of it, or after a crash the blocks of the level below would stay. By itself it does nothing.
                it.save(true)
            }
        }
        colonies.replace(off) { result ->
            rising -= now.id
            if (result == StoreResult.STORED) {
                idle.remove(now.id)
                worldOf(now)?.let { Groundwork.forget(it, now.id) }
                plugin.logger.info("${name(off, colony)}: its owner called the move off")
                tell(colony, "The $moving stays where it is: you called its move off. The builder takes down what stands at the new place, and brings the blocks back.", NamedTextColor.RED)
                return@replace
            }
            worldOf(now)?.persistentDataContainer?.remove(goingUp(now))
            unwritten += waiting
            if (wasAtWork) now.blueprint?.let { jobs[now.id] = newJob(now, colony, it).also(BuildJob::start) }
            orders.look(colony)
            tell(colony, if (result == StoreResult.FAILED) "This could not be saved, so the $title goes on. Please try again later." else DATABASE_OFF, NamedTextColor.RED)
        }
        orders.look(colony)
        return null
    }

    private fun leaveRest(building: Building, colony: Colony): String? {
        val title = title(building)
        if (isLeft(building)) return "Nobody works at the $title any more."
        val blueprint = building.blueprint
        if (building.id !in jobs && !isHeldBack(building) || blueprint == null || worldOf(building)?.hasLoaded(building.site, blueprint) != true) {
            return "The place of the $title is not loaded. Please go there and try again."
        }
        leavePlace(building)
        plugin.logger.info("${name(building, colony)} stays as it is: its owner wants no more of it taken down")
        val until = leaving.getValue(building) / (20 * 60) + 1
        tell(colony, "Nothing more is taken down there. What still stands are ordinary blocks now, and they are yours, with what is in the chests. " +
            "If the server stops in the next $until minutes, the work goes on; then cancel it again.", NamedTextColor.RED)
        return null
    }

    private fun watchAgain(world: World) {
        val lost = Groundwork.watchAgain(world)
        jobs.values.forEach { it.readGroundAgain(world) }
        if (lost > 0) plugin.logger.warning("The world ${world.name} has gone on without this plugin. Buildings whose ground is not cleared any further: $lost")
    }

    /** Something came to [block]. A building that nobody works on has its list in the world only. */
    private fun cameIn(block: Block) {
        jobs.values.forEach { it.groundChanged(block) }
        val world = block.world
        Groundwork.idsIn(world).filter { it !in jobs }.forEach { id ->
            Groundwork.readFrom(world, id)?.takeIf { it.cameIn(block) }?.writeTo(world, id)
        }
    }

    private fun worldOf(building: Building) = plugin.server.worlds.find { it.key.toString() == building.corner.world }

    private fun resume(building: Building, colony: Colony) {
        val blueprint = building.blueprint
            ?: return leave(building, colony, "this version of the plugin does not know this type of building")
        if (if (building.isRoad) !roadworks.isOnLand(building) else outsideClaim(building.site, blueprint, colony) != null) {
            return leave(building, colony, "its place is no longer inside your claim")
        }
        jobs[building.id] = newJob(building, colony, blueprint).also { it.start() }
        plugin.logger.info("${name(building, colony)} goes on")
    }

    /** The work at a road goes on at [building], which is the next part of it. With [stocked] the same builder comes from the part before. */
    internal fun goOn(building: Building, stocked: Boolean) {
        val colony = colonyOf(building)
        idle.remove(building.id)
        jobs.remove(building.id)?.stop()
        if (!roadworks.isOnLand(building)) return leave(building, colony, "its place is no longer inside your claim")
        jobs[building.id] = newJob(building, colony, building.own!!, stocked).also { it.start() }
    }

    /** Nobody works there any more. */
    internal fun dropJob(id: UUID) {
        jobs.remove(id)?.stop()
        idle.remove(id)
    }

    private fun leave(building: Building, colony: Colony, reason: String) {
        idle[building.id] = reason
        plugin.logger.warning("${name(building, colony)} does not go on. The owner was told: $reason")
    }

    /**
     * Stores a new building at [site], in the world of [owner], and starts to build it. Then [started] hears of it. Or nothing is
     * built and [refused] hears why. Both on the server thread, at once or later; neither when it is cancelled before.
     * It keeps the style of [blueprint] over all its levels. When [blueprint] has a core, this puts it down and takes the item for it from
     * [owner]. If storing fails, it stays there: the block is the item in another form.
     */
    fun start(
        owner: Player,
        colony: Colony,
        blueprint: Blueprint,
        site: Site,
        refused: (String) -> Unit,
        started: (BuildJob) -> Unit,
    ) = start(owner, colony, blueprint, site, null, refused, started = started)

    /** The same for who has seen in [shown] what of his the builder takes down. When that is more by now, nothing is built. */
    internal fun start(
        owner: Player,
        colony: Colony,
        blueprint: Blueprint,
        site: Site,
        shown: Groundwork?,
        refused: (String) -> Unit,
        /** This building is to move there: the builder puts the core down too, and it costs nothing. Its old one goes at the end. */
        moves: Building? = null,
        started: (BuildJob) -> Unit,
    ) {
        val (refusal, ground) = look(owner.world, site, blueprint, colony, moves)
        if (refusal != null) return refused(refusal)
        if (!ground.isWithin(shown)) return refused("Something stands here now that may be yours. Look again at what will be taken down.")
        val now = timeOfOrder()
        val building = Building(
            id = UUID.randomUUID(),
            colony = colony.id,
            type = blueprint.name,
            level = 1,
            corner = site.corner,
            look = site.look,
            state = BuildingState.UNDER_CONSTRUCTION,
            createdAt = now,
            style = blueprint.style,
            replaces = moves?.id,
        )
        // Before the job looks for it.
        ground.clear.keys.forEach { PlacedGround.confirm(owner.world.blockAt(it)) }
        if (!ground.isEmpty) ground.writeTo(owner.world, building.id)
        val job = newJob(building, colony, blueprint)
        job.prepare(owner.world)
        if (blueprint.core != null && moves == null) {
            OwnWork.of(colony.id) { owner.world.putCoreDown(site, blueprint, owner) }?.let {
                job.stop()
                Groundwork.forget(owner.world, building.id)
                return refused(it)
            }
            // Before anybody else can remember the chest: after a crash the player must not have the item as well.
            owner.saveData()
        }
        // The database must not have a building whose list is lost in a crash.
        if (!ground.isEmpty) owner.world.save()
        jobs[building.id] = job
        colonies.add(building) { result ->
            when (result) {
                StoreResult.STORED -> {
                    orders.look(colony)
                    if (job.start()) started(job)
                }
                else -> {
                    job.stop()
                    jobs.remove(building.id)
                    Groundwork.forget(owner.world, building.id)
                    // When it was cancelled, the end of that tells the owner.
                    if (building.id !in cancelled) {
                        refused(
                            if (result == StoreResult.FAILED) {
                                "The ${blueprint.title} could not be saved, so nothing is built. Please try again later." +
                                    (if (moves == null) howToGetBack(blueprint) else "")
                            } else {
                                // Nobody knows whether it is in the database.
                                DATABASE_OFF + (blueprint.core?.takeIf { moves == null }?.let { " " + staysShut(it.item) } ?: "")
                            },
                        )
                    }
                }
            }
        }
    }

    /**
     * Puts down a [blueprint] that is no more than its core, see [Blueprint.isOwnersBox]: it is finished at once, and nobody builds it. It takes the item for it from
     * [owner]. [refused] hears why not, and then nothing has changed, or the block stays there and is the item in another form. Else [done] hears of it when it is stored.
     */
    internal fun putDown(owner: Player, colony: Colony, blueprint: Blueprint, site: Site, refused: (String) -> Unit, done: (Building) -> Unit) {
        require(blueprint.isOwnersBox) { blueprint.name }
        refusal(owner.world, site, blueprint, colony)?.let { return refused(it) }
        OwnWork.of(colony.id) { owner.world.putCoreDown(site, blueprint, owner) }?.let { return refused(it) }
        // The player first, as for every building: after a crash he must not have the item as well. Then the block, before the database has the building: in between lie
        // only the two saves of this very tick, and a crash right there takes the item.
        owner.saveData()
        owner.world.save()
        val building = Building(UUID.randomUUID(), colony.id, blueprint.name, 1, site.corner, site.look, BuildingState.FINISHED, timeOfOrder(), blueprint.style)
        colonies.add(building) { result ->
            when (result) {
                StoreResult.STORED -> {
                    plugin.logger.info("${name(building, colony)} is there")
                    done(building)
                }
                StoreResult.FAILED -> refused("The ${blueprint.title} could not be saved, so it does not work. Please try again later.${howToGetBack(blueprint)}")
                else -> refused("$DATABASE_OFF ${staysShut(blueprint.core!!.item)}")
            }
        }
    }

    /** Why the finished [building] in [world] cannot go one level up now, or null when it can. It changes nothing. */
    fun upgradeRefusal(world: World, building: Building): String? {
        val colony = colonyOf(building)
        val title = title(building)
        val now = colonies.buildingsOf(colony).find { it.id == building.id } ?: return "The $title is no longer there."
        if (!knowsAll()) return DATABASE_OFF
        if (now.state == BuildingState.UNDER_REPAIR) return "The $title is being repaired."
        if (isUnfinished(now) || now.id in rising) return "The $title is not finished."
        if (colonies.otherPlaceOf(now)?.let { it.state != BuildingState.TAKEN_DOWN } == true) return "The $title is moving. It can be upgraded at its new place."
        val higher = Blueprints.of(now.type, now.level + 1, now.style) ?: return "The $title already has the highest level."
        val lower = now.blueprint ?: return "This version of the plugin does not know the level of the $title."
        if (world.key.toString() != now.corner.world) return "The $title is in another world."
        if (now.corner.y + higher.height > world.maxHeight) return "There is no room for a higher $title below the top of the world."
        if (!world.hasLoaded(now.site, higher)) return "The place of the $title is not loaded. Please go there and try again."
        otherIn(higher, now.site, colony, now)?.let { return "There is no room for a higher $title: the place of the ${title(it)} is in the way." }
        // All of them at once, so that the owner does not have to come back for each.
        val inTheWay = higher.parts.entries.map { (cell, part) -> Triple(world.blockAt(now.site.at(cell)), part, lower.parts[cell]) }
            .filter { (block, part, old) -> !block.isFree() && !block.isOf(part) && !block.isOf(old) }.map { (block) -> block.describe() }
        if (inTheWay.size == 1) return "There is no room for a higher $title: ${inTheWay[0]} is in the way."
        if (inTheWay.isNotEmpty()) {
            val more = if (inTheWay.size > SHOWN) " and ${inTheWay.size - SHOWN} more" else ""
            return "There is no room for a higher $title: ${inTheWay.size} blocks are in the way: ${inTheWay.take(SHOWN).joinToString("; ")}$more."
        }
        return liquidBeside(world, now.site, higher)?.let { "The $title cannot be upgraded right beside water or lava: ${it.describe()} is too close." }
    }

    /**
     * Stores that [building], which is finished, goes one level up, and starts the work. The builder takes it after all that is
     * ordered already. [refused] and [started] as in [start].
     */
    fun upgrade(world: World, building: Building, refused: (String) -> Unit, started: (BuildJob) -> Unit) {
        upgradeRefusal(world, building)?.let { return refused(it) }
        val colony = colonyOf(building)
        val now = colonies.buildingsOf(colony).single { it.id == building.id }
        order(world, now, now.copy(level = now.level + 1, state = BuildingState.UNDER_CONSTRUCTION, orderedAt = timeOfOrder()), colony, "built", refused, started)
    }

    /** Why nothing of the finished [building] in [world] can be mended now, or null when it can. It changes nothing. */
    fun repairRefusal(world: World, building: Building): String? {
        val title = title(building)
        val now = colonies.buildingsOf(colonyOf(building)).find { it.id == building.id } ?: return "The $title is no longer there."
        if (!knowsAll()) return DATABASE_OFF
        if (now.state == BuildingState.UNDER_REPAIR) return "The $title is already being repaired."
        if (isUnfinished(now) || now.id in rising) return "The $title is not finished."
        // After a crash the world may be older than what was built. A repair leaves what is not a gap, so pieces of the level below would stay for good.
        unwritten.entries.find { (it, _) -> it.id == now.id && it.state == BuildingState.UNDER_CONSTRUCTION }?.let { (_, ticks) ->
            return "The builder was at the $title just now, and the server has not saved that yet. Please try again in ${ticks / (20 * 60) + 1} minutes."
        }
        val blueprint = now.blueprint ?: return "This version of the plugin does not know the level of the $title."
        // It would be free, and give its blocks away again and again.
        if (blueprint.core == null) return "The $title is from an older version of the plugin, and cannot be repaired."
        if (world.key.toString() != now.corner.world) return "The $title is in another world."
        if (!world.hasLoaded(now.site, blueprint)) return "The place of the $title is not loaded. Please go there and try again."
        return if (world.stepsLeft(now.site, blueprint, isRepair = true).isEmpty()) "Nothing is missing at the $title." else null
    }

    /**
     * Stores that [building], which is finished, is mended, and starts the work. The builder takes it after what it is at, see [timeOfRepair]. It stays
     * in use, and keeps its level whatever comes. [refused] and [started] as in [start].
     */
    fun repair(world: World, building: Building, refused: (String) -> Unit, started: (BuildJob) -> Unit) {
        repairRefusal(world, building)?.let { return refused(it) }
        val colony = colonyOf(building)
        val now = colonies.buildingsOf(colony).single { it.id == building.id }
        order(world, now, now.copy(state = BuildingState.UNDER_REPAIR, orderedAt = timeOfRepair(colony)), colony, "repaired", refused, started)
    }

    /** The finished building [now] becomes the unfinished [ordered], when that is stored. */
    private fun order(
        world: World, now: Building, ordered: Building, colony: Colony, done: String, refused: (String) -> Unit, started: (BuildJob) -> Unit,
    ) {
        rising[now.id] = ordered
        // That it was finished as it is now must not be stored after this.
        val waiting = unwritten.filterKeys { it.id == now.id }
        unwritten -= waiting.keys
        colonies.replace(ordered) { result ->
            rising -= now.id
            if (result == StoreResult.STORED) {
                val job = newJob(ordered, colony, ordered.blueprint!!)
                if (world.hasLoaded(ordered.site, job.blueprint)) job.prepare(world)
                jobs[ordered.id] = job
                orders.look(colony)
                if (job.start()) started(job)
            } else {
                unwritten += waiting
                refused(if (result == StoreResult.FAILED) "This could not be saved, so nothing is $done. Please try again later." else DATABASE_OFF)
            }
        }
    }

    /**
     * Ends the work on the [current] building and forgets it; for one that goes up or is mended see [stayAsItIs].
     * When that is stored the owner is told. Every block stays, the core
     * with its contents too: nothing moves between the world and a player, which the server saves at different times. The answer
     * is the reason when nothing can be cancelled, otherwise null.
     */
    fun cancel(colony: Colony): String? = cancel(colony, null, colony.owner)

    /**
     * When a builder may have gone to another building a moment ago, the player [by] has to say which one: [number] is that of the last list that he has read.
     * So nothing else is ever cancelled because a building was left or finished meanwhile. The answer is the list when it takes one.
     */
    internal fun cancel(colony: Colony, number: Int?, by: UUID): String? {
        // A new place that is finished but has not taken over is no order any more, and can still be given up.
        val ready = colonies.buildingsOf(colony).filter { it.replaces != null && it.state == BuildingState.FINISHED }.map { Order(it, null) }
        val all = (orders.of(colony) + ready).ifEmpty { return "Nothing is being built in your colony." }
        val building = if (number == null) {
            if (all.size > 1 && !orders.isByTheList(colony)) return list(colony, all, by)
            // One that is just being cancelled, or could not be, is at nobody's any more. It is still the first: nobody ends the next one by asking twice.
            inTurn(colony).firstOrNull() ?: all.first().building
        } else {
            val shown = listed[colony.id to by] ?: return list(colony, all, by)
            all.find { it.building.id == shown.getOrNull(number - 1) }?.building ?: return "There is no number $number any more, so nothing was cancelled. ${list(colony, all, by)}"
        }
        if (building.isRoad) return roadworks.cancel(building, by)
        if (building.replaces != null) return callOff(building)
        if (building.isInUse) {
            stayAsItIs(building, colony, by)
            orders.look(colony)
            return null
        }
        val title = title(building)
        // The first one answers.
        if (!cancelled.add(building.id)) return null
        val job = jobs.remove(building.id)
        job?.stop()
        if (isBuildersHut(building) && payingHut(colony) == null) loads.leave(colony, building)
        colonies.remove(building) { result ->
            cancelled -= building.id
            // Read only now: when the order came from inside the event of a step, that step has counted since.
            val done = job?.done
            val stopped = "stopped" + if (done == null) "" else " after $done of ${job.blueprint.steps.size} steps"
            val rest = if (done == 0) "" else " The blocks that are already placed stay there."
            if (result == StoreResult.STORED) {
                idle.remove(building.id)
                worldOf(building)?.let { Groundwork.forget(it, building.id) }
                plugin.logger.info("${name(building, colony)} $stopped: it was cancelled")
                val back = Blueprints.all[building.type]?.let(::howToGetBack).orEmpty()
                tell(colony, "Building the $title $stopped: it was cancelled.$rest$back", NamedTextColor.RED, by)
            } else if (result == StoreResult.SWITCHED_OFF) {
                // Nobody knows whether it is in the database: the removal may have taken effect, or the order may not.
                idle[building.id] = "it was cancelled, but the colony database cannot be used"
                plugin.logger.warning("${name(building, colony)} $stopped, but may go on after the next start")
                val message = "Building the $title $stopped, but the colony database cannot be used: it may go on after " +
                    "the next server restart. Please tell an administrator.$rest"
                tell(colony, message, NamedTextColor.RED, by)
            } else {
                idle[building.id] = "it was cancelled, but that could not be saved"
                plugin.logger.warning("${name(building, colony)} $stopped, but goes on after the next start")
                val message = "Building the $title $stopped, but that could not be saved: it goes on after the next " +
                    "server restart. Cancel it again to end it for good.$rest"
                tell(colony, message, NamedTextColor.RED, by)
            }
        }
        orders.look(colony)
        return null
    }

    /** What a player has read last, by the ids of the colony and of him: the ids of the buildings. */
    private val listed = HashMap<Pair<UUID, UUID>, List<UUID>>()

    private fun list(colony: Colony, all: List<Order>, by: UUID): String {
        listed[colony.id to by] = all.map { it.building.id }
        val lines = all.mapIndexed { i, (building, post) -> "${i + 1}: ${title(building)}" + post?.worker?.let { " (${it.name} is there)" }.orEmpty() }
        return "Type /colony build cancel and the number of the building: ${lines.inOneList()}."
    }

    /**
     * The upgrade of [building] ends, and it has the level below again, or its repair, and it keeps its own. The blocks stay as they are by now. Of an
     * upgrade the database hears only when these are on the disk, see [unwritten]: until then the next start goes on with the work, so that no hole
     * stays. Of a repair it hears at once: a hole that a crash brings back is damage again, and the owner has ended the order.
     */
    private fun stayAsItIs(building: Building, colony: Colony, by: UUID) {
        jobs.remove(building.id)?.stop()
        idle.remove(building.id)
        val now = if (building.isUpgraded) building.copy(level = building.level - 1) else building
        if (building.isUpgraded) rememberHigher(building)
        colonies.finish(now)
        val (work, doing) = if (building.isUpgraded) "upgrade" to "Building" else "repair" to "Repairing"
        plugin.logger.info("${name(building, colony)} stays at level ${now.level}: the $work was cancelled")
        val message = "$doing the ${title(building)} stopped: it was cancelled. The blocks that are already placed stay there. It stays at level ${now.level}."
        // Also for a repair, and before its answer: an order that comes in between takes it out, see [order], so nothing old is stored after that.
        unwritten[now] = ticksUntilWritten()
        fun tellIt() {
            val until = unwritten[now]?.let { " If the server stops in the next ${it / (20 * 60) + 1} minutes, the work goes on; then cancel it again." }
            tell(colony, message + until.orEmpty(), NamedTextColor.RED, by)
        }
        if (building.isUpgraded) return tellIt()
        colonies.replace(now.copy(state = BuildingState.FINISHED)) {
            if (it == StoreResult.STORED) unwritten -= now
            tellIt()
        }
    }

    /** A changed chunk is written when its last writing is one interval ago. Twice that, to be on the safe side. */
    internal fun ticksUntilWritten() = 2L * autosaveTicks() + QUEUE_TICKS

    /** Where the block is that [building] began with. Null when it began with none, or nobody knows its type. */
    fun coreOf(building: Building): BlockPosition? =
        Blueprints.all[building.type]?.core?.let { building.site.at(it.cell) }

    /** The building that [block] is the core of. */
    fun withCore(block: Block): Building? {
        if (block == coreGoing || !BuildingItem.couldBeCore(block)) return null
        val place = BlockPosition(block.world.key.toString(), block.x, block.y, block.z)
        return colonies.all().flatMap(colonies::buildingsOf).find { coreOf(it) == place && !isLeft(it) }
    }

    /**
     * What the unfinished [building] in [world] still needs and what of it is in the chest that pays, as it is now. Null when nobody can
     * tell, because its place is not loaded.
     */
    internal fun needs(world: World, building: Building): List<Need>? {
        val blueprint = building.blueprint ?: return null
        if (!world.hasLoaded(building.site, blueprint)) return null
        val colony = colonyOf(building)
        val post = orders.holderOf(building, colony) ?: orders.manned(colony).first()
        val store = (payerOf(world, building, post) as? Supply.From)?.store
        val hands = loads.of(world, post)
        return withDirt(needsOf((if (building.state == BuildingState.TAKEN_DOWN) nothingMissing(world, building) else missing.anew(world, building)).items, store, hands), dirtFor(world, building), store, hands)
    }

    /**
     * The item of each step that the builder has still to do at [building], without the core: the one answer for who pays, carries, brings, makes and
     * keeps material. In a repair that is not what the owner has put something else for. Its place must be loaded. Of a building that waits for the
     * builder it may be some seconds old, see [MissingCounts].
     */
    internal fun missingItems(world: World, building: Building): List<String> = stillMissing(world, building).items

    /** The same, counted. For many buildings give the [turn] of their colony. With [takes] what the builder is at is counted at this moment. */
    internal fun stillMissing(
        world: World, building: Building, turn: List<Building> = inTurn(colonyOf(building)), takes: Boolean = false,
    ): StillMissing = if (building.state == BuildingState.TAKEN_DOWN) nothingMissing(world, building) else missing.of(world, building, turn, takes)

    /** Where something is taken down nothing is put there. */
    private fun nothingMissing(world: World, building: Building) = StillMissing(building, world, emptyList(), 0, plugin.server.currentTick, waited = false)

    /** How much dirt the ground of [building] still needs, besides what is dug up there. */
    internal fun dirtFor(world: World, building: Building): Int = jobs[building.id].let { if (it != null) it.dirtNeeded(world) else Groundwork.readFrom(world, building.id)?.dirtNeeded ?: 0 }

    /** The unfinished building that is paid out of the chest at [block]: what the builder of that hut is at, else the first one in turn. Null: none. */
    fun paidFrom(block: Block): Building? {
        val hut = withCore(block)?.takeIf(::isBuildersHut) ?: return null
        val colony = colonyOf(hut)
        val post = orders.postsOf(colony).find { it.hut?.id == hut.id }
        if (post != null) orders.heldBy(post)?.takeIf { it.isPaid }?.let { return it }
        return inTurn(colony).find { it.id == hut.id || post != null && it.isPaid }
    }

    fun colonyOf(building: Building): Colony = colonies.all().single { it.id == building.colony }

    /** The oldest one in use, also while it is mended or its next level is ordered: what was ordered before that is still to be paid. */
    private fun payingHut(colony: Colony) = colonies.buildingsOf(colony).find { isBuildersHut(it) && it.isInUse }

    /** What pays for the next step of [building]. Nothing does while no builder is at it: this is what keeps two away from one building. */
    private fun supplyOf(world: World, building: Building): Supply {
        val colony = colonyOf(building)
        val turn = inTurn(colony)
        val post = orders.holderOf(building, colony) ?: return Supply.None(whyNobodyIsAt(building, colony, turn))
        // No step is put down or taken away without asking here before.
        missing.worksAt(building)
        return payerOf(world, building, post)
    }

    private fun whyNobodyIsAt(building: Building, colony: Colony, turn: List<Building>): String {
        val others = orders.of(colony, turn).filter { it.post != null && it.building.id != building.id }.map { named(it.building) }
        val now = if (others.size > 1) "the builders are building ${others.inOneList()}" else "the builder is building ${others.firstOrNull() ?: "something else"}"
        // In the order of the list he would not be there yet anyway.
        if (!orders.wasLeft(building) || orders.wasPassedOver(building) && turn.takeWhile { it.id != building.id }.any { orders.holderOf(it, colony) != null }) return "$now first"
        // No more than the first one by its name: each new text is a message to the owner.
        val lacks = orders.leftFor(building).let { all -> all.firstOrNull()?.let { " for lack of ${manyOf(it.key.key)}" + if (all.size > 1) " and more" else "" } }.orEmpty()
        return "it could not go on$lacks, and meanwhile $now"
    }

    /** What the builder of [post] lacks for the next steps of [building], see [Orders]. */
    private fun lacking(post: BuildPost, building: Building): Set<Material>? {
        val world = worldOf(building) ?: return null
        val blueprint = building.blueprint ?: return null
        if (colonies.runnerOf(post.colony, plugin.server) == null || !world.hasLoaded(building.site, blueprint)) return null
        val store = when (val from = payerOf(world, building, post)) {
            is Supply.None -> return null
            is Supply.Free -> return emptySet()
            is Supply.From -> from.store
        }
        if (jobs[building.id]?.clearsGround(world) == true) return emptySet()
        val dirt = minOf(dirtFor(world, building), Orders.AHEAD)
        val next = (List(dirt) { "dirt" } + missingItems(world, building)).take(Orders.AHEAD)
        val hands = loads.of(world, post)
        return next.groupingBy { it }.eachCount().filter { (item, count) -> hands.count(plain(item).type).let { it < count && it + store.count(item) < count } }
            .mapTo(LinkedHashSet()) { (item, _) -> plain(item).type }
    }

    /** All that [building] still needs, its dirt too. Null: its place is not loaded. */
    private fun neededAt(building: Building): Map<Material, Int>? {
        val world = worldOf(building) ?: return null
        if (!building.isPaid || building.blueprint?.let { world.hasLoaded(building.site, it) } != true) return null
        val steps = stillMissing(world, building).byType
        val dirt = dirtFor(world, building)
        return if (dirt == 0) steps else steps + (Material.DIRT to dirt + (steps[Material.DIRT] ?: 0))
    }

    /** What pays for [building], which is in [world], when the builder of [post] is at it. It loads nothing but the chest of the building itself. */
    private fun payerOf(world: World, building: Building, post: BuildPost): Supply {
        if (!building.isPaid) return Supply.Free
        if (isFirstHut(building) || building.id == post.hut?.id) return from(building, stores.of(world, building, name = "its chest")!!, building, post)
        val colony = colonyOf(building)
        val hut = post.hut ?: payingHut(colony) ?: return Supply.None(
            colonies.buildingsOf(colony).find(::isBuildersHut)?.let {
                "the Builder's Hut is not finished" + (idle[it.id]?.let { why -> ": $why" } ?: "")
            } ?: "this needs a finished Builder's Hut, and there is none. Craft one from a chest with eight planks around it, and use it in your claim",
        )
        val store = stores.of(world, hut)!!
        return store.whyNot?.let(Supply::None) ?: from(hut, store, building, post)
    }

    /**
     * Out of the [store] of [hut], for [building]. What is not in the hut itself a courier may bring there, but not what lies in another Builder's Hut: that the
     * builder fetches himself. What orders before this one need stays there, see [Orders.keptFrom].
     */
    private fun from(hut: Building, store: Store, building: Building, post: BuildPost): Supply.From {
        val shared = SharedStore(store, { it.building.id != hut.id && hasBuilder(it.building) }) { orders.keptFrom(post, building) }
        return Supply.From(shared, isKept = { store.count(it) > 0 }, givesUp = { orders.givenUpBy(post, building) }) { place, item ->
            if (place == null) store.count(item) == 0 && stores.carrier.brings(hut, item, 1)
            else !isBuildersHut(place.building) && stores.carrier.brings(hut, item, 1)
        }
    }

    fun title(building: Building): String = colonies.titleOf(building)

    /** In the middle of a sentence: "the Sawmill", but "Road 2". */
    internal fun named(building: Building): String = if (building.isRoad) title(building) else "the ${title(building)}"

    /** One line for the owner: what it is, where it stands and how far it is. */
    fun describe(building: Building): String {
        val place = middleOf(building)
        return "${title(building)}${if (building.isRoad) "" else ", level ${building.level}"}, at ${place.x}, ${place.y}, ${place.z} in ${place.world}: ${state(building)}"
    }

    private fun middleOf(building: Building) = building.design?.let(building.site::middle) ?: building.corner

    /** How far [building] is, and what it waits for. */
    fun state(building: Building): String {
        val job = jobs[building.id]
        return when (building.state) {
            BuildingState.TAKEN_DOWN -> if (isLeft(building)) "nobody works there any more, and the server saves that" else if (isHeldBack(building)) "stays until the damage at the new place is repaired" else "being taken down" +
                (job?.done?.let { ", $it of ${job.down!!.steps.size} steps" } ?: "") + ((job?.waiting ?: idle[building.id])?.let { ", waits: $it" } ?: "")
            BuildingState.FINISHED -> if (building.replaces != null) "finished" + whyNotMoved(building)?.let { ", waits: $it" }.orEmpty() else "finished" +
                ((workIn(building) ?: if (isBuildersHut(building)) orders.postsOf(colonyOf(building)).find { it.hut?.id == building.id }?.let(loads::stateOf) else null)?.let { ", $it" } ?: "")
            BuildingState.UNDER_CONSTRUCTION, BuildingState.UNDER_REPAIR ->
                (if (building.state == BuildingState.UNDER_REPAIR) "under repair" else "under construction") +
                (job?.done?.let { ", $it of ${job.blueprint.steps.size} steps" } ?: "") +
                (builderOf(building)?.let { ", ${it.name} builds it" } ?: "") +
                (job?.doing?.let { ", the builder $it" } ?: "") +
                ((job?.waiting ?: idle[building.id])?.let { ", waits: $it" } ?: "") +
                // While it goes up or is mended, who works there goes on.
                (workIn(building)?.takeIf { building.isInUse }?.let { ". Meanwhile $it" } ?: "")
        }
    }

    /**
     * Leaves every building as it is. For the end of the plugin; the next start goes on. Also with those in [unwritten]: the
     * server writes the worlds only after it has stopped the plugins, and may be killed before that is done.
     */
    fun close() {
        if (jobs.isNotEmpty()) plugin.logger.info("Buildings that go on after the next start: ${jobs.size}")
        jobs.values.forEach { it.stop() }
        jobs.values.forEach { it.saveGround() }
        plugin.server.worlds.forEach(Groundwork::watched)
        HandlerList.unregisterAll(watch)
        HandlerList.unregisterAll(missing)
        jobs.clear()
        loads.close()
    }

    private fun newJob(building: Building, colony: Colony, blueprint: Blueprint, stocked: Boolean = false) = BuildJob(
        plugin, Runs(colony.id, { colonies.runnerOf(colony, plugin.server) }, { colonies.tell(colony, plugin.server, it) }), blueprint, building.site, { supplyOf(it, building) },
        { world, site, design -> builderOf(world, site, design, orders.holderOf(building, colony) ?: orders.manned(colony).first()) },
        waits = { reason ->
            plugin.logger.info("${name(building, colony)} waits. The owner was told: $reason")
            tell(colony, "${named(building).replaceFirstChar(Char::uppercase)} waits: $reason. Work goes on by itself as soon as possible.", NamedTextColor.YELLOW)
        },
        finished = finished@{
            if (building.isRoad) return@finished roadworks.stretchDone(building)
            if (building.state == BuildingState.TAKEN_DOWN) return@finished isTakenDown(building, colony)
            val job = jobs.remove(building.id)
            colonies.finish(building)
            unwritten[building] = ticksUntilWritten()
            val isRepair = building.state == BuildingState.UNDER_REPAIR
            // All of it is of one level now.
            if (!isRepair) worldOf(building)?.persistentDataContainer?.run { remove(goingUp(building)); remove(higherAt(building)) }
            plugin.logger.info("${name(building, colony)} is ${if (isRepair) "repaired" else "finished"}")
            val level = if (building.level > 1) " at level ${building.level}" else ""
            val rest = if (isRepair) leftAsItIs(building, blueprint, job?.givenUp.orEmpty()) else ""
            tell(colony, "Your ${title(building)} is ${if (isRepair) "repaired" else "finished$level"}.$rest", NamedTextColor.GREEN)
            orders.look(colony)
        },
        old = if (building.isRoad) roadworks.stretchOf(building).old else if (building.isUpgraded) Blueprints.of(building.type, building.level - 1, building.style) else null,
        // A repair takes nothing away.
        ground = if (building.isRoad) GroundJob(building.id, building.site, blueprint, loads::keepTools, roadworks.bedOf(building)) else if (building.state == BuildingState.UNDER_REPAIR || building.state == BuildingState.TAKEN_DOWN) null else GroundJob(building.id, building.site, blueprint, loads::keepTools),
        isRepair = building.state == BuildingState.UNDER_REPAIR,
        down = if (building.state == BuildingState.TAKEN_DOWN) takingDown(building, blueprint) else null,
        later = { if (building.isRoad) roadworks.later(building) else emptyList() },
        stocked = stocked,
    )

    private fun isTakenDown(building: Building, colony: Colony) {
        val stays = jobs[building.id]?.down?.whatStays()
        val moved = colonies.buildingsOf(colony).find { it.id == building.replaces }?.let(::title) ?: title(building)
        leavePlace(building)
        plugin.logger.info("${name(building, colony)} is gone${if (stays == null) "" else ": $stays"}")
        tell(colony, "What stood at the other place of the $moved is taken down.${stays?.let { " $it" }.orEmpty()}", NamedTextColor.GREEN)
    }

    /** What a repair has not put there again. Its place is loaded: the builder has just looked at it. */
    private fun leftAsItIs(building: Building, blueprint: Blueprint, givenUp: Set<Step>): String {
        val others = worldOf(building)?.let { wordsOfOthers(it.damageOf(building.site, blueprint.steps).others) }
        val fell = when (givenUp.size) {
            0 -> null
            1 -> "1 block did not stay where it belongs."
            else -> "${givenUp.size} blocks did not stay where they belong."
        }
        return listOfNotNull(others, fell).joinToString("") { " $it" }
    }

    internal fun tell(colony: Colony, message: String, colour: NamedTextColor, also: UUID? = null) {
        colonies.tell(colony, plugin.server, text(message, colour), also?.let(plugin.server::getPlayer))
    }

    private fun name(building: Building, colony: Colony) = building.corner.run {
        // It may have another name by now.
        val now = colonies.now(colony)
        "The ${title(building)} of the colony \"${now.name}\" (${now.owner}) at $x, $y, $z in $world"
    }

    /**
     * Whether the records are what the database has. When not, a building may be there that nobody here knows of: only the next
     * start tells.
     */
    fun knowsAll(): Boolean = colonies.canWrite()

    private fun howToGetBack(blueprint: Blueprint) =
        blueprint.core?.let { " Break its ${it.item} to get the ${blueprint.title} back." } ?: ""

    /** Why [blueprint] cannot be built at [site], or null when it can. It changes nothing. [colony] need not be founded yet. */
    fun refusal(world: World, site: Site, blueprint: Blueprint, colony: Colony): String? = look(world, site, blueprint, colony).first

    /** The [refusal], and without one what has to be done to the ground first. The old designs without a core need a free and flat place. */
    internal fun look(world: World, site: Site, blueprint: Blueprint, colony: Colony, moves: Building? = null): Pair<String?, Groundwork> {
        (moves?.let(::whyNotMove) ?: whyNoPlace(world, site, blueprint, colony, moves))?.let { return it to Groundwork() }
        if (blueprint.isOwnersBox) return (whyNotFree(world, site, blueprint) ?: whyNoBox(world, site, blueprint)) to Groundwork()
        if (blueprint.core == null) return whyNotFree(world, site, blueprint) to Groundwork()
        val surveyor = Surveyor(world, site, blueprint, colonies.buildingsOf(colony), colony.claim) { roadworks.owns(colony, it) }
        return surveyor.refusal() to surveyor.work
    }

    /** Why [building] cannot begin to move now, wherever to. Null: it can. */
    internal fun whyNotMove(building: Building): String? {
        val title = title(building)
        val now = colonies.buildingsOf(colonyOf(building)).find { it.id == building.id } ?: return "The $title is no longer there."
        if (!knowsAll()) return DATABASE_OFF
        colonies.otherPlaceOf(now)?.let {
            if (isLeft(it)) return "The $title has moved just now, and the server still saves that. Please try again in some minutes."
            return if (it.state == BuildingState.TAKEN_DOWN) "What is left of the $title at another place has to be taken down first." else "The $title is moving already."
        }
        if (now.state == BuildingState.UNDER_REPAIR) return "The $title is being repaired."
        return if (isUnfinished(now) || now.id in rising) "The $title is not finished." else null
    }

    private fun whyNoPlace(world: World, site: Site, blueprint: Blueprint, colony: Colony, moves: Building? = null): String? {
        if (!knowsAll()) return DATABASE_OFF
        if (world.key.toString() != site.world) return "This place is in another world."
        // Of the old ones without a core there may be more, but only one goes up. Small farms do not count.
        val same = colonies.buildingsOf(colony).filter { it.type == blueprint.name && it.replaces == null && it.style != Styles.SMALL && (blueprint.core != null || !it.isInUse) }
        val most = Features.most(blueprint.name)
        // It pays for the others, and its builder builds them.
        if (most > 1 && blueprint.name == Blueprints.BUILDERS_HUT.name && same.isNotEmpty() && same.none { it.isInUse }) {
            return "Your first ${blueprint.title} has to be finished before you can build another one."
        }
        if (moves == null && same.size >= most) {
            if (most > 1) return "Your colony already has $most of the ${blueprint.title}. There can be no more."
            val place = middleOf(same.first())
            return "Your colony already has a ${blueprint.title}, at ${place.x}, ${place.y}, ${place.z}. There can be only one."
        }
        val floor = site.corner.y
        // One more below, for the ground.
        if (floor - 1 < world.minHeight || floor + blueprint.height > world.maxHeight) {
            return "There is no room here between the bottom and the top of the world."
        }
        outsideClaim(site, blueprint, colony)?.let { return it }
        if (!world.hasLoaded(site, blueprint)) return "This place is not loaded yet. Please try again."
        return otherIn(blueprint, site, colony, null)?.let {
            "There is no room for the ${blueprint.title}: the place of the ${title(it)} is in the way."
        }
    }

    private fun whyNotFree(world: World, site: Site, blueprint: Blueprint): String? {
        // Right blocks may stand there already, as after a cancelled build.
        blueprint.cells.find { cell ->
            val block = world.blockAt(site.at(cell))
            !block.isFree() && !block.isOf(blueprint.parts[cell])
        }?.let {
            return "There is no room for the ${blueprint.title}: ${world.blockAt(site.at(it)).describe()} is in the way."
        }
        blueprint.cells.filter { it.y == 0 }.map { world.blockAt(site.at(it + BELOW)) }.find { !it.isSolid }?.let {
            return "The ${blueprint.title} needs flat, solid ground: there is none at ${it.place()}."
        }
        return liquidBeside(world, site, blueprint)
            ?.let { "The ${blueprint.title} cannot stand right beside water or lava: ${it.describe()} is too close." }
    }

    /** A block of the same kind that stands there already is somebody's, with what lies in it. And whoever brings something stands right beside the box. */
    private fun whyNoBox(world: World, site: Site, blueprint: Blueprint): String? {
        val core = site.at(blueprint.core!!.cell)
        world.blockAt(core).takeUnless { it.isFree() }?.let { return "There is no room for the ${blueprint.title}: ${it.describe()} is in the way." }
        val isRoom = Side.entries.any { world.canStandAt(core.copy(x = core.x + it.dx, z = core.z + it.dz)) }
        return if (isRoom) null else "There is no room for a courier beside the ${blueprint.title}. Leave one side of it free."
    }

    /** Another building than [but] in the box of [blueprint] at [site]. Its empty cells count too: it may still go up, and one would stand in the way of the other. */
    private fun otherIn(blueprint: Blueprint, site: Site, colony: Colony, but: Building?): Building? {
        val box = blueprint.cells.map(site::at).toSet()
        return colonies.buildingsOf(colony).find { other ->
            other.id != but?.id && other.design?.cells.orEmpty().any { cell -> other.site.at(cell) in box }
        }
    }

    private fun liquidBeside(world: World, site: Site, blueprint: Blueprint): Block? =
        blueprint.surroundings.map { site.at(it) }.filter { it.y < world.maxHeight }.map(world::blockAt).find { it.holdsLiquid() }

    private fun outsideClaim(site: Site, blueprint: Blueprint, colony: Colony): String? {
        val (one, two) = site.at(Cell(0, 0, 0)) to site.at(Cell(blueprint.width - 1, 0, blueprint.depth - 1))
        val (xs, zs) = minOf(one.x, two.x)..maxOf(one.x, two.x) to minOf(one.z, two.z)..maxOf(one.z, two.z)
        // One block of each chunk: land can have a gap between the corners.
        fun inEachChunk(blocks: IntRange) = (blocks step 16) + blocks.last
        inEachChunk(xs).firstNotNullOfOrNull { x -> inEachChunk(zs).firstNotNullOfOrNull { z -> colonies.at(site.world, x, z)?.takeIf { it.id != colony.id } } }?.let {
            return "This place belongs to the colony \"${it.name}\"."
        }
        // Blocks beside a new block react to it. With one block between, none of them is ever somebody else's.
        if (!colony.claim.containsAll(site.world, xs.first - 1..xs.last + 1, zs.first - 1..zs.last + 1)) {
            return "The ${blueprint.title} must stand inside your claim, with at least one block between it and the edge."
        }
        return null
    }
}
