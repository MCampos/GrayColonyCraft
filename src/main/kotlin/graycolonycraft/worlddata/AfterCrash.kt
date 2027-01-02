package graycolonycraft.worlddata

import graycolonycraft.building.Hands
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Claim
import org.bukkit.Chunk
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Container
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import java.util.UUID
import java.util.logging.Level

/**
 * Makes one state out of what a crash has left on the disk: the data of the [world] and its chunks are of different moments there, see [Journal]. Each
 * change that any of them knows of is done where it is missing, or else undone where it is there. Where neither can be, the thing is taken away rather
 * than left in two places. Call [run] before anybody takes up what he had in his hands, and never twice.
 */
internal class AfterCrash(private val plugin: Plugin, private val world: World, private val claims: List<Claim>) {
    private val name = world.key.toString()
    private val data = world.persistentDataContainer

    /** The last change that the data of the world know of. */
    private val saved = data.get(NUMBER, PersistentDataType.LONG) ?: 0

    private class Page(val chunk: Chunk, val number: Long, val lines: List<Line>) {
        /** Something was missing here, and is done now. */
        var isMended = false
    }

    /** Null: there is no such chunk. */
    private val pages = HashMap<Long, Page?>()
    private val hands = LinkedHashMap<UUID, MutableList<Lot>>()

    /** How much of a piece of something made is dealt with, by the lot and the piece: each part of that lot names all its pieces. */
    private val used = HashMap<Pair<Long, Long>, Int>()

    /** The made lots with something in them that is still where it came from, and cannot be taken away there. */
    private val twice = HashSet<Long>()
    private var back = 0
    private var gone = 0
    private val goneAt = HashMap<BlockPosition, MutableMap<Material, Int>>()

    /** The world and its chunks may have been of different moments. */
    var wasNeeded = false
        private set

    /** What had been put into the chest [at] a place and was taken out of it again. */
    fun goneFrom(at: BlockPosition): Map<Material, Int> = goneAt[at].orEmpty()

    /** After this the world has to be saved as soon as it can be, before anybody does anything. */
    fun run() {
        // When the data of the world are lost, the chunks know of changes all the same.
        val isNew = !data.has(NUMBER) && !data.has(NOT_PUT_BACK)
        if (data.has(ENDED) || isNew) goOn() else compare()
    }

    /**
     * All chunks were saved after the last change, see [Journal.end], or nobody has ever written anything into them. So there is nothing to compare, and
     * no chunk is loaded for it. The chunks keep their numbers and lines: they are not later than the world.
     */
    private fun goOn() {
        if (!data.has(NUMBER)) data.set(NUMBER, PersistentDataType.LONG, System.currentTimeMillis() shl Journal.NUMBERS_IN_A_MILLISECOND)
        data.remove(LINES)
        data.remove(ENDED)
    }

    private fun compare() {
        wasNeeded = true
        readHands()
        val given = linesIn(data, name, 0)
        for (claim in claims) for (chunk in claim.chunks()) pageAt(chunk.x, chunk.z)
        val before = hands.values.flatten().groupingBy { it.type }.fold(0) { sum, lot -> sum + lot.count }
        cameSince()
        wentSince()
        given.filter { it.number <= saved }.forEach(::comesBack)
        hands.values.forEach { lots -> lots.removeIf { !holds(it) } }
        pages.values.toList().filterNotNull().forEach { page -> page.lines.filter { !it.isIn }.forEach(::checkSources) }
        finish()
        val after = hands.values.flatten().groupingBy { it.type }.fold(0) { sum, lot -> sum + lot.count }
        if (before != after || back > 0 || gone > 0) plugin.logger.info(
            "The world $name was not saved at the end. What the colonists carry is ${after.values.sum()} items now, ${before.values.sum()} at its last save. " +
                "Taken out of chests, because it is somewhere else by now: ${back + gone}",
        )
    }

    private fun readHands() {
        for (key in data.keys.filter { it.namespace == NAMESPACE && it.key.startsWith(Hands.ITEMS) }) {
            val whose = UUID.fromString(key.key.removePrefix(Hands.ITEMS))
            try {
                hands[whose] = Hands.lotsIn(data, world, whose).toMutableList()
            } catch (_: RuntimeException) {
                // It stays as it is, and whoever wants to take it up says so.
            }
        }
    }

    private fun pageAt(x: Int, z: Int): Page? = pages.getOrPut(Chunk.getChunkKey(x, z)) {
        if (!world.isChunkLoaded(x, z) && !world.getChunkAt(x, z, false).isGenerated) return@getOrPut null
        val chunk = world.getChunkAt(x, z)
        val its = chunk.persistentDataContainer
        Page(chunk, its.get(NUMBER, PersistentDataType.LONG) ?: 0, linesIn(its, name, 0))
    }

    private fun pageAt(at: BlockPosition) = pageAt(at.x shr 4, at.z shr 4)

    /** Whether the chunk on the disk is from before the change with this [number]. */
    private fun isMissing(number: Long, at: BlockPosition): Boolean {
        val page = pageAt(at) ?: return true
        if (page.number < number) page.isMended = true
        return page.number < number
    }

    private fun linesSince() = pages.values.filterNotNull().flatMap { it.lines }.filter { it.number > saved }

    /** It is out of a chunk, and the world does not know of it. */
    private fun cameSince() = linesSince().filter { it.isIn && it.who != null }.sortedBy { it.id }
        .forEach { line -> line.pieces.forEach { hands.getOrPut(line.who!!, ::mutableListOf) += Lot.of(it) } }

    /** It is in a chunk, and the world has it in the hands still, or what it is made of. */
    private fun wentSince() = linesSince().filter { !it.isIn }.sortedBy { it.id }.forEach { line ->
        if (line.made == 0L) line.pieces.forEach { takeOut(it.id, it.count) }
        else if (!takeOut(line.made, line.count)) line.pieces.forEach { takeOut(it.id, firstUse(line.made, it)) }
    }

    /** False: nobody has any of that lot. */
    private fun takeOut(id: Long, count: Int): Boolean {
        if (id == 0L) return false
        var left = count
        var some = false
        for (lots in hands.values) for (lot in lots.filter { it.id == id }) {
            some = true
            val less = minOf(left, lot.count)
            left -= less
            if (less == lot.count) lots.remove(lot) else lot.split(less)
        }
        return some
    }

    private fun firstUse(made: Long, piece: Piece): Int {
        val before = used.put(made to piece.id, maxOf(piece.count, used[made to piece.id] ?: 0)) ?: 0
        return maxOf(0, piece.count - before)
    }

    /** It went out of the hands, and the chunk does not have it, or only the first part of it. Then it is in the hands again. */
    private fun comesBack(line: Line) {
        if (!isMissing(line.number, line.at)) return
        val who = line.who ?: return
        var there = pageAt(line.at)?.lines?.find { it.id == line.id && !it.isIn }?.count ?: 0
        val lots = hands.getOrPut(who, ::mutableListOf)
        if (line.made != 0L) {
            if (line.count > there) lots += Lot(line.made, line.type, line.count - there, true, line.pieces)
            return
        }
        for (piece in line.pieces) {
            val some = maxOf(0, piece.count - there)
            there = maxOf(0, there - piece.count)
            if (some > 0) lots += Lot.of(piece.copy(count = some))
        }
    }

    /** Whether any of [lot] may stay in the hands: what is still where it came from is taken away there, or else here. */
    private fun holds(lot: Lot): Boolean {
        if (lot.isMade) return !isTwice(lot.id, lot.pieces)
        val short = missingAt(lot.pieces.single(), lot.count)
        if (short > 0) lot.split(minOf(short, lot.count))
        return lot.count > 0
    }

    private fun isTwice(made: Long, pieces: List<Piece>): Boolean {
        for (piece in pieces) if (missingAt(piece, firstUse(-made, piece)) > 0) twice += made
        return made in twice
    }

    /** As [holds], for what lies in a chunk now. */
    private fun checkSources(line: Line) {
        val short = if (line.made == 0L) line.pieces.sumOf { missingAt(it, it.count) }
        else if (isTwice(line.made, line.pieces)) line.count else 0
        if (short > 0) takeAway(line.at, line.type, minOf(short, line.count), HashSet())
    }

    /** Out of the chest [at] a place, and when they are there no more, from where they went: somebody's hands, or the next chest. */
    private fun takeAway(at: BlockPosition, type: Material, count: Int, seen: MutableSet<BlockPosition>) {
        if (!seen.add(at)) return
        val there = takeFrom(at, type, count)
        gone += there
        if (there > 0) goneAt.getOrPut(at, ::HashMap).merge(type, there, Int::plus)
        var left = count - there
        fun isOfIt(piece: Piece) = piece.at == at && piece.type == type
        for (lots in hands.values) for (lot in lots.filter { it.pieces.any(::isOfIt) }) {
            if (left <= 0) return
            val some = if (lot.isMade) lot.count else minOf(left, lot.count)
            left -= if (lot.isMade) lot.pieces.filter(::isOfIt).sumOf { it.count } else some
            if (some == lot.count) lots.remove(lot) else lot.split(some)
        }
        for (line in pages.values.toList().filterNotNull().flatMap { it.lines }.filter { !it.isIn && it.pieces.any(::isOfIt) }) {
            if (left <= 0) return
            val some = line.pieces.filter(::isOfIt).sumOf { it.count }
            takeAway(line.at, line.type, if (line.made == 0L) minOf(left, some) else line.count, seen)
            left -= some
        }
    }

    /** [count] of [piece] are elsewhere. When they are still where they came from too, they go away there. The answer is how many of them cannot. */
    private fun missingAt(piece: Piece, count: Int): Int {
        if (piece.at == null || count == 0 || !isMissing(piece.number, piece.at)) return 0
        val some = takeFrom(piece.at, piece.type, count)
        back += some
        return count - some
    }

    private fun takeFrom(at: BlockPosition, type: Material, count: Int): Int {
        if (pageAt(at) == null) return 0
        val inventory: Inventory = (world.getBlockAt(at.x, at.y, at.z).getState(false) as? Container)?.inventory ?: return 0
        var left = count
        for ((slot, stack) in inventory.contents.withIndex()) {
            if (left == 0) break
            if (stack == null || stack.isEmpty || !ItemStack.of(type).isSimilar(stack)) continue
            val some = minOf(left, stack.amount)
            inventory.setItem(slot, if (some == stack.amount) null else stack.clone().apply { amount -= some })
            left -= some
        }
        return count - left
    }

    private fun finish() {
        // Higher than all that may be on the disk from a time that is lost now.
        val number = maxOf(saved, pages.values.maxOfOrNull { it?.number ?: 0 } ?: 0, System.currentTimeMillis() shl Journal.NUMBERS_IN_A_MILLISECOND) + 1
        // All of them, and not only those that were mended: from now on each has all that is known, and nothing of it is done again.
        for (page in pages.values) page?.takeIf { it.number > 0 || it.isMended }?.chunk?.persistentDataContainer?.run {
            set(NUMBER, PersistentDataType.LONG, number)
        }
        // The lines stay in the chunks: the server may break off again before it has written the world.
        for ((whose, lots) in hands) Hands.write(data, whose, lots)
        data.set(NUMBER, PersistentDataType.LONG, number)
        data.remove(LINES)
        data.remove(ENDED)
    }

    companion object {
        /** The colonies go on without it: then nobody has what he carried, which is better than twice. */
        fun guarded(plugin: Plugin, world: World, claims: List<Claim>) = AfterCrash(plugin, world, claims).also { guarded(it, plugin, world) }

        private fun guarded(one: AfterCrash, plugin: Plugin, world: World) = try {
            one.run()
        } catch (e: Exception) {
            plugin.logger.log(Level.SEVERE, "What the colonists carried in the world ${world.key} cannot be compared with the chests, and is lost", e)
            val data = world.persistentDataContainer
            data.keys.filter { it.namespace == NAMESPACE && (it.key.startsWith(Hands.ITEMS) || it.key.startsWith(Hands.LOTS)) }.forEach(data::remove)
            listOf(LINES, ENDED).forEach(data::remove)
        }
    }
}
