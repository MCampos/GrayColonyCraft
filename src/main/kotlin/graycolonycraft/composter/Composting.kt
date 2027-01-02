package graycolonycraft.composter

import graycolonycraft.building.Building
import graycolonycraft.building.Job
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Settings
import graycolonycraft.craft.Need
import graycolonycraft.craft.Recipe
import graycolonycraft.craft.Trade
import graycolonycraft.craft.UseUp
import graycolonycraft.feature.Goods
import graycolonycraft.feature.Purpose
import graycolonycraft.feature.Request
import graycolonycraft.lumber.TreeKind
import graycolonycraft.skill.Act
import org.bukkit.Material

private val SEEDS = listOf(Material.WHEAT_SEEDS, Material.BEETROOT_SEEDS, Material.MELON_SEEDS, Material.PUMPKIN_SEEDS)
private val SAPLINGS = TreeKind.entries.map { it.sapling } + listOf(Material.MANGROVE_PROPAGULE, Material.AZALEA, Material.FLOWERING_AZALEA)
private val LEAVES = TreeKind.entries.flatMap { it.leaves } + listOf(Material.MANGROVE_LEAVES, Material.AZALEA_LEAVES, Material.FLOWERING_AZALEA_LEAVES)
private val PLANTS = listOf(
    Material.SHORT_GRASS, Material.TALL_GRASS, Material.FERN, Material.LARGE_FERN, Material.BUSH, Material.LEAF_LITTER, Material.VINE, Material.SHORT_DRY_GRASS,
    Material.TALL_DRY_GRASS, Material.SEAGRASS, Material.MOSS_CARPET, Material.HANGING_ROOTS, Material.DANDELION, Material.POPPY, Material.BLUE_ORCHID,
    Material.ALLIUM, Material.AZURE_BLUET, Material.RED_TULIP, Material.ORANGE_TULIP, Material.WHITE_TULIP, Material.PINK_TULIP, Material.OXEYE_DAISY,
    Material.CORNFLOWER, Material.LILY_OF_THE_VALLEY, Material.SUNFLOWER, Material.LILAC, Material.ROSE_BUSH, Material.PEONY, Material.PINK_PETALS,
    Material.WILDFLOWERS, Material.CACTUS_FLOWER, Material.FIREFLY_BUSH,
)

/**
 * All that becomes bone meal in a colony. A composter of the game takes more than that. Nothing is in this list that somebody can eat, or that food is made of,
 * such as wheat, hay, sugar cane, cocoa, mushrooms, pumpkins and dried kelp, and nothing that is hard to come by, such as a wither rose.
 */
internal val COMPOSTED: List<Material> = SEEDS + SAPLINGS + LEAVES + PLANTS

/** So many layers fill a composter. A little later the bone meal is ready in it. */
internal const val LAYERS = 7

/**
 * What a Composter makes. Seven layers are the least that goes in for one piece of bone meal; of most kinds the game needs three times as many items. The list
 * of what is wanted never asks anybody for the material: the gardener only takes what is over, see [Gardener].
 */
internal object COMPOSTER : Trade("composter", Job.GARDENER, "composter", listOf(Recipe(Material.BONE_MEAL, 1, listOf(Need(LAYERS, COMPOSTED))))) {
    val recipe: Recipe get() = recipes.single()

    override val knowsAll get() = true

    /** For planning by material: it goes without, see above. */
    override fun recipesFor(request: Request): List<Recipe> = emptyList()

    /** A stack for each composter: about three pieces of bone meal. */
    override val load: Int get() = 64

    override fun atOnce(recipe: Recipe, level: Int): Int = level.coerceIn(1, 5)

    /**
     * From one item to the next. In a working day about 16 pieces of bone meal are to come out at level 1 and five times as many at level 5, at the usual speed,
     * when most of what goes in are seeds, saplings and leaves.
     */
    override fun ticksFor(level: Int): Int = PACE[level.coerceIn(1, 5) - 1]

    override val act get() = Act.BONE_MEAL_MADE

    private val PACE = listOf(24, 12, 8, 6, 4)
}

/** What a Composter may take, and how much of each kind stays. */
internal class Composting(colonies: ColonyService) : UseUp(colonies) {
    /** The owner can strike out each kind. */
    fun takes(composter: Building, type: Material): Boolean = colonies.settingIn(composter, nameOf(type)) != 0

    /**
     * How much of each kind who works in [composter] could take now, without those of which there is nothing. It is only what is over in the colony: the count
     * of [Goods] leaves all that the builder, a hut or the owner waits for, what the farmers, herders and lumberjacks keep in their huts, and the minimum stock.
     * Besides so many of each kind stay that there is always something to sow and to plant, and [above] of it too, when nobody has [asked][isAsked] for bone meal.
     */
    fun open(tally: Goods.Tally, composter: Building, isAsked: Boolean): Map<Material, Int> =
        COMPOSTED.filter { takes(composter, it) }.associateWith { tally.free(composter, it, Purpose.SURPLUS, above = stays(composter, it, isAsked)) }.filterValues { it > 0 }

    fun stays(composter: Building, type: Material, isAsked: Boolean): Int = if (isAsked) lastOf(type) else maxOf(above(composter), lastOf(type))

    fun setTakes(composter: Building, type: Material, takes: Boolean, set: (String, Int?) -> Unit) = set(nameOf(type), if (takes) null else 0)

    private fun nameOf(type: Material) = names.getOrPut(type) { Settings.COMPOSTS + type.key }

    companion object {
        private val names = HashMap<Material, String>()

        /** So many always stay: a field of seeds, and some trees. */
        fun lastOf(type: Material): Int = when (type) {
            in SEEDS -> 64
            in SAPLINGS -> 16
            else -> 0
        }
    }
}
