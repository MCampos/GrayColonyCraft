package graycolonycraft.building

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.placing.SeeingWorld
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Bisected
import org.bukkit.block.data.BlockData
import org.bukkit.block.data.Directional
import org.bukkit.block.data.FaceAttachable
import org.bukkit.block.data.MultipleFacing
import org.bukkit.block.data.Rail
import org.bukkit.block.data.type.Bell
import org.bukkit.block.data.type.Lantern
import org.bukkit.block.data.type.PointedDripstone
import org.bukkit.entity.EnderCrystal
import org.bukkit.entity.Entity
import org.bukkit.entity.ItemFrame
import org.bukkit.entity.LeashHitch
import org.bukkit.entity.Minecart
import org.bukkit.entity.Sheep
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.util.BoundingBox
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.ThrowingSupplier
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import java.lang.reflect.Proxy
import java.time.Duration

/**
 * What else changes when one block goes or dirt comes, asked of single blocks in the air at y = 70. That the builder listens to the answers is in
 * [GroundTest]. Only a real server can show that the game itself does the same.
 */
internal class ReachTest {
    private lateinit var server: ServerMock
    private lateinit var world: SeeingWorld
    private lateinit var player: PlayerMock
    private val sides = listOf(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST)
    private val all = sides + BlockFace.UP + BlockFace.DOWN

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        // It remembers what a player puts down.
        MockBukkit.load(GrayColonyCraftPlugin::class.java)
        world = SeeingWorld(server, 60)
        server.addWorld(world)
        player = server.addPlayer()
    }

    @AfterEach
    fun stop() = MockBukkit.unmock()

    private fun at(x: Int, y: Int, z: Int): Block = world.getBlockAt(x, 70 + y, z)
    private fun put(x: Int, y: Int, z: Int, type: Material): Block = at(x, y, z).also { it.type = type }
    private fun Block.placed(type: Material): Block = also {
        it.type = type
        BlockPlaceEvent(it, it.state, it.getRelative(BlockFace.DOWN), ItemStack.of(Material.STONE), player, true, EquipmentSlot.HAND).callEvent()
    }

    private fun Block.loosened() = loosened { false }
    private inline fun <reified T : BlockData> data(type: Material, change: T.() -> Unit): T = (type.createBlockData() as T).apply(change)

    /** For what the mock has no data of its own: only what is asked. */
    private inline fun <reified T : BlockData> seen(type: Material, vararg answers: Pair<String, Any>): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { self, method, args ->
            when (method.name) {
                "getMaterial" -> type
                "clone" -> self
                "equals" -> self === args[0]
                "hashCode" -> 1
                "toString" -> type.name
                "hasFace" -> args[0].let { side -> (answers.toMap().getValue("faces") as Set<*>).contains(side) }
                else -> answers.toMap().getValue(method.name)
            }
        } as T

    /** Where a block has to be, seen from a thing with this [data], so that the thing loses its hold when that block goes. */
    private fun holdersOf(data: BlockData): Set<BlockFace> {
        val thing = at(0, 0, 0)
        return all.filter { side ->
            val block = thing.getRelative(side)
            block.type = Material.STONE
            thing.blockData = data
            val answer = block.loosened()
            block.type = Material.AIR
            thing.type = Material.AIR
            assertTrue(answer.isEmpty() || answer == listOf(thing), "$answer")
            answer.isNotEmpty()
        }.toSet()
    }

    private fun assertHeld(data: BlockData, vararg sides: BlockFace) = assertEquals(sides.toSet(), holdersOf(data), data.material.name)

    // ---- What loses its hold

    @Test
    fun `a lever, a bell, a lantern and dripstone hang where their data says`() {
        fun lever(where: FaceAttachable.AttachedFace) = Material.LEVER.createBlockData().also {
            (it as FaceAttachable).attachedFace = where
            (it as Directional).facing = BlockFace.EAST
        }
        assertHeld(lever(FaceAttachable.AttachedFace.FLOOR), BlockFace.DOWN)
        assertHeld(lever(FaceAttachable.AttachedFace.CEILING), BlockFace.UP)
        assertHeld(lever(FaceAttachable.AttachedFace.WALL), BlockFace.WEST)
        fun bell(where: Bell.Attachment) = data<Bell>(Material.BELL) {
            attachment = where
            facing = BlockFace.EAST
        }
        assertHeld(bell(Bell.Attachment.FLOOR), BlockFace.DOWN)
        assertHeld(bell(Bell.Attachment.CEILING), BlockFace.UP)
        assertHeld(bell(Bell.Attachment.SINGLE_WALL), BlockFace.EAST)
        assertHeld(seen<Lantern>(Material.LANTERN, "isHanging" to true), BlockFace.UP)
        assertHeld(seen<Lantern>(Material.LANTERN, "isHanging" to false), BlockFace.DOWN)
        assertHeld(seen<PointedDripstone>(Material.POINTED_DRIPSTONE, "getVerticalDirection" to BlockFace.UP), BlockFace.DOWN)
        assertHeld(seen<PointedDripstone>(Material.POINTED_DRIPSTONE, "getVerticalDirection" to BlockFace.DOWN), BlockFace.UP)
    }

    /** Cocoa looks at its log, all others away from their wall. */
    @ParameterizedTest
    @ValueSource(strings = ["COCOA", "AMETHYST_CLUSTER", "LARGE_AMETHYST_BUD", "LADDER", "TRIPWIRE_HOOK", "WALL_TORCH", "OAK_WALL_SIGN", "WHITE_WALL_BANNER"])
    fun `what is on the side of a block goes with that one only`(type: Material) =
        assertHeld(seen<Directional>(type, "getFacing" to BlockFace.EAST), if (type == Material.COCOA) BlockFace.EAST else BlockFace.WEST)

    /** Rather one block too many is named than one too few. */
    @ParameterizedTest
    @ValueSource(strings = ["COCOA", "LADDER", "TRIPWIRE_HOOK", "WALL_TORCH", "LANTERN", "GLOW_LICHEN"])
    fun `what hangs and does not say where counts on every side`(type: Material) = assertHeld(seen<BlockData>(type), *all.toTypedArray())

    @Test
    fun `what hangs under a block needs that one, and a hanging sign on a wall needs none`() {
        for (type in listOf(Material.OAK_HANGING_SIGN, Material.SPORE_BLOSSOM, Material.CAVE_VINES)) assertHeld(seen<BlockData>(type), BlockFace.UP)
        assertHeld(seen<Directional>(Material.OAK_WALL_HANGING_SIGN, "getFacing" to BlockFace.EAST))
    }

    @Test
    fun `a vine needs the sides that it has, a slope also the block it leads up to, and scaffolding all but the one above`() {
        // The real data does not answer for a face that this kind cannot have.
        val vine = seen<MultipleFacing>(Material.VINE, "getAllowedFaces" to (sides + BlockFace.UP).toSet(), "faces" to setOf(BlockFace.EAST, BlockFace.UP, BlockFace.DOWN))
        at(0, 0, 0).placed(Material.VINE)
        assertHeld(vine, BlockFace.EAST, BlockFace.UP)
        assertHeld(data<Rail>(Material.RAIL) { shape = Rail.Shape.ASCENDING_EAST }, BlockFace.DOWN, BlockFace.EAST)
        assertHeld(data<Rail>(Material.RAIL) { shape = Rail.Shape.EAST_WEST }, BlockFace.DOWN)
        assertHeld(seen<BlockData>(Material.SCAFFOLDING), *(all - BlockFace.UP).toTypedArray())
    }

    @Test
    fun `what stands needs the block below, also when it is solid, and stone needs nothing`() {
        for (type in listOf(Material.WHEAT, Material.OAK_DOOR, Material.CAKE, Material.CACTUS, Material.ANVIL)) assertHeld(seen<BlockData>(type), BlockFace.DOWN)
        assertHeld(seen<BlockData>(Material.STONE))
    }

    @Test
    fun `what grows or falls by itself is named only when a player has put it there, and fire never`() {
        for ((x, type) in listOf(3 to Material.POPPY, 6 to Material.SAND)) {
            val stone = put(x, 0, 0, Material.STONE)
            val thing = put(x, 1, 0, type)
            assertEquals(emptyList<Block>(), stone.loosened(), "$type")
            assertEquals(listOf(thing.placed(type)), stone.loosened())
        }
        val stone = put(0, 0, 0, Material.STONE)
        at(0, 1, 0).placed(Material.FIRE)
        assertEquals(emptyList<Block>(), stone.loosened())
    }

    @Test
    fun `the other half and more of the same cane go along, but not a cane on its ground nor one door on another`() {
        val lower = put(0, 0, 0, Material.OAK_DOOR)
        val upper = at(0, 1, 0)
        upper.blockData = data<Bisected>(Material.OAK_DOOR) { half = Bisected.Half.TOP }
        assertEquals(emptyList<Block>(), lower.loosened())
        // What is on the other half is found all the same.
        val torch = put(0, 2, 0, Material.TORCH)
        assertEquals(listOf(torch), lower.loosened())
        torch.type = Material.AIR
        upper.blockData = data<Bisected>(Material.OAK_DOOR) { half = Bisected.Half.BOTTOM }
        assertEquals(listOf(upper), lower.loosened())
        val canes = (0..2).map { put(5, it, 0, Material.SUGAR_CANE) }
        assertEquals(emptyList<Block>(), canes.first().loosened())
        assertEquals(listOf(canes.first()), put(5, -1, 0, Material.DIRT).loosened())
    }

    @Test
    fun `vines that hold each other come to an end`() {
        val stone = put(0, 0, 0, Material.STONE)
        for ((x, faces) in mapOf(1 to setOf(BlockFace.WEST, BlockFace.EAST), 2 to setOf(BlockFace.WEST))) {
            at(x, 0, 0).blockData = seen<MultipleFacing>(Material.VINE, "getAllowedFaces" to sides.toSet(), "faces" to faces)
        }
        assertEquals(emptyList<Block>(), assertTimeoutPreemptively(Duration.ofSeconds(20), ThrowingSupplier { stone.loosened() }))
    }

    @Test
    fun `what is listed goes first and is not named, nor is water`() {
        val stone = put(0, 0, 0, Material.STONE)
        for (liquid in listOf(Material.WATER, Material.LAVA)) {
            put(0, 1, 0, liquid)
            assertEquals(emptyList<Block>(), stone.loosened())
        }
        val torch = put(0, 1, 0, Material.TORCH)
        assertEquals(listOf(torch), stone.loosened())
        assertEquals(emptyList<Block>(), stone.loosened { it == torch })
    }

    // ---- Water

    @Test
    fun `water runs in from the sides and from above, not from below`() {
        val stone = put(0, 0, 0, Material.STONE)
        for (side in all) {
            val water = stone.getRelative(side).also { it.type = Material.WATER }
            assertEquals(water.takeIf { side != BlockFace.DOWN }, stone.floodedBy { false }, "$side")
            water.type = Material.AIR
        }
        assertNull(stone.floodedBy { false })
    }

    @Test
    fun `where dirt comes afterwards water may run in when it gets no further, and lava never`() {
        val stone = put(0, 0, 0, Material.STONE)
        val around = (sides + BlockFace.DOWN).map(stone::getRelative).onEach { it.type = Material.STONE }
        val water = around.first().also { it.type = Material.WATER }
        val isFilled = { block: Block -> block == stone }
        assertNull(stone.floodedBy(isFilled))
        assertEquals(water, stone.floodedBy { false })
        for (open in around.drop(1)) {
            open.type = Material.AIR
            assertEquals(water, stone.floodedBy(isFilled), "$open")
            assertNull(stone.floodedBy { it == stone || it == open })
            open.type = Material.WATER
            assertNull(stone.floodedBy(isFilled))
            open.type = Material.STONE
        }
        water.type = Material.LAVA
        assertEquals(water, stone.floodedBy(isFilled))
    }

    /** Water reaches four blocks far, and to a field as high as it is or one lower. */
    @Test
    fun `a field dries only where this water was the last that reached it`() {
        val water = put(0, 0, 0, Material.WATER)
        val none = { _: Block -> false }
        for ((x, y, isWet) in listOf(Triple(4, 0, true), Triple(5, 0, false), Triple(4, -1, true), Triple(4, 1, false), Triple(4, -2, false))) {
            val field = put(x, y, 0, Material.FARMLAND)
            assertEquals(field.takeIf { isWet }, water.driedBy(none), "$x $y")
            field.type = Material.AIR
        }
        val field = put(4, 0, 0, Material.FARMLAND)
        assertNull(water.driedBy { it == field })
        // Other water: as far, one higher, too far, too low, and what is no water.
        for ((x, y, type) in listOf(Triple(8, 0, Material.WATER), Triple(8, 1, Material.WATER), Triple(9, 0, Material.WATER), Triple(8, -1, Material.WATER), Triple(8, 0, Material.LAVA))) {
            val other = put(x, y, 0, type)
            val reaches = x == 8 && y >= 0 && type == Material.WATER
            assertEquals(field.takeUnless { reaches }, water.driedBy(none), "$x $y $type")
            if (reaches) assertEquals(field, water.driedBy { it == other })
            other.type = Material.AIR
        }
        water.type = Material.AIR
        assertNull(water.driedBy(none))
    }

    @Test
    fun `cane dries only when no other side of its ground is wet`() {
        val water = put(0, 0, 0, Material.WATER)
        put(1, 0, 0, Material.DIRT)
        val cane = put(1, 1, 0, Material.SUGAR_CANE)
        assertEquals(cane, water.driedBy { false })
        val other = put(2, 0, 0, Material.WATER)
        assertNull(water.driedBy { false })
        assertEquals(cane, water.driedBy { it == other })
        other.type = Material.LAVA
        assertEquals(cane, water.driedBy { false })
    }

    // ---- Pictures, leads and carts

    private inline fun <reified T : Entity> spawn(x: Double, y: Double, z: Double): T = world.spawn(Location(world, x, 70 + y, z), T::class.java)

    @Test
    fun `a frame hangs on the block behind it, and a lead on the one it is at`() {
        val planks = put(0, 0, 0, Material.OAK_PLANKS)
        assertNull(planks.hangsOn())
        // On the side of the block above, right over the edge of this one.
        val near = spawn<ItemFrame>(1.1, 1.1, 0.5).also { it.setFacingDirection(BlockFace.EAST, true) }
        assertNull(planks.hangsOn())
        assertEquals(near, at(0, 1, 0).hangsOn())
        near.remove()
        val frame = spawn<ItemFrame>(1.1, 0.3, 0.5).also { it.setFacingDirection(BlockFace.EAST, true) }
        assertEquals(frame, planks.hangsOn())
        frame.remove()
        val other = spawn<LeashHitch>(1.1, 0.5, 0.5)
        assertNull(planks.hangsOn())
        other.remove()
        assertEquals(spawn<LeashHitch>(0.5, 0.5, 0.5), planks.hangsOn())
    }

    @Test
    fun `a cart, a frame and a crystal would be stuck, but not beside the place, and who lives is not meant`() {
        val hollow = at(0, 0, 0)
        for ((near, make) in listOf<Pair<Double, (Double) -> Entity>>(1.9 to { spawn<Minecart>(it, 0.0, 0.5) }, 1.9 to { spawn<ItemFrame>(it, 0.3, 0.5) }, 2.4 to { spawn<EnderCrystal>(it, 0.0, 0.5) })) {
            val inside = make(0.5)
            assertEquals(inside, hollow.stuckIn())
            inside.remove()
            val beside = make(near)
            assertFalse(beside.boundingBox.overlaps(BoundingBox.of(hollow)))
            assertNull(hollow.stuckIn(), "$beside")
            beside.remove()
        }
        spawn<Sheep>(0.5, 0.0, 0.5)
        assertNull(hollow.stuckIn())
    }

    // ---- The two questions

    @Test
    fun `dirt covers a field below only when that is filled over too`() {
        val field = put(0, -1, 0, Material.FARMLAND)
        assertEquals("${field.describe()} is in the way: it would turn to dirt", at(0, 0, 0).whyNotCover { false })
        assertNull(at(0, 0, 0).whyNotCover { it == field })
    }

    @Test
    fun `dirt does not come to the last water of a field`() {
        val field = put(2, 0, 0, Material.FARMLAND)
        val water = put(0, 0, 0, Material.WATER)
        assertEquals("${field.describe()} would lose its water when dirt comes to ${water.place()}", water.whyNotCover { false })
    }
}
