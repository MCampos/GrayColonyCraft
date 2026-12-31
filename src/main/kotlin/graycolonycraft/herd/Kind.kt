package graycolonycraft.herd

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Tool
import graycolonycraft.building.designs.CHICKEN_HUT_LEVELS
import graycolonycraft.building.designs.COWHANDS_HUT_LEVELS
import graycolonycraft.building.designs.PIG_HUT_LEVELS
import graycolonycraft.building.designs.SHEPHERDS_HUT_LEVELS
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.entity.Animals
import org.bukkit.entity.Chicken
import org.bukkit.entity.EntityType
import org.bukkit.entity.Steerable
import org.bukkit.inventory.RecipeChoice
import kotlin.math.min

/**
 * The four huts: which [animal] is in the pen, and [many] of it, what it [eats], the first one is what a courier brings, and the [tool] of the
 * herder. [around] is what the hut is made of.
 */
internal enum class Kind(
    val designs: List<Blueprint>,
    val animal: EntityType,
    val one: String,
    val many: String,
    val eats: List<Material>,
    val tool: Tool?,
    val around: () -> RecipeChoice,
    /** What it leaves when it is slaughtered. */
    val leaves: Set<Material>,
) {
    COWS(COWHANDS_HUT_LEVELS, EntityType.COW, "cow", "cows", listOf(Material.WHEAT), null, { RecipeChoice.MaterialChoice(Material.WHEAT) }, setOf(Material.BEEF, Material.LEATHER)),
    SHEEP(SHEPHERDS_HUT_LEVELS, EntityType.SHEEP, "sheep", "sheep", listOf(Material.WHEAT), Tool.SHEARS, { RecipeChoice.MaterialChoice(Tag.WOOL) }, setOf(Material.MUTTON)),
    CHICKENS(
        CHICKEN_HUT_LEVELS, EntityType.CHICKEN, "chicken", "chickens",
        listOf(Material.WHEAT_SEEDS, Material.BEETROOT_SEEDS, Material.MELON_SEEDS, Material.PUMPKIN_SEEDS), null, { RecipeChoice.MaterialChoice(Tag.ITEMS_EGGS) }, setOf(Material.CHICKEN, Material.FEATHER),
    ),
    PIGS(
        PIG_HUT_LEVELS, EntityType.PIG, "pig", "pigs",
        listOf(Material.CARROT, Material.POTATO, Material.BEETROOT), null, { RecipeChoice.MaterialChoice(Material.CARROT) }, setOf(Material.PORKCHOP),
    );

    val type: String get() = designs.first().name

    /**
     * Whether [being] is one of the hut's when it stands in its pen. All others are somebody's, and nobody feeds, shears or counts them: with a name,
     * on a lead, in a boat, under a rider or a saddle, and whatever a plugin has marked or changed. This is the one place that decides it.
     */
    fun isIts(being: Animals): Boolean = being.type == animal && being.isValid && !being.isDead &&
        being.customName() == null && !being.isLeashed && !being.isInsideVehicle && being.passengers.isEmpty() &&
        (being as? Steerable)?.hasSaddle() != true && (being as? Chicken)?.isChickenJockey != true &&
        !being.hasMetadata("NPC") && being.persistentDataContainer.isEmpty && being.scoreboardTags.isEmpty() && !being.isInvulnerable && being.hasAI()

    companion object {
        private val byType = entries.associateBy { it.type }

        fun of(type: String): Kind? = byType[type]
    }
}

/** How many grown ones of a pen stay for each level, and how many young ones. */
internal const val EACH_LEVEL = 2

/**
 * How many animals are to be fed now, so that they breed, in a pen of [level] with [grown] and [young] ones. So many of the grown ones are [ready], and
 * so many are [inLove] already: each two of them count as a young one. One that is left over gets its other half first.
 */
internal fun feedsDue(level: Int, grown: Int, young: Int, ready: Int, inLove: Int): Int {
    val most = EACH_LEVEL * level
    val births = min(most - young, 2 * most - grown - young) - inLove / 2
    val single = inLove % 2
    if (births <= 0 || ready < 2 - single) return 0
    return min(2 * births - single, ready - (ready - single) % 2)
}
