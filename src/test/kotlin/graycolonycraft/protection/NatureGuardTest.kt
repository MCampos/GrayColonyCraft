package graycolonycraft.protection

import org.bukkit.ExplosionResult
import org.bukkit.Material
import org.bukkit.TreeType
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Directional
import org.bukkit.entity.Entity
import org.bukkit.event.block.BlockBurnEvent
import org.bukkit.event.block.BlockDispenseEvent
import org.bukkit.event.block.BlockExplodeEvent
import org.bukkit.event.block.BlockFormEvent
import org.bukkit.event.block.BlockFromToEvent
import org.bukkit.event.block.BlockPistonExtendEvent
import org.bukkit.event.block.BlockPistonRetractEvent
import org.bukkit.event.block.BlockSpreadEvent
import org.bukkit.event.block.SpongeAbsorbEvent
import org.bukkit.event.entity.EntityExplodeEvent
import org.bukkit.event.world.PortalCreateEvent
import org.bukkit.event.world.PortalCreateEvent.CreateReason
import org.bukkit.event.world.StructureGrowEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.util.Vector
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.entity.CreeperMock
import java.util.UUID

class NatureGuardTest : ClaimTest() {
    private val further get() = outside.getRelative(BlockFace.EAST)
    private val deeper get() = inside.getRelative(BlockFace.WEST)

    @Test
    fun `what flows, spreads or burns stays outside, and goes on inside and out of the claim`() {
        val north = world.getBlockAt(50, 70, -113) to world.getBlockAt(50, 70, -112)
        val south = world.getBlockAt(50, 70, 64) to world.getBlockAt(50, 70, 63)
        val west = world.getBlockAt(15, 70, 0) to world.getBlockAt(16, 70, 0)
        for ((from, to) in listOf(outside to inside, north, south, west)) {
            refused(BlockFromToEvent(from, to))
            refused(BlockSpreadEvent(to, from, to.state))
            refused(BlockBurnEvent(to, from))
        }
        for ((from, to) in listOf(inside to outside, inside to deeper, outside to further, world.getBlockAt(32, 70, 0) to world.getBlockAt(31, 70, 0))) {
            allowed(BlockFromToEvent(from, to))
            allowed(BlockSpreadEvent(to, from, to.state))
            allowed(BlockBurnEvent(to, from))
        }
        allowed(BlockBurnEvent(inside))
    }

    @Test
    fun `from one colony into the next is from outside too`() {
        stranger.location = org.bukkit.Location(world, 0.5, 70.0, 0.5)
        foundNear(stranger, "Beta", 280)
        val east = world.getBlockAt(192, 70, 0)
        assertEquals("Beta", colonies.at(world.key.toString(), east.x, east.z)?.name)
        refused(BlockFromToEvent(inside, east))
        refused(BlockFromToEvent(east, inside))
        refused(org.bukkit.event.block.BlockBreakEvent(east, player))
    }

    @Test
    fun `lava inside does not harden from water outside`() {
        inside.type = Material.LAVA
        outside.type = Material.WATER
        refused(BlockFormEvent(inside, inside.state))
        deeper.type = Material.WATER
        allowed(BlockFormEvent(inside, inside.state))
        deeper.type = Material.AIR
        outside.type = Material.AIR
        allowed(BlockFormEvent(inside, inside.state))
        inside.type = Material.WHITE_CONCRETE_POWDER
        outside.type = Material.WATER
        refused(BlockFormEvent(inside, inside.state))
        inside.type = Material.WATER
        allowed(BlockFormEvent(inside, inside.state), "ice")
    }

    @Test
    fun `a piston outside neither pushes nor pulls over the border`() {
        val none = emptyList<Block>()
        refused(BlockPistonExtendEvent(outside, none, BlockFace.WEST), "its head")
        refused(BlockPistonExtendEvent(further, listOf(outside), BlockFace.WEST), "pushes in")
        refused(BlockPistonRetractEvent(further, listOf(inside), BlockFace.EAST), "pulls out")
        refused(BlockPistonExtendEvent(world.getBlockAt(192, 70, 1), listOf(outside, inside), BlockFace.NORTH), "slime along the border")
        allowed(BlockPistonExtendEvent(outside, listOf(further), BlockFace.EAST))
        allowed(BlockPistonRetractEvent(further, listOf(outside), BlockFace.EAST))
        allowed(BlockPistonExtendEvent(inside, listOf(outside), BlockFace.EAST), "from inside")
    }

    @Test
    fun `explosions leave the claim alone, whoever caused them`() {
        for (by in listOf<Entity>(CreeperMock(server, UUID.randomUUID()), player)) {
            val event = EntityExplodeEvent(by, outside.location, mutableListOf(inside, outside, deeper), 1f, ExplosionResult.DESTROY)
            allowed(event)
            assertEquals(listOf(outside), event.blockList())
        }
        val event = BlockExplodeEvent(inside, inside.state, mutableListOf(inside, outside), 1f, ExplosionResult.DESTROY)
        allowed(event)
        assertEquals(listOf(outside), event.blockList())
    }

    @Test
    fun `a tree and a sponge outside leave out what is inside`() {
        fun grow(root: Block, by: org.bukkit.entity.Player?) =
            call(StructureGrowEvent(root.location, TreeType.TREE, by != null, by, mutableListOf(inside.state, outside.state)))
                .blocks.map { it.location }
        val operator = newPlayer("Operator").also { it.isOp = true }
        for (by in listOf(null, stranger, player, operator)) assertEquals(listOf(outside.location), grow(outside, by), "by ${by?.name}")
        assertEquals(2, grow(inside, null).size)
        val soaked = call(SpongeAbsorbEvent(outside, mutableListOf(inside.state, outside.state)))
        assertEquals(listOf(outside.location), soaked.blocks.map { it.location })
        assertEquals(2, call(SpongeAbsorbEvent(inside, mutableListOf(inside.state, outside.state))).blocks.size)
    }

    @Test
    fun `a dispenser outside does not reach inside`() {
        fun dispense(at: Block, to: BlockFace): BlockDispenseEvent {
            at.type = Material.DISPENSER
            at.blockData = (at.blockData as Directional).also { it.facing = to }
            return BlockDispenseEvent(at, ItemStack.of(Material.LAVA_BUCKET), Vector())
        }
        refused(dispense(outside, BlockFace.WEST))
        allowed(dispense(outside, BlockFace.EAST))
        allowed(dispense(inside, BlockFace.WEST))
        allowed(dispense(inside, BlockFace.EAST))
    }

    @Test
    fun `no portal of somebody else opens inside`() {
        fun portal(by: Entity?, reason: CreateReason, vararg blocks: Block) = PortalCreateEvent(blocks.map { it.state }, world, by, reason)
        refused(portal(stranger, CreateReason.NETHER_PAIR, inside))
        refused(portal(null, CreateReason.NETHER_PAIR, inside))
        refused(portal(stranger, CreateReason.FIRE, inside))
        refused(portal(null, CreateReason.FIRE, inside, outside))
        allowed(portal(null, CreateReason.FIRE, inside, deeper), "a dispenser of the owner")
        val operator = newPlayer("Operator").also { it.isOp = true }
        for (by in listOf(player, operator)) for (reason in listOf(CreateReason.FIRE, CreateReason.NETHER_PAIR)) {
            refused(portal(by, reason, inside, outside), "across the border by ${by.name}, $reason")
            allowed(portal(by, reason, inside, deeper), "all inside by ${by.name}, $reason")
            allowed(portal(by, reason, outside, further), "all outside by ${by.name}, $reason")
        }
        allowed(portal(stranger, CreateReason.NETHER_PAIR, outside))
        allowed(portal(stranger, CreateReason.END_PLATFORM, inside))
    }
}
