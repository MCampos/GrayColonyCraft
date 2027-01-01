package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.repair.stepsLeft
import graycolonycraft.skill.TOP_LEVEL
import graycolonycraft.skill.fits
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Barrel
import org.bukkit.block.Chest
import org.bukkit.block.Container
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** What the names mean that were asked for so far. The game takes long to find that out, and it never changes. */
private val materials = ConcurrentHashMap<String, Material>()

/** One [item], a name as in [Step.item], as it comes fresh from the game. */
internal fun plain(item: String): ItemStack =
    ItemStack.of(materials[item] ?: requireNotNull(Material.matchMaterial(item)) { "there is no item $item" }.also { materials[item] = it })

/** How many of an item there are, named as in [Step.item]. */
internal interface Counts {
    /** Only those that count, see [Store]. */
    fun count(item: String): Int

    /** How many are of the same type but do not count. */
    fun special(item: String): Int = 0
}

/** Those of all [parts] together. Each item is counted once, so it is for one list only, see [Looks]. */
internal class Together(private val parts: List<Counts>) : Counts {
    private val counts = HashMap<String, Int>()
    private val specials = HashMap<String, Int>()
    override fun count(item: String): Int = counts.getOrPut(item) { parts.sumOf { it.count(item) } }
    override fun special(item: String): Int = specials.getOrPut(item) { parts.sumOf { it.special(item) } }
}

/**
 * What lies in the containers, for somebody who asks for many items in one go: it reads each container once, at the first question about it. Make a new one
 * for each list and forget it in the same tick: what comes or goes afterwards is not in it.
 */
internal class Looks {
    private val seen = HashMap<BlockPosition, Counts>()
    private val plains = HashMap<String, ItemStack>()

    /** The container at [chest], and [read] gives all that lies in it. */
    fun at(chest: BlockPosition, read: () -> List<ItemStack>): Counts = seen.getOrPut(chest) { Inside(read().groupBy { it.type }) }

    private inner class Inside(private val stacks: Map<Material, List<ItemStack>>) : Counts {
        override fun count(item: String): Int {
            val plain = plains.getOrPut(item) { plain(item) }
            return stacks[plain.type]?.filter(plain::isSimilar)?.sumOf { it.amount } ?: 0
        }

        override fun special(item: String): Int = stacks[plains.getOrPut(item) { plain(item) }.type].orEmpty().sumOf { it.amount } - count(item)
    }
}

/**
 * A store that can count many items in one go. It is no part of [Store] on purpose: one that is made of another with `by` and holds something back would
 * hand on the counts of that one without a word. Without this it is asked item by item, which is slower and right.
 */
internal interface CountsAtOnce {
    fun countedBy(looks: Looks): Counts
}

/** The counts of this store as they are now, for who asks for many items in one go. */
internal fun Store.counted(looks: Looks): Counts = (this as? CountsAtOnce)?.countedBy(looks) ?: this

/**
 * Where workers bring things and take them from. Only ordinary items count, those that stack with a fresh one: whatever has a name, an
 * enchantment or a mark is the player's own and is never taken. An item is named as the game does: "oak_planks". What a call here has taken
 * out or put in has changed in the world when it returns. Server thread only.
 */
internal interface Store : Payer, Counts {
    /** As the owner reads it: "the chest of the Builder's Hut". */
    val name: String

    /** Where it stands, and [chest] is the block that a worker goes to. */
    val building: Building
    val chest: BlockPosition

    /**
     * The containers that it is made of, one by one: out of which something is taken, and into which something is put, the first one first. Who
     * works goes to one of them, deals with that one only while he stands there, and then asks anew. All other calls are about all of them together.
     */
    val from: List<Store> get() = listOf(this)
    val into: List<Store> get() = listOf(this)

    /** Why it cannot be used now: not loaded or gone. Null: it can. Ask it before anything else. */
    val whyNot: String?

    /** A courier makes room in it soon: when it is full, whoever works there waits for that, and the owner need not do anything. */
    val isEmptied: Boolean get() = false

    /** Everything that counts. */
    fun contents(): Map<Material, Int>

    /** Takes [count] out. False, and nothing has changed, when there are not so many. Of a bucket of water only the water is taken. */
    override fun take(item: String, count: Int): Boolean

    /** As [take], but a bucket of water goes out as it is, with its bucket. */
    fun takeWhole(item: String, count: Int): Boolean

    /**
     * The best usable tool of this [kind], a copy, with its enchantments and its wear: the one place where something counts that is not plain.
     * Nothing is taken. Null: there is none. Only those count that are allowed at [level], see [graycolonycraft.skill.ToolLimit].
     */
    fun bestTool(kind: Tool, level: Int = TOP_LEVEL): ItemStack?

    /** The best of this [kind] that nobody uses because it is precious and nearly broken, a copy. Null: there is none. */
    fun keptTool(kind: Tool): ItemStack? = null

    /** Takes out the one that [bestTool] shows. */
    fun takeTool(kind: Tool, level: Int = TOP_LEVEL): ItemStack?

    /** Puts a [tool] back as it is. False, and nothing has changed: there is no empty slot. */
    fun putTool(tool: ItemStack): Boolean

    /** Whether at least one plain [type] would go in; null: something of any kind. */
    fun hasRoom(type: Material? = null): Boolean

    /** Puts [count] plain items of [type] in, and answers how many did not fit. */
    fun put(type: Material, count: Int): Int
}

/** Who carries things between the buildings of a colony, so that others need not. Here nobody does. See [graycolonycraft.courier]. */
internal interface Carrier {
    /**
     * Whether whoever works in [building] leaves it to a courier to bring [count] of [item], which somebody in the colony has. Asked in each look for as
     * long as it is not there. False: nobody has it, or he goes himself, because no courier has come to it for a while.
     */
    fun brings(building: Building, item: String, count: Int): Boolean = false

    /** The same for a tool of this [kind] that is worth more than [worth] and is allowed at [level]. False too when nobody has one. */
    fun bringsTool(building: Building, kind: Tool, worth: Double, level: Int = TOP_LEVEL): Boolean = false
}

/** The container at [chest], as who works there may use it. Null: it is none of these any more. */
internal fun Store.at(chest: BlockPosition): Store? = (from + into).find { it.chest == chest }

/** The container that [item] is taken out of. Null: there is none. */
internal fun Store.placeWith(item: String): Store? = from.find { it.count(item) > 0 }

/** The container with the best tool of this [kind] that is allowed at [level]. Of several equally good ones the first. */
internal fun Store.placeWith(kind: Tool, level: Int = TOP_LEVEL): Store? =
    from.mapNotNull { store -> store.bestTool(kind, level)?.let { store to it.worth } }.maxByOrNull { it.second }?.first

/**
 * The chest, barrel or furnace at [chest]. It is looked up each time, because it may be gone; then nothing is in it. Looking loads its
 * chunk, but [whyNot] does not. [short] is its name where the place is said too.
 */
internal class Stock(
    private val world: World,
    override val building: Building,
    override val chest: BlockPosition,
    override val name: String,
    private val short: String = name,
) : Store, CountsAtOnce {
    // Not a snapshot, so what is changed here is changed in the chest. Of a double chest only its own half.
    private fun inventory(): Inventory? = when (val state = world.blockAt(chest).getState(false)) {
        is Chest -> state.blockInventory
        is Container -> state.inventory
        else -> null
    }

    private fun Inventory?.stacks(): List<ItemStack> = this?.contents.orEmpty().filterNotNull().filterNot { it.isEmpty }

    override val whyNot: String?
        get() {
            val at = "$short at ${chest.x}, ${chest.y}, ${chest.z}"
            if (!world.isChunkLoaded(chest.x shr 4, chest.z shr 4)) return "$at is not loaded, because nobody is near"
            if (inventory() != null) return null
            val kind = building.lowest?.parts?.entries?.find { building.site.at(it.key) == chest }?.value?.block ?: "chest"
            return "$at is gone. Put a new $kind there"
        }

    override fun count(item: String): Int {
        val plain = plain(item)
        return inventory().stacks().filter(plain::isSimilar).sumOf { it.amount }
    }

    override fun special(item: String): Int {
        val type = plain(item).type
        return inventory().stacks().filter { it.type == type }.sumOf { it.amount } - count(item)
    }

    override fun countedBy(looks: Looks): Counts = looks.at(chest) { inventory().stacks() }

    override fun contents(): Map<Material, Int> =
        inventory().stacks().filter { ItemStack.of(it.type).isSimilar(it) }.groupBy { it.type }.mapValues { (_, stacks) -> stacks.sumOf { it.amount } }

    override fun take(item: String, count: Int): Boolean = takeOut(item, count, if (item == "water_bucket") Material.BUCKET else null)

    override fun takeWhole(item: String, count: Int): Boolean = takeOut(item, count, null)

    /** For each one that goes out [rest] stays. */
    private fun takeOut(item: String, count: Int, rest: Material?): Boolean {
        val inventory = inventory() ?: return false
        if (count(item) < count) return false
        repeat(count) { takeOne(inventory, plain(item), rest?.let { ItemStack.of(it) }) }
        return true
    }

    private fun takeOne(inventory: Inventory, plain: ItemStack, rest: ItemStack?) {
        val slot = inventory.contents.indexOfFirst { it != null && plain.isSimilar(it) }
        val there = inventory.getItem(slot)!!
        inventory.setItem(slot, if (there.amount > 1) there.clone().apply { amount -= 1 } else rest)
    }

    /** The slot with the best one. Of several equally good ones the first. */
    private fun slotOf(kind: Tool, level: Int, inventory: Inventory): Int? = inventory.contents.withIndex()
        .filter { (_, it) -> it != null && kind.fits(it, level) }.maxByOrNull { (_, it) -> it!!.worth }?.index

    override fun bestTool(kind: Tool, level: Int): ItemStack? = inventory()?.let { from -> slotOf(kind, level, from)?.let { from.getItem(it)?.asOne() } }

    override fun keptTool(kind: Tool): ItemStack? =
        inventory().stacks().filter { kind.all.isTagged(it.type) && it.isPrecious && !it.isUsable }.maxByOrNull { it.worth }?.asOne()

    override fun takeTool(kind: Tool, level: Int): ItemStack? {
        val inventory = inventory() ?: return null
        val slot = slotOf(kind, level, inventory) ?: return null
        val there = inventory.getItem(slot)!!.clone()
        inventory.setItem(slot, if (there.amount > 1) there.clone().apply { amount -= 1 } else null)
        return there.asOne()
    }

    override fun putTool(tool: ItemStack): Boolean {
        val inventory = inventory() ?: return false
        val slot = inventory.contents.indexOfFirst { it == null || it.isEmpty }
        if (slot >= 0) inventory.setItem(slot, tool.clone())
        return slot >= 0
    }

    /** Every one of the [Tool]s in it as it is, whatever it has been through. Copies. */
    fun tools(): List<ItemStack> =
        inventory().stacks().filter { it.type.maxDurability > 0 && Tool.entries.any { kind -> kind.all.isTagged(it.type) } }.map { it.asOne() }

    /** Takes out one that is exactly like [tool]. False, and nothing has changed: there is none. */
    fun takeOut(tool: ItemStack): Boolean {
        val inventory = inventory() ?: return false
        val slot = inventory.contents.indexOfFirst { it != null && tool.isSimilar(it) }
        if (slot < 0) return false
        val there = inventory.getItem(slot)!!
        inventory.setItem(slot, if (there.amount > 1) there.clone().apply { amount -= 1 } else null)
        return true
    }

    /** Of what a stack lies in it that is not full. */
    fun partlyFull(): Set<Material> =
        inventory().stacks().filter { it.amount < it.maxStackSize && ItemStack.of(it.type).isSimilar(it) }.mapTo(HashSet()) { it.type }

    /** Each slot as it is, null where nothing lies. Only to read: change something with [set]. */
    fun slots(): List<ItemStack?> = inventory()?.contents.orEmpty().map { stack -> stack?.takeUnless { it.isEmpty } }

    /** From now on [stack] lies in this [slot]. It has to be loaded and there. */
    fun set(slot: Int, stack: ItemStack?) = checkNotNull(inventory()) { "no container at $chest" }.setItem(slot, stack?.clone())

    /** No slot takes more than this of anything. */
    val mostInSlot: Int get() = inventory()?.maxStackSize ?: 0

    /** Somebody looks into it, or into the double chest that it is a half of. */
    val isOpen: Boolean
        get() = inventory()?.viewers.orEmpty().isNotEmpty() || (world.blockAt(chest).getState(false) as? Chest)?.inventory?.viewers.orEmpty().isNotEmpty()

    /** For each slot whether it is empty. */
    fun emptySlots(): List<Boolean> = inventory()?.contents.orEmpty().map { it == null || it.isEmpty }

    override fun hasRoom(type: Material?): Boolean = inventory()?.contents.orEmpty().any {
        it == null || it.isEmpty || (type != null && ItemStack.of(type).isSimilar(it) && it.amount < it.maxStackSize)
    }

    override fun put(type: Material, count: Int): Int {
        val inventory = inventory() ?: return count
        var left = count
        while (left > 0) {
            val stack = ItemStack.of(type, minOf(left, type.maxStackSize))
            val over = inventory.addItem(stack.clone()).values.sumOf { it.amount }
            left -= stack.amount - over
            if (over > 0) break
        }
        return left
    }
}

/**
 * Several containers as one store. Nothing is remembered: each call asks for those that are there and loaded at that moment, and what it changes
 * has changed when it returns. So an item is always in exactly one of them. No container may be twice in what [takes] or [puts] answers. While
 * there is none, [first] says where it should be and why it cannot be used.
 */
internal class Several(
    override val name: String,
    private val first: Store,
    private val takes: () -> List<Store>,
    private val puts: () -> List<Store> = takes,
    private val empties: () -> Boolean = { false },
) : Store, CountsAtOnce {
    override val isEmptied: Boolean get() = empties()
    override val from: List<Store> get() = takes().filter { it.whyNot == null }
    override val into: List<Store> get() = puts().filter { it.whyNot == null }

    /** Where something is put now. */
    private val goal: Store get() = into.run { find { it.hasRoom() } ?: firstOrNull() } ?: first
    override val building: Building get() = goal.building
    override val chest: BlockPosition get() = goal.chest

    /** All the others are asked only when the first one cannot be used. */
    override val whyNot: String? get() = first.whyNot?.takeIf { from.isEmpty() }

    override fun count(item: String): Int = from.sumOf { it.count(item) }

    override fun special(item: String): Int = from.sumOf { it.special(item) }

    override fun countedBy(looks: Looks): Counts = Together(from.map { it.counted(looks) })

    override fun contents(): Map<Material, Int> =
        from.flatMap { it.contents().entries }.groupBy({ it.key }, { it.value }).mapValues { (_, counts) -> counts.sum() }

    override fun take(item: String, count: Int): Boolean = shared(item, count) { take(item, it) }

    override fun takeWhole(item: String, count: Int): Boolean = shared(item, count) { takeWhole(item, it) }

    /** Lets each container [takeOut] its share. */
    private fun shared(item: String, count: Int, takeOut: Store.(Int) -> Boolean): Boolean {
        val shares = from.map { it to it.count(item) }
        if (shares.sumOf { it.second } < count) return false
        // No share can fail now: nothing runs in between, no container is in the list twice, and of a double chest each half is only itself.
        var left = count
        for ((store, there) in shares) {
            val share = minOf(left, there)
            if (share > 0 && store.takeOut(share)) left -= share
        }
        return left == 0
    }

    override fun bestTool(kind: Tool, level: Int): ItemStack? = placeWith(kind, level)?.bestTool(kind, level)

    override fun keptTool(kind: Tool): ItemStack? = from.mapNotNull { it.keptTool(kind) }.maxByOrNull { it.worth }

    override fun takeTool(kind: Tool, level: Int): ItemStack? = placeWith(kind, level)?.takeTool(kind, level)

    override fun putTool(tool: ItemStack): Boolean = into.any { it.putTool(tool) }

    override fun hasRoom(type: Material?): Boolean = into.any { it.hasRoom(type) }

    override fun put(type: Material, count: Int): Int = into.fold(count) { left, store -> if (left > 0) store.put(type, left) else 0 }
}

/** Which store a building or a colony uses. Everybody asks here. Server thread only. */
internal class Stores(private val colonies: ColonyService) {
    /** The cells of the chests and barrels in each design, its core first. */
    private val cells = IdentityHashMap<Blueprint, List<Cell>>()

    /** What the features make of a building's own store, see [graycolonycraft.feature.Running.storeFor]. */
    var instead: (Building, Store) -> Store = { _, own -> own }

    /** Who brings to a building what is not there. */
    var carrier: Carrier = object : Carrier {}

    /**
     * Hears what the workers of a colony, by its id, bring that was in none of its stores before, see [Hands.brought]. What a player puts in does not
     * count, nor what somebody carries from one store to another.
     */
    var brought: (UUID, Material, Int) -> Unit = { _, _, _ -> }

    /**
     * The store for [building]: its own chests, or what is used in their place. Without a chest of its own it uses the store of the colony; null when
     * there is none either. [name] and [short] are for its own chests, see [Stock].
     */
    fun of(world: World, building: Building, name: String = nameOf(building), short: String = name): Store? {
        val own = ownOf(world, building, name, short) ?: return colonies.all().find { it.id == building.colony }?.let { ofColony(world, it) }
        return instead(building, own)
    }

    /**
     * All chests and barrels of [building] as one store, and nothing else: see [containersOf]. When none is there, or the building goes up for the
     * first time, its first one. Null: it has none.
     */
    fun ownOf(world: World, building: Building, name: String = nameOf(building), short: String = name): Store? {
        val first = Stock(world, building, chestOf(building) ?: return null, name, short)
        return Several(name, first, { containersOf(world, now(building)).ifEmpty { listOf(first) } })
    }

    /** [building] as it is by now, with its level. */
    private fun now(building: Building): Building =
        colonies.all().find { it.id == building.colony }?.let(colonies::buildingsOf)?.find { it.id == building.id } ?: building

    /** For everybody who has no building of his own: the store of the oldest Builder's Hut that is in use. */
    fun ofColony(world: World, colony: Colony): Store? =
        colonies.buildingsOf(colony).find { it.type == Blueprints.BUILDERS_HUT.name && it.isInUse }?.let { of(world, it) }

    private fun nameOf(building: Building): String {
        val design = building.lowest
        return "the ${design?.let(::storageIn)?.value?.block ?: "chest"} of the ${colonies.titleOf(building)}"
    }

    /** Its first chest or barrel, the core before the others; a furnace only when it is the core and there is nothing else. */
    fun chestOf(building: Building): BlockPosition? =
        building.lowest?.let(::storageIn)?.let { building.site.at(it.key) }

    /**
     * Each chest and barrel of [building] by itself, its core first, as they stand there now: without the warehouse, and without what a player has
     * put beside them. While it goes up those of the level below. Empty while its place is not loaded, which this never does. Ask anew in each look.
     */
    fun containersOf(world: World, building: Building): List<Stock> {
        val design = (if (building.isUpgraded) Blueprints.of(building.type, building.level - 1, building.style) else building.blueprint) ?: return emptyList()
        if (!building.isInUse || world.key.toString() != building.corner.world || !world.hasLoaded(building.site, design)) return emptyList()
        val name = "the ${colonies.titleOf(building)}"
        return placesIn(building, design)
            .filter { world.blockAt(it).getState(false).run { this is Chest || this is Barrel } }.map { Stock(world, building, it, name) }
    }

    /** Where [design] has the chests and barrels of [building], its core first. */
    fun placesIn(building: Building, design: Blueprint): List<BlockPosition> = cells.getOrPut(design) {
        design.parts.filterValues { it.block == "chest" || it.block == "barrel" }.keys.sortedBy { it != design.core?.cell }
    }.map(building.site::at)

    private fun storageIn(design: Blueprint): Map.Entry<Cell, Part>? {
        val core = design.core?.parts?.entries?.first()
        val chests = setOf("chest", "barrel")
        return core?.takeIf { it.value.block in chests } ?: design.parts.entries.find { it.value.block in chests }
            ?: core?.takeIf { it.value.block == "furnace" }
    }
}

/** What pays for the steps of a building. */
internal sealed interface Supply {
    /** They cost nothing. */
    data object Free : Supply

    /** [isBrought]: a courier brings an item to the Builder's Hut, from that container of another building or, without one, in his hands. */
    class From(
        val store: Store,
        /** Whether some of an item is there, but all of it for a building that comes first. */
        val isKept: (String) -> Boolean = { false },
        /** What the builder brings back while nothing goes on, although he needs it. Null: nothing at all, also of what he does not need. */
        val givesUp: () -> Set<Material>? = { null },
        val isBrought: (Store?, String) -> Boolean = { _, _ -> false },
    ) : Supply

    /** Nothing goes up now, and [reason] is why. */
    class None(val reason: String) : Supply
}

/** One kind of [item] that a building still needs, and how many of it are in the chest and in the hands of the builder. */
internal class Need(val item: String, val needed: Int, val inChest: Int, val special: Int, val carried: Int = 0) {
    val missing: Int get() = maxOf(0, needed - inChest - carried)
    fun picture(): ItemStack = plain(item)
}

/**
 * What the steps cost that do not stand, in the order in which it is needed. The core is not in it: the player has put it down.
 * The place must be loaded. Without [store] there is no chest yet, and without [hands] nobody carries anything.
 */
internal fun World.needs(site: Site, blueprint: Blueprint, store: Store?, hands: Hands? = null): List<Need> =
    needsOf(missingItems(site, blueprint), store, hands)

/** The same for these [items]. It reads each container of the [store] once. */
internal fun needsOf(items: List<String>, store: Counts?, hands: Hands? = null): List<Need> {
    val counts = (store as? CountsAtOnce)?.countedBy(Looks()) ?: store
    return items.groupingBy { it }.eachCount()
        .map { (item, needed) -> Need(item, needed, counts?.count(item) ?: 0, counts?.special(item) ?: 0, hands?.count(plain(item).type) ?: 0) }
}

/** These [needs] with the [dirt] that the ground of the building needs before all the rest. */
internal fun withDirt(needs: List<Need>, dirt: Int, store: Counts?, hands: Hands? = null): List<Need> {
    if (dirt == 0) return needs
    val more = needs.find { it.item == "dirt" }?.needed ?: 0
    val first = Need("dirt", dirt + more, store?.count("dirt") ?: 0, store?.special("dirt") ?: 0, hands?.count(Material.DIRT) ?: 0)
    return listOf(first) + needs.filter { it.item != "dirt" }
}

/**
 * The item of each step that is still to do, in the order of the plan, without the core and those [givenUp]. For a building that is stored already ask
 * [Builds.missingItems], which knows whether it [isRepair].
 */
internal fun World.missingItems(site: Site, blueprint: Blueprint, isRepair: Boolean = false, givenUp: Set<Step> = emptySet()): List<String> =
    stepsLeft(site, blueprint, isRepair).filter { it !== blueprint.core && it !in givenUp }.map { it.item }
