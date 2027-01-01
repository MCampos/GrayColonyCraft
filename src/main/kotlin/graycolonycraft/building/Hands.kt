package graycolonycraft.building

import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.inventory.ItemStack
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
 * the items are lost, and the tool is there again if somebody calls [keepTool]. Of a bucket of water only the water is taken.
 */
class Hands : Payer {
    private val items = LinkedHashMap<Material, Int>()
    val contents: Map<Material, Int> get() = items
    val isEmpty: Boolean get() = items.isEmpty()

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

    fun add(type: Material, count: Int) {
        if (count > 0) items.merge(type, count, Int::plus)
    }

    /** As [add], for what has come out of a store of the colony once, as the blocks of its buildings have. */
    internal fun addKnown(type: Material, count: Int) {
        add(type, count)
        if (count > 0) known.merge(type, count, Int::plus)
    }

    fun add(stacks: Collection<ItemStack>) = stacks.filterNot { it.isEmpty }.forEach { add(it.type, it.amount) }

    fun take(type: Material, count: Int): Boolean {
        val rest = count(type) - count
        if (rest < 0) return false
        if (rest == 0) items.remove(type) else items[type] = rest
        forget(type, count)
        return true
    }

    /** So many of those that are [known] go first. How many of [count] were. */
    private fun forget(type: Material, count: Int): Int {
        val there = known[type] ?: return 0
        val gone = minOf(there, count)
        if (gone == there) known.remove(type) else known[type] = there - gone
        return gone
    }

    override fun take(item: String, count: Int): Boolean {
        val type = plain(item).type
        if (!take(type, count)) return false
        if (type == Material.WATER_BUCKET) add(Material.BUCKET, count)
        return true
    }

    /** Takes [count] of [item] out of [store]. True: they are in the hands. False, and nothing has changed, when there are not so many. */
    internal fun takeOutOf(store: Store, item: String, count: Int): Boolean {
        // It takes the water along in its bucket, and brings the bucket back.
        if (!store.takeWhole(item, count)) return false
        add(plain(item).type, count)
        known.merge(plain(item).type, count, Int::plus)
        return true
    }

    /** Puts [count] of [type] into [store]. What does not fit stays here. */
    internal fun putInto(store: Store, type: Material, count: Int = count(type)) {
        if (count <= 0 || count(type) < count) return
        val before = known[type] ?: 0
        take(type, count)
        val left = store.put(type, count)
        add(type, left)
        val new = count - left - before
        if (new > 0) brought(type, new)
        // What did not fit is known only as far as it was before.
        if (before > count - left) known[type] = before - (count - left)
    }

    /** Everything that is in [other], which has it no more. */
    fun addAll(other: Hands) {
        other.items.forEach { (type, count) -> add(type, count) }
        other.items.clear()
        other.known.forEach { (type, count) -> known.merge(type, count, Int::plus) }
        other.known.clear()
        if (held != null || other.held == null) return
        tool = other.tool
        other.tool = null
    }

    /** [lay] gets everything stack by stack, as it lies on the ground, the [tool] last. What it says true to is out of the hands. */
    fun layDown(lay: (ItemStack) -> Boolean) {
        for ((type, all) in items.toList()) {
            for (count in List(all) { 1 }.chunked(type.maxStackSize).map { it.size }) if (lay(ItemStack.of(type, count))) take(type, count)
        }
        tool?.let { if (lay(it)) tool = null }
    }

    /**
     * Into the data of [world], for [whose] building. It is empty then: whoever still has it can put nothing out of it anywhere. When the tool
     * cannot be written this throws, nothing is in the data, and everything is still here.
     */
    fun saveTo(world: World, whose: UUID) {
        val data = world.persistentDataContainer
        val bytes = tool?.serializeAsBytes()
        if (!isEmpty) data.set(keyOf(whose), PersistentDataType.STRING, items.entries.joinToString(" ") { "${it.key}=${it.value}" })
        // Without a tool too: what [keepTool] has written may be older.
        writeTool(world, whose, bytes)
        // From here on it is the colony's. [readFrom] takes all of it for known.
        for ((type, count) in items) (count - (known[type] ?: 0)).let { if (it > 0) brought(type, it) }
        known.clear()
        items.clear()
        held = null
        toolMoved = false
        toolDiffers = false
    }

    companion object {
        private fun keyOf(whose: UUID) = NamespacedKey("graycolonycraft", "hands_$whose")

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

        fun removeFrom(world: World, whose: UUID) {
            world.persistentDataContainer.remove(keyOf(whose))
            world.persistentDataContainer.remove(toolOf(whose))
        }

        /** What [saveTo] has put there, or null. It is still there. When any of it cannot be read this throws. */
        fun readFrom(world: World, whose: UUID): Hands? {
            val data = world.persistentDataContainer
            val text = data.get(keyOf(whose), PersistentDataType.STRING)
            val tool = data.get(toolOf(whose), PersistentDataType.BYTE_ARRAY)
            if (text == null && tool == null) return null
            return Hands().apply {
                text?.split(' ')?.map { it.split('=') }?.forEach { (type, count) -> add(Material.valueOf(type), count.toInt()) }
                known += items
                held = tool?.let(ItemStack::deserializeBytes)
            }
        }
    }
}
