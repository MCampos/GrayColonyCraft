package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import graycolonycraft.worlddata.Journal
import graycolonycraft.worlddata.Lot
import graycolonycraft.worlddata.NAMESPACE
import graycolonycraft.worlddata.Piece
import graycolonycraft.worlddata.itemOf
import graycolonycraft.worlddata.read
import graycolonycraft.worlddata.write
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataContainer
import org.bukkit.persistence.PersistentDataType
import java.util.UUID

/** Out of what a step is paid. */
interface Payer {
    /** Takes [count] plain items out, named as in [Step.item]. False, and nothing has changed, when there are not so many. */
    fun take(item: String, count: Int = 1): Boolean
}

/**
 * The kinds of tools that a worker can have in its hand. The last four are armour: nobody works with it, but it is asked for, brought and made as tools
 * are, see [graycolonycraft.skill.isArmour].
 */
enum class Tool {
    AXE, PICKAXE, HOE, SHOVEL, SWORD, BOW, FISHING_ROD, SHEARS, HELMET, CHESTPLATE, LEGGINGS, BOOTS;

    /** The game's own list of them. It is there only while a server runs. */
    val all: Tag<Material>
        get() = when (this) {
            AXE -> Tag.ITEMS_AXES
            PICKAXE -> Tag.ITEMS_PICKAXES
            HOE -> Tag.ITEMS_HOES
            SHOVEL -> Tag.ITEMS_SHOVELS
            SWORD -> Tag.ITEMS_SWORDS
            BOW -> Tag.ITEMS_ENCHANTABLE_BOW
            FISHING_ROD -> Tag.ITEMS_ENCHANTABLE_FISHING
            SHEARS -> OnlyShears
            HELMET -> Tag.ITEMS_HEAD_ARMOR
            CHESTPLATE -> Tag.ITEMS_CHEST_ARMOR
            LEGGINGS -> Tag.ITEMS_LEG_ARMOR
            BOOTS -> Tag.ITEMS_FOOT_ARMOR
        }
}

/** The game has no list with shears alone. */
private object OnlyShears : Tag<Material> {
    override fun isTagged(item: Material) = item == Material.SHEARS

    override fun getValues() = setOf(Material.SHEARS)

    override fun getKey() = NamespacedKey("graycolonycraft", "shears")
}

/**
 * What a colonist carries: plain items and a [tool], which are nowhere else. [takeFrom] and [saveTo] keep them over a clean stop. After a crash
 * the items are there again as [Journal] has followed them, if somebody has said [isCarriedFor]; for that whoever adds or takes something tells
 * the place that it comes from or goes to. The tool is there again if somebody calls [keepTool]. Of a bucket of water only the water is taken.
 */
class Hands : Payer {
    private val items = LinkedHashMap<Material, Int>()
    val contents: Map<Material, Int> get() = items
    val isEmpty: Boolean get() = items.isEmpty()

    /** The same items as they came in, the oldest first. */
    private val lots = HashMap<Material, ArrayDeque<Lot>>()

    /** It goes up with every change of the items. */
    internal var changes = 0
        private set

    /** For whom they are in the data of their world, and who follows them there. */
    private var whose: UUID? = null
    private var journal: Journal? = null

    /** What of [contents] was in a store of the colony before, see [brought]. */
    private val known = HashMap<Material, Int>()

    /** Hears how many of something get into a store, or into the data of the world, that were in no store before. */
    internal var brought: (Material, Int) -> Unit = { _, _ -> }

    private var held: ItemStack? = null

    /** Neither items nor a tool. */
    val isBare: Boolean get() = isEmpty && held == null

    /** The [tool] has come from somewhere or has gone somewhere since [toolIsSaved]. */
    private var toolMoved = false

    /** It is not any more what [keepTool] has written. */
    private var toolDiffers = false

    /** [keepTool] has something to do. */
    val toolChanged: Boolean get() = toolDiffers || toolMoved

    /** What it works with, a tool with everything that belongs to it. Null: by hand. Set it only when it comes or goes, else see [wear]. */
    var tool: ItemStack?
        get() = held
        set(value) {
            wear(value)
            toolMoved = true
        }

    /** The [tool] was used and is [worn] now. Null: it is broken. */
    fun wear(worn: ItemStack?) {
        held = worn
        toolDiffers = true
    }

    /**
     * Writes the [tool] into the data of [world], for [whose] building, where it stays for as long as it is in the hands: after a crash [takeFrom]
     * finds it there. Call it when [toolChanged], in the tick in which that has happened. True: it has come from a chest or gone somewhere. Then
     * save the world at once, or after a crash it is in both places or in none, and say so with [toolIsSaved].
     */
    fun keepTool(world: World, whose: UUID): Boolean {
        writeTool(world, whose, held?.serializeAsBytes())
        toolDiffers = false
        return toolMoved
    }

    fun toolIsSaved() {
        toolMoved = false
    }

    fun count(type: Material): Int = items[type] ?: 0

    /**
     * [at] is the place that they come from: a container, a block that is gone, or an animal. Null: from nowhere. All of it out of one
     * container or creature [inOneGo]. [isNew]: it was nowhere before, so it cannot be there any more.
     */
    internal fun add(type: Material, count: Int, at: BlockPosition?, inOneGo: Boolean = false, isNew: Boolean = false) {
        if (count <= 0) return
        items.merge(type, count, Int::plus)
        changes++
        val all = lots.getOrPut(type, ::ArrayDeque)
        val follows = at?.let { Journal.of(it.world) }
        if (follows == null) {
            val id = journal?.next() ?: 0
            all += Lot.of(Piece(id, id, type, count, null))
            return
        }
        val last = all.lastOrNull()?.takeIf { lot ->
            !inOneGo && lot.line?.let { it.who == whose && it.at.x shr 4 == at.x shr 4 && it.at.z shr 4 == at.z shr 4 && follows.isOpen(it) } == true && isNew == (lot.pieces.single().at == null)
        }
        val line = follows.came(whose, type, count, at, isNew, last?.line)
        if (last == null) {
            all += Lot.of(line.pieces.single()).also { if (!inOneGo) it.line = line }
        } else {
            last.count += count
            last.pieces = listOf(last.pieces.single().copy(number = line.number, count = last.count))
        }
    }

    fun add(type: Material, count: Int) = add(type, count, null)

    /** As [add], for what has come out of a store of the colony once, as the blocks of its buildings have. */
    internal fun addKnown(type: Material, count: Int, at: BlockPosition? = null, inOneGo: Boolean = false) {
        add(type, count, at, inOneGo)
        if (count > 0) known.merge(type, count, Int::plus)
    }

    fun add(stacks: Collection<ItemStack>) = add(stacks, null)

    internal fun add(stacks: Collection<ItemStack>, at: BlockPosition?, isNew: Boolean = false) = stacks.filterNot { it.isEmpty }.forEach { add(it.type, it.amount, at, isNew = isNew) }

    fun take(type: Material, count: Int): Boolean = take(type, count, null)

    /** [at] is the place where they are then, as with [add]. Null: nowhere. */
    internal fun take(type: Material, count: Int, at: BlockPosition?, inOneGo: Boolean = false): Boolean = takeLots(type, count, at, inOneGo) != null

    private fun takeLots(type: Material, count: Int, at: BlockPosition?, inOneGo: Boolean): List<Lot>? {
        val rest = count(type) - count
        if (rest < 0) return null
        if (rest == 0) items.remove(type) else items[type] = rest
        forget(type, count)
        changes++
        val gone = mutableListOf<Lot>()
        var left = count
        val all = lots[type] ?: return gone
        while (left > 0) {
            val first = all.first()
            gone += if (first.count > left) first.split(left) else all.removeFirst()
            left -= gone.last().count
        }
        if (all.isEmpty()) lots.remove(type)
        if (at != null && gone.isNotEmpty()) Journal.of(at.world)?.went(whose, gone, at, isBlock = !inOneGo)
        return gone
    }

    /** Makes [count] of [product] out of [uses], all of it here in the hands. False, and nothing has changed, when there is not enough. [isKnown]: see [addKnown]. */
    internal fun make(uses: Map<Material, Int>, product: Material, count: Int, isKnown: Boolean = false): Boolean {
        if (uses.any { (type, some) -> count(type) < some }) return false
        val pieces = uses.flatMap { (type, some) -> takeLots(type, some, null, false)!! }.flatMap { it.pieces }
        if (count <= 0) return true
        items.merge(product, count, Int::plus)
        if (isKnown) known.merge(product, count, Int::plus)
        lots.getOrPut(product, ::ArrayDeque) += Lot(journal?.next() ?: 0, product, count, true, pieces)
        return true
    }

    /** So many of those that are [known] go first. How many of [count] were. */
    private fun forget(type: Material, count: Int): Int {
        val there = known[type] ?: return 0
        val gone = minOf(there, count)
        if (gone == there) known.remove(type) else known[type] = there - gone
        return gone
    }

    override fun take(item: String, count: Int): Boolean = pay(item, count, null)

    /** As [take], for a block [at] that place. */
    internal fun pay(item: String, count: Int, at: BlockPosition?): Boolean {
        val type = plain(item).type
        if (!take(type, count, at)) return false
        if (type == Material.WATER_BUCKET) add(Material.BUCKET, count)
        return true
    }

    /** Takes [count] of [item] out of [store]. True: they are in the hands. False, and nothing has changed, when there are not so many. */
    internal fun takeOutOf(store: Store, item: String, count: Int): Boolean {
        // It takes the water along in its bucket, and brings the bucket back.
        val parts = store.from.map { it to it.count(item) }
        if (store.count(item) < count || parts.sumOf { it.second } < count) return false
        var left = count
        for ((part, there) in parts) {
            val some = minOf(left, there)
            if (some <= 0 || !part.takeWhole(item, some)) continue
            addKnown(plain(item).type, some, part.chest, inOneGo = true)
            left -= some
        }
        return left < count || count == 0
    }

    /** Puts [count] of [type] into [store]. What does not fit stays here. */
    internal fun putInto(store: Store, type: Material, count: Int = count(type)) {
        if (count <= 0 || count(type) < count) return
        val before = known[type] ?: 0
        var left = count
        for (part in store.into) {
            if (left == 0) break
            val some = left - part.put(type, left)
            if (some > 0) take(type, some, part.chest, inOneGo = true)
            left -= some
        }
        val new = count - left - before
        if (new > 0) brought(type, new)
    }

    /** Everything that is in [other], which has it no more. */
    fun addAll(other: Hands) {
        other.items.forEach { (type, count) -> items.merge(type, count, Int::plus) }
        other.lots.forEach { (type, all) -> lots.getOrPut(type, ::ArrayDeque) += all }
        other.items.clear()
        other.lots.clear()
        other.changes++
        changes++
        other.known.forEach { (type, count) -> known.merge(type, count, Int::plus) }
        other.known.clear()
        if (held != null || other.held == null) return
        tool = other.tool
        other.tool = null
    }

    /** [lay] gets everything stack by stack, as it lies on the ground [at] a place, the [tool] last. What it says true to is out of the hands. */
    internal fun layDown(at: BlockPosition? = null, lay: (ItemStack) -> Boolean) {
        for ((type, all) in items.toList()) {
            for (count in List(all) { 1 }.chunked(type.maxStackSize).map { it.size }) if (lay(ItemStack.of(type, count))) take(type, count, at, inOneGo = true)
        }
        tool?.let { if (lay(it)) tool = null }
    }

    /**
     * From now on they are in the data of [world] at each save, for [whose] building, and after a crash [takeFrom] finds them there. [beside] is
     * called when they are written. Until [saveTo] or [removeFrom].
     */
    internal fun isCarriedFor(world: World, whose: UUID, beside: () -> Unit = {}) {
        this.whose = whose
        journal = Journal.of(world)?.also { it.follow(whose, this, beside) }
        // What came in before anybody followed it, or was written by an older version.
        for (all in lots.values) for ((i, lot) in all.withIndex()) if (lot.id == 0L) journal?.next()?.let { id ->
            all[i] = Lot(id, lot.type, lot.count, lot.isMade, if (lot.isMade) lot.pieces else lot.pieces.map { it.copy(id = id, number = id) })
        }
    }

    /** What is in them, into the data of [world], for [whose] building. It is still here. The answer is how long the text about the lots is. */
    internal fun writeTo(world: World, whose: UUID): Int =
        write(world.persistentDataContainer, whose, items.keys.flatMap { lots.getValue(it) })

    /** Where those came from that were here at the change [settled] already: by now they are nowhere else on the disk. */
    internal fun forgetPlaces(settled: Long) {
        for (all in lots.values) for ((i, lot) in all.withIndex()) {
            if (lot.id > settled || lot.pieces.isEmpty() || lot.pieces.any { it.number > settled }) continue
            if (!lot.isMade && lot.pieces.single().at == null) continue
            all[i] = Lot(lot.id, lot.type, lot.count, lot.isMade, if (lot.isMade) emptyList() else lot.pieces.map { it.copy(at = null) })
        }
    }

    /**
     * Into the data of [world], for [whose] building. It is empty then: whoever still has it can put nothing out of it anywhere. When the tool
     * cannot be written this throws, nothing is in the data, and everything is still here.
     */
    fun saveTo(world: World, whose: UUID) {
        val bytes = tool?.serializeAsBytes()
        if (this.whose != null && this.whose != whose) removeFrom(world, this.whose!!)
        writeTo(world, whose)
        Journal.of(world)?.leave(whose)
        journal = null
        this.whose = null
        // Without a tool too: what [keepTool] has written may be older.
        writeTool(world, whose, bytes)
        // From here on it is the colony's. [readFrom] takes all of it for known.
        for ((type, count) in items) (count - (known[type] ?: 0)).let { if (it > 0) brought(type, it) }
        known.clear()
        items.clear()
        lots.clear()
        changes++
        held = null
        toolMoved = false
        toolDiffers = false
    }

    companion object {
        /** Worlds have all of these: never change them. */
        internal const val ITEMS = "hands_"
        internal const val LOTS = "lots_"

        internal fun keyOf(whose: UUID) = NamespacedKey(NAMESPACE, "$ITEMS$whose")

        internal fun lotsOf(whose: UUID) = NamespacedKey(NAMESPACE, "$LOTS$whose")

        private fun toolOf(whose: UUID) = NamespacedKey("graycolonycraft", "tool_$whose")

        private fun writeTool(world: World, whose: UUID, bytes: ByteArray?) = when (bytes) {
            null -> world.persistentDataContainer.remove(toolOf(whose))
            else -> world.persistentDataContainer.set(toolOf(whose), PersistentDataType.BYTE_ARRAY, bytes)
        }

        /**
         * What [saveTo] has put there, or null. It is there no more, also when it cannot be read; then this throws. Save the world before any
         * of it can get into a chest: after a crash it would be there twice. With [keepsTool] the tool stays there too, as after [keepTool].
         */
        fun takeFrom(world: World, whose: UUID, keepsTool: Boolean = false): Hands? {
            val hands = try {
                readFrom(world, whose)
            } finally {
                removeFrom(world, whose)
            }
            if (keepsTool) hands?.keepTool(world, whose)
            return hands
        }

        /** [lots] are what [whose] hands have in [data] then. */
        internal fun write(data: PersistentDataContainer, whose: UUID, lots: List<Lot>): Int {
            if (lots.isEmpty()) {
                data.remove(keyOf(whose))
                data.remove(lotsOf(whose))
                return 0
            }
            val items = lots.groupBy { it.type }.entries.joinToString(" ") { (type, some) -> "$type=${some.sumOf { it.count }}" }
            data.set(keyOf(whose), PersistentDataType.STRING, items)
            val text = lots.joinToString(";") { it.write() }
            if (lots.all { it.id == 0L }) data.remove(lotsOf(whose)) else data.write(lotsOf(whose), text)
            return text.length
        }

        /** Whether the data of [world] have any items for [whose]. */
        internal fun areIn(world: World, whose: UUID) = world.persistentDataContainer.has(keyOf(whose))

        /** Nobody has them any more. */
        fun removeFrom(world: World, whose: UUID) {
            Journal.of(world)?.leave(whose)
            world.persistentDataContainer.remove(keyOf(whose))
            world.persistentDataContainer.remove(lotsOf(whose))
            world.persistentDataContainer.remove(toolOf(whose))
        }

        /** What [saveTo] has put there, or null. It is still there. When any of it cannot be read this throws. */
        fun readFrom(world: World, whose: UUID): Hands? {
            val data = world.persistentDataContainer
            val text = data.get(keyOf(whose), PersistentDataType.STRING)
            val tool = data.get(toolOf(whose), PersistentDataType.BYTE_ARRAY)
            if (text == null && tool == null) return null
            return Hands().apply {
                lotsIn(data, world, whose).forEach { lot ->
                    items.merge(lot.type, lot.count, Int::plus)
                    lots.getOrPut(lot.type, ::ArrayDeque) += lot
                }
                known += items
                held = tool?.let(ItemStack::deserializeBytes)
            }
        }

        /** What [whose] hands have in [data]. An item that the game does not know is left out. When it cannot be read this throws. */
        internal fun lotsIn(data: PersistentDataContainer, world: World, whose: UUID): List<Lot> {
            val items = data.get(keyOf(whose), PersistentDataType.STRING)?.split(' ')?.map { it.split('=') }.orEmpty()
                .mapNotNull { (type, count) -> itemOf(type)?.let { it to count.toInt() } }
            val lots = try {
                data.read(lotsOf(whose))?.split(';').orEmpty().mapNotNull { Lot.read(it, world.key.toString()) }
            } catch (_: RuntimeException) {
                emptyList()
            }
            // An older version writes the items only.
            if (lots.groupBy { it.type }.mapValues { (_, some) -> some.sumOf { it.count } } == items.toMap()) return lots.sortedBy { lot -> items.indexOfFirst { it.first == lot.type } }
            return items.map { (type, count) -> Lot.of(Piece(0, 0, type, count, null)) }
        }
    }
}
