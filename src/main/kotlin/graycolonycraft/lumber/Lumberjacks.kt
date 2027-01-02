package graycolonycraft.lumber

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Hands
import graycolonycraft.building.Person
import graycolonycraft.building.Stores
import graycolonycraft.building.Tool
import graycolonycraft.building.letGo
import graycolonycraft.building.titleOf
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.tell
import graycolonycraft.composter.BoneMeal
import graycolonycraft.feature.Carried
import graycolonycraft.feature.Hint
import graycolonycraft.feature.Labourer
import graycolonycraft.feature.LeftBehind
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.ToolCopies
import graycolonycraft.feature.WorkNow
import graycolonycraft.feature.Workshop
import graycolonycraft.home.Entrances
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.world.StructureGrowEvent
import org.bukkit.event.world.WorldUnloadEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import java.util.UUID
import java.util.logging.Level

/** Ticks between two looks at a lumberjack. */
internal const val LOOK_TICKS = graycolonycraft.feature.LOOK_TICKS

/** So many columns are looked at every [LOOK_TICKS]. */
private const val COLUMNS = 256

/** At each so many looks somebody sees to the shears, and so many ticks long the answer counts what leaves a colony lacks. */
private const val LOOKS_FOR_LEAVES = 10
private const val LACKS_TICKS = 200

/**
 * The lumberjacks of all finished huts. [personOf] is the colonist who works in one, or null when there is none. However many they are, one of
 * them searches at a time, and none takes a tree that another one is at. Server thread only.
 */
internal class Lumberjacks(
    private val plugin: Plugin,
    private val colonies: ColonyService,
    private val stores: Stores = Stores(colonies),
    /** Hears of each new one and its hut. */
    private val begins: (Building, Labourer) -> Unit = { _, _ -> },
    /** The huts whose lumberjack has its things in its hands: a copy of them must not drop, see [LeftBehind]. */
    private val atWork: MutableSet<UUID> = HashSet(),
    private val entrances: Entrances? = null,
    /** See [letBeesOut]. */
    private val bees: (Block) -> Boolean = ::letBeesOut,
    private val boneMeal: BoneMeal? = null,
    /** How many leaves of which kind a colony lacks, that are nowhere and that nobody brings. It looks at all orders, so it is not asked at each look. */
    private val lacking: (Colony) -> Map<Material, Int> = { emptyMap() },
    private val personOf: (Building) -> Person?,
) : Running, Listener {
    private class Work(val colony: Colony, val hut: Building, val load: Load, val hands: Hands, val lumberjack: Lumberjack)

    /** By the id of the hut. */
    private val all = LinkedHashMap<UUID, Work>()
    private val copies = ToolCopies(plugin)
    private var turn = 0

    /** What each colony [lacking] said last, by its id, and when that was. */
    private val lacks = HashMap<UUID, Pair<Int, Map<Material, Int>>>()

    private var looks = 0

    fun start() {
        GrownTrees.readAgain()
        plugin.server.pluginManager.registerEvents(this, plugin)
        plugin.server.scheduler.runTaskTimer(plugin, Runnable(::look), LOOK_TICKS.toLong(), LOOK_TICKS.toLong())
    }

    /** What happens in [building], for its owner. Null when it is not the finished hut of a lumberjack. */
    override fun stateOf(building: Building): String? = if (building.type != Blueprints.LUMBERJACKS_HUT.name) {
        null
    } else {
        all[building.id]?.lumberjack?.run { state + owes?.let { ". $it" }.orEmpty() } ?: "the lumberjack waits: the world is not loaded"
    }

    override fun keepsTool(building: Building, tool: ItemStack): Boolean =
        all[building.id]?.lumberjack?.run { usesTool(tool) || Tool.SHEARS.all.isTagged(tool.type) } == true

    override fun requests(colony: Colony): List<Request> = all.values.filter { it.colony.id == colony.id && it.lumberjack.wantsShears }.mapNotNull { work ->
        val hut = colonies.buildingsOf(colony).find { it.id == work.hut.id } ?: return@mapNotNull null
        Request("shears", 1, "the ${colonies.titleOf(hut)}. Leaves are cut with shears", hut, Tool.SHEARS)
    }

    override fun hintFor(colony: Colony, request: Request): Hint? {
        val kind = Tag.LEAVES.values.find { it.key.key == request.item }?.takeIf { request.kind == null } ?: return null
        val tree = TreeKind.entries.find { kind in it.leaves }?.name?.lowercase()?.replace('_', ' ') ?: return Hint("No lumberjack cuts these leaves. Cut them yourself with shears.")
        val huts = all.values.filter { it.colony.id == colony.id }.ifEmpty { return Hint("A lumberjack cuts leaves with shears. Build a Lumberjack's Hut, or cut them yourself.") }
        val house = if (huts.size == 1) "the ${colonies.titleOf(huts.single().hut)}" else "a Lumberjack's Hut"
        val world = worldOf(colony) ?: return null
        val one = if (tree.first() in "aeiou") "an $tree" else "a $tree"
        val near = huts.filter { kind in it.lumberjack.leavesNear(world) }
            .ifEmpty { return Hint("There is no $tree tree near $house. Plant $tree saplings there, or cut the leaves yourself with shears.") }
        val able = near.filter { personOf(it.hut) != null }.ifEmpty { return Hint("A lumberjack cuts leaves with shears, but nobody works in $house.") }
        return Hint(
            when {
                able.any { it.lumberjack.hasShears(world) } -> "The lumberjack cuts them with shears from the next $tree tree that is cut down."
                able.any { it.lumberjack.shearsAreBrought } -> "The lumberjack cuts them from $one tree as soon as the courier has brought shears."
                else -> "The lumberjack cuts them with shears, but has none. Put shears into $house."
            },
        )
    }

    override fun workOf(who: Colonist): WorkNow? = all[colonies.lifeOf(who).workplace]?.lumberjack?.report

    override fun carriedBy(who: Colonist): Carried? {
        val work = all[colonies.lifeOf(who).workplace] ?: return null
        val logs = if (work.load.count > 0) mapOf(work.load.kind.log to work.load.count + work.hands.count(work.load.kind.log)) else emptyMap()
        return Carried(work.hands.contents + logs, work.hands.tool?.type)
    }

    private fun look() {
        val huts = colonies.all().flatMap { colony ->
            colonies.buildingsOf(colony).filter { it.type == Blueprints.LUMBERJACKS_HUT.name && it.isInUse }.map { colony to it }
        }
        // Whose hut is not there any more is free.
        val inUse = huts.map { it.second.id }.toSet()
        all.values.filter { it.hut.id !in inUse }.forEach(::leave)
        val toSave = mutableSetOf<World>()
        val works = huts.mapNotNull { (colony, hut) -> all[hut.id] ?: worldOf(colony)?.let { begin(it, colony, hut, toSave) } }
        // What was read is out of the data of the world. It is saved so before any of it can get into a chest: after a crash it would be there twice.
        toSave.forEach { it.save() }
        if (looks++ % LOOKS_FOR_LEAVES == 0) lookForLeaves()
        works.forEach { it.lumberjack.look() }
        keepTools()
        val searching = all.values.filter { it.lumberjack.searches }
        if (searching.isNotEmpty()) {
            val next = searching[turn++ % searching.size]
            worldOf(next.colony)?.let { next.lumberjack.search(it, COLUMNS) }
        }
        all.values.forEach { work -> worldOf(work.colony)?.let { work.load.keepOwed(it, work.hut.id) } }
    }

    /** Of each colony that lacks leaves one lumberjack at a time gets shears: the first near whose hut some grow that nobody with shears can cut. */
    private fun lookForLeaves() {
        val now = plugin.server.currentTick
        lacks.keys.retainAll(all.values.map { it.colony.id }.toSet())
        for (works in all.values.groupBy { it.colony.id }.values) {
            val colony = works.first().colony
            val world = worldOf(colony) ?: continue
            val kinds = (lacks[colony.id]?.takeIf { now - it.first < LACKS_TICKS } ?: (now to lacking(colony)).also { lacks[colony.id] = it }).second.keys
            val near = if (kinds.isEmpty()) emptyMap() else works.filter { personOf(it.hut) != null }.associateWith { it.lumberjack.leavesNear(world) intersect kinds }.filterValues { it.isNotEmpty() }
            val cut = near.filterKeys { it.lumberjack.hasShears(world) }.values.flatten().toSet()
            val asks = near.entries.find { (_, some) -> !cut.containsAll(some) }?.key
            works.forEach { it.lumberjack.asksForShears(world, it === asks) }
        }
    }

    /** What [colony] lacks now, less what its lumberjacks are about to bring. */
    private fun leavesLacking(colony: Colony): Map<Material, Int> {
        val coming = all.values.filter { it.colony.id == colony.id }.map { it.lumberjack.leavesToCome }
        return lacking(colony).mapValues { (kind, count) -> count - coming.sumOf { it[kind] ?: 0 } }.filterValues { it > 0 }
    }

    /** As the workers of a Crew: the axe is in the data of the world too, and is there again after a crash. */
    override fun keepTools() = copies.keep(
        all.values.mapNotNull { work ->
            worldOf(work.colony)?.let { ToolCopies.Copy(work.hands, it) { LeftBehind.keepTool(it, work.hut.id, work.hut.corner, work.hands) } }
        },
    )

    private fun begin(world: World, colony: Colony, hut: Building, toSave: MutableSet<World>): Work {
        fun <T> read(what: () -> T?): T? = try {
            what()?.also { toSave += world }
        } catch (e: RuntimeException) {
            plugin.logger.log(Level.WARNING, "What the lumberjack of the colony ${colony.id} had in its hands cannot be read, and is lost", e)
            null
        }
        // Its own, or what the last one of the colony has left. Before there could be several huts all of it was there.
        val load = read { Load.takeFrom(world, hut.id) } ?: read { Load.takeFrom(world, colony.id) } ?: Load()
        // Its own, or those of the last hut of the colony.
        listOf(hut.id, colony.id).forEach { whose ->
            try {
                load.takeOwed(world, whose)
            } catch (e: RuntimeException) {
                plugin.logger.log(Level.WARNING, "Which trees the lumberjack of the colony ${colony.id} still has to plant cannot be read, and is lost", e)
            }
        }
        load.keepOwed(world, hut.id)
        val wood = LeftBehind.takeUp(plugin, world, Load.woodOf(hut.id))?.also { toSave += world } ?: Hands()
        val hands = LeftBehind.takeUp(plugin, world, hut.id, keepsTool = true)?.also { toSave += world }
            ?: read { Hands.takeFrom(world, handsOf(colony))?.also { LeftBehind.keepTool(world, hut.id, hut.corner, it) } } ?: Hands()
        // After a crash the tree may be another one than the logs are of.
        if (!load.takeWood(wood)) hands.addAll(wood)
        load.wood.brought = { type, count -> stores.brought(colony.id, type, count) }
        hands.isCarriedFor(world, hut.id) { LeftBehind.keepPlace(world, hut.id, hut.corner, hands) }
        load.wood.isCarriedFor(world, Load.woodOf(hut.id)) { LeftBehind.keepPlace(world, Load.woodOf(hut.id), hut.corner, load.wood) }
        atWork += listOf(hut.id, Load.woodOf(hut.id))
        val place = Workshop(plugin, colonies, stores, colony, hut, hands, { personOf(hut) }, { colonies.workerOf(hut) }, entrances) { reason ->
            plugin.logger.info("The lumberjack of the colony ${colony.id} waits. The owner was told: $reason")
            val message = "The lumberjack waits: $reason. Work goes on by itself as soon as possible."
            colonies.tell(colony, plugin.server, text(message, NamedTextColor.YELLOW))
        }
        val taken = { all.values.filter { it.hut.id != hut.id }.flatMap { it.load.roots } }
        return Work(colony, hut, load, hands, Lumberjack(place, load, bees, { leavesLacking(colony) }, boneMeal, taken).also { begins(hut, it) }).also { all[hut.id] = it }
    }

    /**
     * For the next hut when the last one goes, and the [Load] is by the id of the colony. Worlds have it: never change it. That id itself is for the
     * hands of its builder.
     */
    private fun handsOf(colony: Colony) = UUID.nameUUIDFromBytes("lumberjack ${colony.id}".toByteArray())

    private fun worldOf(colony: Colony) = plugin.server.worlds.find { it.key.toString() == colony.centre.world }

    /** The event comes before the world is saved. When the world is back, [begin] reads it there. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: WorldUnloadEvent) = layDown { worldOf(it.colony) == event.world }

    /** Whoever plants where a sapling of a lumberjack stood has that one. The lumberjack says afterwards that the new one is its own. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockPlaceEvent) {
        if (Tag.SAPLINGS.isTagged(event.blockPlaced.type)) PlantedTrees.change(event.blockPlaced, false)
    }

    /**
     * A tree that a lumberjack has planted takes the place of no flower and of nothing that somebody has put down: there it has a leaf less. It never
     * keeps one from growing. The protection of the claims takes blocks out of the same list, before this.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun on(event: StructureGrowEvent) {
        if (event.location.block in PlantedTrees) event.blocks.removeIf { isKept(it.block) }
    }

    /** The tree that it was at stays for the next one. */
    override fun lost(who: Colonist): Hands? {
        val work = all[colonies.lifeOf(who).workplace] ?: return null
        letGo(plugin, work.lumberjack::release)
        return Hands().apply {
            addAll(work.hands)
            addAll(work.load.wood)
        }
    }

    override fun handsOver(who: Colonist) {
        all[colonies.lifeOf(who).workplace]?.let { letGo(plugin, it.lumberjack::handOver) }
    }

    override fun hasMoved(before: Building, now: Building) {
        layDown { it.hut.id == now.id }
        all.values.filter { it.colony.id == now.colony }.forEach { letGo(plugin, it.lumberjack::release) }
    }

    override fun close() = layDown { true }

    /** What [some] have in their hands goes into the data of their worlds, for the next start. */
    private fun layDown(some: (Work) -> Boolean) {
        val ending = all.values.filter(some)
        ending.forEach { work ->
            letGo(plugin, work.lumberjack::release)
            atWork -= setOf(work.hut.id, Load.woodOf(work.hut.id))
            worldOf(work.colony)?.let {
                work.load.writeTo(it, work.hut.id)
                save(it, Load.woodOf(work.hut.id), work.hut, work.load.wood)
                save(it, work.hut.id, work.hut, work.hands)
            }
        }
        all.values.removeAll(ending.toSet())
    }

    private fun save(world: World, whose: UUID, hut: Building, hands: Hands) {
        if (!hands.isBare) return LeftBehind.leave(world, whose, hut.corner, hands)
        // What is written may be older.
        hands.saveTo(world, whose)
        LeftBehind.keepPlace(world, whose, hut.corner, hands)
    }

    /** The hut of [work] is gone. When it was the last of its colony the next one gets what was in the hands; else that lies where the hut stood. */
    private fun leave(work: Work) {
        letGo(plugin, work.lumberjack::release)
        all -= work.hut.id
        atWork -= setOf(work.hut.id, Load.woodOf(work.hut.id))
        val world = worldOf(work.colony) ?: return
        work.hands.addAll(work.load.wood)
        save(world, Load.woodOf(work.hut.id), work.hut, work.load.wood)
        // The copy of its tool.
        LeftBehind.keepTool(world, work.hut.id, work.hut.corner, Hands())
        Load().keepOwed(world, work.hut.id)
        if (all.values.none { it.colony.id == work.colony.id }) {
            work.load.writeTo(world, work.colony.id)
            work.hands.saveTo(world, handsOf(work.colony))
        } else {
            work.load.saplings(world).forEach(work.hands::add)
            LeftBehind.leave(world, work.hut.id, work.hut.corner, work.hands)
        }
    }
}
