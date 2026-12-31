package graycolonycraft.hutsign

import graycolonycraft.colony.BlockPosition
import org.bukkit.Chunk
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.persistence.PersistentDataType
import java.util.UUID

/** Something that has happened [count] times in a row, the last time [at], in milliseconds. */
internal data class News(val at: Long, val words: String, val count: Int = 1)

/** Who worked in a building when it was looked at, and how good he was at the [skill] that counts there. */
internal data class Seen(val name: String, val skill: String, val level: Int)

/** How a building was when it was last looked at. The [matters] are what waits for the owner, by a key that stays while the numbers in it change. */
internal data class State(val level: Int, val workers: Map<UUID, Seen>, val recipes: Set<String>, val matters: Map<String, String>)

/**
 * What a building remembers: where its sign hangs, how it was when somebody last looked, and its [news], the newest first. It is in the data of the chunk
 * in which the building begins, so it is saved with the blocks. Only for looking at: what cannot be read is left out.
 */
internal data class Notebook(val sign: BlockPosition? = null, val state: State? = null, val news: List<News> = emptyList()) {
    /**
     * The same thing twice in a row is one entry. So is a matter that has come again after it was over. Of several new levels in a row only the last one
     * stays: a beginner learns so fast that nothing else would be left.
     */
    fun with(words: String, at: Long): Notebook {
        val clean = words.replace('\n', ' ')
        val last = news.firstOrNull()
        val before = news.getOrNull(1)
        val new = when {
            last?.words == clean -> listOf(last.copy(at = at, count = last.count + 1)) + news.drop(1)
            before?.words == clean && last!!.words.startsWith(OVER) -> listOf(before.copy(at = at, count = before.count + 1)) + news.drop(2)
            last != null && isNextOf(last.words, clean) -> listOf(News(at, clean)) + news.drop(1)
            else -> listOf(News(at, clean)) + news
        }
        return copy(news = new.take(KEPT))
    }

    /** As in "Anna reached Strength level 5" and then 6. */
    private fun isNextOf(last: String, words: String) = REACHED in words && last.substringBeforeLast(' ') == words.substringBeforeLast(' ')

    private fun lines(): List<String> {
        val place = sign?.let { "sign;${it.x};${it.y};${it.z}" }
        val known = state?.let { state ->
            listOf("level;${state.level}") + state.workers.map { (id, who) -> "worker;$id;${who.level};${who.skill};${who.name}" } +
                state.recipes.map { "recipe;$it" } + state.matters.map { (key, words) -> "matter;${key.replace(';', ',')};${words.replace('\n', ' ')}" }
        }
        return listOfNotNull(place) + known.orEmpty() + news.map { "news;${it.at};${it.count};${it.words}" }
    }

    fun writeTo(chunk: Chunk, building: UUID) = chunk.persistentDataContainer.set(keyOf(building), PersistentDataType.STRING, lines().joinToString("\n"))

    /** With what [line] says. */
    private fun read(line: String, world: String): Notebook {
        val rest = line.substringAfter(';')
        fun parts(count: Int) = rest.split(';', limit = count).also { require(it.size == count) }
        fun known(change: State.() -> State) = copy(state = state?.change())
        return when (line.substringBefore(';')) {
            "sign" -> parts(3).map(String::toInt).let { (x, y, z) -> copy(sign = BlockPosition(world, x, y, z)) }
            "level" -> copy(state = State(rest.toInt(), emptyMap(), emptySet(), emptyMap()))
            "worker" -> parts(4).let { (id, level, skill, name) -> known { copy(workers = workers + (UUID.fromString(id) to Seen(name, skill, level.toInt()))) } }
            "recipe" -> known { copy(recipes = recipes + rest) }
            "matter" -> parts(2).let { (key, words) -> known { copy(matters = matters + (key to words)) } }
            "news" -> parts(3).let { (at, count, words) -> if (news.size >= KEPT) this else copy(news = news + News(at.toLong(), words, count.toInt())) }
            else -> this
        }
    }

    companion object {
        /** So many news. */
        const val KEPT = 20

        /** With this the news begin that something is over. */
        const val OVER = "Settled: "

        /** With this in them they tell of a new level of somebody. */
        const val REACHED = " reached "

        private fun keyOf(building: UUID) = NamespacedKey("graycolonycraft", "hut_$building")

        /** The chunk in which it is, or null when it is not loaded. */
        fun chunkOf(world: World, corner: BlockPosition): Chunk? =
            if (world.isChunkLoaded(corner.x shr 4, corner.z shr 4)) world.getChunkAt(corner.x shr 4, corner.z shr 4) else null

        fun of(chunk: Chunk, building: UUID): Notebook {
            val world = chunk.world.key.toString()
            val text = try {
                chunk.persistentDataContainer.get(keyOf(building), PersistentDataType.STRING)
            } catch (_: IllegalArgumentException) {
                // Somebody has put something else there.
                null
            } ?: return Notebook()
            return text.lines().fold(Notebook()) { all, line ->
                try {
                    all.read(line, world)
                } catch (_: IllegalArgumentException) {
                    all
                }
            }
        }

        fun remove(chunk: Chunk, building: UUID) = chunk.persistentDataContainer.remove(keyOf(building))
    }
}
