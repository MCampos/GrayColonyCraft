package graycolonycraft.board

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What fits on a sign. Without a server. */
class SignTextTest {
    /** Counted by hand in the font of the game: each letter with one pixel behind it. */
    @Test
    fun `the width is that of the letters and not their number`() {
        for ((words, width) in mapOf("i" to 2, "l" to 3, "t" to 4, "f" to 5, "W" to 6, "@" to 7, " " to 4, "Hall 2" to 6 + 6 + 3 + 3 + 4 + 6)) {
            assertEquals(width, widthOf(words), words)
        }
        assertTrue(fits("i".repeat(45)))
        assertEquals(listOf(true, false), listOf(15, 16).map { fits("W".repeat(it)) })
        // Rather too wide than too narrow.
        assertTrue(widthOf("\u4e2d") >= 9)
    }

    @Test
    fun `a text is broken between words only, and a word that is too long fits nowhere`() {
        assertEquals(listOf("Put 12 oak planks", "into the Builder's", "Hut"), wrap("Put 12 oak planks into the Builder's Hut"))
        assertEquals(null, wrap("a WWWWWWWWWWWWWWWW"))
    }

    private fun fit(vararg words: String) = fit(words.map { Entry(it) })

    @Test
    fun `what has no room is counted and never left out silently`() {
        assertEquals(emptyList<String>(), fit())
        assertEquals(listOf("a", "b", "c"), fit("a", "b", "c"))
        assertEquals(listOf("a", "b", "and 2 more"), fit("a", "b", "c", "d"))
        // The second one needs two lines, and there is room for one.
        assertEquals(listOf("a", "and 2 more"), fit("a", "WWWWWWWWWW WWWWWWWWWW", "c"))
        assertEquals(listOf("WWWWWWWWWW", "WWWWWWWWWW", "and 1 more"), fit("WWWWWWWWWW WWWWWWWWWW", "c d WWWWWWWWWWWWW"))
    }

    @Test
    fun `the longest form that fits is taken, and a short one rather than to leave something out`() {
        val long = Entry("WWWWWWWWWW WWWWWWWWWW", "short")
        assertEquals(listOf("WWWWWWWWWW", "WWWWWWWWWW"), fit(listOf(long)))
        assertEquals(listOf("WWWWWWWWWW", "WWWWWWWWWW", "a"), fit(listOf(long, Entry("a"))))
        assertEquals(listOf("short", "a", "b"), fit(listOf(long, Entry("a"), Entry("b"))))
        assertEquals(listOf("short", "short", "and 2 more"), fit(listOf(long, long, long, long)))
    }

    @Test
    fun `nothing is cut, and what is too long in every form says that a click tells it`() {
        val endless = Entry("WWWWWWWW ".repeat(9).trim())
        assertEquals(listOf("Click for more"), fit(listOf(endless)))
        assertEquals(listOf("Click for more", "a", "b"), fit(listOf(endless, Entry("a"), Entry("b"))))
        assertEquals(listOf("Click for more"), fit(listOf(Entry("W".repeat(20)))))
        // Too long for the two lines above the count.
        assertEquals(listOf("Click for more", "and 1 more"), fit(listOf(Entry("WWWWWWWWWW ".repeat(3).trim()), Entry("a"))))
        assertTrue(fits(Entry.MORE))
    }

    @Test
    fun `a sign has always four lines, and the chat gets all of it`() {
        val text = SignText("Next", Mood.COULD_DO, listOf("a", "b", "c", "d").map { Entry("$it in full", it) })
        val plain = PlainTextComponentSerializer.plainText()
        assertEquals(4, text.lines.size)
        assertEquals(4, SignText("Next", Mood.COULD_DO).lines.size)
        assertEquals(Mood.COULD_DO.colour, text.lines[0].color())
        assertEquals("Next\n- a in full\n- b in full\n- c in full\n- d in full", plain.serialize(text.inFull))
    }
}
