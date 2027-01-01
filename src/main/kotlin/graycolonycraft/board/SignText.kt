package graycolonycraft.board

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.empty
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.map.MinecraftFont

/** The game draws only so many pixels of a line of a sign, and cuts the rest off in the middle of a word. */
internal const val LINE_PIXELS = 90

/** Below the heading. */
internal const val LINES = 3

/** How wide the game draws [words]: each letter with the pixel behind it. A letter that nobody knows counts as a wide one. */
internal fun widthOf(words: String): Int = words.sumOf { (MinecraftFont.Font.getChar(it)?.width ?: 8) + 1 }

internal fun fits(line: String) = widthOf(line) <= LINE_PIXELS

/** In lines that fit, broken between words. Null: one word alone is too long. */
internal fun wrap(words: String): List<String>? =
    words.split(' ').fold(emptyList<String>()) { lines, word ->
        val longer = lines.lastOrNull()?.let { "$it $word" }
        when {
            longer != null && fits(longer) -> lines.dropLast(1) + longer
            fits(word) -> lines + word
            else -> return null
        }
    }

/** One thing that a sign says: [words] in full, and [shorter] ways to say it, the best one first. None is ever cut: where all are too long, it says so. */
internal class Entry(val words: String, vararg shorter: String) {
    private val forms = (listOf(words) + shorter).mapNotNull(::wrap).filter { it.size <= LINES }.ifEmpty { listOf(listOf(MORE)) }

    /** The first of its forms in at most [lines]. */
    fun within(lines: Int): List<String> = forms.find { it.size <= lines } ?: listOf(MORE)

    /** The fewest lines that it needs. */
    val least: Int = forms.minOf { it.size }

    companion object {
        /** The whole text comes with a click. */
        const val MORE = "Click for more"
    }
}

/** [entries] in at most [LINES] lines. Those that have no room are counted in the last one: nothing is left out without a word. */
internal fun fit(entries: List<Entry>): List<String> {
    for (shown in entries.size downTo 1) {
        val more = entries.size - shown
        val some = entries.take(shown)
        val room = if (more > 0) LINES - 1 else LINES
        var spare = room - some.sumOf { it.least }
        if (spare < 0 && shown > 1) continue
        // The first ones may take what is left to say more.
        val lines = some.flatMap { entry -> entry.within(entry.least + spare).also { spare -= maxOf(0, it.size - entry.least) } }
        return if (more > 0) lines + "and $more more" else lines
    }
    return emptyList()
}

/** The words say it too: a colour alone does not reach everybody. */
internal enum class Mood(val colour: NamedTextColor) {
    /** Something stands still until the owner does something. */
    NEEDS_OWNER(NamedTextColor.RED),

    /** It goes on, and the owner could make it better. */
    COULD_DO(NamedTextColor.YELLOW),
    WELL(NamedTextColor.GREEN),
    PAUSED(NamedTextColor.GRAY),
}

/**
 * What stands on one sign: a [title] in the colour of its [mood] and what of the [entries] fits. [fullTitle] is for where there is room, and [more] is
 * only said there.
 */
internal class SignText(val title: String, val mood: Mood, val entries: List<Entry>, private val fullTitle: String = title, private val more: List<String> = emptyList()) {
    constructor(title: String, mood: Mood, vararg entries: Entry) : this(title, mood, entries.toList())

    /** Always four. */
    val lines: List<Component> =
        listOf(text(title, mood.colour)) + fit(entries).let { all -> List(LINES) { all.getOrNull(it)?.let { line -> text(line, NamedTextColor.WHITE) } ?: empty() } }

    /** For the chat, where there is room for all of it. */
    val inFull: Component =
        (entries.map { it.words } + more).fold(text(fullTitle, mood.colour) as Component) { all, words -> all.append(text("\n- $words", NamedTextColor.WHITE)) }
}
