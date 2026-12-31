package graycolonycraft.lumber

import org.bukkit.Axis
import org.bukkit.Chunk
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.data.Orientable
import org.bukkit.persistence.PersistentDataType
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max

// Which log belongs to which tree where several stand so close that their logs touch. Server thread only.

/** A larger tree stays. The largest that the game grows from saplings have about 150 logs. */
private const val MOST_LOGS = 200

/** So far from the log it begins with, along x and z, a tree may reach. */
internal const val REACH = 16

/** Nothing further from the log it begins with is looked at, along x and z. Within [JUDGED], with one block around. */
private const val SIGHT = JUDGED - 2

/** So many logs in branches that hang together are looked at. */
private const val MOST_BRANCHES = 1000

/** So many blocks are looked at for one tree, besides those at its crown. */
private const val MOST_LOOKS = 100_000

/** The roots of neighbours are at most so much higher or lower. */
private const val NEAR = 4

/** The trunk of a tree that grew is at least so high, and that of a spruce of two by two: its crown alone would not tell it from a post. */
private const val HIGH = 4
private const val HIGH_SPRUCE = 13

/** So far from a root the crown of its tree has leaves that [Crown] asks for. */
private const val CROWN_REACH = 3

/** So many columns of a round crown may be bare on one side, when so many trees with whole crowns touch it. */
private const val LOST = 4
private const val WITNESSES = 3

/** So far behind a bare column the leaves go on. */
private const val BEHIND = 2

/** A level of a [Crown] that reaches two blocks away from the trunk, with its corners. */
private const val SQUARE = 3

/**
 * The blocks around the highest log of a trunk that have leaves, from the level [lowest] up. Each level reaches so [wide] away from the trunk, without
 * its corners. So many of its columns may be [bare]: somebody has felled a neighbour by hand.
 */
private class Crown(isThick: Boolean, val bare: Int, val lowest: Int, vararg wide: Int) {
    val columns: Map<Pair<Int, Int>, List<Int>> = wide.withIndex().flatMap { (level, width) ->
        val far = minOf(width, 2)
        val ends = listOf(-far, if (isThick) far + 1 else far)
        val all = (ends[0]..ends[1]).flatMap { x -> (ends[0]..ends[1]).map { z -> x to z } }
        all.filter { (x, z) -> width == SQUARE || far == 0 || x !in ends || z !in ends }.map { it to lowest + level }
    }.groupBy({ it.first }, { it.second })
}

/**
 * The crowns that the game gives its trees without exception: 80 of each kind were measured. The last two of the oak are of large
 * ones. A post beside a tree has hardly ever such a one. The other thin kinds have none by which one could tell them from a post.
 */
private val round = Crown(false, 1, -2, 2, 2, 1, 1)
private val thinCrowns = mapOf(
    TreeKind.OAK to listOf(round, Crown(false, 0, -1, 1, 2, 1), Crown(false, 0, 0, 1, 2, 2, 1)),
    TreeKind.BIRCH to listOf(round),
    TreeKind.JUNGLE to listOf(round),
)
private val flat = Crown(true, 1, -1, SQUARE, SQUARE, 1)
private val thickCrowns = mapOf(
    TreeKind.SPRUCE to listOf(Crown(true, 0, -10, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0), Crown(true, 0, -1, 1, 1, 0)),
    TreeKind.JUNGLE to listOf(Crown(true, 1, 0, SQUARE, SQUARE, SQUARE)),
    TreeKind.DARK_OAK to listOf(flat),
    TreeKind.PALE_OAK to listOf(flat),
)

/** Whether a tree has it that grows: a log on end. */
internal fun Block.isUpright() = (blockData as? Orientable)?.axis == Axis.Y

/** The [stem]: the logs that stand straight above the [roots], and where two by two bend on their way up, those too. */
internal class Trunk(val kind: TreeKind, val roots: List<Block>, val stem: Set<Block>) {
    val floor = roots.first().y

    /** One block or two by two, as this kind grows. */
    val isWhole = if (roots.size == 1) kind.thin else kind.thick

    /** Between two trunks at the same distance every log goes to the first one, whichever of them is judged. */
    fun isBefore(other: Trunk): Boolean = compareValuesBy(this, other, { it.roots[0].x }, { it.roots[0].z }, { it.floor }) < 0

    /** So a tree stands on the ground: with its trunk, and with nothing else. */
    fun isAllThatStandsOf(logs: Set<Block>) = logs.none { it !in roots && (it.y <= floor || it.getRelative(0, -1, 0).type in ground) }
}

/** The [logs] of one trunk, what is [around] them, and the other trunks [beside] them. [isKnown]: neither too many nor too far away. */
internal class Limbs(val logs: Set<Block>, val around: Set<Block>, val beside: Set<Trunk>, val isKnown: Boolean)

/**
 * The trees that stand together around [start]. A log belongs to the trunk that is the fewest steps from log to log away, so that whatever is left
 * after one tree is felled still hangs on its own trunk.
 */
internal class Grove(private val start: Block) {
    private val trunks = HashMap<Block, Trunk?>()
    private val limbs = HashMap<Trunk, Limbs>()

    /** So many blocks were looked at. */
    var looks = 0
        private set

    val isTooLarge get() = looks > MOST_LOOKS

    private fun isInSight(block: Block) = max(abs(block.x - start.x), abs(block.z - start.z)) <= SIGHT

    private fun around(block: Block): List<Block> = touching.map(block::beside).also { looks += it.size }

    /** The trunk that [log] is in, or null: then it is in a branch, or stands on no soil. */
    fun trunkAt(log: Block): Trunk? {
        if (log in trunks) return trunks[log]
        val stem = generateSequence(log) { it.getRelative(0, -1, 0) }.takeWhile { it.type == log.type && it.isUpright() }.toList()
        looks += 2 * stem.size
        val root = stem.lastOrNull()?.takeIf { it.getRelative(0, -1, 0).isSoil() }
        if (root != null && root !in trunks) findTrunks(TreeKind.of(log.type)!!, root)
        // Of two by two trunks it has all four.
        return (if (root == null) null else trunks[root]).also { trunks[log] = it }
    }

    /** All trunks whose roots hang together with [root] side by side. Only so it is clear which four are one tree. */
    private fun findTrunks(kind: TreeKind, root: Block) {
        fun isRoot(block: Block) = block.type == kind.log && block.isUpright() && block.getRelative(0, -1, 0).isSoil()
        val roots = linkedSetOf(root)
        if (kind.thick) {
            val next = ArrayDeque(roots)
            while (next.isNotEmpty()) for (way in level) {
                val block = next.first().beside(way).also { looks += 3 }
                if (isInSight(block) && isRoot(block) && roots.add(block)) next += block
                if (way == level.last()) next.removeFirst()
            }
        }
        val left = roots.sortedWith(compareBy({ it.x }, { it.z })).toCollection(LinkedHashSet())
        while (left.isNotEmpty()) {
            // Nothing that is left lies before it, so it can only be the first corner of its four.
            val first = left.first()
            val four = listOf(first, first.getRelative(0, 0, 1), first.getRelative(1, 0, 0), first.getRelative(1, 0, 1))
            fun above(foot: Block) = generateSequence(foot) { it.getRelative(0, 1, 0) }.takeWhile { it.type == kind.log && it.isUpright() }.toList()
            // The four of one tree are as high as each other, but for one log. Else a kind that grows thin too stands there four times.
            fun isOne() = !kind.thin || four.map { above(it).size }.let { it.max() - it.min() <= 1 }
            val own = four.takeIf { kind.thick && left.containsAll(it) && isOne() } ?: listOf(first)
            left -= own.toSet()
            val stem = own.flatMap(::above).toMutableSet()
            if (!kind.thin && own.size > 1) stem += bent(four)
            stem.removeIf { trunks[it] != null }
            looks += 2 * stem.size
            val trunk = Trunk(kind, own, stem)
            stem.forEach { trunks[it] = trunk }
        }
    }

    /** The logs of a trunk with these [four] roots, level by level: each is straight above the last one or one block to a side. */
    private fun bent(four: List<Block>): List<Block> = generateSequence(four) { last ->
        (listOf(Triple(0, 0, 0)) + level).map { (x, _, z) -> last.map { it.getRelative(x, 1, z) } }
            .find { next -> looks += 4; next.all { it.type == four[0].type && it.isUpright() && trunks[it] == null } }
    }.flatten().toList()

    /** The trunk that [log] belongs to. Null: there is none, or it is not sure which. */
    fun trunkOf(log: Block): Trunk? {
        val nearest = nearestTrunk(log) ?: return null
        // A trunk that bends is known only once its foot has been found.
        return (listOf(nearest) + limbsOf(nearest).beside).find { log in limbsOf(it).logs }
    }

    /** The trunk that is the fewest steps away from [log], of several the first one, as in [limbsOf]. */
    private fun nearestTrunk(log: Block): Trunk? {
        val seen = hashSetOf(log)
        var edge = listOf(log)
        while (edge.isNotEmpty() && seen.size <= MOST_LOGS) {
            edge.mapNotNull(::trunkAt).reduceOrNull { one, other -> if (other.isBefore(one)) other else one }?.let { return it }
            edge = edge.flatMap(::around).filter { it.type == log.type && isInSight(it) && seen.add(it) }
        }
        return null
    }

    fun limbsOf(trunk: Trunk): Limbs = limbs.getOrPut(trunk) {
        // All branches that hang on it, with those of others, and how many steps away from it they are.
        val steps = LinkedHashMap<Block, Int>()
        trunk.stem.associateWithTo(steps) { 0 }
        val others = LinkedHashSet<Trunk>()
        val next = ArrayDeque(trunk.stem)
        // Up to so many steps nothing is left out.
        var sure = Int.MAX_VALUE
        while (next.isNotEmpty()) {
            val log = next.removeFirst()
            val step = steps.getValue(log)
            if (!isInSight(log) || steps.size > trunk.stem.size + MOST_BRANCHES || isTooLarge) {
                sure = step
                break
            }
            for (block in around(log)) {
                if (block in steps || block.type != trunk.kind.log) continue
                val other = trunkAt(block)
                if (other != null) others += other else next += block.also { steps[it] = step + 1 }
            }
        }

        // From all those trunks at once: who comes first has the log.
        val owner = HashMap<Block, Trunk>()
        var edge: Map<Block, Trunk> = (others + trunk).flatMap { one -> one.stem.map { it to one } }.toMap()
        val isAlone = others.isEmpty() || steps.size == trunk.stem.size
        if (isAlone) steps.keys.associateWithTo(owner) { trunk }
        while (!isAlone && edge.isNotEmpty()) {
            owner += edge
            val further = HashMap<Block, Trunk>()
            for ((log, whose) in edge) for (block in around(log)) {
                if (block !in steps || block in owner) continue
                if (further[block]?.isBefore(whose) != true) further[block] = whose
            }
            edge = further
        }
        val logs = steps.keys.filterTo(LinkedHashSet()) { owner[it] === trunk }
        val outside = LinkedHashSet<Block>()
        val beside = LinkedHashSet<Trunk>()
        for (log in logs) for (block in around(log)) {
            if (block in logs) continue
            outside += block
            // Another kind may touch it too.
            if (TreeKind.of(block.type) != null) (owner[block] ?: nearestTrunk(block))?.let(beside::add)
        }
        val isNear = logs.all { max(abs(it.x - start.x), abs(it.z - start.z)) <= if (start in logs) REACH else SIGHT }
        Limbs(logs, outside, beside, isNear && logs.size <= MOST_LOGS && logs.maxOf { steps.getValue(it) } <= sure / 2)
    }

    /**
     * Whether [trunk] and all whose logs touch its own are trees that grew, as far as one can see: else some of it may be a building, and the leaves
     * above that may be those of this tree. One further away that is none keeps only those that touch it.
     */
    fun isAmongTrees(trunk: Trunk): Boolean {
        val beside = limbsOf(trunk).beside
        return beside.isEmpty() || (beside + trunk).all { !isTooLarge && looksGrown(it) }
    }

    /** Stricter than for a tree that stands alone: here the leaves may be those of a neighbour. */
    private fun looksGrown(trunk: Trunk): Boolean = isSound(trunk) && (hasCrown(trunk) || lostSideOf(trunk) != null)

    /** Whether it stands as a tree does and nothing is at it that does not grow. This says nothing of its crown. */
    private fun isSound(trunk: Trunk): Boolean {
        val its = limbsOf(trunk)
        val kind = trunk.kind
        if (!its.isKnown || !trunk.isWhole || trunk.stem.size < (if (kind == TreeKind.SPRUCE && trunk.roots.size > 1) HIGH_SPRUCE else HIGH) * trunk.roots.size) return false
        if (!trunk.isAllThatStandsOf(its.logs)) return false
        if (!kind.lie && !its.logs.all(Block::isUpright)) return false
        if (its.around.any { it.type != Material.BEE_NEST && TreeKind.of(it.type) == null && isForeign(it, trunk.floor) }) return false
        return its.logs.none { it in PlacedLogs }
    }

    private fun hasCrown(trunk: Trunk): Boolean {
        val isThick = trunk.roots.size > 1
        val logs = limbsOf(trunk).logs
        // The trunk of some thick kinds bends, so theirs is looked for among all logs.
        val top = if (!isThick) trunk.stem.maxBy { it.y } else logs.sortedByDescending { it.y }.find { corner ->
            listOf(1 to 0, 0 to 1, 1 to 1).all { (x, z) -> corner.getRelative(x, 0, z) in logs }
        }
        return top != null && (if (isThick) thickCrowns else thinCrowns)[trunk.kind].orEmpty().any { bareOf(trunk, top, it).size <= it.bare }
    }

    /** The columns of the [crown] around [top] that have no leaves, without those where a neighbour was felled. */
    private fun bareOf(trunk: Trunk, top: Block, crown: Crown): Set<Pair<Int, Int>> {
        val gaps = GrownTrees.gapsOf(trunk, limbsOf(trunk).logs)
        return crown.columns.filterTo(HashMap()) { (at, levels) ->
            top.getRelative(at.first, 0, at.second).let { side -> (side.x to side.z) !in gaps && !isCovered(side, levels) }
        }.keys
    }

    /**
     * The columns that the round crown of [trunk] lacks on one side, where neighbours were felled and nobody remembers it. Null when that is not what
     * one sees. A post beside a tree may lack as little, so this counts only at a hole in a grove: several trunks that have their whole crowns touch
     * it, a shaft goes down to the soil where a trunk stood, and behind all that is bare the leaves of the grove go on. At its edge there are none.
     */
    private fun lostSideOf(trunk: Trunk): Set<Pair<Int, Int>>? {
        if (round !in thinCrowns[trunk.kind].orEmpty() || trunk.roots.size > 1) return null
        val top = trunk.stem.maxBy { it.y }
        val bare = bareOf(trunk, top, round)
        if (bare.size > LOST || bare.any { (x, z) -> abs(x) + abs(z) <= 1 }) return null
        fun hasLeaves(x: Int, z: Int) = round.columns.getValue(0 to 0).any { isCovered(top.getRelative(x, 0, z), listOf(it)) }
        val isHole = level.any { (dx, _, dz) ->
            bare.all { (x, z) -> x * dx + z * dz > 0 && (1..BEHIND).any { hasLeaves(x + dx * it, z + dz * it) } }
        }
        if (!isHole || bare.none { (x, z) -> top.getRelative(x, 0, z).isOpenToSoil(top.y - trunk.floor + NEAR) }) return null
        val beside = limbsOf(trunk).beside
        if (beside.size < WITNESSES || !beside.all { isSound(it) && hasCrown(it) }) return null
        return bare.mapTo(HashSet()) { (x, z) -> top.x + x to top.z + z }
    }

    /** Whether leaves or logs are in all those [levels] above [side]. */
    private fun isCovered(side: Block, levels: List<Int>): Boolean {
        looks += levels.size
        return levels.all { side.getRelative(0, it, 0).let { block -> isGrownLeaf(block) || TreeKind.of(block.type) != null } }
    }

    /** The leaves that may be the crown of [trunk]. Other kinds that stand close to it, or stood there, may have put theirs in the place of its own. */
    fun crownOf(trunk: Trunk): Set<Material> =
        limbsOf(trunk).let { if (it.beside.isNotEmpty() || GrownTrees.gapsOf(trunk, it.logs).isNotEmpty()) TreeKind.leaves else trunk.kind.leaves }

    /** Before [trunk] is felled: which of those around it look like trees now. Afterwards their crowns have a gap where it stood. */
    fun rememberAround(trunk: Trunk) {
        val columns = trunk.roots.flatMapTo(LinkedHashSet()) { root ->
            (-CROWN_REACH..CROWN_REACH).flatMap { x -> (-CROWN_REACH..CROWN_REACH).map { z -> root.getRelative(x, 0, z) } }
        }
        val near = columns.flatMap { foot -> (-NEAR..NEAR).map { foot.getRelative(0, it, 0) } }.also { looks += it.size }
            .filter { TreeKind.of(it.type) != null }.mapNotNullTo(LinkedHashSet(), ::trunkAt)
        // All are looked at before one is remembered: what is remembered counts as a whole crown for the next one.
        (near - trunk).filter { limbsOf(it).beside.isNotEmpty() && looksGrown(it) }
            .map { it to if (hasCrown(it)) emptySet() else lostSideOf(it).orEmpty() }
            .forEach { (one, lost) -> GrownTrees.remember(one, limbsOf(one).logs, trunk, lost) }
    }

    /** Somebody breaks the log [start], a player too. While it stands one can still see that those around it are trees. */
    fun rememberBreak() {
        val trunk = trunkAt(start) ?: return
        if (looksGrown(trunk)) rememberAround(trunk)
    }
}

/**
 * Trees that had their crown while their neighbours still stood, with their logs. Where a trunk of those neighbours is felled the crown may have a
 * gap from then on, and nowhere else. A tree is forgotten as soon as one of its logs is broken or others are there. The chunk of its root has it
 * too, so that a grove that is half felled goes on after a stop.
 */
internal object GrownTrees {
    /** So many chunks are kept in memory. One more, and the one that was not used for the longest time is read from its data the next time. */
    private const val MOST_CHUNKS = 500

    /** So many trees are kept for one chunk. */
    private const val MOST_IN_CHUNK = 256

    /** The world has it: never change it, nor the numbers in it. For each tree: its root, how many of each follow, its logs, the neighbours, the gaps. */
    private val key = NamespacedKey("graycolonycraft", "grown_trees")

    /** The logs in the trunks of the [neighbours], and the columns in which one of just those was broken: the [gaps]. */
    private class Known(val logs: Set<Long>, val neighbours: MutableSet<Long> = HashSet(), val gaps: MutableSet<Pair<Int, Int>> = HashSet())

    /** The trees whose roots are in the chunk at [x], [z]. While it is not loaded its data cannot be read or written, that is made up for. */
    private class Here(val world: World, val x: Int, val z: Int) {
        val trees = object : LinkedHashMap<Pair<TreeKind, Long>, Known>() {
            override fun removeEldestEntry(eldest: Map.Entry<Pair<TreeKind, Long>, Known>) = size > MOST_IN_CHUNK
        }
        var isRead = false
        var isChanged = false

        /** What was broken near it before it was read. */
        val broken = LinkedHashSet<Block>()

        fun breaks(log: Block) {
            if (!isRead) broken += log
            if (trees.values.removeIf { log.blockKey in it.logs }) isChanged = true
            for (known in trees.values) if (log.blockKey in known.neighbours && known.gaps.add(log.x to log.z)) isChanged = true
        }

        /** A tree that is not there any more is left out. */
        fun read() {
            if (isRead || !world.isChunkLoaded(x, z)) return
            isRead = true
            val data = world.getChunkAt(x, z).persistentDataContainer.get(key, PersistentDataType.LONG_ARRAY) ?: LongArray(0)
            var at = 0
            while (at + 4 <= data.size) {
                val root = data[at]
                val counts = (1..3).map { data[at + it] }
                at += 4
                // Not what was written here.
                if (counts.any { it < 0 || it > data.size } || at + counts.sum() > data.size) break
                val (logs, neighbours, gaps) = counts.map { count -> data.copyOfRange(at, at + count.toInt()).also { at += it.size } }
                val kind = TreeKind.of(world.getBlockAt(Block.getBlockKeyX(root), Block.getBlockKeyY(root), Block.getBlockKeyZ(root)).type) ?: continue
                trees.putIfAbsent(kind to root, Known(logs.toHashSet(), neighbours.toHashSet(), gaps.mapTo(HashSet()) { Block.getBlockKeyX(it) to Block.getBlockKeyZ(it) }))
            }
            broken.forEach(::breaks)
            broken.clear()
            // Nothing else may change here before the server stops.
            write()
        }

        fun write() {
            if (!isChanged || !isRead || !world.isChunkLoaded(x, z)) return
            val data = trees.flatMap { (tree, known) ->
                listOf(tree.second, known.logs.size.toLong(), known.neighbours.size.toLong(), known.gaps.size.toLong()) + known.logs + known.neighbours +
                    known.gaps.map { (gapX, gapZ) -> Block.getBlockKey(gapX, 0, gapZ) }
            }
            val container = world.getChunkAt(x, z).persistentDataContainer
            if (data.isEmpty()) container.remove(key) else container.set(key, PersistentDataType.LONG_ARRAY, data.toLongArray())
            isChanged = false
        }
    }

    /** The one that was used last is the last one. */
    private val chunks = LinkedHashMap<Pair<UUID, Long>, Here>(16, 0.75f, true)

    /** What is in the data of the chunks is read anew. */
    fun readAgain() = chunks.clear()

    /** Loads nothing. */
    private fun at(world: World, x: Int, z: Int): Here {
        val here = chunks.getOrPut(world.uid to Chunk.getChunkKey(x, z)) { Here(world, x, z) }
        here.read()
        if (chunks.size > MOST_CHUNKS) {
            // Its data have all that is known. One that could not be written yet stays.
            chunks.values.find { it !== here && it.isRead && !it.isChanged }?.let { chunks -= it.world.uid to Chunk.getChunkKey(it.x, it.z) }
        }
        return here
    }

    private fun at(trunk: Trunk) = trunk.roots.first().let { at(it.world, it.x shr 4, it.z shr 4) }

    private fun keyOf(trunk: Trunk) = trunk.kind to trunk.roots.first().blockKey

    private fun find(trunk: Trunk, logs: Set<Block>): Known? {
        val here = at(trunk)
        val known = here.trees[keyOf(trunk)] ?: return null
        if (logs.size == known.logs.size && logs.all { it.blockKey in known.logs }) return known
        here.trees -= keyOf(trunk)
        here.isChanged = true
        here.write()
        return null
    }

    /** [lost]: columns that are bare already. */
    fun remember(trunk: Trunk, logs: Set<Block>, beside: Trunk, lost: Set<Pair<Int, Int>>) {
        val here = at(trunk)
        val known = find(trunk, logs) ?: Known(logs.mapTo(HashSet()) { it.blockKey }).also { here.trees[keyOf(trunk)] = it }
        val isNew = known.neighbours.addAll(beside.stem.map { it.blockKey })
        if (known.gaps.addAll(lost) || isNew) here.isChanged = true
        here.write()
    }

    fun gapsOf(trunk: Trunk, logs: Set<Block>): Set<Pair<Int, Int>> = find(trunk, logs)?.gaps.orEmpty()

    /** Somebody breaks this [log], a lumberjack or a player. */
    fun onBreak(log: Block) {
        // No tree reaches further from its root.
        for (x in (log.x - REACH shr 4)..(log.x + REACH shr 4)) for (z in (log.z - REACH shr 4)..(log.z + REACH shr 4)) {
            at(log.world, x, z).run {
                breaks(log)
                write()
            }
        }
    }
}
