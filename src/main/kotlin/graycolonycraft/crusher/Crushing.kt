package graycolonycraft.crusher

import graycolonycraft.building.Job
import graycolonycraft.craft.Need
import graycolonycraft.craft.Recipe
import graycolonycraft.craft.Trade
import graycolonycraft.skill.Act
import org.bukkit.Material
import org.bukkit.Sound

private fun crush(raw: Material, product: Material) = Recipe(product, 1, listOf(Need(2, listOf(raw))))

/**
 * What a Crusher makes, each out of two of the one before it. The game itself has no such recipes. Two go in for one that comes out, so that nobody gains
 * anything by it, whatever else is made out of these.
 */
internal object CRUSHER : Trade(
    "crusher", Job.GRINDER, "grindstone",
    listOf(crush(Material.COBBLESTONE, Material.GRAVEL), crush(Material.GRAVEL, Material.SAND), crush(Material.SAND, Material.CLAY)),
) {
    override val knowsAll get() = true

    /** Its steps are longer than those of the other trades. */
    override val load get() = 8

    /** In a working day, with the ways to the chests and at the usual speed, 64 pieces come out at level 1, and twice as many with each level. */
    override fun atOnce(recipe: Recipe, level: Int): Int = 1 shl (level.coerceIn(1, 5) - 1)

    override fun ticksFor(level: Int): Int = 180

    override val act get() = Act.STONE_CRUSHED

    override val sound: Sound get() = Sound.BLOCK_GRINDSTONE_USE
}

/** What [recipe] of the [CRUSHER] takes. */
internal val Recipe.raw: Material get() = needs.single().any.single()
