package graycolonycraft.lumber

import org.bukkit.Axis
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.data.Orientable
import org.bukkit.inventory.ItemStack
import org.mockbukkit.mockbukkit.block.BlockMock

/**
 * Oaks that grew on a server, 21 trunks that all touch each other, block by block. Three more stood on the east side and were felled by hand, so the
 * one at 9, 8 lacks its crown there. From the ground up, each layer from north to south: T a log on end, x and z one that lies along that axis,
 * o a leaf, s a sapling, f a flower, g the ground.
 */
private val LAYERS = listOf(
    "ggggggggggggggg gggggggggg..... gggggggggg..... gggggggggg..... ggggggggggg.... ggggggggggg.... ...ggggggggg... .....gggggggg.. " +
        ".....ggggggggg. .....gggggggggg gg...gggggggggg gg..ggggggggggg ggg.ggggggggggg ggg.ggggggggggg ggggggggggggggg",
    "ggggggg..ggg... gggggg......... .ggggg......... ..ggg..ff...... ..........f.... .....TTTTfT.... .....TTTsTTT... .....TsT.Tf.... " +
        ".....Ts.TT..... .....TTTT...... ............... ............... ............... ............... ...............",
    "...f........... ............... .....f......... ....ooooooo.... ....ooooooooo.. ...ooTTTToToo.. ...ooTTToTTToo. ...ooToToToooo. " +
        "...ooTooTTo.oo. ...ooTTTTo..oo. ....oooooo.ooo. .........o.oo.. ............... ............... ...............",
    "............... ............... ............... .....oooooo.... ....oooooooo... ...ooTTTToToo.. ...ooTTToTTToo. ...ooToToToooo. " +
        "...ooTooTTo.oo. ...ooTTTTo..oo. ...ooooooooooo. ....ooooooooo.. ............... ............... ...............",
    "............... ............... ............... ...oooooooooo.. ...oooooooooo.. ...ooTTTToTooo. ...ooTTToTTToo. ...ooToToToooo. " +
        "...ooTooTTo.oo. ...ooTTTTo..o.. ...ooooooooo... ...oooooooo.... ............... ............... ...............",
    "............... ............... ............... ....ooo..oooo.. ...oooooooooo.. ...ooTooooTooo. ...oxooToooToo. ...ooToooToooo. " +
        "....ooooToooo.. ....oTTTTo..o.. ....oooooooo... .....ooooo..... ............... ............... ...............",
    "............... ............... ............... ............... ...ooo....oo... ..oooToo.oToo.. ..oxooxxoooTo.. ..ooxToooTooo.. " +
        "...ooooooo.o... ....oooTTo..... .....ooooo..... ............... ............... ............... ...............",
    "............... ............... ............... ............... ..oooo..o.o.... .oooooooxooo... .oooooooooooo.. .ooooToooToo... " +
        "..oooo.oooxo... ......ooooo.... .....o.oo...... ............... ............... ............... ...............",
    "............... ............... ............... .......ooo..... ..ooooooooo.... .oooooooooo.... .ooooooooooo... .ooooToxxTooo.. " +
        "..ooooooooxoo.. ....oo.ooozoo.. ....oo.o.ooo... .....ooo....... .....oo........ ............... ...............",
    "............... ............... ............... .......ooo..... ..ooo.ooooo.... .oooooooozo.... .oooooooozoo... .ooooooooTooo.. " +
        "..ooooooooooo.. ....ooooooooo.. ....o.o..ooz... ..........ozo.. .....o.....o... ............... ...............",
    "............... ............... .........o..... .......oozo.... ......ooozo.... ...oooooooo.... ..oooooooooo... ...ooooooTooo.. " +
        "...oooooooooo.. ....ooooooooo.. ....ooo..ooooo. .....o...ooooo. .........ooooo. ..........ooo.. ...............",
    "............... ........ooo.... .......ooooo... .......ooooo... .......ooooo... ....ooooooo.... ...ooooooo..... ...ooooooTo.... " +
        "...oooooozoo... ....ooooooooo.. .....o...ooooo. .........ooooo. .........ooooo. ..........ooo.. ...............",
    "............... ........ooo.... .......ooooo... .......ooooo... .......ooooo... .......oooo.... .....o.oooo.... ....oooooToo... " +
        ".....o.ooooo... .......oooooo.. ........oooooo. .........ooooo. .........ooooo. ..........ooo.. ...............",
    "............... ........ooo.... .......ooooo... .......ooooo... .......ooooo... ........ooo.... .......ooooo... .......ooooo... " +
        ".......ooooo... .......ooooo... ........oooo... ..........ooo.. ...........o... ............... ...............",
    "............... ............... .........o..... ........ooo.... .........o..... ........ooo.... .......ooooo... .......ooooo... " +
        ".......ooooo... .......ooooo... ........ooo.... ............... ............... ............... ...............",
    "............... ............... ............... ............... ............... ........ooo.... .......ooooo... .......ooooo... " +
        ".......ooooo... ........ooo.... ............... ............... ............... ............... ...............",
    "............... ............... ............... ............... ............... ............... .........o..... ........ooo.... " +
        ".........o..... ............... ............... ............... ............... ............... ...............",
)

/** The recorded oaks with their corner at [x], [z]. Answers their roots. */
internal fun World.growRecorded(x: Int = 0, z: Int = 0): List<Block> {
    for ((y, layer) in LAYERS.withIndex()) for ((dz, row) in layer.split(' ').withIndex()) for ((dx, what) in row.withIndex()) {
        val block = getBlockAt(x + dx, GROUND + y, z + dz)
        when (what) {
            'T', 'x', 'z' -> {
                block.type = Material.OAK_LOG
                if (what != 'T') block.blockData = (block.blockData as Orientable).also { it.axis = if (what == 'x') Axis.X else Axis.Z }
                (block as BlockMock).setDrops(listOf(ItemStack.of(Material.OAK_LOG)))
            }
            'o' -> block.putLeaf(Material.OAK_LEAVES)
            's' -> block.type = Material.OAK_SAPLING
            'f' -> block.type = Material.WHITE_TULIP
            'g' -> block.type = Material.GRASS_BLOCK
            else -> block.type = Material.AIR
        }
    }
    return LAYERS[1].split(' ').flatMapIndexed { dz, row -> row.indices.filter { row[it] == 'T' }.map { getBlockAt(x + it, GROUND + 1, z + dz) } }
}
