package graycolonycraft.npc

import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.attribute.Attribute
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Zombie
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import kotlin.math.pow
import kotlin.math.sqrt

/** Who is on a road and how fast. That a body really gets on faster by that shows a trial on a server. */
class RoadsTest {
    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var roads: Roads

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        world = server.addSimpleWorld("plain")
        roads = Roads(MockBukkit.createMockPlugin())
    }

    @AfterEach
    fun stop() = MockBukkit.unmock()

    private val LivingEntity.speed get() = getAttribute(Attribute.MOVEMENT_SPEED)!!.baseValue

    private fun somebody(): LivingEntity = world.spawn(Location(world, 0.5, 71.0, 0.5), Zombie::class.java).apply {
        getAttribute(Attribute.MOVEMENT_SPEED)!!.baseValue = USUAL
        stands(0, Material.GRASS_BLOCK)
    }

    /** At [x], on a block of its own. */
    private fun LivingEntity.stands(x: Int, ground: Material, height: Double = 1.0) {
        world.getBlockAt(x, 70, 0).type = ground
        teleport(Location(world, x + 0.5, 70 + height, 0.5))
    }

    private fun look() = server.scheduler.performTicks(Roads.TICKS)

    private fun assertSpeed(times: Double, who: LivingEntity) = assertEquals(USUAL * times, who.speed, 1e-9)

    @Test
    fun `on a road somebody is faster by a quarter, and beside it as fast as usual again, on the same walk`() {
        val who = somebody()
        roads.follow(who, 1f) { true }
        assertSpeed(1.0, who)
        for (ground in Roads.BLOCKS) {
            who.stands(1, ground)
            look()
            assertSpeed(ROAD, who)
            who.stands(2, Material.GRASS_BLOCK)
            look()
            assertSpeed(1.0, who)
        }
        // The game reckons with the speed twice.
        assertEquals(1.25, ROAD * ROAD, 1e-9)
    }

    @Test
    fun `a path, a slab and a stair count although the feet are in them, and other stone does not`() {
        val who = somebody()
        roads.follow(who, 1f) { true }
        for ((ground, height) in listOf(Material.DIRT_PATH to 0.9375, Material.COBBLESTONE_SLAB to 0.5, Material.BRICK_STAIRS to 0.5)) {
            who.stands(1, ground, height)
            look()
            assertSpeed(ROAD, who)
        }
        for (ground in listOf(Material.STONE, Material.OAK_PLANKS, Material.COBBLED_DEEPSLATE, Material.WATER)) {
            who.stands(1, ground)
            look()
            assertSpeed(1.0, who)
        }
    }

    @Test
    fun `on a step it goes on as before`() {
        val who = somebody()
        who.stands(1, Material.GRAVEL)
        roads.follow(who, 1f) { true }
        who.stands(2, Material.AIR)
        look()
        assertSpeed(ROAD, who)
    }

    @Test
    fun `who is fast already gets no faster than all may be, and nobody gets slower by a road`() {
        assertEquals(ROAD, Roads.onRoad(1f), 1e-9)
        assertEquals(1.15 * Roads.FASTER, 1.15 * Roads.onRoad(1.15f).pow(2), 1e-6)
        assertEquals(Roads.FASTEST, 1.3 * Roads.onRoad(1.3f).pow(2), 1e-6)
        assertEquals(1.0, Roads.onRoad(2f), 1e-9)
    }

    @Test
    fun `a new walk in the middle of another one goes on as fast, and never adds to it`() {
        val who = somebody()
        who.stands(1, Material.COBBLESTONE)
        repeat(5) {
            roads.follow(who, 1f) { true }
            assertSpeed(ROAD, who)
        }
        roads.leave(who)
        assertSpeed(1.0, who)
        assertEquals(0, roads.walking)
    }

    @Test
    fun `who has arrived or is gone is as fast as usual and looked after no longer, and then nothing runs`() {
        val (one, two) = somebody() to somebody()
        var walks = true
        one.stands(1, Material.COBBLESTONE)
        two.stands(1, Material.COBBLESTONE)
        roads.follow(one, 1f) { walks }
        roads.follow(two, 1f) { true }
        walks = false
        look()
        assertSpeed(1.0, one)
        assertSpeed(ROAD, two)
        assertEquals(1, roads.walking)
        assertTrue(server.scheduler.pendingTasks.isNotEmpty())
        two.remove()
        look()
        assertEquals(0, roads.walking)
        assertFalse(server.scheduler.pendingTasks.any { !it.isCancelled })
        // And begins again with the next one.
        walks = true
        roads.follow(one, 1f) { walks }
        one.stands(2, Material.GRASS_BLOCK)
        look()
        assertSpeed(1.0, one)
    }

    private companion object {
        const val USUAL = 0.3
        val ROAD = sqrt(Roads.FASTER)
    }
}
