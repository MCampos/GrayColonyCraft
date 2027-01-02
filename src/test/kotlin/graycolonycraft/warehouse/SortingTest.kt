package graycolonycraft.warehouse

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.building.Stock
import graycolonycraft.building.blockAt
import graycolonycraft.colony.BlockPosition
import net.kyori.adventure.text.Component.text
import org.bukkit.Material
import org.bukkit.block.ShulkerBox
import org.bukkit.enchantments.Enchantment
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.BlockStateMeta
import org.bukkit.inventory.meta.BundleMeta
import org.bukkit.inventory.meta.Damageable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import kotlin.random.Random

/** What goes where in the chests of a Warehouse, without anybody who carries it. */
internal class SortingTest {
    private lateinit var server: ServerMock
    private lateinit var world: WorldMock

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        world = server.addSimpleWorld("world")
    }

    @AfterEach
    fun stop() = MockBukkit.unmock()

    private fun stock(x: Int, data: String, y: Int = 70): Stock {
        val place = BlockPosition(world.key.toString(), x, y, 4)
        world.blockAt(place).type = Material.CHEST
        world.blockAt(place).blockData = server.createBlockData("minecraft:$data")
        val house = Building(UUID.randomUUID(), UUID.randomUUID(), WAREHOUSE, 3, place, Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
        return Stock(world, house, place, "the Warehouse")
    }

    private fun single(x: Int) = stock(x, "chest[facing=south,type=single]")

    /** Who looks at chests that face south has the west on the left. */
    private fun double(x: Int) = listOf(stock(x, "chest[facing=south,type=right]"), stock(x + 1, "chest[facing=south,type=left]"))

    private fun Stock.fill(vararg stacks: ItemStack) = stacks.forEachIndexed { i, stack -> set(i, stack) }
    private fun Stock.types() = slots().filterNotNull().map { it.type }.toSet()
    private fun of(type: Material, count: Int = 1) = ItemStack.of(type, count)
    private fun countsIn(chests: List<Stock>) = chests.flatMap { it.slots() }.filterNotNull().groupingBy { it.asOne() }.fold(0) { sum, one -> sum + one.amount }

    @Test
    fun `things find their group`() {
        val expected = mapOf(
            Group.WOOD to listOf(Material.OAK_LOG, Material.BIRCH_PLANKS, Material.STICK, Material.OAK_DOOR, Material.OAK_SIGN, Material.CHEST, Material.LADDER),
            Group.STONE to listOf(Material.COBBLESTONE, Material.DIRT, Material.SAND, Material.GRAVEL, Material.STONE_BRICKS, Material.FURNACE, Material.CLAY_BALL),
            Group.METAL to listOf(Material.IRON_INGOT, Material.RAW_IRON, Material.COAL, Material.DIAMOND, Material.IRON_ORE, Material.GOLD_NUGGET, Material.IRON_BLOCK, Material.LANTERN),
            Group.FOOD to listOf(Material.BREAD, Material.WHEAT, Material.WHEAT_SEEDS, Material.OAK_SAPLING, Material.EGG, Material.CARROT, Material.PUMPKIN, Material.BEEF),
            Group.TOOLS to listOf(Material.IRON_PICKAXE, Material.BOW, Material.ARROW, Material.SHEARS, Material.LEATHER_BOOTS, Material.SHIELD),
            Group.REST to listOf(Material.STRING, Material.SHULKER_BOX, Material.BUNDLE, Material.ENDER_PEARL, Material.PAPER),
        )
        for ((group, types) in expected) assertEquals(types.associateWith { group }, types.associateWith(Group::of))
        Material.entries.filter { !it.name.startsWith("LEGACY_") && it.isItem }.forEach(Group::of)
    }

    @Test
    fun `of two double chests side by side each has its own halves`() {
        val (one, two) = double(0) to double(2)
        assertEquals(listOf(one, two), world.asChests(listOf(two[1], one[0], two[0], one[1])).sortedBy { it[0].chest.x })
        // Half of one that has lost the other half, beside a chest of a player that is not in the list.
        assertEquals(listOf(listOf(one[0])), world.asChests(listOf(one[0])))
        assertEquals(listOf(listOf(one[0]), listOf(two[1])), world.asChests(listOf(one[0], two[1])))
    }

    @Test
    fun `who has things for several chests goes from floor to floor only once`() {
        val chests = listOf(0 to 70, 1 to 74, 2 to 70, 3 to 78, 4 to 74).map { (x, y) -> stock(x, "chest[facing=south,type=single]", y) }
        val types = listOf(Material.OAK_LOG, Material.COBBLESTONE, Material.BREAD, Material.STRING, Material.EGG)
        chests.zip(types).forEach { (chest, type) -> chest.fill(of(type)) }
        assertEquals(listOf(0, 2, 1, 4, 3), world.stopsFor(chests, types.associateWith { 3 }, null).map { it.chest.chest.x })
    }

    @Test
    fun `all that lies there is there afterwards, and nothing has changed about it`() {
        val special = listOf(
            of(Material.IRON_PICKAXE).apply { editMeta { (it as Damageable).damage = 40 } },
            of(Material.IRON_PICKAXE).apply { addUnsafeEnchantment(Enchantment.EFFICIENCY, 3) },
            of(Material.IRON_PICKAXE),
            of(Material.OAK_LOG, 20).apply { editMeta { it.displayName(text("Mine")) } },
            of(Material.SHULKER_BOX).apply {
                editMeta { meta -> (meta as BlockStateMeta).blockState = (meta.blockState as ShulkerBox).apply { inventory.addItem(of(Material.DIAMOND, 12)) } }
            },
            of(Material.BUNDLE).apply { editMeta { (it as BundleMeta).addItem(of(Material.EMERALD, 5)) } },
        )
        val plain = listOf(Material.OAK_LOG, Material.COBBLESTONE, Material.BREAD, Material.STRING, Material.EGG, Material.IRON_INGOT)
        repeat(20) { seed ->
            val random = Random(seed)
            val chests = listOf(listOf(single(-3)), double(0), double(2), double(4))
            val all = chests.flatten()
            for (stock in all) for (slot in 0 until 27) {
                val type = plain.random(random)
                stock.set(slot, if (random.nextInt(10) == 0) special.random(random) else if (random.nextInt(3) == 0) null else of(type, 1 + random.nextInt(type.maxStackSize)))
            }
            val before = countsIn(all)
            val used = all.sumOf { it.slots().filterNotNull().size }
            val sorting = Sorting(chests)
            assertTrue(sorting.isRight)
            assertTrue(sorting.write())
            assertEquals(before, countsIn(all))
            assertEquals(used - sorting.won, all.sumOf { it.slots().filterNotNull().size })
            // Of everything there is at most one stack that is not full, and it lies together.
            val now = chests.flatten().flatMap { it.slots() }.filterNotNull()
            assertTrue(now.groupBy { it.asOne() }.values.all { same -> same.count { it.amount < it.maxStackSize } <= 1 })
            assertEquals(now.map { it.asOne() }.distinct().size, now.map { it.asOne() }.zipWithNext().count { (a, b) -> a != b } + 1)
            assertEquals(0, Sorting(chests).touched.size)
        }
    }

    @Test
    fun `each group begins in a chest of its own while there are enough`() {
        val chests = listOf(listOf(single(-3)), double(0), double(2), double(4))
        val all = chests.flatten()
        all.forEach { it.fill(of(Material.BREAD, 64), of(Material.OAK_LOG, 64), of(Material.STONE, 64), of(Material.STRING, 64)) }
        assertTrue(Sorting(chests).write())
        assertEquals(listOf(Material.OAK_LOG, Material.STONE, Material.BREAD, Material.STRING).map { setOf(it) }, chests.map { chest -> chest.flatMap { it.types() }.toSet() })
    }

    @Test
    fun `a full Warehouse stays full, and a stack that is too large stays where it is`() {
        val chests = listOf(listOf(single(0)), listOf(single(2)))
        val all = chests.flatten()
        for (stock in all) for (slot in 0 until 27) stock.set(slot, of(if (slot % 2 == 0) Material.STONE else Material.OAK_LOG, 64))
        val large = of(Material.EGG).apply { amount = 40 }
        all[1].set(5, large)
        val before = countsIn(all)
        val sorting = Sorting(chests)
        assertTrue(sorting.write())
        assertEquals(0, sorting.won)
        assertEquals(before, countsIn(all))
        assertEquals(large, all[1].slots()[5])
        assertEquals(List(25) { Material.OAK_LOG } + List(2) { Material.STONE }, all[0].slots().map { it?.type })
    }

    @Test
    fun `when a chest goes before all is written the others are as they were`() {
        val chests = listOf(listOf(single(0)), listOf(single(2)))
        val all = chests.flatten()
        all[0].fill(of(Material.STRING, 3), of(Material.STONE, 4))
        all[1].fill(of(Material.OAK_LOG, 5), of(Material.STONE, 6))
        val sorting = Sorting(chests)
        val before = all[0].slots()
        world.blockAt(all[1].chest).type = Material.AIR
        assertThrows(IllegalStateException::class.java) { sorting.write() }
        assertEquals(before, all[0].slots())
    }

    // ---- What a courier brings

    private fun stops(all: List<Stock>, goods: Map<Material, Int>, tool: ItemStack? = null) =
        world.stopsFor(all, goods, tool).associate { all.indexOf(it.chest) to (it.goods to it.takesTool) }

    @Test
    fun `it goes onto stacks first, then to the same, then to its group, then where there is most room`() {
        val all = listOf(single(0), single(2), single(4), single(6))
        all[0].fill(of(Material.STRING), of(Material.PAPER))
        all[1].fill(of(Material.OAK_LOG, 60), of(Material.STONE))
        all[2].fill(of(Material.OAK_PLANKS, 64), of(Material.STICK, 64))
        assertEquals(mapOf(1 to (mapOf(Material.OAK_LOG to 100) to false)), stops(all, mapOf(Material.OAK_LOG to 100)))
        assertEquals(mapOf(2 to (mapOf(Material.BIRCH_LOG to 5) to false)), stops(all, mapOf(Material.BIRCH_LOG to 5)))
        assertEquals(mapOf(3 to (mapOf(Material.BREAD to 5) to false)), stops(all, mapOf(Material.BREAD to 5)))
        // What comes along goes by what came before it.
        assertEquals(mapOf(3 to (mapOf(Material.BREAD to 5, Material.WHEAT to 70) to false)), stops(all, mapOf(Material.BREAD to 5, Material.WHEAT to 70)))
        assertEquals(mapOf(3 to (emptyMap<Material, Int>() to true)), stops(all, emptyMap(), of(Material.IRON_AXE)))
        all[0].set(5, of(Material.BOW))
        assertEquals(mapOf(0 to (emptyMap<Material, Int>() to true)), stops(all, emptyMap(), of(Material.IRON_AXE)))
    }

    @Test
    fun `no more is shared out than there is room, and what has a name is no stack to join`() {
        val all = double(0)
        for (stock in all) for (slot in 0 until 27) stock.set(slot, of(Material.STONE, 64))
        all[1].set(3, of(Material.STONE, 60))
        all[0].set(3, of(Material.OAK_LOG, 10).apply { editMeta { it.displayName(text("Mine")) } })
        assertEquals(mapOf(1 to (mapOf(Material.STONE to 4) to false)), stops(all, mapOf(Material.STONE to 100, Material.OAK_LOG to 5), of(Material.IRON_AXE)))
        all[0].set(9, null)
        assertEquals(
            mapOf(0 to (mapOf(Material.STONE to 64) to false), 1 to (mapOf(Material.STONE to 4) to false)),
            stops(all, mapOf(Material.STONE to 100, Material.OAK_LOG to 5)),
        )
        assertEquals(emptyMap<Int, Any>(), stops(emptyList(), mapOf(Material.STONE to 1)))
    }
}
