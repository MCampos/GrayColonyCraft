package graycolonycraft.warehouse

import graycolonycraft.building.Tool
import org.bukkit.Material
import org.bukkit.Tag
import java.util.EnumMap

/** The kinds of things by which a Warehouse is kept in order, in the order in which they lie there. */
internal enum class Group(val title: String, val icon: Material) {
    WOOD("Wood", Material.OAK_LOG),
    STONE("Stone and dirt", Material.COBBLESTONE),
    METAL("Metal and ore", Material.IRON_INGOT),
    FOOD("Food and farm", Material.WHEAT),
    TOOLS("Tools and armor", Material.IRON_PICKAXE),
    REST("Everything else", Material.STRING);

    companion object {
        /** What was asked for so far: each question goes through many lists of the game. */
        private val known = EnumMap<Material, Group>(Material::class.java)

        /** The game's own lists come first, so that a new item finds its group by itself. Server thread only. */
        fun of(type: Material): Group = known.getOrPut(type) {
            when {
                // By the lists they are dug with a pickaxe, or colored.
                Tag.SHULKER_BOXES.isTagged(type) || Tag.ITEMS_BUNDLES.isTagged(type) -> REST
                type.maxDurability > 0 || Tool.entries.any { it.all.isTagged(type) } || Tag.ITEMS_ARROWS.isTagged(type) -> TOOLS
                type.isEdible || type in farm || farmLists.any { it.isTagged(type) } -> FOOD
                type in metal || metalLists.any { it.isTagged(type) } -> METAL
                type in wood || woodLists.any { it.isTagged(type) } -> WOOD
                type in stone || stoneLists.any { it.isTagged(type) } -> STONE
                else -> REST
            }
        }

        private val farmLists = listOf(
            Tag.ITEMS_VILLAGER_PLANTABLE_SEEDS, Tag.ITEMS_COW_FOOD, Tag.ITEMS_CHICKEN_FOOD, Tag.ITEMS_PIG_FOOD, Tag.ITEMS_HORSE_FOOD, Tag.ITEMS_EGGS,
            Tag.ITEMS_MEAT, Tag.ITEMS_FISHES, Tag.ITEMS_SAPLINGS, Tag.ITEMS_LEAVES, Tag.ITEMS_FLOWERS,
        )
        private val metalLists = listOf(
            Tag.ITEMS_COAL_ORES, Tag.ITEMS_COPPER_ORES, Tag.ITEMS_IRON_ORES, Tag.ITEMS_GOLD_ORES, Tag.ITEMS_LAPIS_ORES, Tag.ITEMS_REDSTONE_ORES,
            Tag.ITEMS_DIAMOND_ORES, Tag.ITEMS_EMERALD_ORES, Tag.ITEMS_COALS, Tag.ITEMS_TRIM_MATERIALS, Tag.ITEMS_METAL_NUGGETS, Tag.ITEMS_COPPER,
            Tag.BEACON_BASE_BLOCKS, Tag.ITEMS_BARS, Tag.ITEMS_CHAINS, Tag.ITEMS_RAILS, Tag.ITEMS_LANTERNS, Tag.ITEMS_ANVIL,
        )
        private val woodLists = listOf(Tag.ITEMS_LOGS, Tag.ITEMS_PLANKS, Tag.ITEMS_BOATS, Tag.ITEMS_SIGNS, Tag.ITEMS_HANGING_SIGNS, Tag.MINEABLE_AXE)
        private val stoneLists = listOf(Tag.ITEMS_STONE_CRAFTING_MATERIALS, Tag.MINEABLE_PICKAXE, Tag.MINEABLE_SHOVEL)

        // What is in none of the lists, or in the wrong one.
        private val farm = setOf(
            Material.WHEAT, Material.SUGAR, Material.SUGAR_CANE, Material.HAY_BLOCK, Material.BONE_MEAL, Material.CACTUS, Material.PUMPKIN, Material.CARVED_PUMPKIN,
            Material.MELON, Material.NETHER_WART, Material.COCOA_BEANS, Material.CAKE, Material.KELP, Material.MILK_BUCKET, Material.BROWN_MUSHROOM, Material.RED_MUSHROOM,
        )
        private val metal = setOf(
            Material.RAW_IRON, Material.RAW_GOLD, Material.RAW_COPPER, Material.RAW_IRON_BLOCK, Material.RAW_GOLD_BLOCK, Material.RAW_COPPER_BLOCK,
            Material.NETHER_GOLD_ORE, Material.NETHER_QUARTZ_ORE, Material.COAL_BLOCK, Material.REDSTONE_BLOCK, Material.LAPIS_BLOCK, Material.NETHERITE_SCRAP,
            Material.ANCIENT_DEBRIS, Material.BUCKET, Material.HOPPER, Material.CAULDRON, Material.IRON_DOOR, Material.IRON_TRAPDOOR,
        )
        private val wood = setOf(Material.STICK, Material.BOWL, Material.BAMBOO)
        private val stone = setOf(Material.FLINT, Material.CLAY_BALL, Material.BRICK, Material.NETHER_BRICK)
    }
}
