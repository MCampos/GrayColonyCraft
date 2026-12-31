package graycolonycraft.board

import graycolonycraft.building.Blueprints
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.food.FOODS
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.persistence.PersistentDataType
import java.util.UUID

/** What the workers bring in is counted in these. */
internal enum class Goods(val title: String) {
    WOOD("Wood"), STONE("Stone"), ORE("Ore"), FOOD("Food");

    companion object {
        private val stones = setOf(Material.COBBLESTONE, Material.COBBLED_DEEPSLATE, Material.SANDSTONE, Material.RED_SANDSTONE)
        private val ores = setOf(
            Material.COAL, Material.RAW_IRON, Material.RAW_COPPER, Material.RAW_GOLD, Material.REDSTONE, Material.LAPIS_LAZULI, Material.DIAMOND,
            Material.EMERALD,
        )

        private val cooked = setOf(Material.BAKED_POTATO, Material.BEETROOT_SOUP, Material.RABBIT_STEW)

        fun of(type: Material): Goods? = when {
            Tag.LOGS.isTagged(type) -> WOOD
            type in stones || Tag.BASE_STONE_OVERWORLD.isTagged(type) -> STONE
            type in ores || type.name.endsWith("_ORE") -> ORE
            // What was cooked has counted when it came in raw.
            type in FOODS && !type.name.startsWith("COOKED_") && type !in cooked -> FOOD
            else -> null
        }
    }
}

/**
 * What a colony remembers for its board: what came in today and the day before, the last things that have happened, and when it last worked. It is in
 * the data of its world, as the hands of the workers are. The game saves that and the chests at different times, so after a crash the count of a day
 * may be off by what was brought in between; nothing but the signs uses it. Read it anew each time.
 */
internal class Diary private constructor(private val colony: UUID) {
    class News(val day: Long, val what: String)
    private data class Person(val name: String, val isChild: Boolean)

    private var day = 0L
    private var today = IntArray(Goods.entries.size)
    private var yesterday = IntArray(Goods.entries.size)

    /** When the colony was last seen at work, in milliseconds. */
    var seen: Long? = null

    /** The newest first. */
    var news: List<News> = emptyList()
        private set

    /** The buildings with their finished levels and the colonists as [compare] has last seen them. Null: never yet. */
    private var levels: Map<UUID, Int>? = null
    private var people: Map<UUID, Person> = emptyMap()

    fun today(what: Goods) = today[what.ordinal]
    fun yesterday(what: Goods) = yesterday[what.ordinal]

    /** A new [now] begins a new count. When more than one has passed, or the time was set back, nothing is known of the day before. */
    private fun turnTo(now: Long) {
        if (now == day) return
        yesterday = if (now == day + 1) today else IntArray(Goods.entries.size)
        today = IntArray(Goods.entries.size)
        day = now
    }

    /**
     * Writes down what is different since the last time: so nothing is missed that happened while no board stood, or that a crash took out of the data of
     * the world. The first time everything is as it always was.
     */
    fun compare(colonies: ColonyService, colony: Colony) {
        val buildings = colonies.buildingsOf(colony).filter { it.isInUse }
        val nowLevels = buildings.associate { it.id to if (it.isUpgraded) it.level - 1 else it.level }
        val nowPeople = colonies.colonistsOf(colony).associate { it.id to Person(it.name, colonies.lifeOf(it).childSince != null) }
        val before = levels
        if (before != null) {
            val built = buildings.filter { nowLevels.getValue(it.id) > (before[it.id] ?: 0) }.map {
                "${Blueprints.all[it.type]?.title ?: it.type} ${nowLevels[it.id]} is built"
            }
            val changed = nowPeople.mapNotNull { (id, now) ->
                val then = people[id]
                when {
                    then == null -> if (now.isChild) "${now.name} was born" else "${now.name} has joined"
                    then.isChild && !now.isChild -> "${now.name} has grown up"
                    else -> null
                }
            }
            val gone = (people - nowPeople.keys).values.map { "${it.name} has died" }
            news = ((built + changed + gone).map { News(day, it) }.reversed() + news).take(KEPT)
        }
        levels = nowLevels
        people = nowPeople
    }

    private fun writeTo(world: World) {
        val lines = mutableListOf("day;$day", "today;${today.joinToString(";")}", "yesterday;${yesterday.joinToString(";")}")
        seen?.let { lines += "seen;$it" }
        news.mapTo(lines) { "news;${it.day};${it.what}" }
        levels?.let { all ->
            lines += "known"
            all.mapTo(lines) { (id, level) -> "building;$id;$level" }
            people.mapTo(lines) { (id, who) -> "person;$id;${who.name};${who.isChild}" }
        }
        world.persistentDataContainer.set(keyOf(colony), PersistentDataType.STRING, lines.joinToString("\n"))
    }

    private fun read(line: String) {
        val parts = line.split(';')
        fun counts() = parts.drop(1).map(String::toInt).toIntArray().also { require(it.size == Goods.entries.size) }
        when (parts[0]) {
            "day" -> day = parts[1].toLong()
            "today" -> today = counts()
            "yesterday" -> yesterday = counts()
            "seen" -> seen = parts[1].toLong()
            "news" -> news += News(parts[1].toLong(), parts[2])
            "known" -> levels = emptyMap()
            "building" -> levels = levels.orEmpty() + (UUID.fromString(parts[1]) to parts[2].toInt())
            "person" -> people += UUID.fromString(parts[1]) to Person(parts[2], parts[3].toBoolean())
        }
    }

    companion object {
        /** So many news. */
        const val KEPT = 10

        private const val DAY_TICKS = 24000

        private fun keyOf(colony: UUID) = NamespacedKey("graycolonycraft", "diary_$colony")

        /** The number of the day that the game shows on its F3 page. */
        fun dayOf(world: World): Long = Math.floorDiv(world.fullTime, DAY_TICKS.toLong())

        /** As it is now. What cannot be read begins anew: it is only for looking at. */
        fun of(world: World, colony: UUID): Diary {
            val text = world.persistentDataContainer.get(keyOf(colony), PersistentDataType.STRING)
            val diary = try {
                Diary(colony).apply { text?.lines()?.forEach(::read) }
            } catch (_: RuntimeException) {
                Diary(colony)
            }
            return diary.apply { turnTo(dayOf(world)) }
        }

        /** Reads it, lets [change] change it and writes it. */
        fun change(world: World, colony: UUID, change: Diary.() -> Unit): Diary = of(world, colony).apply(change).also { it.writeTo(world) }

        fun count(world: World, colony: UUID, what: Goods, count: Int) {
            change(world, colony) { today[what.ordinal] += count }
        }
    }
}
