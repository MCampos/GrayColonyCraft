package graycolonycraft.lumber

import graycolonycraft.building.BELOW
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.building.Part
import graycolonycraft.building.Site
import graycolonycraft.building.Step
import graycolonycraft.building.Store
import graycolonycraft.building.Tool
import graycolonycraft.building.blockAt
import graycolonycraft.building.canStandAt
import graycolonycraft.building.isBeside
import graycolonycraft.building.isFree
import graycolonycraft.building.isUsable
import graycolonycraft.building.place
import graycolonycraft.building.worn
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Settings
import graycolonycraft.composter.BoneMeal
import graycolonycraft.composter.Portions
import graycolonycraft.feature.Labourer
import graycolonycraft.feature.NOBODY
import graycolonycraft.feature.TURN_TICKS
import graycolonycraft.feature.Waits
import graycolonycraft.feature.Workshop
import graycolonycraft.skill.Act
import graycolonycraft.skill.toolsLastFor
import org.bukkit.HeightMap
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Player
import org.bukkit.event.block.BlockBreakEvent
import java.util.logging.Level
import kotlin.math.abs
import kotlin.math.max

/**
 * The lumberjack of one hut that is in use. It looks for a tree, fells it from the bottom up, plants it again and puts the logs into a chest of the
 * hut, or where the colony has its things when that is full. A tree with a root that is [taken] is another lumberjack's. A log is in the world, or in
 * [Load.count], or in the chest, and changes over in one go. Its state says at any time what it does or waits for. Server thread only.
 */
internal class Lumberjack(
    at: Workshop,
    private val load: Load,
    private val bees: (Block) -> Boolean = ::letBeesOut,
    /** How many leaves of which kind the colony lacks now, without those that a lumberjack is about to bring. */
    private val lacking: () -> Map<Material, Int> = { emptyMap() },
    private val boneMeal: BoneMeal? = null,
    private val taken: () -> List<BlockPosition> = { emptyList() },
) : Labourer(at) {
    private val plugin = at.plugin
    private val colonies = at.colonies
    private val colony get() = at.colony
    private val hut = at.building
    private val blueprint = Blueprints.LUMBERJACKS_HUT

    /** The tree of [load] was judged where it stands, not only from the hut. */
    private var judged = load.begun

    /** To the place where the tree stood, see [plant]. */
    private var turned = false

    /** Where the search is among [columns], whether this pass has found a tree, and until when columns are left out. */
    private var column = 0
    private var foundOne = false
    private val leftAlone = HashMap<Pair<Int, Int>, Int>()

    /** Why the trees stay that it has found and may not fell, by the lowest log of each. They are longer here than [leftAlone]. */
    private val refused = HashMap<Block, String>()

    /** Since the owner has read that there is no tree. */
    private var hasFelled = true

    /** What was [refused] when the owner last read of it, and in which tick that was. */
    private var told: Map<Block, String> = emptyMap()
    private var toldAt = 0

    /** Whether the owner wants trees with a bee nest to be felled too, and as it was at the last [search]. */
    private val cutsNests get() = colonies.settingIn(hut, Settings.CUT_BEE_NESTS) == 1
    private var didCutNests = cutsNests

    /** The leaves of its tree that the colony lacks, with their kinds. They are cut when the first log has gone: then the tree does not stay. */
    private val crop = ArrayDeque<Pair<Block, Material>>()
    private var isCutting = false

    /** It has nothing to do and wants a [search]. */
    var searches = false
        private set

    override val doing: String
        get() = when {
            load.begun && crop.isNotEmpty() -> "the lumberjack cuts leaves (${load.kind.name.lowercase().replace('_', ' ')})"
            judged && load.roots.isNotEmpty() && load.left.isEmpty() -> "the lumberjack plants a tree (${load.kind.name.lowercase().replace('_', ' ')})"
            load.roots.isNotEmpty() -> "the lumberjack cuts down a tree (${load.kind.name.lowercase().replace('_', ' ')})"
            load.count > 0 -> "the lumberjack brings ${load.count} logs"
            fed != null -> "the lumberjack uses bone meal on a sapling"
            seek != null -> "the lumberjack looks for a place to plant a tree (${seek!!.tree.kind.name.lowercase().replace('_', ' ')})"
            else -> "the lumberjack looks for a tree"
        }

    override val carried: String? get() = if (load.count > 0) "${load.count} logs" else super.carried

    override val tool = Tool.AXE

    override val trade: Set<Material> = TreeKind.entries.flatMapTo(hashSetOf(Material.STICK, Material.APPLE)) { listOf(it.log, it.sapling) }

    override fun waits(why: Waits): Boolean {
        searches = false
        turned = false
        return super.waits(why)
    }

    override fun work(world: World, owner: Player) {
        searches = false
        if (load.roots.isNotEmpty()) return fell(world, owner)
        val store = store(world)
        if (load.count > 0) return bringLogs(world, store)
        if (feeds(world)) return
        if (hasPerson() && hands.contents.values.sum() < FULL && gather(world, store, GATHERED)) return
        if (!deliver(world, store)) return
        if (!store.hasRoom()) throw full(store, "${store.name} has no empty slot")
        if (!hasPerson()) throw Waits(NOBODY)
        if (fetchesShears(world, store)) return
        release()
        searches = true
    }

    override fun store(world: World): Store {
        // It has a chest of its own, so there always is one.
        val store = at.stores.of(world, at.building, name = "the chest of the hut", short = "the chest")!!
        store.whyNot?.let { throw Waits(it, told = true) }
        return store
    }

    /** The logs too. A tree that is half felled waits for the next one. */
    override fun putDown(world: World) {
        if (load.count > 0) storeOrNull(world)?.into?.forEach(::putLogs)
        super.putDown(world)
    }

    private fun bringLogs(world: World, store: Store) {
        val place = store.into.find { it.hasRoom(load.kind.log) } ?: throw full(store)
        if (!isAt(world, place)) return
        swingAt(world, place.chest)
        putLogs(place)
        if (load.count == 0) wentWell()
    }

    private fun putLogs(place: Store) {
        load.wood.putInto(place, load.kind.log)
    }

    // ---- Felling

    private fun fell(world: World, owner: Player) {
        val root = load.roots.first()
        if (!world.isLoadedAround(root.x, root.z, JUDGED)) throw Waits("the tree at ${root.x}, ${root.y}, ${root.z} is not loaded, because nobody is near")
        if (!isAtTree(world, root)) return
        if (!judged) {
            // A walk ago it was one.
            val judgement = judge(world.blockAt(root), cutsNests, ::belongs)
            val tree = judgement.tree ?: return giveUp(judgement.why)
            load.take(tree)
            judged = true
            chooseLeaves(world, tree)
        }
        if (load.begun && crop.isNotEmpty()) return cutLeaf(world, owner)
        if (isCutting) {
            isCutting = false
            seenWith(null)
        }
        if (load.left.isNotEmpty()) chop(world, owner) else plant(world, owner)
    }

    /** A tree that nobody can walk to stays. Once it has begun with one it goes on all the same. */
    private fun isAtTree(world: World, root: BlockPosition): Boolean {
        val open = openWay(world, root) { placesAt(world, load.roots).toList() }
        if (open.goesOn()) return false
        if (open.place == null && !load.begun) {
            giveUp(NO_WAY)
            return false
        }
        if (open.place == null && moved) {
            // Nothing stands there yet: the sapling finds another place.
            load.roots.forEach { leaveAlone(it.x, it.z) }
            load.owe()
            leaves()
            return false
        }
        return isAt(world, root) { open.place ?: placesAt(world, load.roots).firstOrNull() }
    }

    /**
     * One step at the bee nests that hang at the tree, before its first log: the bees come out, and the nest is lost, or in the hands when the tool has
     * Silk Touch. True: there is none.
     */
    private fun clearsNests(world: World, owner: Player): Boolean {
        if (!cutsNests) return true
        val nest = load.left.asSequence().map(world::blockAt).filter { it.type == load.kind.log }.flatMap { log -> level.map(log::beside) }.find(::isGrownNest) ?: return true
        if (!breaks(nest)) return false
        val before = nest.blockData
        val event = BlockBreakEvent(nest, owner).apply { isDropItems = false }
        if (!goesOnAfter { plugin.server.pluginManager.callEvent(event) }) return false
        val why = if (event.isCancelled || nest.blockData != before || belongs(nest) != null) PROTECTED else {
            var areOut = false
            if (!goesOnAfter { areOut = bees(nest) }) return false
            if (areOut) null else SHUT_NEST
        }
        if (why != null) {
            if (load.begun) load.left.clear() else giveUp(why)
            return false
        }
        val nests = if (hands.tool?.let { it.isUsable && it.containsEnchantment(Enchantment.SILK_TOUCH) } == true) 1 else 0
        // First into the hands, as a log.
        if (nests > 0) hands.add(Material.BEE_NEST, nests, nest.position())
        try {
            nest.type = Material.AIR
        } finally {
            if (nest.type == Material.BEE_NEST && nests > 0) hands.take(Material.BEE_NEST, nests, nest.position())
        }
        world.playSound(nest.location, Sound.BLOCK_WOOD_BREAK, 1f, 0.8f)
        wear(nest)
        return false
    }

    private fun chop(world: World, owner: Player) {
        if (!clearsNests(world, owner)) return
        val block = world.blockAt(load.left.first())
        // What is not a log any more takes no time.
        if (block.type == load.kind.log && !breaks(block)) return
        load.left.removeFirst()
        val log = load.kind.log
        val before = block.blockData
        if (stays(world, block)) return
        val drops = dropsOf(block)
        val event = BlockBreakEvent(block, owner).apply { isDropItems = false }
        // Until it is gone it is still one of those that are left, also for a stop in between.
        load.left.addFirst(block.position())
        if (!goesOnAfter { plugin.server.pluginManager.callEvent(event) }) return
        load.left.removeFirst()
        if (event.isCancelled || block.blockData != before) {
            // Where the first one is refused the others are too, most likely, and a whole tree is better than half of one.
            if (!load.begun) giveUp(PROTECTED)
            return
        }
        // Whoever hears of the event may build too.
        if (stays(world, block)) return
        world.playSound(block.location, Sound.BLOCK_WOOD_BREAK, 1f, 0.8f)
        load.begun = true
        hasFelled = true
        wentWell()
        val (logs, rest) = drops.filterNot { it.isEmpty }.partition { it.type == log }
        val count = logs.sumOf { it.amount }
        // Before the neighbours hear that it is gone: one of them may stop the plugin or unload the world, and that saves what is in the hands.
        load.wood.add(log, count, block.position())
        hands.add(rest, block.position())
        try {
            block.type = Material.AIR
        } finally {
            if (block.type == log) {
                load.wood.take(log, count, block.position())
                rest.forEach { hands.take(it.type, it.amount, block.position()) }
            }
        }
        if (block.type != log) learns(Act.LOG_FELLED)
        wear(block)
    }

    /**
     * Whether [block], the next log, has to stay: somebody was faster, or has put something of his own there while the lumberjack was at work.
     * What is at the leaves needs all the logs that are left.
     */
    private fun stays(world: World, block: Block): Boolean {
        val alone = block.type != load.kind.log || belongs(block) != null || isTouched(block, load.kind, load.roots.first().y, cutsNests)
        if (!alone && whatIsAtCrown(load.left.map(world::blockAt) + block) == null) return false
        if (!load.begun) giveUp("") else if (!alone) load.left.clear()
        return true
    }

    /**
     * One sapling for each root that is gone, in its place, whatever grows or stands around, unless a building is in the way. Then the tree is owed,
     * see [seek]. What another plugin refuses, and what alone would never grow, goes into the store.
     */
    private fun plant(world: World, owner: Player) {
        // A log that was refused still stands. One that somebody has put there since is no root.
        val felled = load.roots.filter { root -> world.blockAt(root).let { it.type != load.kind.log || it in PlacedLogs } }
        // One that stands already may have been planted just before a stop.
        val roots = felled.filterNot { load.hasPlanted(world, it) }
        if (roots.isEmpty()) return leaves()
        if (!turned) {
            // It still looks up to the last log.
            turned = true
            turnTo(world, roots.first())
            return pause(TURN_TICKS)
        }
        turned = false
        val isWhole = load.kind.thin || felled.size == load.roots.size
        val free = roots.filter { canPlant(world, it) }
        val land = Land(world)
        val fits = isWhole && free.isNotEmpty() && (load.kind.thin || free.size == roots.size) && !land.isBuilt(roots, reachOf(load.kind, roots)) &&
            !(moved && land.hasTree(roots, apartOf(load.kind, roots)))
        if (!fits) {
            if (load.kind.thin || roots.size == THICK) {
                load.roots = roots
                load.owe()
            } else {
                hands.add(load.kind.sapling, roots.size)
            }
            return leaves()
        }
        val name = load.kind.sapling.key.key
        val step = Step(mapOf(Cell(0, 0, 0) to Part(name)), name, BELOW)
        (roots - free.toSet()).forEach { load.owed += Owed(load.kind, listOf(it)) }
        load.roots = free
        for (place in free) {
            // Until it stands or is refused it belongs to the load, also for a stop in between.
            var refused: String? = null
            load.placing = place
            val goesOn = goesOnAfter { refused = world.place(Site(place, Look.SOUTH), step, owner) }
            if (refused == null) PlantedTrees.change(world.blockAt(place), true)
            if (!goesOn) return
            load.roots -= place
            load.placing = null
            if (refused != null) hands.add(load.kind.sapling, 1)
        }
        leaves()
    }

    private fun leaves() {
        load.leaveTree()
        crop.clear()
        judged = false
        moved = false
    }

    private fun canPlant(world: World, place: BlockPosition): Boolean {
        val block = world.blockAt(place)
        return block.isFree() && !block.isSomebodys() && block.getRelative(0, -1, 0).isSoil() && buildingAt(place.x, place.z) == null
    }

    private fun reachOf(kind: TreeKind, roots: List<BlockPosition>) = if (roots.size > 1) kind.wideCrown else kind.crown

    /** So far from other trees it keeps when it does not grow where it was. */
    private fun apartOf(kind: TreeKind, roots: List<BlockPosition>) = max(reachOf(kind, roots), APART)

    /** The columns of the land, each looked up once. */
    private inner class Land(private val world: World) {
        private val known = HashMap<Pair<Int, Int>, Column>()
        val seen get() = known.size

        private fun around(roots: List<BlockPosition>, reach: Int, what: (Column) -> Boolean): Boolean =
            (roots.minOf { it.x } - reach..roots.maxOf { it.x } + reach).any { x ->
                (roots.minOf { it.z } - reach..roots.maxOf { it.z } + reach).any { z ->
                    what(known.getOrPut(x to z) { if (buildingAt(x, z) != null) Column(Column.NONE, Int.MAX_VALUE) else world.columnAt(x, z) })
                }
            }

        /** Whether the grown tree would reach into a building. What ends below its foot is out of its reach. */
        fun isBuilt(roots: List<BlockPosition>, reach: Int) = around(roots, reach) { it.built >= roots.first().y }

        fun hasTree(roots: List<BlockPosition>, apart: Int) = around(roots, apart) { it.tree >= roots.first().y - LOWER }
    }

    // ---- Leaves

    private fun shears(world: World): Shears? = Shears.of(at.stores.containersOf(world, hut))

    fun hasShears(world: World): Boolean = shears(world) != null

    /** It is to get shears, because leaves are lacking that it could cut. */
    var wantsShears = false
        private set

    /** A courier is to bring them. */
    var shearsAreBrought = false
        private set

    /** What it brings of leaves, in its hands or still at the tree. */
    val leavesToCome: Map<Material, Int>
        get() = (hands.contents.filterKeys { it in TreeKind.leaves }.toList() + crop.map { it.second to 1 }).groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }

    /** Call it every second: a courier forgets what nobody asks for. */
    fun asksForShears(world: World, wants: Boolean) {
        wantsShears = wants && !hasShears(world)
        shearsAreBrought = wantsShears && at.stores.carrier.bringsTool(hut, Tool.SHEARS, 0.0)
    }

    /**
     * Without a courier it goes to the chest that has shears, but takes none from another lumberjack. From there they get
     * into its own hut in one go, and the world is saved in the same tick, or after a crash they could be in both chests or in none. True: it is busy
     * with that.
     */
    private fun fetchesShears(world: World, store: Store): Boolean {
        if (!wantsShears || shearsAreBrought) return false
        val place = store.from.find { it.building.type != hut.type && it.bestTool(Tool.SHEARS) != null } ?: return false
        val home = at.stores.containersOf(world, hut).find { it.hasRoom() } ?: return false
        if (!isAt(world, place)) return true
        swingAt(world, place.chest)
        wantsShears = false
        val shears = place.takeTool(Tool.SHEARS) ?: return true
        if (!home.putTool(shears) && !place.putTool(shears)) world.dropItem(hut.corner.run { Location(world, x + 0.5, y + 1.0, z + 0.5) }, shears)
        try {
            world.save()
        } catch (e: Exception) {
            plugin.logger.log(Level.SEVERE, "The world is not saved after the lumberjack has fetched shears. After a crash they may be gone or there twice", e)
        }
        return true
    }

    /** Of the [tree] that it is about to fell: as many leaves as the colony lacks, if there are shears for them. */
    private fun chooseLeaves(world: World, tree: Tree) {
        crop.clear()
        if (!hasShears(world)) return
        val wanted = lacking().filterKeys { it in tree.kind.leaves }.ifEmpty { return }
        val own = ownLeaves(tree.logs.toSet(), wanted.keys).filter { belongs(it) == null }
        for ((kind, count) in wanted) own.filter { it.type == kind }.take(count).mapTo(crop) { it to kind }
    }

    /** One step at the next leaf of the [crop]. It is in the world or in the hands, and changes over in one go. */
    private fun cutLeaf(world: World, owner: Player) {
        val (leaf, kind) = crop.first()
        val shears = shears(world) ?: return crop.clear()
        fun isThere() = leaf.type == kind && isGrownLeaf(leaf) && belongs(leaf) == null
        if (!isThere()) {
            crop.removeFirst()
            return
        }
        isCutting = true
        seenWith(shears.item)
        if (!breaks(leaf)) return
        val event = BlockBreakEvent(leaf, owner).apply { isDropItems = false }
        if (!goesOnAfter { plugin.server.pluginManager.callEvent(event) }) return
        // Where one is refused the others are too, most likely.
        if (event.isCancelled) return crop.clear()
        crop.removeFirst()
        // Whoever hears of the event may build, or take the shears.
        val now = shears(world)
        if (now == null || !isThere()) return
        world.playSound(leaf.location, Sound.BLOCK_GRASS_BREAK, 1f, 1f)
        // First into the hands, as a log.
        hands.add(kind, 1, leaf.position())
        try {
            leaf.type = Material.AIR
        } finally {
            if (leaf.type == kind) hands.take(kind, 1, leaf.position())
        }
        if (leaf.type == kind) return
        // Looked up again: whoever heard that the leaf is gone may have been at the chest.
        val used = shears(world) ?: return
        val worn = used.item.worn(colonies.skills.chance, at.whoIs()?.let { colonies.skills.toolsLastFor(it, bow = false) } ?: 1.0)
        used.wear(worn)
        if (worn == null) world.playSound(leaf.location, Sound.ENTITY_ITEM_BREAK, 1f, 1f)
    }

    /** What [leavesNear] has found, and when. */
    private var near: Pair<Int, Set<Material>>? = null

    /** The leaves of all trees and saplings that are seen from above where it looks for trees. It loads nothing, and looks once a minute at most. */
    fun leavesNear(world: World): Set<Material> {
        val now = plugin.server.currentTick
        near?.let { (at, found) -> if (now - at < NEAR) return found }
        val middle = hut.site.middle(blueprint)
        val found = HashSet<Material>()
        for ((dx, dz) in columns) {
            val (x, z) = middle.x + dx to middle.z + dz
            if (!world.isChunkLoaded(x shr 4, z shr 4) || !colony.claim.containsBlock(hut.corner.world, x, z)) continue
            val top = world.getBlockAt(x, world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING), z)
            if (top.type in TreeKind.leaves) {
                if (top.type !in found && isGrownLeaf(top)) found += top.type
            } else {
                val above = top.getRelative(0, 1, 0).type
                TreeKind.entries.find { it.sapling == above }?.let { found += it.leaves }
            }
        }
        near = now to found
        return found
    }

    // ---- Bone meal

    private val portions = Portions { plugin.server.currentTick }

    /** The sapling that gets the next piece, how many each has had without becoming a tree, and until when it gets no more. */
    private var fed: BlockPosition? = null
    private val pieces = HashMap<BlockPosition, Int>()
    private val fedEnough = HashMap<BlockPosition, Int>()

    /** Until then it looks for no bone meal and no sapling. */
    private var feedsAgain = 0

    /** One step of it, when the owner wants it: get some, or use one piece on a sapling. False: there is nothing to do for that now. */
    private fun feeds(world: World): Boolean {
        val meal = boneMeal?.takeIf { it.isOn(hut) }
        val now = plugin.server.currentTick
        val has = hands.count(BoneMeal.ITEM)
        if (meal == null) portions.end()
        // It does not go for a single piece.
        val least = if (has > 0) 1 else BATCH
        if (meal == null || portions.ready < least || has == 0 && now < feedsAgain) {
            fed = null
            return false
        }
        val sapling = fed?.takeIf { mayGrow(world, it) } ?: saplingToFeed(world)
        val place = if (has > 0) null else meal.placeFor(world, hut)
        fed = sapling.takeIf { has > 0 || place != null }
        if (fed == null) {
            feedsAgain = now + EMPTY
            return false
        }
        if (place != null) {
            if (!isAt(world, place)) return true
            swingAt(world, place.chest)
            hands.takeOutOf(place, BoneMeal.ITEM.key.key, minOf(portions.ready, place.count(BoneMeal.ITEM.key.key)))
            return true
        }
        val goal = sapling!!
        val open = openWay(world, goal) { placesAt(world, listOf(goal)).toList() }
        if (open.goesOn()) return true
        if (open.place == null) {
            hasEnough(goal)
            return true
        }
        if (!isAt(world, goal) { open.place }) return true
        pause(STEP)
        swingAt(world, goal)
        if (!hands.take(BoneMeal.ITEM, 1, goal)) return true
        val block = world.blockAt(goal)
        var done = false
        if (!goesOnAfter { done = meal.giveTo(block) }) {
            if (!done) meal.leaveAt(block)
            return true
        }
        if (done) {
            portions.isUsed()
            if (!Tag.SAPLINGS.isTagged(block.type)) hasEnough(goal) else if (pieces.merge(goal, 1, Int::plus)!! >= ENOUGH) hasEnough(goal, GIVEN_UP)
        } else {
            hands.addKnown(BoneMeal.ITEM, 1, goal, inOneGo = true)
            hasEnough(goal)
        }
        return true
    }

    /** It is a tree, or will not become one: something is in the way that cannot be seen from here. */
    private fun hasEnough(sapling: BlockPosition, ticks: Int = LEFT_ALONE) {
        fed = null
        pieces -= sapling
        fedEnough[sapling] = plugin.server.currentTick + ticks
    }

    /** The nearest one that a lumberjack has planted, and that can become a tree. It loads nothing. */
    private fun saplingToFeed(world: World): BlockPosition? {
        val now = plugin.server.currentTick
        fedEnough.values.removeIf { it <= now }
        pieces.keys.removeIf { !Tag.SAPLINGS.isTagged(world.blockAt(it).type) }
        val middle = hut.site.middle(blueprint)
        return PlantedTrees.near(world, middle.x, middle.z, RADIUS).map { it.position() }.sortedBy { (it.x - middle.x) * (it.x - middle.x) + (it.z - middle.z) * (it.z - middle.z) }
            .filter { it !in fedEnough }.take(LOOKS_AT).find { mayGrow(world, it) }
    }

    /** Whether the sapling at [place] is one of a lumberjack, in the claim, and has room for the whole tree: no building that it would reach into, and nothing right above it. */
    private fun mayGrow(world: World, place: BlockPosition): Boolean {
        if (!world.isLoadedAround(place.x, place.z, JUDGED) || !colony.claim.containsBlock(place.world, place.x, place.z)) return false
        val type = world.blockAt(place).type
        val kind = TreeKind.entries.find { it.sapling == type } ?: return false
        if (world.blockAt(place) !in PlantedTrees) return false
        // Four in a square become one thick tree, whoever has planted them. Some kinds grow in no other way.
        val squares = if (!kind.thick) emptyList() else listOf(-1 to -1, -1 to 0, 0 to -1, 0 to 0).map { (dx, dz) ->
            listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1).map { (x, z) -> place.copy(x = place.x + dx + x, z = place.z + dz + z) }
        }.filter { all -> all.all { world.blockAt(it).type == type } }
        // The sapling of somebody else is not to be used up for it.
        if (squares.any { all -> all.any { world.blockAt(it) !in PlantedTrees } }) return false
        // Which one of several squares becomes the tree is for the game to choose, so each needs its room.
        val trees = squares.ifEmpty { if (kind.thin) listOf(listOf(place)) else return false }
        val land = Land(world)
        return trees.all { roots ->
            roots.all { root ->
                (1..ROOM).all { up -> world.getBlockAt(root.x, root.y + up, root.z).let { it.isEmpty || Tag.LEAVES.isTagged(it.type) } } && buildingAt(root.x, root.z) == null
            } && !land.isBuilt(roots, reachOf(kind, roots))
        }
    }

    // ---- Trees that it owes

    /**
     * One search for a place for [tree] or another one of its [Owed.group]: where each of them stood, and then, for all of them, the columns of the whole
     * circle around the hut, the nearest to [tree] first.
     */
    private inner class Seek(world: World, val tree: Owed) {
        val same = load.owed.filter { it.group == tree.group }
        val land = Land(world)
        var next = 0
        private val middle = hut.site.middle(blueprint)
        private val from = tree.roots.first()
        val columns = Companion.columns.map { (dx, dz) -> middle.x + dx to middle.z + dz }
            .sortedBy { (x, z) -> (x - from.x) * (x - from.x) + (z - from.z) * (z - from.z) }

        fun isInside(place: BlockPosition, radius: Int): Boolean {
            val (dx, dz) = place.x - middle.x to place.z - middle.z
            return dx * dx + dz * dz <= radius * radius
        }
    }

    private var seek: Seek? = null

    /** It goes to another place than the one where the tree stood. */
    private var moved = false

    /** The [Owed.group]s for which there was no place, and when it looks again. */
    private val noPlace = HashMap<Pair<TreeKind, Int>, Int>()

    /** For the owner, as long as there is no place for a tree. */
    val owes: String?
        get() {
            if (load.owed.none { it.group in noPlace }) return null
            val kinds = load.owed.groupBy { it.kind }.map { (kind, trees) -> "${trees.size} ${kind.name.lowercase().replace('_', ' ')}" }
            val (trees, them) = if (load.owed.size == 1) "tree" to "it" else "trees" to "them"
            return "The lumberjack still has to plant ${load.owed.size} $trees (${kinds.joinToString()}), but finds no place for $them away from buildings and other trees, and looks again every few minutes"
        }

    /** Looks at the next places for [tree], at some [most] columns of the land, and loads nothing. */
    private fun seek(world: World, tree: Owed, most: Int) {
        val seek = seek?.takeIf { it.tree === tree } ?: Seek(world, tree).also { seek = it }
        val until = seek.land.seen + most
        repeat(most) {
            if (seek.land.seen >= until) return
            if (seek.next == seek.same.size + seek.columns.size) {
                noPlace[tree.group] = plugin.server.currentTick + AGAIN
                this.seek = null
                return
            }
            val again = seek.same.getOrNull(seek.next)
            val places = if (again != null) again.roots.takeIf { fitsAgain(world, seek, it) } else otherPlace(world, seek, seek.columns[seek.next - seek.same.size])
            seek.next++
            if (places == null) return@repeat
            moved = again == null
            load.plants(again ?: tree, places)
            judged = true
            noPlace -= tree.group
            this.seek = null
            return
        }
    }

    /** Whether the tree can stand where it stood. After a move of the hut that may be far away. */
    private fun fitsAgain(world: World, seek: Seek, roots: List<BlockPosition>): Boolean {
        val reach = reachOf(seek.tree.kind, roots)
        val others = taken()
        return roots.all { it !in others && !isLeftAlone(it.x, it.z) && seek.isInside(it, GATHERED) && colony.claim.containsBlock(it.world, it.x, it.z) } &&
            world.isLoadedAround(roots.first().x, roots.first().z, JUDGED) && roots.all { canPlant(world, it) } && !seek.land.isBuilt(roots, reach)
    }

    /**
     * Where the saplings of the tree would stand at [column], as they stood before: under the open sky, wholly inside the claim and the circle, away
     * from buildings and other trees. Null: not there.
     */
    private fun otherPlace(world: World, seek: Seek, column: Pair<Int, Int>): List<BlockPosition>? {
        val (x, z) = column
        val (kind, first) = seek.tree.kind to seek.tree.roots.first()
        val (reach, apart) = reachOf(kind, seek.tree.roots) to apartOf(kind, seek.tree.roots)
        // As much as it needs loaded to work there, or it would stand and wait for it.
        if (!world.isLoadedAround(x, z, JUDGED) || isLeftAlone(x, z)) return null
        val y = world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING) + 1
        val places = seek.tree.roots.map { it.copy(x = it.x - first.x + x, y = y, z = it.z - first.z + z) }
        val fits = places.all { place ->
            seek.isInside(place, RADIUS) && canPlant(world, place) &&
                listOf(-reach, reach).all { dx -> listOf(-reach, reach).all { dz -> colony.claim.containsBlock(place.world, place.x + dx, place.z + dz) } }
        }
        // Where another lumberjack is about to plant is a tree too.
        val isApart = fits && taken().none { other -> places.any { max(abs(it.x - other.x), abs(it.z - other.z)) <= apart } }
        return places.takeIf { isApart && !seek.land.isBuilt(it, reach) && !seek.land.hasTree(it, apart) && placesAt(world, it).any() }
    }

    private fun giveUp(why: String) {
        plugin.server.worlds.find { it.key.toString() == load.roots.first().world }?.let { refused[it.blockAt(load.roots.first())] = why }
        load.left.forEach { leaveAlone(it.x, it.z) }
        load.roots.forEach { leaveAlone(it.x, it.z) }
        load.leaveTree()
        crop.clear()
        judged = false
    }

    /** Why [log] is none for the lumberjack, or null. */
    private fun belongs(log: Block): String? = when {
        !colony.claim.containsBlock(hut.corner.world, log.x, log.z) -> OUTSIDE
        log in PlacedLogs -> "somebody has put a log there"
        else -> buildingAt(log.x, log.z)?.let { "$TOO_CLOSE ${it.type}" }
    }

    /** The building of the colony that is at this column or right beside it. */
    private fun buildingAt(x: Int, z: Int): Building? = colonies.buildingsOf(colony).find {
        val known = it.design ?: return@find max(abs(it.corner.x - x), abs(it.corner.z - z)) <= UNKNOWN
        !it.site.isBeside(known, x + 0.5, z + 0.5, 1.5)
    }

    // ---- Searching

    private fun isLeftAlone(x: Int, z: Int) = leftAlone[x to z]?.let { it > plugin.server.currentTick } == true

    private fun leaveAlone(x: Int, z: Int) {
        leftAlone[x to z] = plugin.server.currentTick + LEFT_ALONE
    }

    /**
     * Looks for a place for a tree that it owes, when it is time for that. Else it looks at the next [most] columns around the hut, from the sky, and
     * judges one tree at most. It loads nothing.
     */
    fun search(world: World, most: Int) {
        val middle = hut.site.middle(blueprint)
        val now = plugin.server.currentTick
        if (cutsNests != didCutNests) {
            // What was left alone is looked at again at once.
            didCutNests = cutsNests
            leftAlone.clear()
            refused.clear()
            column = 0
            foundOne = false
        }
        load.owed.find { (noPlace[it.group] ?: now) <= now }?.let { return seek(world, it, SOUGHT) }
        repeat(most) {
            if (column == columns.size) return endOfSearch(now)
            val (x, z) = columns[column++].let { (dx, dz) -> middle.x + dx to middle.z + dz }
            if (!world.isChunkLoaded(x shr 4, z shr 4) || isLeftAlone(x, z)) return@repeat
            val top = world.getBlockAt(x, world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES), z)
            if (TreeKind.of(top.type) == null || !world.isLoadedAround(x, z, JUDGED)) return@repeat
            val judgement = judge(top, cutsNests, ::belongs)
            val tree = judgement.tree
            val foot = judgement.logs.minWith(compareBy({ it.y }, { it.x }, { it.z }))
            refused -= foot
            if (tree == null || placesAt(world, tree.roots.map { it.position() }).none()) {
                judgement.logs.forEach { leaveAlone(it.x, it.z) }
                if (judgement.hasCrown) refused[foot] = if (tree == null) judgement.why else NO_WAY
            } else if (taken().let { others -> tree.roots.any { it.position() in others } }) {
                // There are trees, so this is no reason to wait for them to grow.
                foundOne = true
            } else {
                load.take(tree)
                judged = false
                foundOne = true
            }
            return
        }
    }

    /**
     * That there is no tree the owner reads once, and again only when it has felled another one meanwhile. Of trees that stay he reads again when most of them
     * are others, or stay for another reason, or after a day.
     */
    private fun endOfSearch(now: Int) {
        column = 0
        leftAlone.values.removeIf { it <= now }
        if (!foundOne) {
            refused.keys.removeIf { it.world.isChunkLoaded(it.x shr 4, it.z shr 4) && TreeKind.of(it.type) == null }
            val none = "there is no grown tree to cut down within $RADIUS blocks of the hut"
            val stay = whyRefused()
            val isNews = if (stay == null) hasFelled else now - toldAt >= DAY || refused.count { (tree, why) -> told[tree] != why } * 2 > refused.size
            // Also the same words again.
            if (isNews) wentWell()
            if (waits(Waits(stay ?: none, isNews, EMPTY, ADVICE, "no grown trees", "Plant trees near $house", stops = false))) {
                hasFelled = false
                if (stay != null) {
                    told = refused.toMap()
                    toldAt = now
                }
            }
        }
        foundOne = false
    }

    /** Null: it has found no tree at all. */
    private fun whyRefused(): String? {
        val reasons = refused.values.map(::inPlainWords).groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
        val count = refused.size
        if (count == 0) return null
        if (count == 1) return "1 tree near the hut cannot be cut down, because it ${reasons.single().key.first}"
        val told = reasons.take(REASONS).map { (words, trees) -> "$trees ${if (trees == 1) words.first else words.second}" }
        val rest = reasons.drop(REASONS).sumOf { it.value }
        return "$count trees near the hut cannot be cut down: ${(told + listOfNotNull("$rest for other reasons".takeIf { rest > 0 })).joinToString()}"
    }

    /** The free places beside [roots], the nearest first, outside of every building. */
    private fun placesAt(world: World, roots: List<BlockPosition>): Sequence<BlockPosition> {
        val root = roots.first()
        val around = (-BESIDE..BESIDE + 1).flatMap { x -> (-BESIDE..BESIDE + 1).map { z -> root.x + x to root.z + z } }
        fun away(x: Int, z: Int) = roots.minOf { (it.x - x) * (it.x - x) + (it.z - z) * (it.z - z) }
        return around.sortedBy { (x, z) -> away(x, z) }.asSequence().mapNotNull { (x, z) ->
            HEIGHTS.map { BlockPosition(root.world, x, root.y + it, z) }.find(world::canStandAt)?.takeIf { buildingAt(x, z) == null }
        }
    }

    private companion object {
        /** So far around the hut it looks for trees, in blocks. */
        const val RADIUS = 32

        /** As far as that, and what the crown of the last tree has thrown further. */
        const val GATHERED = RADIUS + 4

        /** With so many loose things in its hands it goes to the chest first. */
        const val FULL = 64
        const val ADVICE = ". Saplings need time to grow, so more trees near the hut mean less waiting"

        /** The columns in the circle around the hut, the nearest first. */
        val columns = (-RADIUS..RADIUS).flatMap { x -> (-RADIUS..RADIUS).map { z -> x to z } }
            .filter { (x, z) -> x * x + z * z <= RADIUS * RADIUS }
            .sortedBy { (x, z) -> x * x + z * z }

        /** So far from a trunk it may stand, and from a building of an unknown kind it stays away. */
        const val BESIDE = 3
        const val UNKNOWN = 16
        val HEIGHTS = listOf(0, 1, -1, 2, -2)

        /** In another place it keeps at least so far from other trees, also from one whose foot is so much lower. */
        const val APART = 3
        const val LOWER = 4

        /** The roots of a thick tree. */
        const val THICK = 4

        /** So many columns are looked up in each search for a place. One crown more can be read at the end. */
        const val SOUGHT = 64

        /** So many reasons why trees stay the owner reads. */
        const val REASONS = 3

        // In ticks.
        const val EMPTY = 20 * 20
        const val AGAIN = 20 * 120
        const val LEFT_ALONE = 20 * 600
        const val NEAR = 20 * 60
        const val STEP = 20

        /** So many pieces of bone meal it fetches at least, and so many one sapling gets at most: nearly all are trees before that. */
        const val BATCH = 4
        const val ENOUGH = 12

        /** In ticks: two days. Until then others have their turn. */
        const val GIVEN_UP = 48000

        /** So much above a sapling has to be free, and so many of the nearest ones it looks at in one go. */
        const val ROOM = 7
        const val LOOKS_AT = 12

        /** A day of the game. */
        const val DAY = 24000
    }
}
