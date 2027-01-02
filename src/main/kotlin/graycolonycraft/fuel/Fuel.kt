package graycolonycraft.fuel

import graycolonycraft.building.inOneList
import graycolonycraft.building.manyOf
import graycolonycraft.food.item
import org.bukkit.Material
import org.bukkit.Tag

/** What burns before all else does. */
internal val FIRE = listOf(Material.COAL, Material.CHARCOAL)

/** Something that burns for so many [ticks] in a furnace of the game. */
internal class Fuel(val type: Material, val ticks: Int) {
    val isPlanks = Tag.ITEMS_PLANKS.isTagged(type)
    val isLog = Tag.ITEMS_LOGS_THAT_BURN.isTagged(type)
    val isWood get() = isPlanks || isLog

    /** In a blast furnace and a smoker it burns half as long and smelts twice as fast. The game drops what is left of a tick there, so it is reckoned for them. */
    private val quick = ticks / 2

    /** How many whole things so many [pieces] smelt, one after the other. */
    fun makes(pieces: Int): Int = pieces * quick / A_THING

    /** How many pieces it takes for [count] things. */
    fun piecesFor(count: Int): Int = (count * A_THING + quick - 1) / quick

    /** As many pieces as [count] things take, or a few more when nothing of their heat is wasted then. */
    fun wholeFor(count: Int): Int {
        val least = piecesFor(count)
        return (least..minOf(least + MORE, type.maxStackSize)).find { it * quick % A_THING == 0 } ?: least
    }

    /** So many things have to be made with it that [count] are left when each piece that burns is made again. Only for a fuel that smelts more than itself. */
    fun toGain(count: Int): Int {
        if (count <= 0) return 0
        var all = count
        while (all - piecesFor(all) < count) all++
        return all
    }

    companion object {
        /** In ticks, in the faster ovens. */
        private const val A_THING = 100

        /** In ticks, in a furnace. */
        const val IN_FURNACE = 2 * A_THING

        private const val MORE = 3
        private var known: List<Fuel>? = null

        /**
         * All that burns, as the server says it, in the order in which it is burnt: coal, charcoal, then what burns shortest, so that little is wasted. Of what
         * burns equally long planks go first and then logs. Tools and weapons are not in it: who works needs them. Asked while a server runs.
         */
        val all: List<Fuel>
            get() = known ?: Material.entries.filter { !it.isLegacy && it.isItem && it.isFuel && it.maxDurability <= 0 }
                .map { Fuel(it, it.asItemType()?.burnDuration ?: 0) }
                .filter { it.quick > 0 && it.makes(it.type.maxStackSize) > 0 }
                .sortedWith(compareBy({ fuel -> FIRE.indexOf(fuel.type).let { if (it < 0) FIRE.size else it } }, { it.ticks }, { if (it.isPlanks) 0 else if (it.isLog) 1 else 2 }, { it.type.ordinal }))
                .also { known = it }
    }
}

/** As in "coal, charcoal, planks or logs". [wood] says it in another way when there are several kinds of it. */
internal fun List<Fuel>.inWords(wood: String? = null): String {
    val names = groupBy { if (it.isPlanks) "planks" else if (it.isLog) "logs" else manyOf(it.type.item) }.map { (name, all) -> if (all.size == 1) manyOf(all.single().type.item) else name }
    val woods = filter { it.isWood }
    val all = if (wood == null || woods.size < 2) names else names.filter { it != "planks" && it != "logs" && woods.none { one -> manyOf(one.type.item) == it } } + wood
    return (if (all.size > MOST_NAMES) all.take(MOST_NAMES - 1) + "other things" else all).inOneList("or")
}

private const val MOST_NAMES = 5
