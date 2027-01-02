package graycolonycraft.crusher

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.composter.HutsWorld
import graycolonycraft.cook.OvenMarks
import graycolonycraft.feature.Shared
import graycolonycraft.smelt.SMELTERY
import graycolonycraft.smelt.SMELTS
import graycolonycraft.smelt.SmeltFeature
import org.bukkit.Material
import org.bukkit.block.Furnace
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private val COBBLE = Material.COBBLESTONE
private val CLAY = Material.CLAY
private val BALL = Material.CLAY_BALL

/** Clay balls of the Crusher, and the bricks of the Smeltery out of them. The ovens burn here as those of the game: ten seconds for each, and a coal for eight. */
internal class ClayBallTest : HutsWorld() {
    private lateinit var crusher: Building
    private lateinit var smeltery: Building
    private val done = HashMap<Any, Int>()

    override fun features(shared: Shared) = listOf(CrusherFeature.start(shared), SmeltFeature.start(shared))

    private fun starts() {
        crusher = building("crusher", -10).also { worker(it, "grinder") }
        smeltery = building(SMELTERY.type, 30, -30).also { worker(it, "smelter") }
        storage.taught[smeltery.id] = setOf("minecraft:brick", "minecraft:bricks")
        begin()
        put(smeltery, Material.COAL, 30)
        server.scheduler.runTaskTimer(plugin, Runnable { burns() }, 1, 1)
    }

    @AfterEach
    fun forgets() {
        OvenMarks.trades -= SMELTS
    }

    private val ovens get() = smeltery.design!!.parts.filterValues { it.block == "furnace" }.keys.map { world.getBlockAt(place(smeltery.site.at(it))) }

    private fun burns() {
        for (block in ovens) {
            val oven = block.getState(false) as Furnace
            val raw = oven.inventory.smelting?.takeUnless { it.isEmpty }
            val fuel = oven.inventory.fuel?.takeUnless { it.isEmpty }
            if (oven.burnTime <= 0 && raw != null && fuel != null) {
                oven.burnTime = fuel.type.asItemType()!!.burnDuration.toShort()
                oven.inventory.fuel = if (fuel.amount > 1) fuel.asQuantity(fuel.amount - 1) else null
            }
            if (oven.burnTime <= 0) continue
            oven.burnTime = (oven.burnTime - 1).toShort()
            if (raw == null) continue
            val ticks = done.merge(block, 1, Int::plus)!!
            if (ticks < 200) continue
            done[block] = 0
            oven.inventory.result = ItemStack.of(SMELTS.makes.getValue(raw.type), 1 + (oven.inventory.result?.takeUnless { it.isEmpty }?.amount ?: 0))
            oven.inventory.smelting = if (raw.amount > 1) raw.asQuantity(raw.amount - 1) else null
        }
    }

    private fun inOvens(type: Material) = ovens.sumOf { (it.getState(false) as Furnace).inventory.contents.filterNotNull().filter { item -> item.type == type }.sumOf { item -> item.amount } }

    /** In quarters of a cobblestone's worth: eight cobblestone are one clay block, four balls, four bricks, and one block of bricks. */
    private fun worth() = all(COBBLE) + 2 * all(Material.GRAVEL) + 4 * all(Material.SAND) + 8 * all(CLAY) + 2 * (all(BALL) + inOvens(BALL) + all(Material.BRICK) + inOvens(Material.BRICK)) + 8 * all(Material.BRICKS)

    private fun bothRest() {
        rests(crusher)
        rests(smeltery)
        rests(crusher)
    }

    @Test
    fun `bricks come out of nothing but cobblestone, eight for each block, and nobody makes more than is needed on the way`() {
        starts()
        put(house, COBBLE, 200)
        asked = listOf(Material.BRICKS to 5)
        until("the bricks are there", most = 60000) { count(hut, Material.BRICKS) + all(Material.BRICKS) >= 5 }
        bothRest()
        assertEquals(listOf(5, 160, 0, 0, 0, 0, 0), listOf(Material.BRICKS, COBBLE, Material.GRAVEL, Material.SAND, CLAY, BALL, Material.BRICK).map(::all))
        assertEquals(200, worth())
    }

    /** No design has clay in it. For the builder the count is the same for each material, so this is shown with the stone that the way to the bricks begins with. */
    @Test
    fun `what the builder needs for what he has to build is not used up for bricks`() {
        val tower = building("guard_tower", 40, 40).let { it.copy(state = BuildingState.UNDER_CONSTRUCTION) }
        storage.buildings[storage.buildings.indexOfFirst { it.id == tower.id }] = tower
        starts()
        put(house, COBBLE, 600)
        val need = 600 - shared.goods.free(world, crusher, COBBLE)
        take(house, COBBLE)
        assertTrue(need > 8, "$need")
        put(house, COBBLE, need + 30)
        asked = listOf(Material.BRICKS to 5)
        rests(crusher, ticks = 3000)
        bothRest()
        // 24 of the 30 are three blocks of bricks. What is left over of them is no clay block.
        assertEquals(3, all(Material.BRICKS))
        assertEquals(need + 6, all(COBBLE) + 2 * all(Material.GRAVEL) + 4 * all(Material.SAND))
        assertTrue(all(COBBLE) >= need, "${all(COBBLE)}")
    }

    @Test
    fun `bricks that somebody needs may use up clay that is only kept in store`() {
        keep(CLAY to 5)
        starts()
        put(house, CLAY, 5)
        asked = listOf(Material.BRICKS to 2)
        until("the bricks are there", most = 60000) { all(Material.BRICKS) == 2 }
        // And then clay is made again for the store.
        put(house, COBBLE, 40)
        until("the clay is there again", most = 60000) { all(CLAY) == 5 }
        bothRest()
        assertEquals(listOf(5, 2, 24), listOf(all(CLAY), all(Material.BRICKS), all(COBBLE)))
    }

    @Test
    fun `balls and bricks that are only to be kept in store leave the clay alone that is kept too`() {
        keep(CLAY to 5, BALL to 8)
        starts()
        put(house, CLAY, 6)
        rests(crusher, ticks = 2000)
        assertEquals(listOf(5, 4), listOf(all(CLAY), all(BALL)))
        put(house, COBBLE, 30)
        until("the rest is there", most = 60000) { all(BALL) == 8 }
        bothRest()
        assertEquals(listOf(5, 8, 22), listOf(all(CLAY), all(BALL), all(COBBLE)))
    }

    @Test
    fun `no clay becomes balls because there is too much of it`() {
        starts()
        put(house, CLAY, 100)
        set("use_up_above", 0, crusher)
        set("use_up_for", 2, crusher)
        set("use_up", 1, crusher)
        ticks(5000)
        assertEquals(listOf(100, 0), listOf(all(CLAY), all(BALL)))
    }
}
