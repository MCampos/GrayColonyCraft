package graycolonycraft.upgrade

import graycolonycraft.building.BELOW
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Building
import graycolonycraft.building.Cell
import graycolonycraft.building.Part
import graycolonycraft.building.Piece
import graycolonycraft.building.Side
import graycolonycraft.colony.StoreResult
import graycolonycraft.command.STEP
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Features
import graycolonycraft.placing.HallTest
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.Container
import org.bukkit.block.data.Bisected
import org.bukkit.block.data.type.Door
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Two levels that have everything which can go wrong. From the first to the second two planks become cobblestone, a plank and a door are
 * taken down, and a barrel and a plank are new. A chest, a barrel and a furnace stay.
 */
internal object Depot : Feature {
    private val legend = mapOf(
        'C' to Piece(Part("chest", mapOf("type" to "single"), Side.TOWARDS)),
        'B' to Piece(Part("barrel", mapOf("facing" to "up"))),
        'F' to Piece(Part("furnace", facing = Side.TOWARDS)),
        'b' to Piece(Part("barrel", mapOf("facing" to "up"))),
        'w' to Piece(Part("oak_planks")),
        'c' to Piece(Part("cobblestone")),
        'D' to Piece(
            mapOf(
                Cell(0, 0, 0) to Part("oak_door", mapOf("half" to "lower", "hinge" to "left"), Side.AWAY),
                Cell(0, 1, 0) to Part("oak_door", mapOf("half" to "upper", "hinge" to "left"), Side.AWAY),
            ),
            heldBy = BELOW,
        ),
    )

    private fun level(level: Int, vararg layers: String) =
        Blueprint("depot", layers.map { it.split(' ') }, legend, title = "Depot", core = 'C', level = level)

    val level1 = level(1, "CBF.. wwwww", "..... wwD..", "..... ww...")
    val level2 = level(2, "CBFb. wcwww", "..... wc..w", "..... w....")
    override val designs = listOf(level1, level2)

    /** What the first level costs without its chest. */
    val material = mapOf(Material.BARREL to 1, Material.FURNACE to 1, Material.OAK_PLANKS to 9, Material.OAK_DOOR to 1)

    /** What the second one costs when the first one stands, and how many steps it takes with those that take something down. */
    val more = mapOf(Material.BARREL to 1, Material.COBBLESTONE to 2, Material.OAK_PLANKS to 1)
    const val STEPS = 6
}

/** The [Depot] through the whole plugin. Its chest comes to 112, 70, -30, the rest to the west and south of it. The Builder's Hut pays. */
abstract class UpgradeTest : HallTest() {
    init {
        Features.use(Features.standard + Depot)
    }

    @AfterEach
    fun onlyTheStandardOnes() = Features.use(Features.standard)

    protected fun building(type: String): Building = colonies.buildingsOf(colonies.all().single()).single { it.type == type }
    protected val depot: Building get() = building("depot")

    /** Counted as in the design: from the left, up, from the front. */
    protected fun at(x: Int, y: Int, z: Int): Block = world.getBlockAt(112 - x, 70 + y, -30 + z)

    private val box get() = Depot.level1.cells.map { at(it.x, it.y, it.z) }

    protected fun assertStands(design: Blueprint) = design.cells.forEach {
        assertEquals(design.parts[it]?.block ?: "air", at(it.x, it.y, it.z).type.key.key, "$it")
    }

    protected fun inside(block: Block): Inventory = (block.getState(false) as Container).inventory

    protected fun put(material: Map<Material, Int>) =
        material.forEach { (type, count) -> assertTrue(hutChest().addItem(ItemStack.of(type, count)).isEmpty()) }

    protected fun buildDepot() {
        confirm(Depot.level1, world.getBlockAt(112, 70, -30))
        val answer = answer()
        assertTrue(answer.startsWith("The Depot is being built"), answer)
        put(Depot.material)
        tick(STEP * 16)
        assertStands(Depot.level1)
        assertTrue("Your Depot is finished." in drain())
    }

    /** Everything there is of each material: in the chest that pays, on the ground and in the blocks of the depot. It must never change. */
    protected fun everything(): Map<Material, Int> {
        val items = hutChest().contents.filterNotNull() + lying().map { it.itemStack }
        // The upper half of a door is no item.
        val blocks = box.filter { !it.type.isAir && (it.blockData as? Door)?.half != Bisected.Half.TOP }
        return (items.map { it.type to it.amount } + blocks.map { it.type to 1 }).groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }
    }

    /** Lets the server run and looks in each tick whether something is lost or doubled. */
    protected fun tickAndCount(ticks: Long, all: Map<Material, Int>) = repeat(ticks.toInt()) {
        tick(1)
        assertEquals(all, everything())
    }

    /** Orders the next level and waits until it is stored. */
    protected fun upgrade(building: Building = depot) {
        var started = false
        builds.upgrade(world, building, { error(it) }) { started = true }
        waitUntil { started }
    }

    protected fun waitUntil(done: () -> Boolean) {
        val deadline = System.nanoTime() + 20_000_000_000
        while (!done()) {
            check(System.nanoTime() < deadline) { "no answer" }
            tick(1)
            // As in [next].
            Thread.sleep(2)
        }
    }

    /** As if it had been brought there. Nothing in the world changes. */
    protected fun setLevel(type: String, level: Int) {
        var result: StoreResult? = null
        colonies.replace(building(type).copy(level = level)) { result = it }
        waitUntil { result != null }
        assertEquals(StoreResult.STORED, result)
    }
}
