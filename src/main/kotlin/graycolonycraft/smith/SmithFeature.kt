package graycolonycraft.smith

import graycolonycraft.building.Building
import graycolonycraft.building.designs.BLACKSMITHS_HUT_LEVELS
import graycolonycraft.building.isPrecious
import graycolonycraft.craft.TradeFeature
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import org.bukkit.Material
import org.bukkit.inventory.ItemStack

/** Out of iron and stone: tools and armour for who has none, and what the buildings have of iron. */
internal object SmithFeature : TradeFeature(BLACKSMITHS_HUT, BLACKSMITHS_HUT_LEVELS, Material.IRON_NUGGET) {
    private val made = BLACKSMITHS_HUT.recipes.map { it.product }.toSet()

    override fun start(shared: Shared): Running {
        val smith = super.start(shared)
        return object : Running by smith {
            /** Swords and armour too, which otherwise leave no hut. What has a name or a spell the smith has not made. */
            override fun givesTool(building: Building, tool: ItemStack): Boolean = building.type == trade.type && tool.type in made && !tool.isPrecious
        }
    }
}
