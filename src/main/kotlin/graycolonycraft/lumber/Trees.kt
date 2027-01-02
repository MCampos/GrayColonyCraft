package graycolonycraft.lumber

import org.bukkit.HeightMap
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Beehive
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Directional
import org.bukkit.block.data.type.Leaves
import org.bukkit.entity.Hanging
import org.bukkit.persistence.PersistentDataType
import org.bukkit.util.BoundingBox
import kotlin.math.abs

// What is a tree that grew, and what may be somebody's building. In doubt it is a building. Server thread only.

/**
 * The kinds that are felled. [thin] and [thick] say whether its trunk may be one block or two by two: a sapling of this kind grows
 * again like that. The branches of some kinds [lie]. The world's data hold these names: never rename one.
 */
internal enum class TreeKind(
    val log: Material,
    val sapling: Material,
    val thin: Boolean,
    val thick: Boolean,
    val lie: Boolean,
    /** So far from its trunk a grown tree reaches at most, along x and z, and [wideCrown] a thick one. Measured. */
    val crown: Int,
    val wideCrown: Int,
    vararg leaves: Material,
) {
    OAK(Material.OAK_LOG, Material.OAK_SAPLING, true, false, true, 7, 7, Material.OAK_LEAVES),
    BIRCH(Material.BIRCH_LOG, Material.BIRCH_SAPLING, true, false, false, 2, 2, Material.BIRCH_LEAVES),
    SPRUCE(Material.SPRUCE_LOG, Material.SPRUCE_SAPLING, true, true, false, 3, 4, Material.SPRUCE_LEAVES),
    JUNGLE(Material.JUNGLE_LOG, Material.JUNGLE_SAPLING, true, true, false, 2, 7, Material.JUNGLE_LEAVES),
    ACACIA(Material.ACACIA_LOG, Material.ACACIA_SAPLING, true, false, false, 6, 6, Material.ACACIA_LEAVES),
    CHERRY(Material.CHERRY_LOG, Material.CHERRY_SAPLING, true, false, true, 8, 8, Material.CHERRY_LEAVES),
    POPLAR(
        Material.POPLAR_LOG, Material.POPLAR_SAPLING, true, false, true, 7, 7,
        Material.RED_POPLAR_LEAVES, Material.ORANGE_POPLAR_LEAVES, Material.YELLOW_POPLAR_LEAVES,
    ),
    DARK_OAK(Material.DARK_OAK_LOG, Material.DARK_OAK_SAPLING, false, true, false, 5, 5, Material.DARK_OAK_LEAVES),
    PALE_OAK(Material.PALE_OAK_LOG, Material.PALE_OAK_SAPLING, false, true, false, 5, 5, Material.PALE_OAK_LEAVES),
    ;

    val leaves: Set<Material> = leaves.toSet()

    companion object {
        private val byLog = entries.associateBy { it.log }

        fun of(log: Material): TreeKind? = byLog[log]

        /** Of all kinds. Where two stand close together the one that grew last has put its leaves above the other one too. */
        val leaves: Set<Material> = entries.flatMapTo(HashSet()) { it.leaves }
    }
}

/** A tree that may be felled: its [logs] from the bottom up, and the [roots] among them, which stand on the ground. */
internal class Tree(val kind: TreeKind, val logs: List<Block>, val roots: List<Block>)

/** What was found out about the [logs] of one trunk: the [tree], or [why] they stay. [hasCrown] says that they look like a tree all the same. */
internal class Judgement(val logs: Set<Block>, val tree: Tree?, val why: String = "", val hasCrown: Boolean = tree != null)

/** Leaves further from a log than this fall in any case (net.minecraft LeavesBlock). */
private const val LEAF_REACH = 6

/** So far from its logs leaves are cut from a tree. */
private const val CUT_REACH = 3

/** So far around its first log everything must be loaded to judge a tree: logs, leaves, and what touches those. */
internal const val JUDGED = REACH + LEAF_REACH + 1

private const val MOST_LEAVES = 3000

/** Fewer leaves of its own are no crown. */
private const val FEWEST_LEAVES = 20

/** What grows by itself between trees, or hangs on them, and nobody builds with. */
private val growing: Set<Material> = Tag.SAPLINGS.values + Tag.SMALL_FLOWERS.values + PlacedLogs.hanging + setOf(
    Material.AIR, Material.CAVE_AIR, Material.SHORT_GRASS, Material.TALL_GRASS, Material.FERN, Material.LARGE_FERN, Material.BUSH,
    Material.DEAD_BUSH, Material.FIREFLY_BUSH, Material.SWEET_BERRY_BUSH, Material.PINK_PETALS, Material.WILDFLOWERS, Material.SUNFLOWER,
    Material.LILAC, Material.ROSE_BUSH, Material.PEONY, Material.SUGAR_CANE, Material.LILY_PAD,
)

/** What a shore has beside a trunk, not higher than its foot. */
private val wet: Set<Material> = setOf(
    Material.WATER, Material.ICE, Material.SEAGRASS, Material.TALL_SEAGRASS, Material.KELP, Material.KELP_PLANT,
)

/** What the ground is made of. Players build with it too, so beside a trunk only where the trunk begins. */
internal val ground: Set<Material> = Tag.SUBSTRATE_OVERWORLD.values + setOf(
    Material.STONE, Material.GRANITE, Material.DIORITE, Material.ANDESITE, Material.DEEPSLATE, Material.TUFF, Material.CALCITE,
    Material.GRAVEL, Material.CLAY, Material.SAND, Material.SANDSTONE, Material.RED_SAND, Material.SNOW_BLOCK, Material.COAL_ORE,
    Material.COPPER_ORE, Material.IRON_ORE,
)

/** What may touch leaves that fall, besides what is above: they take none of it along. */
private val besideLeaves: Set<Material> = ground + wet + Tag.OVERWORLD_NATURAL_LOGS.values + setOf(
    Material.BROWN_MUSHROOM_BLOCK, Material.RED_MUSHROOM_BLOCK, Material.MUSHROOM_STEM, Material.BEE_NEST,
)

/** What grows by itself, besides the leaves. */
private val natural: Set<Material> = growing + besideLeaves

/** What players put into a garden or beside a way, however high: it is no wall and no roof. */
private val small: Set<Material> = listOf(
    Tag.FENCES, Tag.FENCE_GATES, Tag.ALL_SIGNS, Tag.BANNERS, Tag.PRESSURE_PLATES, Tag.FLOWER_POTS, Tag.CANDLES, Tag.LANTERNS, Tag.CHAINS, Tag.LEAVES,
).flatMapTo(hashSetOf(Material.CACTUS, Material.BAMBOO, Material.END_ROD)) { it.values }

/** What a growing tree would take the place of (the tag replaceable_by_trees of the game) and somebody may have planted. */
private val flowers: Set<Material> = Tag.SMALL_FLOWERS.values + setOf(
    Material.SUNFLOWER, Material.LILAC, Material.ROSE_BUSH, Material.PEONY, Material.PITCHER_PLANT,
)

internal val touching = (-1..1).flatMap { x -> (-1..1).flatMap { y -> (-1..1).map { z -> Triple(x, y, z) } } } - Triple(0, 0, 0)
private val faces = touching.filter { (x, y, z) -> abs(x) + abs(y) + abs(z) == 1 }

internal val level = faces.filter { it.second == 0 }

internal fun Block.beside(way: Triple<Int, Int, Int>) = getRelative(way.first, way.second, way.third)

/** Whether a sapling that is planted on it grows. */
internal fun Block.isSoil() = Tag.SUBSTRATE_OVERWORLD.isTagged(type)

/** Whether from here down to soil, at most [deep] blocks, there is nothing but air and plants: a trunk may have stood there. */
internal fun Block.isOpenToSoil(deep: Int): Boolean =
    generateSequence(this) { it.getRelative(0, -1, 0) }.take(deep + 1).find { it.type !in growing }?.isSoil() == true

/** Whether every chunk is loaded that is [margin] blocks away from [x], [z] or less. */
internal fun World.isLoadedAround(x: Int, z: Int, margin: Int): Boolean {
    fun chunks(at: Int) = ((at - margin) shr 4)..((at + margin) shr 4)
    return chunks(x).all { cx -> chunks(z).all { cz -> isChunkLoaded(cx, cz) } }
}

/**
 * Judges the tree that the log [start] belongs to. Others may stand so close that their logs touch its own, see [Grove]. [belongs] says to whom a
 * single log belongs that must stay, or null. With [cutsNests] a bee nest that grew there is no reason to stay. Everything [JUDGED] blocks around must be
 * loaded.
 */
internal fun judge(start: Block, cutsNests: Boolean = false, belongs: (Block) -> String?): Judgement {
    val kind = TreeKind.of(start.type) ?: return Judgement(setOf(start), null, "not a log of a tree")
    val grove = Grove(start)
    val trunk = grove.trunkOf(start) ?: return Judgement(setOf(start), null, NO_TRUNK)
    val limbs = grove.limbsOf(trunk)
    val logs = limbs.logs
    val top = logs.maxOf { it.y }
    fun stays(why: String) = Judgement(logs + start, null, why, logs.any { it.y == top && it.getRelative(0, 1, 0).let { leaf -> leaf.type in TreeKind.leaves && isGrownLeaf(leaf) } })

    if (!limbs.isKnown || grove.isTooLarge) return stays(TOO_LARGE)
    val floor = trunk.floor
    val trees = limbs.beside.flatMapTo(HashSet()) { grove.limbsOf(it).logs }
    val (nests, others) = limbs.around.filter { it !in trees }.partition { cutsNests && isGrownNest(it) }
    nests.firstNotNullOfOrNull(belongs)?.let { return stays(it) }
    others.find { isForeign(it, floor) }?.let {
        return stays(if (cutsNests && it.type == Material.BEE_NEST) "somebody has put a nest there" else "${it.type.key.key} touches it")
    }
    if (!trunk.isWhole) return stays(NO_TRUNK)
    if (!trunk.isAllThatStandsOf(logs)) return stays("it stands on the ground in more than one place")
    if (!kind.lie && !logs.all(Block::isUpright)) return stays("a log lies")
    logs.firstNotNullOfOrNull(belongs)?.let { return stays(it) }
    whyNoCrown(logs, grove.crownOf(trunk))?.let { return stays(it) }
    if (!grove.isAmongTrees(trunk)) return stays(AT_LOGS)
    grove.rememberAround(trunk)

    return Judgement(logs, Tree(kind, logs.sortedWith(compareBy({ it.y }, { it.x }, { it.z })), trunk.roots))
}

private const val NO_TRUNK = "it does not stand on the ground on one trunk"
private const val TOO_LARGE = "it is too large"
internal const val AT_LOGS = "it touches logs that may be part of a building"
internal const val OUTSIDE = "it is not wholly inside the claim"
internal const val TOO_CLOSE = "it is too close to the"
internal const val PROTECTED = "something does not let it be felled"
internal const val SHUT_NEST = "the bees cannot get out of its nest"
internal const val NO_WAY = "there is no place to stand beside it"

/** Why trees stay, for the owner: for one of them and for several. */
internal fun inPlainWords(why: String): Pair<String, String> = when {
    why == OUTSIDE -> "stands outside your border" to "stand outside your border"
    why.startsWith(TOO_CLOSE) -> "stands too close to a building" to "stand too close to a building"
    why.startsWith("bee_nest") -> "has a bee nest" to "have a bee nest"
    why == SHUT_NEST -> "has a bee nest that is blocked" to "have a bee nest that is blocked"
    why == TOO_LARGE -> "is too large" to "are too large"
    why == PROTECTED -> "is in a protected place" to "are in a protected place"
    why == NO_WAY -> "cannot be reached" to "cannot be reached"
    why == AT_LOGS || why == NO_TRUNK -> "may be part of a building" to "may be part of a building"
    else -> "has something attached that somebody may have built" to "have something attached that somebody may have built"
}

/** Whether something is at [log] now that did not grow there, while the tree of this [kind] that begins at [floor] is felled. [cutsNests] as in [judge]. */
internal fun isTouched(log: Block, kind: TreeKind, floor: Int, cutsNests: Boolean = false): Boolean =
    touching.map(log::beside).filterNot { cutsNests && isGrownNest(it) }.any { it.type != kind.log && (TreeKind.of(it.type) == null || it in PlacedLogs) && isForeign(it, floor) }

/**
 * Whether [block] is a bee nest that nobody has put there. A beehive is never one. The nest of a tree that grows always faces south (net.minecraft
 * BeehiveDecorator), so one that faces another way is somebody's, also when it is from before [PlacedLogs] has known of nests.
 */
internal fun isGrownNest(block: Block) =
    block.type == Material.BEE_NEST && (block.blockData as? Directional)?.facing == BlockFace.SOUTH && block !in PlacedLogs

/**
 * Lets the bees out of the nest or hive at [block], and they are angry at nobody. False: some cannot get out, for example because something is right
 * before it.
 */
internal fun letBeesOut(block: Block): Boolean {
    val nest = block.getState(false) as? Beehive ?: return true
    for (bee in nest.releaseEntities()) {
        bee.anger = 0
        bee.target = null
    }
    return (block.getState(false) as? Beehive)?.entityCount.let { it == null || it == 0 }
}

/** Whether [block], which touches a log of a tree that begins at [floor], is something that does not grow there. */
internal fun isForeign(block: Block, floor: Int): Boolean {
    val type = block.type
    return type !in growing && !((type in ground || type in wet) && block.y <= floor) && !isGrownLeaf(block) || isPlaced(block)
}

/** Whether somebody has put [block] there, or one that hangs down from it, although it could have grown. */
private fun isPlaced(block: Block): Boolean =
    block.type in PlacedLogs.hanging && (block in PlacedLogs || block.getRelative(0, -1, 0).let { it.type == block.type && isPlaced(it) })

/**
 * The leaves of these kinds that have grown at the [logs] of one tree and at no other, those right beside a log first. Each has to hang on these logs alone,
 * by the distance that the game keeps in it: one that is as near to another tree is not in it.
 */
internal fun ownLeaves(logs: Set<Block>, kinds: Set<Material>): List<Block> {
    val all = ArrayList<Block>()
    var edge = logs
    for (away in 1..CUT_REACH) {
        fun distance(block: Block) = if (Tag.LOGS.isTagged(block.type)) 0 else (block.blockData as? Leaves)?.distance
        edge = edge.flatMap { from -> faces.map(from::beside) }.toCollection(LinkedHashSet()).filterTo(LinkedHashSet()) { leaf ->
            leaf.type in kinds && isGrownLeaf(leaf) && distance(leaf) == away && faces.map(leaf::beside).all { it in edge || distance(it) != away - 1 }
        }
        all += edge
    }
    return all
}

internal fun isGrownLeaf(block: Block) = (block.blockData as? Leaves)?.isPersistent == false

/** Null when the leaves at the [logs], of the kinds [its], are a crown and nothing of a player's is at them. */
private fun whyNoCrown(logs: Set<Block>, its: Set<Material>): String? {
    val top = logs.maxOf { it.y }
    if (logs.none { it.y == top && it.getRelative(0, 1, 0).type in its }) return "no leaves are above its top"
    val leaves = HashSet<Block>()
    return whatIsAtCrown(logs, leaves) ?: "it has hardly any leaves".takeIf { leaves.count { it.type in its } < FEWEST_LEAVES }
}

/** Looks at every leaf that could fall when the [logs] are gone, and adds it to [leaves]. Null when nothing of a player's is at them. */
internal fun whatIsAtCrown(logs: Collection<Block>, leaves: MutableSet<Block> = HashSet()): String? {
    var edge = logs
    // Once more than the leaves reach, for what touches the last ones.
    for (step in 0..LEAF_REACH) {
        val further = ArrayList<Block>()
        for (from in edge) for (way in faces) {
            val block = from.beside(way)
            if (block in leaves) continue
            val type = block.type
            if (Tag.LEAVES.isTagged(type)) {
                if (step == LEAF_REACH) continue
                if (!isGrownLeaf(block)) return "a player has put leaves there"
                leaves += block
                further += block
            } else if (step > 0 && (type !in growing && type !in besideLeaves || isPlaced(block) || way.second == 1 && type.hasGravity())) {
                return "${type.key.key} touches its leaves"
            }
        }
        if (leaves.size > MOST_LEAVES) return "it has too many leaves"
        edge = further
    }
    // Frames and pictures hang on leaves too.
    val box = (logs + leaves).map(BoundingBox::of).reduce(BoundingBox::union).expand(1.0)
    return "something hangs on it".takeIf { logs.first().world.getNearbyEntities(box) { it is Hanging }.isNotEmpty() }
}

/** Whether a tree that grows has to leave [block] alone, although the game would put a leaf there: a flower, or what somebody has put down. */
internal fun isKept(block: Block): Boolean =
    block.type in flowers || (block.blockData as? Leaves)?.isPersistent == true || isPlaced(block)

/** Whether somebody has put [block] down that a sapling would take the place of. */
internal fun Block.isSomebodys() = isPlaced(this)

/** What is in a column of the land: the height of the highest log or sapling of a [tree], and of the highest part of a building. */
internal class Column(val tree: Int, val built: Int) {
    companion object {
        const val NONE = Int.MIN_VALUE
    }
}

/**
 * Looks from the sky down to the ground at [x], [z], and one block around. A building is what stands like a wall or a roof: a solid block that does
 * not grow by itself and is not [small], with another one or with air right below it. So a chest, a floor on the ground or a lamp on a fence is
 * none. Of the stone that the ground is made of only what hardly comes by itself counts, see [isCeiling] and [isThin]; an overhang is none.
 */
internal fun World.columnAt(x: Int, z: Int): Column {
    var tree = Column.NONE
    for (y in getHighestBlockYAt(x, z, HeightMap.WORLD_SURFACE) downTo minHeight) {
        val block = getBlockAt(x, y, z)
        val type = block.type
        if (type.isAir) continue
        val below = block.getRelative(0, -1, 0)
        if (type in ground) return Column(tree, if (isCeiling(block) || isThin(block) && isThin(below)) y else Column.NONE)
        if (isPart(block) && (below.isEmpty || isPart(below))) return Column(tree, y)
        if (tree == Column.NONE && (TreeKind.of(type) != null && block !in PlacedLogs || Tag.SAPLINGS.isTagged(type))) tree = y
    }
    return Column(tree, Column.NONE)
}

private fun isPart(block: Block): Boolean {
    val type = block.type
    if (!type.isSolid || type in small) return false
    // Last, because it reads the data of the chunk.
    return type !in natural || Tag.LOGS.isTagged(type) && block in PlacedLogs
}

/** The middle of a flat piece of stone, one block thick and three wide each way, with air below. The edge of a cliff hangs over too. */
private fun isCeiling(block: Block): Boolean {
    fun hangs(one: Block) = one.type in ground && !one.isSoil() && one.getRelative(0, -1, 0).isEmpty
    return hangs(block) && level.all { hangs(block.beside(it)) }
}

/** Stone with air on two opposite sides. Earth is none: nobody can tell it from a hill. */
private fun isThin(block: Block): Boolean = block.type in ground && !block.isSoil() &&
    (block.getRelative(1, 0, 0).isEmpty && block.getRelative(-1, 0, 0).isEmpty || block.getRelative(0, 0, 1).isEmpty && block.getRelative(0, 0, -1).isEmpty)

/** Remembers in the data of its chunk where a lumberjack has planted a sapling, until somebody else plants one there. */
internal object PlantedTrees {
    /** The world has it: never change it, nor the numbers in it. */
    private val key = NamespacedKey("graycolonycraft", "planted_trees")

    private fun numberOf(block: Block) = (block.x and 15) or ((block.z and 15) shl 4) or (block.y shl 8)

    private fun of(block: Block): IntArray = block.chunk.persistentDataContainer.get(key, PersistentDataType.INTEGER_ARRAY) ?: IntArray(0)

    operator fun contains(block: Block): Boolean = numberOf(block) in of(block)

    /** All within [radius] of a column, along x and z. Loads nothing. Of some the sapling may be gone. */
    fun near(world: World, x: Int, z: Int, radius: Int): List<Block> = ((x - radius shr 4)..(x + radius shr 4)).flatMap { chunkX ->
        ((z - radius shr 4)..(z + radius shr 4)).filter { world.isChunkLoaded(chunkX, it) }.flatMap { chunkZ ->
            of(world.getBlockAt(chunkX shl 4, 0, chunkZ shl 4)).map { world.getBlockAt((chunkX shl 4) + (it and 15), it shr 8, (chunkZ shl 4) + (it shr 4 and 15)) }
        }
    }.filter { it.x in x - radius..x + radius && it.z in z - radius..z + radius }

    /** Loads nothing: whoever hears of a block that is placed may have unloaded it. */
    fun change(block: Block, planted: Boolean) {
        if (!block.world.isChunkLoaded(block.x shr 4, block.z shr 4)) return
        val before = of(block)
        val number = numberOf(block)
        if ((number in before) == planted) return
        val now = if (planted) before + number else before.filter { it != number }.toIntArray()
        val data = block.chunk.persistentDataContainer
        if (now.isEmpty()) data.remove(key) else data.set(key, PersistentDataType.INTEGER_ARRAY, now)
    }
}
