package graycolonycraft.cook

import graycolonycraft.food.item
import org.bukkit.Material
import org.bukkit.Material.BAKED_POTATO
import org.bukkit.Material.BEETROOT
import org.bukkit.Material.BOWL
import org.bukkit.Material.BROWN_MUSHROOM
import org.bukkit.Material.CARROT
import org.bukkit.Material.RED_MUSHROOM
import org.bukkit.Material.WHEAT

/** So [many] of one of the [options], whichever is there. */
internal class Ingredient(val many: Int, vararg options: Material) {
    val options: List<Material> = options.toList()
}

/**
 * What a cook makes, with the recipes of the game: [makes] pieces of [product] out of one set of [needs]. Of the same kind of food the first one
 * goes first.
 */
internal enum class Dish(val product: Material, val makes: Int, val inOven: Boolean, vararg needs: Ingredient) {
    BEEF(Material.COOKED_BEEF, Material.BEEF),
    PORK(Material.COOKED_PORKCHOP, Material.PORKCHOP),
    MUTTON(Material.COOKED_MUTTON, Material.MUTTON),
    CHICKEN(Material.COOKED_CHICKEN, Material.CHICKEN),
    RABBIT(Material.COOKED_RABBIT, Material.RABBIT),
    SALMON(Material.COOKED_SALMON, Material.SALMON),
    COD(Material.COOKED_COD, Material.COD),
    POTATO(BAKED_POTATO, Material.POTATO),
    RABBIT_STEW(
        Material.RABBIT_STEW, 1, false,
        Ingredient(1, BOWL), Ingredient(1, Material.COOKED_RABBIT), Ingredient(1, CARROT), Ingredient(1, BAKED_POTATO),
        Ingredient(1, BROWN_MUSHROOM, RED_MUSHROOM),
    ),
    MUSHROOM_STEW(Material.MUSHROOM_STEW, 1, false, Ingredient(1, BOWL), Ingredient(1, BROWN_MUSHROOM), Ingredient(1, RED_MUSHROOM)),
    BEETROOT_SOUP(Material.BEETROOT_SOUP, 1, false, Ingredient(1, BOWL), Ingredient(6, BEETROOT)),
    KELP(Material.DRIED_KELP, Material.KELP),
    PIE(
        Material.PUMPKIN_PIE, 1, false,
        Ingredient(1, Material.PUMPKIN), Ingredient(1, Material.SUGAR), Ingredient(1, Material.EGG, Material.BROWN_EGG, Material.BLUE_EGG),
    ),
    COOKIES(Material.COOKIE, 8, false, Ingredient(2, WHEAT), Ingredient(1, Material.COCOA_BEANS)),
    BREAD(Material.BREAD, 1, false, Ingredient(3, WHEAT)),
    ;

    /** Out of an oven. */
    constructor(product: Material, raw: Material) : this(product, 1, true, Ingredient(1, raw))

    val needs: List<Ingredient> = needs.toList()

    companion object {
        /** By what goes into the oven. */
        val ofRaw: Map<Material, Dish> = entries.filter { it.inOven }.associateBy { it.needs.single().options.single() }
        val products: Set<Material> = entries.map { it.product }.toSet()
        val ingredients: Set<Material> = entries.flatMap { dish -> dish.needs.flatMap { it.options } }.toSet()

        /** Whether the owner has [kept] [type] for himself, or all that is made of it: then no cook wants it. */
        fun isForbidden(type: Material, kept: Set<String>): Boolean {
            val dishes = entries.filter { dish -> dish.needs.any { type in it.options } }
            return type.item in kept || dishes.isNotEmpty() && dishes.all { it.product.item in kept }
        }
    }
}
