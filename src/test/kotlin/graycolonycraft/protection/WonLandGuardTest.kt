package graycolonycraft.protection

import org.bukkit.ExplosionResult
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.TreeType
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockBurnEvent
import org.bukkit.event.block.BlockExplodeEvent
import org.bukkit.event.block.BlockFromToEvent
import org.bukkit.event.block.BlockPistonExtendEvent
import org.bukkit.event.block.BlockPistonRetractEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.block.BlockSpreadEvent
import org.bukkit.event.entity.EntityPlaceEvent
import org.bukkit.event.inventory.InventoryMoveItemEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.event.world.StructureGrowEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.entity.ArmorStandMock
import org.mockbukkit.mockbukkit.inventory.InventoryMock
import java.util.UUID

/**
 * Land with every kind of corner. East of the square of Alpha, which ends with chunk 11, towers have won this, seen from above with north at the top (A Alpha, B Beta,
 * which begins with chunk 15, and a dot is nobody's):
 *
 *     z \ x  11 12 13 14 15
 *       -1    A  .  .  .  B
 *        0    A  A  A  A  B
 *        1    A  .  .  A  B
 *        2    A  A  A  A  B
 *        3    A  .  .  .  B
 */
class WonLandGuardTest : ClaimTest() {
    private val won = setOf(12 to 0, 13 to 0, 14 to 0, 14 to 1, 12 to 2, 13 to 2, 14 to 2)
    private val chunks = (10..16).flatMap { x -> (-2..4).map { z -> x to z } }
    private val faces = listOf(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST)

    private fun landAt(chunk: Pair<Int, Int>): String? = when {
        chunk.first <= 11 && chunk.second in -7..3 || chunk in won -> "Alpha"
        chunk.first in 15..25 && chunk.second in -7..3 -> "Beta"
        else -> null
    }

    private fun landAt(block: Block) = landAt((block.x shr 4) to (block.z shr 4))

    @BeforeEach
    fun win() {
        foundNear(newPlayer("Neighbor").also { it.location = Location(world, 100.5, 70.0, -20.5) }, "Beta", 20 * 16)
        val alpha = colonies.ownedBy(player.uniqueId)!!.id
        restart { sql { statement -> won.forEach { (x, z) -> statement.execute("INSERT INTO won_land VALUES ('$alpha', $x, $z)") } } }
        for (chunk in chunks) world.loadChunk(chunk.first, chunk.second)
    }

    /** Each pair of blocks side by side that are in two chunks, at both ends of the border between these. */
    private fun pairs(): List<Triple<Block, Block, BlockFace>> = chunks.flatMap { (x, z) ->
        faces.flatMap { face ->
            listOf(0, 15).map { along ->
                val blockX = 16 * x + (if (face.modX == 0) along else if (face.modX > 0) 15 else 0)
                val blockZ = 16 * z + (if (face.modZ == 0) along else if (face.modZ > 0) 15 else 0)
                world.getBlockAt(blockX, 70, blockZ).let { Triple(it, it.getRelative(face), face) }
            }
        }
    }

    private fun name(one: Block, other: Block) = "${one.x} ${one.z} (${landAt(one)}) to ${other.x} ${other.z} (${landAt(other)})"

    @Test
    fun `whose a block is`() {
        for (chunk in chunks) for (dx in listOf(0, 15)) for (dz in listOf(0, 15)) for (y in listOf(world.minHeight, world.maxHeight - 1)) {
            val block = world.getBlockAt(16 * chunk.first + dx, y, 16 * chunk.second + dz)
            val land = landAt(chunk)
            assertEquals(land, colonies.at(world.key.toString(), block.x, block.z)?.name)
            val events = listOf(
                { BlockBreakEvent(block, stranger) },
                { BlockPlaceEvent(block, block.state, block, ItemStack.of(Material.STONE), stranger, true, EquipmentSlot.HAND) },
            )
            for (event in events) if (land == null) allowed(event(), "$chunk") else refused(event(), "$chunk")
            if (land == "Alpha") allowed(BlockBreakEvent(block, player), "$chunk")
            if (land == "Beta") refused(BlockBreakEvent(block, player), "$chunk")
        }
    }

    @Test
    fun `nothing flows, spreads, burns or is pushed over any part of the border from outside`() {
        for ((from, to, face) in pairs()) {
            val comesIn = landAt(to) != null && landAt(to) != landAt(from)
            val behind = from.getRelative(face.oppositeFace)
            val events = listOf(
                BlockFromToEvent(from, to), BlockSpreadEvent(to, from, to.state), BlockBurnEvent(to, from), BlockPistonExtendEvent(from, emptyList(), face),
                BlockPistonExtendEvent(behind, listOf(from), face), BlockPistonRetractEvent(behind, listOf(to), face.oppositeFace),
            )
            for (event in events) if (comesIn) refused(event, name(from, to)) else allowed(event, name(from, to))
        }
    }

    @Test
    fun `explosions and trees leave out what is won`() {
        for ((from, to) in pairs()) {
            val blast = call(BlockExplodeEvent(from, from.state, mutableListOf(from, to), 1f, ExplosionResult.DESTROY))
            assertEquals(listOf(from, to).filter { landAt(it) == null }, blast.blockList(), name(from, to))
            val tree = call(StructureGrowEvent(from.location, TreeType.TREE, false, null, mutableListOf(from.state, to.state)))
            val stays = landAt(to) == null || landAt(to) == landAt(from)
            assertEquals(if (stays) 2 else 1, tree.blocks.size, name(from, to))
        }
    }

    private fun chest(at: Block): Inventory = object : InventoryMock(null, InventoryType.CHEST) {
        override fun getLocation(): Location = at.location
    }

    @Test
    fun `no hopper reaches over the border, and nobody else puts a thing up`() {
        for ((from, to) in pairs()) {
            fun move(pushes: Boolean) = InventoryMoveItemEvent(chest(from), ItemStack.of(Material.DIRT), chest(to), pushes)
            if (landAt(to) != null && landAt(to) != landAt(from)) refused(move(true), name(from, to)) else allowed(move(true), name(from, to))
            if (landAt(from) != null && landAt(to) != landAt(from)) refused(move(false), name(from, to)) else allowed(move(false), name(from, to))
            val stand = EntityPlaceEvent(ArmorStandMock(server, UUID.randomUUID()).at(to), stranger, to, BlockFace.UP, EquipmentSlot.HAND)
            if (landAt(to) != null) refused(stand, name(from, to)) else allowed(stand, name(from, to))
        }
    }
}
