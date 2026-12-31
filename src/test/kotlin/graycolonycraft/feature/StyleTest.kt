package graycolonycraft.feature

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingItem
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.building.Part
import graycolonycraft.building.Piece
import graycolonycraft.building.Site
import graycolonycraft.building.Stores
import graycolonycraft.building.Styles
import graycolonycraft.building.whyNoCore
import graycolonycraft.colony.BlockPosition
import graycolonycraft.command.STEP
import graycolonycraft.placing.HallTest
import org.bukkit.Material
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private val legend = mapOf(
    'C' to Piece(Part("chest", mapOf("type" to "single"))),
    'B' to Piece(Part("barrel")),
    'b' to Piece(Part("birch_planks")),
    'c' to Piece(Part("cobblestone")),
)

private fun nordic(vararg layers: String, level: Int = 1, core: Char = 'C', style: String = "nordic") =
    Blueprint("pump", layers.map { listOf(it) }, legend, title = "Pump", core = core, level = level, style = style)

private val nordic1 = nordic("Cbb", "..B", "..b")
private val nordic2 = nordic("Cbc", "..B", "..b", level = 2)

private fun pumpWith(vararg designs: Blueprint) = object : Feature by Pump {
    override val designs = designs.toList()
}

/** A building in another style, through the whole plugin. It is the [Pump], with a barrel that the standard one does not have. */
internal class StyleTest : HallTest() {
    init {
        // The others first, so that the order in the list does not matter.
        Features.use(Features.standard + pumpWith(nordic2, nordic1, Pump.level2, Pump.level1))
    }

    @AfterEach
    fun back() = Features.use(Features.standard)

    private val colony get() = colonies.all().single()
    private val pump: Building get() = colonies.buildingsOf(colony).single { it.type == "pump" }
    private fun put(type: Material, count: Int) = assertTrue(hutChest().addItem(ItemStack.of(type, count)).isEmpty())
    private fun at(west: Int, up: Int = 0) = world.getBlockAt(100 - west, 70 + up, -19)

    /** With the ordinary building block of the pump in the hand. */
    private fun orderNordic(): String? {
        var refused: String? = null
        var started = false
        player.inventory.setItemInMainHand(BuildingItem.of(Pump.level1))
        val site = Site.around(BlockPosition(world.key.toString(), 100, 70, -19), Look.SOUTH, nordic1)
        builds.start(player, colony, Blueprints.toOrder("pump", "nordic")!!, site, { refused = it }) { started = true }
        val deadline = System.nanoTime() + 20_000_000_000
        while (!started && refused == null) {
            check(System.nanoTime() < deadline) { "no answer" }
            tick(1)
            Thread.sleep(2)
        }
        return refused
    }

    @Test
    fun `an order names its style, and the building keeps it over its levels, a start and another default`() {
        found()
        finishHut()
        assertNull(orderNordic())
        assertTrue(player.inventory.itemInMainHand.isEmpty)
        assertEquals("nordic" to nordic1, pump.run { style to blueprint })
        put(Material.BIRCH_PLANKS, 3)
        put(Material.BARREL, 1)
        tick(STEP * 8)
        assertEquals(BuildingState.FINISHED, pump.state)
        assertEquals(listOf(Material.CHEST, Material.BIRCH_PLANKS, Material.BIRCH_PLANKS, Material.BARREL), listOf(at(0), at(1), at(2), at(2, 1)).map { it.type })
        val chests = Stores(colonies).containersOf(world, pump).map { it.chest }
        assertEquals(listOf(0 to 70, 2 to 71), chests.map { 100 - it.x to it.y })

        put(Material.COBBLESTONE, 1)
        var up = false
        builds.upgrade(world, pump, { error(it) }) { up = true }
        val deadline = System.nanoTime() + 20_000_000_000
        while (!up) {
            check(System.nanoTime() < deadline) { "no answer" }
            tick(1)
            Thread.sleep(2)
        }
        assertEquals(nordic2, pump.blueprint)
        tick(STEP * 6)
        assertEquals(Material.COBBLESTONE, at(2).type)
        restart()
        assertEquals(Triple("nordic", 2, nordic2), pump.run { Triple(style, level, blueprint) })
        assertEquals("standard", colonies.styleOf(colony))
    }

    @Test
    fun `the block of another building does not pay for it`() {
        found()
        finishHut()
        player.inventory.setItemInMainHand(BuildingItem.of(hall))
        var refused: String? = null
        val site = Site.around(BlockPosition(world.key.toString(), 100, 70, -19), Look.SOUTH, nordic1)
        assertTrue(world.whyNoCore(site, nordic1, player)!!.startsWith("You have no "))
        builds.start(player, colony, nordic1, site, { refused = it }) { }
        assertTrue(refused!!.startsWith("You have no "), refused)
        assertEquals(1, player.inventory.itemInMainHand.amount)
        assertTrue(at(0).isEmpty)
        assertEquals(1, colonies.buildingsOf(colony).size)
    }

    @Test
    fun `a type is offered only in the styles that it has, and else is ordered in the standard one`() {
        assertEquals(listOf("standard", "nordic"), Styles.of("pump").map { it.id })
        assertEquals(listOf("standard", "medieval", "nordic"), Styles.of("farm").map { it.id })
        assertEquals(emptyList<String>(), Styles.of("nothing").map { it.id })
        assertEquals(listOf("Standard", "Medieval", "Nordic"), Styles.offered().map { it.title })
        assertEquals(Pump.level1, Blueprints.all["pump"])
        assertEquals(nordic1, Blueprints.toOrder("pump", "nordic"))
        assertEquals(Pump.level1, Blueprints.toOrder("pump", "medieval"))
        assertEquals("Medieval", Styles.titleOf("medieval"))
    }

    @Test
    fun `designs that would take a building for another one are refused at the start`() {
        val before = Features.designs
        fun refused(vararg designs: Blueprint) =
            assertThrows(IllegalArgumentException::class.java) { Features.use(listOf(pumpWith(*designs))) }.message!!
        assertTrue("standard" in refused(nordic1))
        assertTrue("unknown style" in refused(Pump.level1, nordic("Cbb", style = "round")))
        assertTrue("ground" in refused(Pump.level1, nordic("Cbbb")))
        assertTrue("ground" in refused(Pump.level1, nordic("bCb")))
        assertTrue("ground" in refused(Pump.level1, nordic("Bbb", core = 'B')))
        assertTrue("levels" in refused(Pump.level1, nordic2))
        assertTrue("core" in refused(Pump.level1, nordic("bCb", style = Styles.SMALL)))
        assertEquals(before, Features.designs)
        assertFalse(Features.designs.isEmpty())
    }

    @Test
    fun `the style of the small farms may have another ground, and nobody can order or pick it`() {
        val small = nordic("Cbbb", style = Styles.SMALL)
        Features.use(listOf(pumpWith(small, Pump.level1)))
        assertEquals(small, Blueprints.of("pump", 1, Styles.SMALL))
        assertEquals(Pump.level1, Blueprints.all["pump"])
        assertEquals(listOf("standard"), Styles.of("pump").map { it.id })
        assertEquals(listOf("standard"), Styles.offered().map { it.id })
    }

    @Test
    fun `a building of a style that this version does not know has the place and the chest of the standard one`() {
        val old = Building(
            java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), "pump", 1, BlockPosition("w", 0, 0, 0), Look.SOUTH, BuildingState.FINISHED,
            java.time.Instant.EPOCH, "round",
        )
        assertNull(old.blueprint)
        assertEquals(Pump.level1, old.design)
        assertEquals(old.site.at(Cell(0, 0, 0)), Stores(colonies).chestOf(old))
    }
}
