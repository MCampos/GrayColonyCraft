package graycolonycraft.hutsign

import graycolonycraft.colony.BlockPosition
import org.bukkit.Chunk
import org.bukkit.NamespacedKey
import org.bukkit.persistence.PersistentDataType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import java.util.UUID

/** What a building remembers, in the data of a chunk. */
internal class NotebookTest {
    private val server = MockBukkit.mock()
    private val world = server.addSimpleWorld("world")
    private val chunk: Chunk = world.getChunkAt(0, 0)
    private val id = UUID.randomUUID()
    private val key = NamespacedKey("graycolonycraft", "hut_$id")
    private val anna = UUID.randomUUID()

    @AfterEach
    fun stop() = MockBukkit.unmock()

    @Test
    fun `it reads what it wrote`() {
        val state = State(3, mapOf(anna to Seen("Anna", "Strength", 12)), setOf("minecraft:oak_fence"), mapOf("Miner: no; pickaxe" to "Settled: no; pickaxe"))
        val book = Notebook(BlockPosition(world.key.toString(), 1, -60, -5), state).with("Anna; the miner,\nhas come", 7)
        book.writeTo(chunk, id)
        val read = Notebook.of(chunk, id)
        assertEquals(listOf(News(7, "Anna; the miner, has come")), read.news)
        assertEquals(book.sign, read.sign)
        assertEquals(state.copy(matters = mapOf("Miner: no, pickaxe" to "Settled: no; pickaxe")), read.state)
        assertEquals(Notebook(), Notebook.of(chunk, UUID.randomUUID()))
    }

    @Test
    fun `what cannot be read is left out, and the rest stays`() {
        val text = "sign;1;x;2\nlevel;2\nworker;nobody;1;a;b\nworker;$anna;4;Focus;Anna\nnews;soon;1;never\nnews;5;2;twice\n\nnews\nsomething;else\nmatter;alone"
        chunk.persistentDataContainer.set(key, PersistentDataType.STRING, text)
        val read = Notebook.of(chunk, id)
        assertNull(read.sign)
        assertEquals(State(2, mapOf(anna to Seen("Anna", "Focus", 4)), emptySet(), emptyMap()), read.state)
        assertEquals(listOf(News(5, "twice", 2)), read.news)
    }

    @Test
    fun `the same twice in a row is counted, and only so many are kept`() {
        val matter = Notebook().with("No seeds", 1).with("No seeds", 2)
        assertEquals(listOf(News(2, "No seeds", 2)), matter.news)
        // It was over in between.
        val over = matter.with("${Notebook.OVER}no seeds", 3)
        assertEquals(listOf(News(4, "No seeds", 3)), over.with("No seeds", 4).news)
        assertEquals(3, over.with("Something else", 4).news.size)
        val learnt = Notebook().with("Anna reached Strength level 5", 1).with("Anna reached Strength level 6", 2).with("Ben reached Strength level 6", 3)
        assertEquals(listOf("Ben reached Strength level 6", "Anna reached Strength level 6"), learnt.news.map { it.words })
        val many = (1..50).fold(Notebook()) { all, i -> all.with("News $i", i.toLong()) }
        assertEquals(Notebook.KEPT, many.news.size)
        assertEquals("News 50", many.news.first().words)
    }

    @Test
    fun `how long ago it was`() {
        val minute = 60_000L
        assertEquals(
            listOf("Just now", "Just now", "1 minute ago", "59 minutes ago", "1 hour ago", "2 days ago"),
            listOf(-5L, 59_999L, minute, 59 * minute, 60 * minute, 50 * 60 * minute).map(HutPage::agoOf),
        )
    }
}
