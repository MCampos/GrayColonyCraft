package graycolonycraft.craft

import graycolonycraft.building.Building
import graycolonycraft.building.Tool
import graycolonycraft.building.areSeveral
import graycolonycraft.building.designs.SAWMILL_LEVELS
import graycolonycraft.building.isPrecious
import graycolonycraft.building.manyOf
import graycolonycraft.colony.Colony
import graycolonycraft.feature.Hint
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import org.bukkit.Material
import org.bukkit.inventory.ItemStack

/** Out of wood, and with string what fishers and guards work with. */
internal object SawmillFeature : TradeFeature(SAWMILL, SAWMILL_LEVELS, Material.STICK) {
    /** What this trade needs and nobody in a colony makes. */
    private val from = mapOf("string" to "from spiders", "feather" to "from chickens", "flint" to "from gravel")

    override fun start(shared: Shared): Running {
        val running = super.start(shared)
        return object : Running by running {
            /** Bows too, which otherwise leave no hut. What has a name or a spell the sawyer has not made. */
            override fun givesTool(building: Building, tool: ItemStack): Boolean =
                building.type == trade.type && !tool.isPrecious && (Tool.BOW.all.isTagged(tool.type) || Tool.FISHING_ROD.all.isTagged(tool.type))

            override fun hintFor(colony: Colony, request: Request): Hint? = running.hintFor(colony, request)
                ?: from[request.item]?.takeIf { request.to?.type == trade.type }?.let { Hint("${manyOf(request.item).replaceFirstChar(Char::uppercase)} ${if (areSeveral(request.item)) "come" else "comes"} $it. Bring some.") }
        }
    }
}
