package graycolonycraft.lumber

import org.bukkit.Axis
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.data.Orientable
import org.bukkit.block.data.type.Leaves
import org.bukkit.entity.ItemFrame
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.block.BlockMock
import org.mockbukkit.mockbukkit.world.WorldMock
import kotlin.math.abs
import kotlin.random.Random

/** The ground has its surface at this height. */
internal const val GROUND = 69

/**
 * Puts a grown tree on the ground at [x], [z]: a trunk of [height] logs, one or two by two, and a crown of leaves around its last three and on
 * top. Answers its logs.
 */
internal fun World.growTree(x: Int, z: Int, kind: TreeKind = TreeKind.OAK, height: Int = 5, thick: Boolean = !kind.thin): List<Block> {
    val wide = if (thick) 1 else 0
    val top = GROUND + height
    for (dx in 0..wide) for (dz in 0..wide) getBlockAt(x + dx, GROUND, z + dz).type = Material.DIRT
    for (y in top - 2..top + 1) for (lx in x - 2..x + 2 + wide) for (lz in z - 2..z + 2 + wide) {
        getBlockAt(lx, y, lz).takeIf { it.isEmpty }?.putLeaf(kind.leaves.first())
    }
    return (1..height).flatMap { y -> (0..wide).flatMap { dx -> (0..wide).map { dz -> getBlockAt(x + dx, GROUND + y, z + dz) } } }
        .onEach {
            it.type = kind.log
            // The mock does not know what a block drops.
            (it as BlockMock).setDrops(listOf(ItemStack.of(kind.log)))
        }
}

/** An oak or a birch with the crown that the game gives it: two wide in two levels, then one wide in two, on top without corners. */
internal fun World.growReal(x: Int, z: Int, height: Int, kind: TreeKind = TreeKind.OAK): List<Block> {
    getBlockAt(x, GROUND, z).type = Material.DIRT
    for (y in -2..1) for (dx in -2..2) for (dz in -2..2) {
        val wide = if (y < 0) 2 else 1
        if (maxOf(abs(dx), abs(dz)) > wide || abs(dx) == wide && abs(dz) == wide) continue
        getBlockAt(x + dx, GROUND + height + y, z + dz).takeIf { TreeKind.of(it.type) == null }?.putLeaf(kind.leaves.first())
    }
    return (1..height).map { getBlockAt(x, GROUND + it, z) }.onEach {
        it.type = kind.log
        (it as BlockMock).setDrops(listOf(ItemStack.of(kind.log)))
    }
}

/** The owner's grove, seen from above: a trunk at each T, the first one at 0, 0. */
internal val GROVE = listOf("TTTT.T.", "TTT.TTT", "T...T..", "T..TT.T", "TTT..TT")
    .flatMapIndexed { z, row -> row.indices.filter { row[it] == 'T' }.map { it to z } }

internal fun Block.putLeaf(type: Material, persistent: Boolean = false) {
    blockData = (type.createBlockData() as Leaves).apply { isPersistent = persistent }
}

/** What is a tree that grew, and what is somebody's. */
internal class TreesTest {
    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private val player by lazy { server.addPlayer() }

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        world = server.addSimpleWorld("world")
        for (x in -30..30) for (z in -30..30) world.getBlockAt(x, GROUND, z).type = Material.GRASS_BLOCK
        GrownTrees.readAgain()
    }

    @AfterEach
    fun stop() {
        MockBukkit.unmock()
    }

    private fun at(x: Int, y: Int, z: Int): Block = world.getBlockAt(x, GROUND + y, z)

    private fun put(type: Material, x: Int, y: Int, z: Int): Block = at(x, y, z).also { it.type = type }

    private fun judged(log: Block = at(0, 5, 0)) = judge(log) { null }

    /** Why the tree at 0, 0 stays. */
    private fun why(): String {
        val judged = judged()
        assertNull(judged.tree)
        return judged.why
    }

    private fun Block.lay(axis: Axis) {
        blockData = (blockData as Orientable).also { it.axis = axis }
    }

    @ParameterizedTest
    @EnumSource(TreeKind::class)
    fun `a grown tree of each kind is one, whole, from the bottom up`(kind: TreeKind) {
        val logs = world.growTree(0, 0, kind)
        val tree = judged().tree
        assertNotNull(tree, judged().why)
        assertEquals(kind, tree!!.kind)
        assertEquals(logs.toSet(), tree.logs.toSet())
        assertEquals(logs.size, tree.logs.size)
        assertEquals(tree.logs.sortedBy { it.y }, tree.logs)
        assertEquals(logs.filter { it.y == GROUND + 1 }.toSet(), tree.roots.toSet())
    }

    @ParameterizedTest
    @EnumSource(TreeKind::class)
    fun `it has one trunk or two by two, as its saplings grow`(kind: TreeKind) {
        world.growTree(0, 0, kind, thick = false)
        assertEquals(kind.thin, judged().tree != null)
        world.growTree(10, 10, kind, thick = true)
        // Of a kind that never grows two by two they are four trees, and those are known by their crowns.
        assertEquals(if (kind.thick) 4 else if (kind in listOf(TreeKind.OAK, TreeKind.BIRCH)) 1 else null, judged(at(10, 5, 10)).tree?.roots?.size)
    }

    @Test
    fun `branches belong to it, also over a corner, and lie only where the kind has them`() {
        val logs = world.growTree(0, 0) + put(Material.OAK_LOG, 1, 4, 1) + put(Material.OAK_LOG, 2, 5, 2)
        logs.last().lay(Axis.X)
        assertEquals(logs.toSet(), judged().tree!!.logs.toSet())
        world.growTree(10, 10, TreeKind.BIRCH)
        put(Material.BIRCH_LOG, 11, 4, 10).lay(Axis.X)
        assertEquals("a log lies", judged(at(10, 5, 10)).why)
    }

    @Test
    fun `what grows on it and beside it does not matter`() {
        world.growTree(0, 0)
        put(Material.VINE, 1, 2, 0)
        put(Material.SHORT_GRASS, 0, 1, 1)
        put(Material.SHELF_MUSHROOM, -1, 2, 0)
        put(Material.GRASS_BLOCK, -1, 1, 0)
        at(3, 4, 0).putLeaf(Material.BIRCH_LEAVES)
        assertNotNull(judged().tree, judged().why)
    }

    /** All of it grows on trees too, and falls with them. */
    @ParameterizedTest
    @EnumSource(Material::class, names = ["VINE", "PALE_HANGING_MOSS", "PALE_MOSS_CARPET", "SNOW", "LEAF_LITTER", "BROWN_MUSHROOM", "RED_MUSHROOM", "SHELF_MUSHROOM"])
    fun `what has grown on it does not matter, but what a player has put there does`(type: Material) {
        val player = server.addPlayer()
        world.growTree(0, 0)
        // At the trunk, and at a leaf away from it.
        for ((x, y, why) in listOf(Triple(1, 2, "touches it"), Triple(3, 4, "touches its leaves"))) {
            val block = put(type, x, y, 0)
            assertNotNull(judged().tree, judged().why)
            PlacedLogs.on(BlockPlaceEvent(block, block.state, block, ItemStack.of(Material.STONE), player, true, EquipmentSlot.HAND))
            assertEquals("${type.key.key} $why", why())
            server.scheduler.performTicks(1)
            PlacedLogs.on(BlockBreakEvent(block, player))
            block.type = Material.AIR
            assertNotNull(judged().tree, judged().why)
        }
    }

    @Test
    fun `a vine that a player has put under grown ones hangs on the tree too`() {
        world.growTree(0, 0)
        val vines = (4 downTo 1).map { put(Material.VINE, 3, it, 0) }
        assertNotNull(judged().tree, judged().why)
        PlacedLogs.on(BlockPlaceEvent(vines.last(), vines.last().state, vines[2], ItemStack.of(Material.VINE), server.addPlayer(), true, EquipmentSlot.HAND))
        assertEquals("vine touches its leaves", why())
    }

    @Test
    fun `sand on a leaf would fall, beside and under it it does not`() {
        world.growTree(0, 0)
        put(Material.SAND, 3, 4, 0)
        put(Material.SAND, 2, 2, 0)
        assertNotNull(judged().tree, judged().why)
        put(Material.SAND, 2, 7, 0)
        assertEquals("sand touches its leaves", why())
    }

    @Test
    fun `a cabin, a wall, a pillar, a floor and a log on the ground are none`() {
        for (x in 0..6) for (z in 0..6) for (y in 1..3) if (x in listOf(0, 6) || z in listOf(0, 6)) put(Material.OAK_LOG, x, y, z)
        assertNull(judged(at(0, 3, 0)).tree)
        for (x in 0..4) for (y in 1..2) put(Material.OAK_LOG, x - 15, y, 0)
        assertNull(judged(at(-15, 2, 0)).tree)
        for (y in 1..5) put(Material.OAK_LOG, -15, y, 10)
        assertEquals("no leaves are above its top", judged(at(-15, 5, 10)).why)
        for (x in 0..3) for (z in 0..3) put(Material.OAK_LOG, x + 15, 0, z + 15)
        assertNull(judged(at(15, 0, 15)).tree)
        put(Material.OAK_LOG, 15, 1, -15)
        assertNull(judged(at(15, 1, -15)).tree)
    }

    /** Even when nothing but the kind of its leaves tells it from a grown one. */
    @Test
    fun `a tree that a player has built is none, and one single leaf of his is enough`() {
        world.growTree(0, 0)
        at(2, 4, 2).putLeaf(Material.OAK_LEAVES, persistent = true)
        assertEquals("a player has put leaves there", why())
        at(2, 4, 2).putLeaf(Material.OAK_LEAVES)
        assertNotNull(judged().tree)
        at(1, 4, 0).putLeaf(Material.OAK_LEAVES, persistent = true)
        assertEquals("oak_leaves touches it", why())
    }

    @Test
    fun `a wall, a torch, a ladder, a fence or a floor at the trunk, also at a corner, makes it stay`() {
        world.growTree(0, 0)
        val things = listOf(
            Material.COBBLESTONE, Material.OAK_PLANKS, Material.WALL_TORCH, Material.LADDER, Material.OAK_FENCE, Material.OAK_WALL_SIGN, Material.STONE,
            Material.DIRT, Material.BEE_NEST, Material.COCOA, Material.WATER, Material.BIRCH_LOG, Material.STRIPPED_OAK_LOG, Material.OAK_WOOD,
        )
        for (type in things) for ((x, z) in listOf(1 to 0, -1 to 1)) {
            put(type, x, 2, z)
            assertEquals("${type.key.key} touches it", why())
            put(Material.AIR, x, 2, z)
        }
        put(Material.COBBLESTONE, 0, 1, 1)
        assertEquals("cobblestone touches it", why())
        put(Material.AIR, 0, 1, 1)
        assertNotNull(judged().tree)
    }

    @Test
    fun `a tree house in the leaves makes it stay, also at the last leaf that falls`() {
        world.growTree(0, 0)
        val lantern = put(Material.LANTERN, 0, 2, 2)
        assertEquals("lantern touches its leaves", why())
        lantern.type = Material.AIR
        put(Material.OAK_PLANKS, 3, 4, 0)
        assertEquals("oak_planks touches its leaves", why())
        put(Material.AIR, 3, 4, 0)
        for (x in 3..6) at(x, 4, 0).putLeaf(Material.OAK_LEAVES)
        put(Material.OAK_PLANKS, 7, 4, 0)
        assertEquals("oak_planks touches its leaves", why())
        // The seventh leaf falls in any case, and is no matter of the lumberjack.
        at(7, 4, 0).putLeaf(Material.OAK_LEAVES)
        put(Material.OAK_PLANKS, 8, 4, 0)
        assertNotNull(judged().tree, judged().why)
        at(7, 4, 0).putLeaf(Material.OAK_LEAVES, persistent = true)
        assertNotNull(judged().tree, judged().why)
    }

    @Test
    fun `an item frame at the trunk or at a leaf makes it stay`() {
        world.growTree(0, 0)
        for ((x, y) in listOf(1.05 to 2.5, 3.05 to 4.5)) {
            val frame = world.spawn(Location(world, x, GROUND + y, 0.5), ItemFrame::class.java)
            assertEquals("something hangs on it", why())
            frame.remove()
            assertNotNull(judged().tree)
        }
    }

    @Test
    fun `no trunk on the ground, or a second one that is none, makes it stay`() {
        world.growTree(0, 0)
        put(Material.STONE, 0, 0, 0)
        assertEquals("it does not stand on the ground on one trunk", why())
        // A beam from the trunk to a small hill.
        put(Material.DIRT, 0, 0, 0)
        for (x in 1..3) put(Material.OAK_LOG, x, 2, 0)
        put(Material.DIRT, 3, 1, 0)
        assertEquals(AT_LOGS, why())
        put(Material.STONE, 3, 1, 0)
        assertEquals("it stands on the ground in more than one place", why())
        // Four logs on the ground that are no square.
        world.growTree(10, 10, TreeKind.DARK_OAK)
        put(Material.AIR, 11, 1, 11)
        put(Material.DARK_OAK_LOG, 12, 1, 11)
        assertEquals("it does not stand on the ground on one trunk", judged(at(10, 5, 10)).why)
    }

    @Test
    fun `leaves of another kind, or hardly any, are no crown`() {
        world.growTree(0, 0)
        for (y in 3..6) for (x in -2..2) for (z in -2..2) if (at(x, y, z).type == Material.OAK_LEAVES) at(x, y, z).putLeaf(Material.AZALEA_LEAVES)
        assertEquals("no leaves are above its top", why())
        for (y in 3..6) for (x in -2..2) for (z in -2..2) if (at(x, y, z).type == Material.AZALEA_LEAVES) at(x, y, z).putLeaf(Material.BIRCH_LEAVES)
        assertEquals("no leaves are above its top", why())
        for (y in 3..6) for (x in -2..2) for (z in -2..2) if (at(x, y, z).type == Material.BIRCH_LEAVES) at(x, y, z).putLeaf(Material.AZALEA_LEAVES)
        for (y in 3..6) for (x in -2..2) for (z in -2..2) if (at(x, y, z).type == Material.AZALEA_LEAVES) at(x, y, z).type = Material.AIR
        at(0, 6, 0).putLeaf(Material.OAK_LEAVES)
        assertEquals("it has hardly any leaves", why())
    }

    @Test
    fun `one log that belongs to somebody makes the whole tree stay`() {
        val logs = world.growTree(0, 0)
        assertEquals("mine", judge(at(0, 5, 0)) { log -> "mine".takeIf { log == logs[1] } }.why)
    }

    @Test
    fun `a whole forest of touching logs is given up soon`() {
        for (x in -25..25) for (z in -25..25) put(Material.OAK_LOG, x, 1, z)
        val judged = judged(at(0, 1, 0))
        assertNull(judged.tree)
        assertEquals(true, judged.logs.size < 300)
    }

    @Test
    fun `mangrove and all else that is no kind of it stays`() {
        for (type in listOf(Material.MANGROVE_LOG, Material.STRIPPED_OAK_LOG, Material.OAK_WOOD, Material.CRIMSON_STEM, Material.OAK_PLANKS)) {
            world.growTree(0, 0).forEach { it.type = type }
            if (type == Material.MANGROVE_LOG) {
                for (y in 3..6) for (x in -2..2) for (z in -2..2) if (at(x, y, z).type == Material.OAK_LEAVES) at(x, y, z).putLeaf(Material.MANGROVE_LEAVES)
            }
            assertNull(judged().tree, "$type")
            for (y in 1..6) for (x in -2..2) for (z in -2..2) put(Material.AIR, x, y, z)
        }
    }

    // ---- Trees that stand close together

    /** Fells the tree as the lumberjack does, and it is planted again. Answers its logs. */
    private fun fell(root: Block): Set<Block> {
        val judged = judged(root)
        assertNotNull(judged.tree, "${root.x}, ${root.z}: ${judged.why}")
        judged.logs.forEach(::breaks)
        return judged.logs
    }

    private fun breaks(log: Block) {
        PlacedLogs.on(BlockBreakEvent(log, player))
        log.type = Material.AIR
    }

    /** Each is a tree of its own, whichever goes first, and in the end nothing is left. */
    private fun fellsAll(trees: List<List<Block>>) {
        for ((number, tree) in trees.withIndex()) {
            for (rest in trees.drop(number)) {
                val judged = judged(rest.last())
                assertEquals(rest.toSet(), judged.tree?.logs?.toSet(), "after $number at ${rest[0].x}, ${rest[0].z}: ${judged.why}")
            }
            assertEquals(tree.toSet(), fell(tree[0]))
        }
        for (x in -20..20) for (y in 1..30) for (z in -20..20) assertNull(TreeKind.of(at(x, y, z).type), "$x, $y, $z")
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 2, 3])
    fun `the grove of the owner is felled tree by tree, in any order`(order: Int) {
        assertEquals(22, GROVE.size)
        fellsAll(GROVE.map { (x, z) -> world.growReal(x, z, 4 + (x + z * 2) % 3) }.shuffled(Random(order)))
    }

    @Test
    fun `a grove may be larger than any tree, and of several kinds`() {
        val trees = (-4..4).flatMap { x -> (-4..4).map { z -> world.growReal(x, z, 5 + (x * x + z) % 2, if ((x + z) % 3 == 0) TreeKind.BIRCH else TreeKind.OAK) } }
        assertEquals(true, trees.sumOf { it.size } > 400)
        fellsAll(trees.shuffled(Random(1)))
    }

    @Test
    fun `two by two trunks side by side are one tree each, also beside thin ones`() {
        for (kind in listOf(TreeKind.DARK_OAK, TreeKind.SPRUCE, TreeKind.JUNGLE)) {
            val trees = listOf(0 to 0, 2 to 0, 4 to 1, 0 to 2, 2 to 3).map { (x, z) -> world.growTree(x, z, kind, 14, thick = true) }
            // As the game does it: spruces have leaves far down, jungle trees one level more on top.
            for (x in -2..7) for (z in -2..6) for (y in (if (kind == TreeKind.SPRUCE) 2 else 12)..16) at(x, y, z).takeIf { it.isEmpty }?.putLeaf(kind.leaves.first())
            fellsAll(if (kind == TreeKind.JUNGLE) trees + listOf(world.growTree(-1, 0, kind, 6, thick = false)) else trees)
            clear()
        }
    }

    @Test
    fun `a trunk of two by two that bends toward another one keeps its own logs`() {
        // One goes a block to the side in its upper half, so that it touches the other one.
        for ((straight, foot, bent) in listOf(Triple(3, 0, 1), Triple(0, 3, 2))) {
            val one = world.growTree(foot, 0, TreeKind.DARK_OAK, 4) +
                (5..7).flatMap { y -> (bent..bent + 1).flatMap { x -> (0..1).map { z -> put(Material.DARK_OAK_LOG, x, y, z) } } }
            val other = world.growTree(straight, 0, TreeKind.DARK_OAK, 7)
            for (x in -4..8) for (z in -3..4) for (y in 5..8) at(x, y, z).takeIf { it.isEmpty }?.putLeaf(Material.DARK_OAK_LEAVES)
            for (tree in listOf(one, other)) for (log in tree) assertEquals(tree.toSet(), judged(log).tree?.logs?.toSet(), judged(log).why)
            clear()
        }
    }

    @Test
    fun `four thin trees of a kind that may be thick are four, and a low post of spruce is none`() {
        fellsAll((0..3).map { world.growReal(it % 2, it / 2, 4 + it * 2, TreeKind.JUNGLE) })
        val spruces = (0..1).map { world.growTree(it * 2, 0, TreeKind.SPRUCE, 12, thick = true) }
        for (x in -2..5) for (z in -2..3) for (y in 1..14) at(x, y, z).takeIf { it.isEmpty }?.putLeaf(Material.SPRUCE_LEAVES)
        assertEquals(AT_LOGS, judged(spruces[0][0]).why)
    }

    /** Beside a tree of the game's shape, two by two like its trunk. */
    @Test
    fun `a post of two by two at a dark oak stays`() {
        for (high in 3..9) for (x in listOf(-2, 2)) {
            val tree = world.growTree(0, 0, TreeKind.DARK_OAK, 6)
            val post = (1..high).flatMap { y -> (0..1).flatMap { dx -> (0..1).map { dz -> put(Material.DARK_OAK_LOG, x + dx, y, dz) } } }
            for (log in listOf(tree[0], post[0])) assertNull(judged(log).tree, "$x, $high")
            clear()
        }
    }

    /** From before the plugin remembered what somebody has put down, so only the planks tell it. */
    @Test
    fun `a tree in a grove that has planks at its trunk keeps those beside it`() {
        val trees = (0..5).map { x -> world.growReal(x, 0, 5) }
        put(Material.OAK_PLANKS, -1, 1, 0)
        assertEquals("oak_planks touches it", judged(trees[0][0]).why)
        assertEquals(AT_LOGS, judged(trees[1][0]).why)
        assertNotNull(judged(trees[2][0]).tree)
    }

    @Test
    fun `two that are lower than any grown tree stay`() {
        val low = (0..1).map { x -> world.growReal(x, 0, 3) }
        assertEquals(AT_LOGS, judged(low[0][0]).why)
    }

    @Test
    fun `the last of a mixed grove is a tree too, though the leaves of the others are on it`() {
        val birch = world.growReal(0, 0, 5, TreeKind.BIRCH)
        val oaks = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1).map { (x, z) -> world.growReal(x, z, 5) }
        oaks.forEach { fell(it[0]) }
        assertNotNull(judged(birch[0]).tree, judged(birch[0]).why)
    }

    @Test
    fun `branches that meet go with the nearer trunk`() {
        val one = world.growTree(0, 0, height = 7).toMutableList()
        val other = world.growTree(6, 0, height = 7).toMutableList()
        for (x in 1..5) put(Material.OAK_LOG, x, 6, 0).also { it.lay(Axis.X) }.let { if (x <= 3) one += it else other += it }
        assertEquals(one.toSet(), judged(one[6]).tree?.logs?.toSet(), judged(one[6]).why)
        assertEquals(other.toSet(), judged(other[6]).tree?.logs?.toSet(), judged(other[6]).why)
        fell(other[0])
        assertEquals(one.toSet(), fell(one[0]))
    }

    /** Beside a tree of every height, at a side and at a corner, whoever put it there, before the plugin remembered logs. */
    @ParameterizedTest
    @EnumSource(TreeKind::class, names = ["OAK", "BIRCH"])
    fun `a post, a wall and a row of posts at a real tree stay, and the tree too`(kind: TreeKind) {
        for (tall in 4..7) for (post in 1..8) for (corner in 0..1) for (long in listOf(1, 2, 5)) {
            val tree = world.growReal(0, 0, tall)
            val his = (1..long).flatMap { x -> (1..post).map { y -> put(kind.log, x, y, corner) } }
            val name = "tree $tall, $long posts of $post, corner $corner"
            for (log in his) assertNull(judged(log).tree, name)
            assertNull(judged(tree[0]).tree, name)
            clear()
        }
    }

    /** Nothing but its shape tells it from them, and a post has another one. */
    @Test
    fun `a post in the crown of a large oak stays, and thin trees without a crown of their own shape too`() {
        val tree = world.growTree(0, 0, height = 10)
        for (x in -4..4) for (z in -4..4) for (y in 6..11) at(x, y, z).takeIf { it.isEmpty && (abs(x) < 4 || y % 2 == 0) }?.putLeaf(Material.OAK_LEAVES)
        val branch = (1..3).map { put(Material.OAK_LOG, -it, 7, 0).also { log -> log.lay(Axis.X) } }
        for (z in 0..1) for (high in 4..5) {
            val post = (1..high).map { put(Material.OAK_LOG, 3, it, z) } + (1..2).map { put(Material.OAK_LOG, it, high, z).also { log -> log.lay(Axis.X) } }
            for (log in post + tree + branch) assertNull(judged(log).tree, "$z, $high")
            post.forEach { it.type = Material.AIR }
        }
        clear()
        for (kind in listOf(TreeKind.SPRUCE, TreeKind.ACACIA, TreeKind.CHERRY, TreeKind.POPLAR)) {
            val two = (0..1).map { world.growTree(it, 0, kind, thick = false) }
            for (one in two) assertEquals(AT_LOGS, judged(one[0]).why)
            clear()
        }
    }

    @Test
    fun `a wall at a grove, a house at a tree, and posts with leaves on them stay`() {
        GROVE.forEach { (x, z) -> world.growReal(x, z, 5 + (x + z) % 2) }
        val wall = (-1..7).flatMap { x -> (1..4).map { y -> put(Material.OAK_LOG, x, y, 5) } }
        for (log in wall) assertNull(judged(log).tree, "${log.x}")
        assertNull(judged(at(1, 1, 4)).tree)
        clear()
        // Four corners of logs and walls of planks; one corner is at the tree and wholly under its leaves.
        val tree = world.growReal(0, 0, 6)
        val posts = listOf(1 to 0, 5 to 0, 1 to 4, 5 to 4).flatMap { (x, z) -> (1..5).map { put(Material.OAK_LOG, x, it, z) } }
        for (x in 2..4) for (y in 1..3) put(Material.OAK_PLANKS, x, y, 0)
        for (log in posts + tree) assertNull(judged(log).tree)
        clear()
        val row = (0..3).flatMap { x -> (1..5).map { put(Material.OAK_LOG, x, it, 0) } }
        for (x in -2..5) for (z in -2..2) for (y in 3..6) at(x, y, z).takeIf { it.isEmpty }?.putLeaf(Material.OAK_LEAVES, persistent = true)
        for (log in row) assertNull(judged(log).tree)
    }

    @Test
    fun `one log that a player has put into a grove keeps the trees that touch it, and no others`() {
        val trees = (0..11).map { x -> world.growReal(x, 0, 5) }
        PlacedLogs.on(BlockPlaceEvent(trees[2][3], trees[2][3].state, trees[2][2], ItemStack.of(Material.OAK_LOG), server.addPlayer(), true, EquipmentSlot.HAND))
        assertEquals(listOf(0, 4, 5, 6, 7, 8, 9, 10, 11), (0..11).filter { judged(trees[it][0]).tree != null })
        assertEquals(AT_LOGS, judged(trees[3][0]).why)
    }

    @Test
    fun `a neighbour that somebody has felled by hand leaves one side bare`() {
        val trees = (0..2).map { x -> world.growReal(x, 0, 5) }
        trees[0].forEach { it.type = Material.AIR }
        assertNotNull(judged(trees[1][0]).tree)
        for (y in 1..6) put(Material.AIR, 1, y, 1)
        assertEquals(AT_LOGS, judged(trees[1][0]).why)
    }

    @ParameterizedTest
    @EnumSource(Material::class, names = ["WATER", "ICE", "SEAGRASS", "TALL_SEAGRASS", "KELP", "KELP_PLANT", "LILY_PAD", "SUGAR_CANE"])
    fun `what a shore has beside the foot or below it is no obstacle`(type: Material) {
        world.growTree(0, 0)
        for ((x, y) in listOf(1 to 1, 1 to 0, -1 to 0)) put(type, x, y, 0)
        assertNotNull(judged().tree, judged().why)
    }

    @Test
    fun `the largest groves are judged with a bounded number of looks`() {
        // Nothing is closer together than this.
        for (x in -25..25) for (z in -25..25) {
            put(Material.DIRT, x, 0, z)
            for (y in 1..6) put(Material.OAK_LOG, x, y, z)
            at(x, 7, z).putLeaf(Material.OAK_LEAVES)
        }
        val grove = Grove(at(0, 6, 0))
        val trunk = grove.trunkOf(at(0, 6, 0))!!
        grove.isAmongTrees(trunk)
        grove.rememberAround(trunk)
        assertEquals(true, grove.looks < 50_000, "${grove.looks}")
    }

    @Test
    fun `a post that stands alone under leaves of two kinds stays`() {
        val post = (1..5).map { put(Material.OAK_LOG, 0, it, 0) }
        put(Material.DIRT, 0, 0, 0)
        for (y in 3..6) for (x in -2..2) for (z in -2..2) at(x, y, z).takeIf { it.isEmpty }?.putLeaf(Material.OAK_LEAVES)
        at(0, 6, 0).putLeaf(Material.BIRCH_LEAVES)
        for (log in post) assertEquals("no leaves are above its top", judged(log).why)
    }

    /** Where trees were planted once anybody may have built before the plugin remembered logs, and leaves of a neighbour may hang over it. */
    @Test
    fun `posts where trees have been planted stay`() {
        // All in one chunk: only where it is loaded the marks are kept.
        val posts = (7..8).map { x -> (1..5).map { put(Material.OAK_LOG, x, it, 7) }.also { put(Material.DIRT, x, 0, 7) } }
        for (x in 4..11) for (z in 4..10) if (z != 7 || x !in 7..8) PlantedTrees.change(at(x, 1, z).also { it.chunk.load() }, true)
        assertEquals(true, at(6, 1, 7) in PlantedTrees)
        for (y in 4..6) for (x in 5..10) at(x, y, 7).takeIf { it.isEmpty }?.putLeaf(Material.OAK_LEAVES)
        for (y in 4..6) for (x in 7..8) for (z in 8..12) at(x, y, z).putLeaf(Material.OAK_LEAVES)
        for (log in posts.flatten()) assertEquals(AT_LOGS, judged(log).why)
    }

    @Test
    fun `a post on stone at the foot of a tree, or lower, keeps the tree`() {
        for (low in listOf(1, 0, -1)) for (alone in listOf(true, false)) {
            val tree = world.growReal(0, 0, 6)
            val beside = if (alone) emptyList() else world.growReal(-1, 0, 6)
            put(Material.STONE, 1, low - 1, 0)
            val post = (low..2).map { put(Material.OAK_LOG, 1, it, 0) }
            for (log in tree + beside + post) assertNull(judged(log).tree, "$low, $alone")
            post.forEach { it.type = Material.AIR }
            put(Material.DIRT, 1, 0, 0)
            put(Material.DIRT, 1, -1, 0)
            put(Material.DIRT, 1, -2, 0)
            clear()
        }
    }

    /** Also the log in the middle, which is as near to the one as to the other. */
    @Test
    fun `whichever log is asked for, it is in the tree that is found, and that is always the same`() {
        for (way in listOf(1, -1)) for (far in 5..8) {
            val trees = listOf(0, far * way).map { world.growTree(it, 0, height = 7) }
            val branch = (1 until far).map { put(Material.OAK_LOG, it * way, 6, 0).also { log -> log.lay(Axis.X) } }
            // One that hangs on the middle of it.
            val more = put(Material.OAK_LOG, far / 2 * way, 7, 1)
            val all = trees.flatten() + branch + more
            val found = all.associateWith { judged(it).tree?.logs?.toSet() }
            for (log in all) {
                val its = found.getValue(log)
                assertNotNull(its, "$far, $way: ${judged(log).why}")
                assertEquals(true, log in its!!, "$far, $way, ${log.x}")
                for (other in its) assertEquals(its, found[other])
            }
            clear()
        }
    }

    /** Its upper logs are nearer to the other trunk than to the part of their own that stands straight. */
    @Test
    fun `a log high up in a bent trunk is that of its own tree`() {
        val one = world.growTree(0, 0, TreeKind.DARK_OAK, 4) + (5..7).flatMap { y ->
            (y - 4..y - 3).flatMap { x -> (0..1).map { z -> put(Material.DARK_OAK_LOG, x, y, z) } }
        }
        val other = world.growTree(5, 0, TreeKind.DARK_OAK, 7)
        for (x in -4..10) for (z in -3..4) for (y in 5..8) at(x, y, z).takeIf { it.isEmpty }?.putLeaf(Material.DARK_OAK_LEAVES)
        for (tree in listOf(one, other)) for (log in tree) {
            assertEquals(tree.toSet(), judged(log).tree?.logs?.toSet(), "${log.x}, ${log.y}: ${judged(log).why}")
        }
    }

    /** The branch between two oaks is as near to the one as to the other in its middle, where the birch touches it. */
    @Test
    fun `a tree that touches the middle of a branch between two others is a tree`() {
        val oaks = listOf(0, 6).map { world.growReal(0, it, 5) }
        val birch = world.growReal(1, 3, 5, TreeKind.BIRCH)
        for ((x, y, z) in listOf(Triple(-1, 4, 1), Triple(-1, 4, 2), Triple(0, 4, 3), Triple(-1, 3, 4), Triple(-1, 4, 5))) put(Material.OAK_LOG, x, y, z).lay(Axis.X)
        for (tree in oaks + listOf(birch)) assertNotNull(judged(tree[0]).tree, judged(tree[0]).why)
        assertEquals(oaks[0][0], judged(at(0, 4, 3)).tree!!.roots.single())
    }

    /** Something else than a player may have put them there, which nobody remembers: another plugin, a command. */
    @Test
    fun `posts in the places of trees that were felled stay`() {
        for (high in 4..6) {
            val trees = (0..4).map { world.growReal(it, 0, 5) }
            for (one in listOf(2, 1, 3)) fell(trees[one][0])
            clear()
            for (x in 0..1) for (y in 1..high) put(Material.OAK_LOG, x, y, 0)
            for (x in 0..1) for (y in high..high + 1) for (z in 0..5) at(x, y, z).takeIf { it.isEmpty }?.putLeaf(Material.OAK_LEAVES)
            for (y in high..high + 1) for (x in 2..4) for (z in 0..5) at(x, y, z).putLeaf(Material.OAK_LEAVES)
            for (x in 0..1) assertEquals(AT_LOGS, judged(at(x, 1, 0)).why, "$x, $high")
            clear()
        }
    }

    /** The gaps are where trees were felled, but these logs are none that were known. */
    @Test
    fun `posts of another height in the places of trees stay`() {
        val gone = listOf(0 to 1, 0 to -1)
        val trees = (listOf(0 to 0, 1 to 0) + gone).map { (x, z) -> world.growReal(x, z, 5) }
        trees.takeLast(2).forEach { fell(it[0]) }
        for (x in 0..1) assertNotNull(judged(at(x, 1, 0)).tree, judged(at(x, 1, 0)).why)
        clear()
        for (x in 0..1) world.growReal(x, 0, 6)
        for ((x, z) in gone) for (y in 1..8) put(Material.AIR, x, y, z)
        for (x in 0..1) assertEquals(AT_LOGS, judged(at(x, 1, 0)).why)
    }

    /** Two oaks with a gap on each side where others stood; the same logs are put there again, by nobody that the plugin hears of. */
    private fun twoWithGaps(between: (List<List<Block>>) -> Unit): List<Block> {
        val gone = listOf(0 to 1, 0 to -1)
        val trees = (listOf(0 to 0, 1 to 0) + gone).map { (x, z) -> world.growReal(x, z, 5) }
        between(trees)
        for (x in 0..1) world.growReal(x, 0, 5)
        for ((x, z) in gone) for (y in 1..8) put(Material.AIR, x, y, z)
        return (0..1).map { at(it, 1, 0) }
    }

    @Test
    fun `posts with the very logs of a tree that was broken stay`() {
        for (root in twoWithGaps { trees -> trees.takeLast(2).forEach { fell(it[0]) } }) assertNotNull(judged(root).tree, judged(root).why)
        clear()
        val posts = twoWithGaps { trees ->
            trees.takeLast(2).forEach { fell(it[0]) }
            trees.take(2).forEach { tree -> tree.forEach(::breaks) }
        }
        for (root in posts) assertEquals(AT_LOGS, judged(root).why)
    }

    @Test
    fun `another log that is broken above a neighbour, or below it, leaves no gap`() {
        for (y in listOf(9, -3)) {
            val roots = twoWithGaps { trees ->
                trees.forEach { assertNotNull(judged(it[0]).tree) }
                for (z in listOf(-1, 1)) breaks(put(Material.OAK_LOG, 0, y, z))
            }
            for (root in roots) assertEquals(AT_LOGS, judged(root).why)
            clear()
        }
    }

    @Test
    fun `where nobody was felled a crown may have no gap, though it has some elsewhere`() {
        val trees = listOf(0 to 0, 1 to 0, 0 to 1, 0 to -1).map { (x, z) -> world.growReal(x, z, 5) }
        trees.takeLast(2).forEach { fell(it[0]) }
        assertNotNull(judged(trees[0][0]).tree, judged(trees[0][0]).why)
        for (z in listOf(-1, 1)) for (y in 1..8) put(Material.AIR, -1, y, z)
        assertEquals(AT_LOGS, judged(trees[0][0]).why)
    }

    @Test
    fun `a neighbour that was only looked at leaves no gap`() {
        for (root in twoWithGaps { trees -> trees.forEach { assertNotNull(judged(it[0]).tree) } }) assertEquals(AT_LOGS, judged(root).why)
    }

    // ---- Oaks as they stood on a server, where somebody had felled three of them

    private fun load() {
        for (x in -3..3) for (z in -3..3) world.loadChunk(x, z)
    }

    /** Fells [some] and judges all [roots] that are left each time. */
    private fun fellsEach(some: List<Block>, roots: List<Block>) {
        for ((number, root) in some.withIndex()) {
            for (one in roots - some.take(number).toSet()) assertNotNull(judged(one).tree, "after $number at ${one.x}, ${one.z}: ${judged(one).why}")
            fell(root)
        }
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 2, 3, 4, 5])
    fun `a real grove whose neighbours were felled before is felled in any order, also over a stop`(order: Int) {
        load()
        val roots = world.growRecorded()
        assertEquals(21, roots.size)
        val shuffled = roots.shuffled(Random(order))
        for (part in shuffled.chunked(5)) {
            fellsEach(part, shuffled.dropWhile { it != part[0] })
            GrownTrees.readAgain()
        }
        for (x in 0..14) for (y in 1..17) for (z in 0..14) assertNull(TreeKind.of(at(x, y, z).type), "$x, $y, $z")
    }

    /** From the top down or from the bottom up, and the server stops afterwards. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `a player who fells some trees of a grove by hand does not keep the others from being felled`(down: Boolean) {
        load()
        val roots = world.growRecorded()
        val his = listOf(9 to 7, 8 to 8, 8 to 9, 6 to 5, 7 to 6, 5 to 8).map { (x, z) -> at(x, 1, z) }
        for (root in his) judged(root).logs.sortedBy { if (down) -it.y else it.y }.forEach(::breaks)
        GrownTrees.readAgain()
        val rest = roots - his.toSet()
        fellsEach(rest, rest)
    }

    /** The real oak at the hole without one of the signs of a hole: then it may as well be a post that stands at a grove. */
    @Test
    fun `a crown that lacks one side counts only at a hole in a grove, among three whole trees`() {
        fun why() = judged(at(9, 1, 8)).why
        world.growRecorded()
        assertNotNull(judged(at(9, 1, 8)).tree)
        // Nothing goes on behind the hole.
        for (x in 10..14) for (z in 5..14) for (y in 1..17) if (at(x, y, z).type == Material.OAK_LEAVES && x >= 11) put(Material.AIR, x, y, z)
        assertEquals(AT_LOGS, why())
        world.growRecorded()
        // No trunk can have stood on stone.
        for (x in 10..11) for (z in 8..10) put(Material.STONE, x, 0, z)
        assertEquals(AT_LOGS, why())
        world.growRecorded()
        // Right at the trunk something is bare.
        for (y in 2..5) put(Material.AIR, 10, y, 8)
        assertEquals(AT_LOGS, why())
        world.growRecorded()
        assertNotNull(judged(at(9, 1, 8)).tree)
        // Fewer trees touch it.
        for (log in judged(at(8, 1, 9)).logs) log.type = Material.AIR
        assertEquals(AT_LOGS, why())
    }

    /** From before the plugin remembered logs: posts, one alone and in rows, at the edge of a grove, where three trees and more touch each. */
    @Test
    fun `posts at the edge of a grove stay, whatever their height`() {
        for (high in 1..9) for (long in 1..3) {
            for (x in 0..5) for (z in 0..2) world.growReal(x, z, 5 + (x + z) % 2)
            val posts = (1..long).map { x -> (1..high).map { put(Material.OAK_LOG, x, it, 3) } }
            for (log in posts.flatten()) assertNull(judged(log).tree, "$high, $long")
            clear()
        }
    }

    /** The world has it. */
    private val kept = NamespacedKey("graycolonycraft", "grown_trees")

    /** More chunks than are kept in memory, and one that is not loaded while a neighbour is felled. */
    @Test
    fun `what the chunks remember is not lost when others are looked at, nor when one is not loaded`() {
        load()
        val trees = (6..8).map { world.growReal(it, 6, 5) }
        fell(trees[0][0])
        val chunk = trees[0][0].chunk
        val before = chunk.persistentDataContainer.get(kept, PersistentDataType.LONG_ARRAY)!!.toList()
        for (x in 100..700) GrownTrees.onBreak(world.getBlockAt(x * 16, GROUND, 0))
        // Something changes in the chunk, and what it knew is still there.
        world.growReal(6, 12, 5)
        world.growReal(7, 12, 5)
        fell(at(6, 1, 12))
        val after = chunk.persistentDataContainer.get(kept, PersistentDataType.LONG_ARRAY)!!.toList()
        assertEquals(true, after.containsAll(before) && after.size > before.size)

        assertNotNull(judged(trees[1][0]).tree)
        GrownTrees.readAgain()
        world.unloadChunk(0, 0)
        trees[1].forEach { GrownTrees.onBreak(it); it.type = Material.AIR }
        world.loadChunk(0, 0)
        // The second time from the data alone, as after a stop.
        repeat(2) {
            assertEquals(setOf(6 to 6, 7 to 6), GrownTrees.gapsOf(Grove(trees[2][0]).trunkOf(trees[2][0])!!, trees[2].toSet()))
            GrownTrees.readAgain()
        }
    }

    @Test
    fun `what is kept in the chunk is forgotten with the tree`() {
        load()
        val trees = (6..8).map { world.growReal(it, 6, 5) }
        val chunk = trees[0][0].chunk
        fell(trees[0][0])
        assertEquals(true, chunk.persistentDataContainer.has(kept))
        trees.drop(1).forEach { fell(it[0]) }
        assertEquals(false, chunk.persistentDataContainer.has(kept))
    }

    private fun clear() {
        for (x in -10..12) for (y in 1..12) for (z in -10..12) if (!at(x, y, z).isEmpty) put(Material.AIR, x, y, z)
    }
}
