package graycolonycraft.warehouse

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Building
import graycolonycraft.building.designs.LARGE_WAREHOUSE_LEVELS
import graycolonycraft.building.designs.WAREHOUSE_LEVELS
import graycolonycraft.building.designs.styledLevelsOf
import graycolonycraft.feature.CoreRecipe
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import org.bukkit.Tag
import org.bukkit.inventory.RecipeChoice

/** The Warehouse with these [designs]. Nobody works there: the workers of the other buildings bring and take. */
internal open class WarehouseWith(final override val designs: List<Blueprint>) : Feature {
    override val most = mapOf(WAREHOUSE to 4)

    override fun recipes() = designs.take(1).map { CoreRecipe(it, RecipeChoice.MaterialChoice(Tag.PLANKS)) }

    override fun start(shared: Shared): Running {
        val warehouses = Warehouses(shared.plugin.server, shared.colonies, shared.stores, shared.goods::othersFor, shared.goods::bringsItself)
        val page = WarehousePage(shared)
        return object : Running by warehouses, KnowsRoom by page {
            override fun menuOf(building: Building) = page.menuOf(building)
        }
    }
}

internal object WarehouseFeature : WarehouseWith(WAREHOUSE_LEVELS + styledLevelsOf("warehouse") + LARGE_WAREHOUSE_LEVELS)
