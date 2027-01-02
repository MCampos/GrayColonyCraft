package graycolonycraft.placing

import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** The square of the land ends at x 191. Of the chunks behind it 12 and 14 are won in the row from z -32 to -17, and 12 to 14 in the one from z -48 to -33. */
class PlacingOnWonLandTest : PlacingTest() {
    @ParameterizedTest
    // In the middle of won land, over the edge that was there before, and in the gap, over its edge, and with no block between that and the hut.
    @CsvSource("200,true", "191,true", "216,false", "208,false", "206,false", "205,true", "232,true")
    fun `a building stands on won land, and not in a gap`(x: Int, isLand: Boolean) {
        found()
        val id = colonies.ownedBy(player.uniqueId)!!.id
        restart { sql { statement -> listOf(12 to -2, 14 to -2, 12 to -3, 13 to -3, 14 to -3).forEach { (x, z) -> statement.execute("INSERT INTO won_land VALUES ('$id', $x, $z)") } } }
        for (chunkX in 11..15) for (z in -4..0) world.loadChunk(chunkX, z)
        for (blockX in 176..250) for (z in -48..-1) world.getBlockAt(blockX, 69, z).type = Material.STONE
        player.location = Location(world, x + 0.5, 70.0, -28.5, 0f, 0f)
        drain()
        take()
        val spot = world.getBlockAt(x, 70, -25)
        use(spot.getRelative(BlockFace.DOWN))
        press(BUTTON_CONFIRM)
        if (isLand) {
            assertEquals(Material.CHEST, spot.type)
            assertTrue(next(player).startsWith("The Builder's Hut is being built"))
        } else {
            assertEquals("The Builder's Hut must stand inside your claim, with at least one block between it and the edge.", said())
            assertEquals(Material.AIR, spot.type)
        }
    }
}
