package graycolonycraft.worlddata

import graycolonycraft.building.Hands
import graycolonycraft.colony.BlockPosition
import org.bukkit.Bukkit
import org.bukkit.Chunk
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.persistence.PersistentDataContainer
import org.bukkit.persistence.PersistentDataType
import java.util.UUID
import java.util.logging.Level

/** Worlds and chunks have all of these: never change them. In both the number of the last change, and lines about the last ones. */
internal val NUMBER = NamespacedKey(NAMESPACE, "carried_number")
internal val LINES = NamespacedKey(NAMESPACE, "carried_lines")

/** In the data of a world whose chunks are all on the disk as they are, and nothing in them changes any more: see [Journal.end]. */
internal val ENDED = NamespacedKey(NAMESPACE, "carried_ended")

/** In bytes. Longer than this it gets only until the whole world is saved, see [Journal.isFull]. Nothing is left out before that. */
internal const val LONGEST = 60_000

/** What was given away in the whole world may be so many times as long: it is written only when the world is saved, and not with each change. */
private const val OF_ALL = 10

/** In ticks. What the server was told to save is on the disk by then. */
internal const val WRITTEN_AFTER = 200

/** In ticks. */
private const val FULL_AGAIN = 1200

/** As bytes: a longer text than 65535 the server could not write, and then the whole chunk would not be saved. */
internal fun PersistentDataContainer.write(key: NamespacedKey, text: String) = set(key, PersistentDataType.BYTE_ARRAY, text.encodeToByteArray())

internal fun PersistentDataContainer.read(key: NamespacedKey): String? = get(key, PersistentDataType.BYTE_ARRAY)?.decodeToString()

/** In ticks. What the same one does in the same chunk within this time is one line. So much work at most is lost when the chunk is saved in between. */
private const val TOGETHER = 200

/** The names of items that were told of already. */
private val unknown = HashSet<String>()

/** Null, with one line in the log: the game does not know it, maybe because it is older than the world. */
internal fun itemOf(name: String): Material? = Material.matchMaterial(name) ?: null.also {
    if (unknown.add(name)) Bukkit.getLogger().warning("[GrayColonyCraft] Somebody carried $name, which this game does not know. It is left out")
}

/** [count] of [type] that came into somebody's hands [at] a place, in one go or nearly. [id] is theirs for ever; [number] is that of the change. */
internal data class Piece(val id: Long, val number: Long, val type: Material, val count: Int, val at: BlockPosition?) {
    fun write() = "${id.short()},${number.short()},${type.key.key},$count" + at?.run { ",$x,$y,$z" }.orEmpty()

    companion object {
        /** Null: an item that is not known. */
        fun read(text: String, world: String): Piece? {
            val parts = text.split(',')
            val at = if (parts.size < 7) null else BlockPosition(world, parts[4].toInt(), parts[5].toInt(), parts[6].toInt())
            return Piece(parts[0].long(), parts[1].long(), itemOf(parts[2]) ?: return null, parts[3].toInt(), at)
        }
    }
}

/**
 * Some of what is in the hands. Either as it came: then [pieces] is the one that it is of, with the same [count]. Or [isMade], out of all the [pieces],
 * which are no more.
 */
internal class Lot(val id: Long, val type: Material, var count: Int, val isMade: Boolean, var pieces: List<Piece>) {
    /** Where it came in, while more may come to it. */
    var line: Line? = null

    /** Takes [some] off. What goes is a lot of its own. */
    fun split(some: Int): Lot {
        count -= some
        if (isMade) return Lot(id, type, some, true, pieces)
        val piece = pieces.single()
        pieces = listOf(piece.copy(count = count))
        return Lot(id, type, some, false, listOf(piece.copy(count = some)))
    }

    fun write(): String = if (isMade) "${id.short()},${type.key.key},$count:" + pieces.joinToString(" ") { it.write() } else pieces.single().write()

    companion object {
        fun of(piece: Piece) = Lot(piece.id, piece.type, piece.count, false, listOf(piece))

        fun read(text: String, world: String): Lot? {
            if (':' !in text) return Piece.read(text, world)?.let(::of)
            val (id, type, count) = text.substringBefore(':').split(',')
            val pieces = text.substringAfter(':').split(' ').filter { it.isNotEmpty() }.mapNotNull { Piece.read(it, world) }
            return Lot(id.long(), itemOf(type) ?: return null, count.toInt(), true, pieces)
        }
    }
}

/**
 * One change between the hands of [who] and a chunk, [at] this place: [count] of [type] came [isIn] to the hands or went out. [id] is the number of its
 * first part and [number] that of its last. What went out was the lot [made], or the [pieces] as they had come in when that is 0.
 */
internal class Line(
    val isIn: Boolean, val id: Long, number: Long, val who: UUID?, val at: BlockPosition, val type: Material, count: Int, val made: Long, pieces: List<Piece>,
    /** When it began, in ticks of the server. */
    val since: Int,
) {
    var number = number
        private set
    var count = count
        private set
    var pieces = pieces
        private set
    private var text: String? = null

    fun grow(number: Long, more: List<Piece>) {
        this.number = number
        count += more.sumOf { it.count }
        val first = pieces.toMutableList()
        for (piece in more) {
            val there = first.indexOfFirst { it.id == piece.id }
            if (there < 0) first += piece else first[there] = piece.copy(count = first[there].count + piece.count)
        }
        pieces = first
        text = null
    }

    fun write(): String = text ?: buildString {
        append(if (isIn) '+' else '-').append(id.short()).append(',').append(number.short()).append(',').append(who ?: "")
        append(',').append(at.x).append(',').append(at.y).append(',').append(at.z).append(',').append(type.key.key).append(',').append(count)
        append(',').append(made.short()).append(':')
        pieces.joinTo(this, " ") { it.write() }
    }.also { text = it }

    companion object {
        fun read(text: String, world: String, since: Int): Line? {
            val parts = text.substring(1).substringBefore(':').split(',')
            val at = BlockPosition(world, parts[3].toInt(), parts[4].toInt(), parts[5].toInt())
            val pieces = text.substringAfter(':').split(' ').filter { it.isNotEmpty() }.mapNotNull { Piece.read(it, world) }
            val who = parts[2].ifEmpty { null }?.let(UUID::fromString)
            return Line(text[0] == '+', parts[0].long(), parts[1].long(), who, at, itemOf(parts[6]) ?: return null, parts[7].toInt(), parts[8].long(), pieces, since)
        }
    }
}

private fun Long.short() = toString(36)
private fun String.long() = toLong(36)

/** The lines in [data], the oldest first. One that cannot be read is left out. */
internal fun linesIn(data: PersistentDataContainer, world: String, since: Int): List<Line> =
    data.read(LINES)?.split('\n').orEmpty().mapNotNull { text ->
        try {
            Line.read(text, world, since)
        } catch (_: RuntimeException) {
            null
        }
    }

/** The answer is how long it is. */
internal fun write(lines: Collection<Line>, data: PersistentDataContainer): Int {
    val text = lines.joinToString("\n") { it.write() }
    if (lines.isEmpty()) data.remove(LINES) else data.write(LINES, text)
    return text.length
}

/**
 * Follows everything that changes over between the hands of the colonists and a chunk of [world], so that after a crash each thing is there once.
 *
 * The server saves the data of the world every few minutes, and each chunk by itself, as long after its own last save. So on the disk a chest can be some
 * minutes older or newer than what the world says of the hands. But what is in a chunk is all of one moment, and so are its own data. Therefore each
 * change has a number, always a higher one, and the chunk gets it in the same moment: on the disk it has all changes up to its number, and none after it.
 * The chunk has a line about each of its last changes too, and the world one about all that was given away last. With the world goes what each one has in
 * his hands, and out of which change. [AfterCrash] puts it all together at the next start.
 *
 * Server thread only. A line goes after [keeps] ticks: by then all is saved.
 */
internal class Journal(private val world: World, private val keeps: Int) {
    private val name = world.key.toString()

    private class Carrier(val hands: Hands, val beside: () -> Unit) {
        /** [Hands.changes] when it was written. */
        var written = -1
    }

    private val carriers = LinkedHashMap<UUID, Carrier>()

    /** Those of the chunks where something has changed since the start. */
    private val pages = HashMap<Long, ArrayDeque<Line>>()

    /** All that went out. */
    private val given = ArrayDeque<Line>()
    private var hasGiven = false

    var number: Long = maxOf((world.persistentDataContainer.get(NUMBER, PersistentDataType.LONG) ?: 0) + 1, System.currentTimeMillis() shl NUMBERS_IN_A_MILLISECOND)
        private set

    /** What is from before the last save may be in the data of the world on the disk, so it stays as it is. */
    private var lastSave = number

    /** The last change, and the tick, of the last time when the whole world was saved because this [isFull]. */
    private var wholeNumber = 0L
    private var wholeTick = 0

    /** Somewhere the text is longer than [LONGEST]. Save the world with all its chunks, and say so with [wasSavedWhole]. */
    var isFull = false
        private set

    private val now get() = Bukkit.getCurrentTick()

    private fun hasLength(length: Int) {
        if (length > LONGEST && (wholeNumber == 0L || now - wholeTick > FULL_AGAIN)) isFull = true
    }

    /** From then on nobody has to know what was before. */
    fun wasSavedWhole() {
        isFull = false
        wholeNumber = number
        wholeTick = now
    }

    /** All up to this change is on the disk, in the chunks as in the data of the world. */
    private val settled get() = if (wholeNumber > 0 && now - wholeTick > WRITTEN_AFTER) wholeNumber else 0

    fun next(): Long = ++number

    /**
     * From now on [hands] are in the data of the world at each save, for [whose] building, and [beside] is called when they have changed. Until
     * [Hands.saveTo] or [Hands.removeFrom].
     */
    fun follow(whose: UUID, hands: Hands, beside: () -> Unit) {
        carriers[whose] = Carrier(hands, beside)
    }

    fun leave(whose: UUID) {
        carriers.remove(whose)
    }

    /** Whether more of the same may come to what is in [line]. */
    fun isOpen(line: Line): Boolean = line.id > lastSave && now - line.since < TOGETHER

    /** Of what came in [at] a place, where it was not before when it [isNew]. With [with] it comes to that one. */
    fun came(who: UUID?, type: Material, count: Int, at: BlockPosition, isNew: Boolean, with: Line?): Line {
        val number = next()
        val from = at.takeUnless { isNew }
        val line = with?.apply { grow(number, listOf(Piece(id, number, type, count, from))) }
            ?: Line(true, number, number, who, at, type, count, 0, listOf(Piece(number, number, type, count, from)), now).also { pageAt(at).add(it) }
        write(at, number)
        return line
    }

    /** [lots] of one type went out [at] a place. Into the [same] chest, oven or creature only once: each time is a line. */
    fun went(who: UUID?, lots: List<Lot>, at: BlockPosition, isBlock: Boolean) {
        val page = pageAt(at)
        val (made, plain) = lots.partition { it.isMade }
        if (plain.isNotEmpty()) {
            val pieces = plain.flatMap { it.pieces }
            val last = page.lastOrNull { !it.isIn }?.takeIf { isBlock && it.who == who && it.made == 0L && it.type == pieces[0].type && isOpen(it) }
            val number = next()
            if (last != null) last.grow(number, pieces) else add(page, Line(false, number, number, who, at, pieces[0].type, pieces.sumOf { it.count }, 0, pieces, now))
        }
        for (lot in made) next().let { add(page, Line(false, it, it, who, at, lot.type, lot.count, lot.id, lot.pieces, now)) }
        hasGiven = true
        write(at, number)
    }

    private fun add(page: ArrayDeque<Line>, line: Line) {
        page += line
        given += line
    }

    private fun chunkAt(at: BlockPosition): Chunk = world.getChunkAt(at.x shr 4, at.z shr 4)

    private fun pageAt(at: BlockPosition): ArrayDeque<Line> = pages.getOrPut(Chunk.getChunkKey(at.x shr 4, at.z shr 4)) {
        ArrayDeque(linesIn(chunkAt(at).persistentDataContainer, name, now))
    }

    private fun write(at: BlockPosition, number: Long) {
        val data = chunkAt(at).persistentDataContainer
        val page = pageAt(at)
        forgetOld(page)
        hasLength(write(page, data))
        data.set(NUMBER, PersistentDataType.LONG, number)
    }

    private fun forgetOld(lines: ArrayDeque<Line>): Boolean {
        val before = lines.size
        val settled = settled
        while (lines.isNotEmpty() && (now - lines.first().since > keeps || lines.first().number <= settled)) lines.removeFirst()
        return lines.size < before
    }

    /** Right before the data of the world are saved. */
    fun save() {
        for ((whose, carrier) in carriers) {
            if (carrier.hands.changes == carrier.written) continue
            carrier.hands.forgetPlaces(settled)
            hasLength(carrier.hands.writeTo(world, whose))
            carrier.beside()
            carrier.written = carrier.hands.changes
        }
        val data = world.persistentDataContainer
        if (forgetOld(given) || hasGiven) hasLength(write(given, data) / OF_ALL)
        hasGiven = false
        // Without a change the world stays as it is, and the server need not write it.
        if (number != lastSave || !data.has(NUMBER)) data.set(NUMBER, PersistentDataType.LONG, number)
        lastSave = number
        pages.values.removeIf { it.isEmpty() || now - it.last().since > keeps }
    }

    /** The next save is the last one: everybody has put down what he was doing, and nobody does anything any more. */
    var isEnding = false

    private var hasEnded = false

    /**
     * For a world that the server saves for the last time after this. First [saveAll] has to bring it to the disk with all its chunks, and only then the
     * data of the world say that it has ended. So when they say that on the disk, all chunks are there too, wherever the server was broken off.
     */
    fun end(saveAll: (World) -> Unit) {
        isEnding = false
        save()
        try {
            saveAll(world)
        } catch (e: Exception) {
            // The next start compares everything.
            return Bukkit.getLogger().log(Level.WARNING, "[GrayColonyCraft] The world $name could not be saved before its end", e)
        }
        world.persistentDataContainer.set(ENDED, PersistentDataType.BYTE, 1)
        hasEnded = true
    }

    /** The world is still here: its end was called off. True: the disk may say that it has ended, so save it at once. */
    fun goesOn(): Boolean {
        isEnding = false
        if (!hasEnded) return false
        world.persistentDataContainer.remove(ENDED)
        hasEnded = false
        return true
    }

    companion object {
        /** As a power of two. After a crash the numbers must not come again, so they go on with the clock. */
        const val NUMBERS_IN_A_MILLISECOND = 10

        /** By the keys of their worlds. */
        private val all = HashMap<String, Journal>()

        /** Null: nobody follows what happens in this world. */
        fun of(world: String): Journal? = all[world]

        fun of(world: World): Journal? = all[world.key.toString()]

        fun begin(world: World, keeps: Int) = Journal(world, keeps).also { all[world.key.toString()] = it }

        fun endAll(saveAll: (World) -> Unit = { it.save(true) }) {
            all.values.forEach { it.end(saveAll) }
            all.clear()
        }
    }
}
