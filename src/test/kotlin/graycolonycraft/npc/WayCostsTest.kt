package graycolonycraft.npc

import org.bukkit.Location
import org.bukkit.Material
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.world.WorldMock

/** What a way costs, with made-up walkers. That the real ones of Citizens take it shows the trial on a server. */
class WayCostsTest {
    @Suppress("unused")
    enum class Ground {
        OPEN, FIRE, LAVA, DAMAGING, POWDER_SNOW, ON_TOP_OF_POWDER_SNOW, DAMAGE_CAUTIOUS, FIRE_IN_NEIGHBOR, DAMAGING_IN_NEIGHBOR, WATER, WATER_BORDER
    }

    class Navigation {
        var floats = false

        fun setCanFloat(yes: Boolean) {
            floats = yes
        }
    }

    interface Walks {
        val costs: MutableMap<Ground, Float>
        val navigation: Navigation
        fun setPathfindingMalus(ground: Ground, cost: Float) {
            costs[ground] = cost
        }
    }

    class Walker(override val costs: MutableMap<Ground, Float> = HashMap(), override val navigation: Navigation = Navigation()) : Walks

    @Suppress("unused", "UNUSED_PARAMETER")
    interface Other {
        val navigation: Navigation
        fun setPathfindingMalus(ground: Thread.State, cost: Float)
    }

    private val harm = listOf(Ground.FIRE, Ground.LAVA, Ground.DAMAGING, Ground.POWDER_SNOW, Ground.ON_TOP_OF_POWDER_SNOW, Ground.DAMAGE_CAUTIOUS)

    private fun costs(water: Float = 20f, leaves: Boolean = false) = Walker().also { WayCosts(Walks::class.java).set(it, water, leaves) }.costs

    @AfterEach
    fun stop() {
        if (MockBukkit.isMocked()) MockBukkit.unmock()
    }

    @Test
    fun `no way leads over what hurts, beside it is dear, and a bank is as good as any ground`() {
        for (water in listOf(Wading.DEAR, Wading.CHEAP, WayCosts.NEVER)) {
            val costs = costs(water)
            assertEquals(water, costs[Ground.WATER])
            assertTrue(harm.all { costs.getValue(it) < 0 }, "$costs")
            assertTrue(costs.getValue(Ground.FIRE_IN_NEIGHBOR) > 0 && costs.getValue(Ground.DAMAGING_IN_NEIGHBOR) > 0)
            assertEquals(0f, costs[Ground.WATER_BORDER])
            assertFalse(Ground.OPEN in costs)
        }
    }

    @Test
    fun `a way through water leads along its surface`() {
        val walker = Walker()
        WayCosts(Walks::class.java).set(walker, 20f, leaves = false)
        assertTrue(walker.navigation.floats)
    }

    @Test
    fun `who stands in what hurts finds a way out of it`() {
        val costs = costs(leaves = true)
        assertTrue((harm - Ground.LAVA).all { costs.getValue(it) > costs.getValue(Ground.FIRE_IN_NEIGHBOR) }, "$costs")
        assertTrue(costs.getValue(Ground.LAVA) < 0)
    }

    @Test
    fun `on its way out of what hurts nobody sends it elsewhere, until it is out or stands`() {
        val escape = Escape()
        assertFalse(escape.goesOn(isHurt = true, walking = true))
        escape.begin()
        assertTrue(escape.goesOn(isHurt = true, walking = true))
        assertTrue(escape.goesOn(isHurt = true, walking = true))
        assertFalse(escape.goesOn(isHurt = false, walking = true))
        // That was the end of it, also when the next way leads into something that hurts.
        assertFalse(escape.goesOn(isHurt = true, walking = true))
        escape.begin()
        assertFalse(escape.goesOn(isHurt = true, walking = false))
        assertFalse(escape.goesOn(isHurt = true, walking = true))
    }

    @Test
    fun `another Citizens than the one it is made for is noticed at once`() {
        assertThrows(IllegalArgumentException::class.java) { WayCosts(Other::class.java) }
        assertThrows(NoSuchElementException::class.java) { WayCosts(Runnable::class.java) }
    }

    @Test
    fun `water gets cheaper after a walk that has failed`() {
        MockBukkit.mock()
        val world = WorldMock(Material.GRASS_BLOCK, 69)
        fun at(x: Double) = Location(world, x, 70.0, 0.5)
        val (dear, cheap) = Wading.DEAR to Wading.CHEAP
        assertTrue(dear > cheap && cheap > 0)
        val wading = Wading()
        fun next(here: Double, to: Double, walking: Boolean = false, flees: Boolean = false) = wading.next(at(here), at(to), walking, flees)

        assertEquals(dear, next(0.5, 20.5))
        // On its way it has not failed, also when the place it goes to has moved a little.
        assertEquals(dear, next(3.5, 22.5, walking = true))
        // It has other plans, on its way.
        assertEquals(dear, next(5.5, 30.5, walking = true))
        assertEquals(cheap, next(8.5, 30.5))
        // Also while it goes on, after the same foe for one.
        assertEquals(cheap, next(12.5, 31.5, walking = true))
        // It was there, up to the last block.
        assertEquals(dear, next(30.1, 0.5))
        // It ended on its way, and the next one goes somewhere else.
        assertEquals(dear, next(20.5, 40.5))
        // Then to about the same place, after a foe for one.
        assertEquals(cheap, next(25.5, 43.5))
        wading.forget()
        assertEquals(dear, next(25.5, 43.5))
        // It has a way there already, but it can still be stopped where it is.
        assertTrue(wading.leadsTo(at(40.5), here = at(30.5)))
        assertFalse(wading.leadsTo(at(40.5), here = at(40.1)))
        assertFalse(wading.leadsTo(at(35.5), here = at(30.5)))
        assertFalse(Wading().leadsTo(at(40.5), here = at(30.5)))
        // Who flees does not try the dry way first.
        assertEquals(cheap, Wading().next(at(0.5), at(9.5), walking = false, flees = true))
    }

    @Test
    fun `who has not got there in a hurry goes at the usual pace, until it is there`() {
        MockBukkit.mock()
        val world = WorldMock(Material.GRASS_BLOCK, 69)
        fun at(x: Double) = Location(world, x, 70.0, 0.5)
        val wading = Wading()
        wading.next(at(0.5), at(20.5), walking = false, flees = false)
        assertEquals(1.3f, wading.paceOf(1.3f))
        wading.next(at(8.5), at(20.5), walking = false, flees = false)
        assertEquals(1f, wading.paceOf(1.3f))
        assertTrue(wading.isCareful)
        wading.next(at(20.5), at(0.5), walking = false, flees = false)
        assertEquals(1.3f, wading.paceOf(1.3f))
    }
}
