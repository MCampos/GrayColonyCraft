package graycolonycraft.lumber

import graycolonycraft.building.Hands
import graycolonycraft.colony.BlockPosition
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.persistence.PersistentDataType
import java.util.UUID

internal fun Block.position() = BlockPosition(world.key.toString(), x, y, z)

/** A felled tree that is not planted again yet, one sapling for each of its [roots]. They are where it stood. */
internal class Owed(val kind: TreeKind, val roots: List<BlockPosition>) {
    /** What finds no place for one finds none for another that is the same. */
    val group get() = kind to roots.size
}

/**
 * What a lumberjack has in its hands, [count] logs of [kind], and the tree it is at: its [roots], where it is planted again, and the logs that
 * are [left], from the bottom up. It has [begun] once the first log is broken. No [roots]: it is at no tree.
 */
internal class Load(var kind: TreeKind = TreeKind.OAK) {
    /** The logs, apart from all else that the lumberjack carries. */
    val wood = Hands()
    val count: Int get() = wood.count(kind.log)
    var roots: List<BlockPosition> = emptyList()
    val left = ArrayDeque<BlockPosition>()
    var begun = false

    /** The root whose sapling is being placed just now. After a stop in between one that stands there is its own; any other is somebody else's. */
    var placing: BlockPosition? = null

    /**
     * The trees for which there was no place, the oldest first. Their saplings are nowhere else: neither in the hands nor in a chest, so no courier
     * takes them away.
     */
    val owed = mutableListOf<Owed>()

    /** Only with empty hands. */
    fun take(tree: Tree) {
        check(count == 0) { "$count logs of $kind are still in the hands" }
        kind = tree.kind
        roots = tree.roots.map { it.position() }
        left.clear()
        tree.logs.mapTo(left) { it.position() }
        begun = false
    }

    /** It is at no tree any more. */
    fun leaveTree() {
        roots = emptyList()
        left.clear()
        begun = false
        placing = null
    }

    /** The saplings of the tree that it is at wait for a place. */
    fun owe() {
        owed += Owed(kind, roots)
        leaveTree()
    }

    /** Goes to plant [tree] at [places]. Only with empty hands. */
    fun plants(tree: Owed, places: List<BlockPosition>) {
        check(count == 0 && roots.isEmpty()) { "it is still at a tree" }
        owed -= tree
        kind = tree.kind
        roots = places
        left.clear()
        begun = true
    }

    /**
     * Whether the sapling at [root], one of its roots, is its own. After a crash the world may be newer than the debt: then the mark in the chunk
     * says it. No other lumberjack plants at these roots.
     */
    fun hasPlanted(world: World, root: BlockPosition): Boolean {
        if (!world.isChunkLoaded(root.x shr 4, root.z shr 4)) return false
        val block = world.getBlockAt(root.x, root.y, root.z)
        return block.type == kind.sapling && (root == placing || block in PlantedTrees)
    }

    /** All saplings that are still to be planted, also of a tree that is half down. */
    fun saplings(world: World): Map<Material, Int> {
        val felled = if (begun) roots.filter { it !in left && !hasPlanted(world, it) } else emptyList()
        return (owed + Owed(kind, felled)).filter { it.roots.isNotEmpty() }.groupBy { it.kind.sapling }.mapValues { (_, trees) -> trees.sumOf { it.roots.size } }
    }

    /**
     * What it owes is in the data of [world] all the time, so that a crash does not lose it. The tree that it is at counts too once it has begun,
     * with the logs that are left, unless [writeTo] keeps that one.
     */
    fun keepOwed(world: World, whose: UUID, withThis: Boolean = true) {
        val trees = owed.map { "${it.kind} ${write(it.roots)}" }
        val text = (if (withThis && begun) trees + "$kind ${write(roots)}|${write(left)}" else trees).joinToString(";")
        val data = world.persistentDataContainer
        if (text == data.get(owedKeyOf(whose), PersistentDataType.STRING).orEmpty()) return
        if (text.isEmpty()) data.remove(owedKeyOf(whose)) else data.set(owedKeyOf(whose), PersistentDataType.STRING, text)
    }

    /**
     * Writes it into the data of [world], which the server saves after it has stopped the plugins. A tree that is not begun is not worth it: it
     * is found again. The [wood] is by itself, see [woodOf].
     */
    fun writeTo(world: World, colony: UUID) {
        keepOwed(world, colony, withThis = false)
        if (!begun) return
        // The number was that of the logs once.
        val text = "${write(roots)};${write(left)};${write(listOfNotNull(placing))}"
        world.persistentDataContainer.set(keyOf(colony), PersistentDataType.STRING, "$kind;0;$text")
    }

    /** Takes over what [keepOwed] has put into the data of [world] for [whose]. A world without it owes nothing. */
    fun takeOwed(world: World, whose: UUID) {
        val text = world.persistentDataContainer.get(owedKeyOf(whose), PersistentDataType.STRING) ?: return
        world.persistentDataContainer.remove(owedKeyOf(whose))
        for (tree in text.split(';')) {
            val of = TreeKind.valueOf(tree.substringBefore(' '))
            val places = tree.substringAfter(' ').split('|')
            val at = read(world, places[0])
            if (places.size == 1) {
                owed += Owed(of, at)
            } else {
                // After a crash it goes on with that tree, as after a stop.
                check(wood.isEmpty && roots.isEmpty()) { "it is still at a tree" }
                kind = of
                roots = at
                left += read(world, places[1])
                begun = true
            }
        }
    }

    /** Takes over the logs [others]. False: they are not of this [kind], and it has or fells such a tree. */
    fun takeWood(others: Hands): Boolean {
        val type = others.contents.keys.singleOrNull() ?: return others.isEmpty
        if (type != kind.log) {
            if (!wood.isEmpty || roots.isNotEmpty()) return false
            kind = TreeKind.entries.find { it.log == type } ?: return false
        }
        wood.addAll(others)
        return true
    }

    companion object {
        /** By this id the logs of the lumberjack of a hut, [whose], are in the data of the world, as [Hands]. Worlds have it: never change it. */
        fun woodOf(whose: UUID): UUID = UUID.nameUUIDFromBytes("logs $whose".toByteArray())

        private fun owedKeyOf(whose: UUID) = NamespacedKey("graycolonycraft", "owed_trees_$whose")

        private fun write(places: Iterable<BlockPosition>) = places.joinToString(" ") { "${it.x},${it.y},${it.z}" }

        private fun read(world: World, places: String) = places.split(' ').filter { it.isNotEmpty() }
            .map { place -> place.split(',').map(String::toInt).let { (x, y, z) -> BlockPosition(world.key.toString(), x, y, z) } }

        private fun keyOf(colony: UUID) = NamespacedKey("graycolonycraft", "lumberjack_$colony")

        /** Takes out of the data of [world] what [writeTo] has put there. Null: nothing was. It is there no more, also when it cannot be read. */
        fun takeFrom(world: World, colony: UUID): Load? {
            val data = world.persistentDataContainer
            val text = data.get(keyOf(colony), PersistentDataType.STRING) ?: return null
            data.remove(keyOf(colony))
            val parts = text.split(';')
            val (kind, count, roots, left) = parts
            return Load(TreeKind.valueOf(kind)).also {
                it.wood.add(it.kind.log, count.toInt())
                it.roots = read(world, roots)
                it.left += read(world, left)
                it.begun = it.roots.isNotEmpty()
                it.placing = parts.getOrNull(4)?.let { place -> read(world, place).firstOrNull() }
            }
        }
    }
}
