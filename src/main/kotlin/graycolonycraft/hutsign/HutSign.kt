package graycolonycraft.hutsign

import graycolonycraft.building.Building
import org.bukkit.NamespacedKey
import org.bukkit.Tag
import org.bukkit.block.Block
import org.bukkit.block.Sign
import org.bukkit.persistence.PersistentDataType
import java.util.UUID

private val MARK = NamespacedKey("graycolonycraft", "hut_sign")

/** The mark says where the sign hangs too: one that somebody has copied to another place is his. */
private fun Block.markFor(building: UUID) = "$building;$x;$y;$z"

internal fun Sign.mark(building: Building) = persistentDataContainer.set(MARK, PersistentDataType.STRING, block.markFor(building.id))

/** The id of the building whose sign this is. Null: it is none of ours, so it is somebody's and nothing may happen to it. */
internal fun Block.hutOfSign(): UUID? {
    if (!Tag.WALL_SIGNS.isTagged(type)) return null
    val mark = (getState(false) as? Sign)?.persistentDataContainer?.get(MARK, PersistentDataType.STRING) ?: return null
    val id = try {
        UUID.fromString(mark.substringBefore(';'))
    } catch (_: IllegalArgumentException) {
        return null
    }
    return id.takeIf { mark == markFor(it) }
}

/** One of the signs that this plugin hangs up beside the doors, see [HutSigns]. */
internal fun Block.isHutSign(): Boolean = hutOfSign() != null
