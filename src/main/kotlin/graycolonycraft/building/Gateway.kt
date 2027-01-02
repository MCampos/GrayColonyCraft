package graycolonycraft.building

import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Bisected
import org.bukkit.block.data.Openable
import org.bukkit.block.data.Powerable

// Doors and gates that a hand opens: of wood and of copper. Those of iron are not for colonists, and neither is anything that redstone moves.

/** The gate, or the lower half of the door, that [this] is a part of. Null: it is neither, or no hand opens it. */
internal fun Block.gateway(): Block? {
    val type = type
    if (Tag.FENCE_GATES.isTagged(type)) return takeUnless { it.hasPower() }
    if (!Tag.MOB_INTERACTABLE_DOORS.isTagged(type)) return null
    val lower = if ((blockData as? Bisected)?.half == Bisected.Half.TOP) getRelative(BlockFace.DOWN) else this
    return lower.takeUnless { it.type != type || it.hasPower() || it.getRelative(BlockFace.UP).hasPower() }
}

private fun Block.hasPower() = (blockData as? Powerable)?.isPowered == true

/** Of a [gateway]. */
internal val Block.standsOpen: Boolean get() = (blockData as? Openable)?.isOpen == true

/** Opens or shuts a [gateway], with its sound. False: there was nothing to do. */
internal fun Block.turnGateway(open: Boolean): Boolean {
    val halves = if (Tag.FENCE_GATES.isTagged(type)) listOf(this) else listOf(this, getRelative(BlockFace.UP)).filter { it.type == type }
    if (gateway() != this || halves.all { it.standsOpen == open }) return false
    halves.forEach { half -> half.setBlockData((half.blockData as Openable).apply { isOpen = open }, false) }
    val sound = if (Tag.FENCE_GATES.isTagged(type)) (if (open) Sound.BLOCK_FENCE_GATE_OPEN else Sound.BLOCK_FENCE_GATE_CLOSE) else (if (open) Sound.BLOCK_WOODEN_DOOR_OPEN else Sound.BLOCK_WOODEN_DOOR_CLOSE)
    world.playSound(location.clone().add(0.5, 0.5, 0.5), sound, 1f, 1f)
    return true
}
