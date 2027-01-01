package graycolonycraft.food

import graycolonycraft.building.Job
import graycolonycraft.building.Store
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Life
import graycolonycraft.cook.COOKHOUSE
import graycolonycraft.feature.Shared
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import java.util.UUID

/** How much [Life.food] goes in a day of the game, 20 minutes. So a full colonist is hungry after one day and starves after two. */
internal const val DAY = 10.0
internal const val FULL = 20.0

/** From here down it is hungry. */
internal const val HUNGRY = 10.0

/** Up to here it goes on eating, so that a few berries become a meal. */
internal const val SATED = 16.0

/** So much [Life.food] comes from one point of the food bar of a player: a bread is a meal for a day. */
internal const val PER_POINT = 2.0

/** The type of the building of the farmer. */
private const val FARM = "farm"

/**
 * All that is eaten; [nextFood] says in which order. Whatever is not in here is left alone: golden food, food that can harm, and what comes
 * out of a bottle.
 */
internal val FOODS: Map<Material, Food> = linkedMapOf(
    Material.BREAD to Food(5, Kind.BREAD),
    Material.BEETROOT to Food(1, Kind.PLANTS),
    Material.CARROT to Food(3, Kind.PLANTS),
    Material.POTATO to Food(1),
    Material.BAKED_POTATO to Food(5, Kind.PLANTS),
    Material.APPLE to Food(4, Kind.PLANTS),
    Material.SWEET_BERRIES to Food(2, Kind.PLANTS),
    Material.GLOW_BERRIES to Food(2, Kind.PLANTS),
    Material.MELON_SLICE to Food(2, Kind.PLANTS),
    Material.DRIED_KELP to Food(1, Kind.PLANTS),
    Material.COOKED_COD to Food(5, Kind.FISH),
    Material.COOKED_SALMON to Food(6, Kind.FISH),
    Material.COOKED_CHICKEN to Food(6, Kind.MEAT),
    Material.COOKED_RABBIT to Food(5, Kind.MEAT),
    Material.COOKED_MUTTON to Food(6, Kind.MEAT),
    Material.COOKED_PORKCHOP to Food(8, Kind.MEAT),
    Material.COOKED_BEEF to Food(8, Kind.MEAT),
    Material.COD to Food(2),
    Material.SALMON to Food(2),
    Material.TROPICAL_FISH to Food(1),
    Material.RABBIT to Food(3),
    Material.MUTTON to Food(2),
    Material.PORKCHOP to Food(3),
    Material.BEEF to Food(3),
    Material.COOKIE to Food(2, Kind.SWEETS),
    Material.PUMPKIN_PIE to Food(8, Kind.SWEETS),
    Material.MUSHROOM_STEW to Food(6, Kind.PLANTS, inBowl = true),
    Material.BEETROOT_SOUP to Food(6, Kind.PLANTS, inBowl = true),
    Material.RABBIT_STEW to Food(10, Kind.MEAT, Kind.PLANTS, inBowl = true),
)

/** Whether somebody who lives like this is hungry. */
internal fun isHungry(life: Life): Boolean = life.food <= HUNGRY

/** Whether [colony] has a meal for a day for each colonist. False too when its store cannot be used now. */
internal fun Shared.hasFoodForAll(colony: Colony): Boolean {
    val stores = worldOf(colony)?.let { pantriesOf(it, colony) }.orEmpty()
    return stores.isNotEmpty() && foodIn(contentsOf(stores), colonies.keptFoodOf(colony)) >= DAY * colonies.colonistsOf(colony).size
}

internal fun Shared.worldOf(colony: Colony): World? = plugin.server.worlds.find { it.key.toString() == colony.centre.world }

/** The store of the colony, when it can be used now. Without one nobody can eat, so nobody gets hungrier and nobody starves. */
internal fun Shared.storeOf(world: World, colony: Colony): Store? = stores.ofColony(world, colony)?.takeIf { it.whyNot == null }

/**
 * The containers out of which the colonists of [colony] eat, each once: those of all Cookhouses, then those of its store. Empty when its store cannot
 * be used now.
 */
internal fun Shared.pantriesOf(world: World, colony: Colony): List<Store> {
    val store = storeOf(world, colony) ?: return emptyList()
    val kitchen = colonies.buildingsOf(colony).filter { it.type == COOKHOUSE }.flatMap { stores.containersOf(world, it) }
    return kitchen + store.from.filter { other -> kitchen.none { it.chest == other.chest } }
}

/** What is in all of [stores] together. */
internal fun contentsOf(stores: List<Store>): Map<Material, Int> =
    stores.flatMap { it.contents().entries }.groupBy({ it.key }, { it.value }).mapValues { (_, counts) -> counts.sum() }

/** What there is to eat in [contents], in [Life.food], without what the owner has [kept] for himself. */
internal fun foodIn(contents: Map<Material, Int>, kept: Set<String>): Double =
    contents.entries.sumOf { (type, count) -> (FOODS[type]?.takeIf { type.item !in kept }?.points ?: 0) * count * PER_POINT }

/** One piece of [type] in [store], which is one container: who eats goes there and takes it out of that one. */
internal class Bite(val store: Store, val type: Material)

/** What a colonist of [colony] who lives like [life] eats next, or null when there is nothing. */
internal fun Shared.nextBite(world: World, colony: Colony, life: Life): Bite? = bitesFor(world, colony, life, null, null).firstOrNull()

/**
 * The same for who is [here], in each Cookhouse that has it, the nearest first, but for the one where he eats already, by its id: he [stays] there. When no
 * Cookhouse has it, it is in the store of the colony.
 */
internal fun Shared.bitesFor(world: World, colony: Colony, life: Life, here: Location?, stays: UUID?): List<Bite> {
    val there = pantriesOf(world, colony).map { it to it.contents() }
    val food = nextFood(life, there.flatMap { it.second.keys }.toSet(), colonies.keptFoodOf(colony)) ?: return emptyList()
    val (kitchens, stores) = there.filter { food in it.second }.map { it.first }.distinctBy { it.building.id }.partition { it.building.type == COOKHOUSE }
    fun way(store: Store): Double = if (store.building.id == stays || here == null) 0.0 else store.chest.run { (x - here.x) * (x - here.x) + (z - here.z) * (z - here.z) }
    return (kitchens.sortedBy(::way).ifEmpty { stores.take(1) }).map { Bite(it, food) }
}

/**
 * Whether hunger can stop the work of somebody in [colony] who lives like [life]. Not before there is a farm, and never that of the farmer: he
 * brings the food, so without him a colony would starve for good.
 */
internal fun Shared.canStarve(colony: Colony, life: Life): Boolean =
    life.job != Job.FARMER.id && colonies.buildingsOf(colony).any { it.type == FARM && it.isInUse }

internal fun Shared.isStarving(world: World, colony: Colony, life: Life): Boolean =
    life.food <= 0 && canStarve(colony, life) && storeOf(world, colony) != null
