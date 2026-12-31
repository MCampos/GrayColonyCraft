package graycolonycraft.courier

import graycolonycraft.building.Building
import org.bukkit.Material
import org.bukkit.inventory.ItemStack

/** One way of a courier: so many [items] and perhaps a [tool] out of the containers of [from] into those of [to]. */
internal class Errand(val from: Building, val to: Building, val items: MutableMap<Material, Int>, var tool: ItemStack? = null) {
    /** It has taken what there was, and brings it. */
    var isLoaded = false

    /** What has come to [to]. */
    val arrived = HashSet<Material>()
}

/** [to] lacks [count] of [type]. */
internal class Lack(val to: Building, val type: Material, val count: Int)
