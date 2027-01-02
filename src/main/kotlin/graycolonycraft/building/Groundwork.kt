package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Claim
import graycolonycraft.herd.Pen
import graycolonycraft.hutsign.isHutSign
import graycolonycraft.life.withArticle
import graycolonycraft.lumber.PlacedLogs
import graycolonycraft.lumber.JUDGED
import graycolonycraft.lumber.TreeKind
import graycolonycraft.lumber.isLoadedAround
import graycolonycraft.lumber.judge
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Beehive
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.TileState
import org.bukkit.block.data.Bisected
import org.bukkit.block.data.type.Leaves
import org.bukkit.entity.Hanging
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.util.BoundingBox
import java.util.UUID
import kotlin.math.max

// What has to be done to the ground before a new building goes up: looked at once, shown to the player, and then done as it was shown.

/** A hollow under a floor may be so deep, and water in it so deep. */
private const val DEEPEST = 10
private const val SHALLOW = 3

/** So many steps lead down from a floor that would stand on a wall of dirt. */
private const val STEPS_OUT = 2

private val sides = listOf(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST)
private val portals = setOf(Material.NETHER_PORTAL, Material.END_PORTAL, Material.END_PORTAL_FRAME, Material.END_GATEWAY)
private val tallPlants = setOf(
    Material.SUNFLOWER, Material.LILAC, Material.ROSE_BUSH, Material.PEONY, Material.TALL_GRASS, Material.LARGE_FERN, Material.PITCHER_PLANT,
)

/** What drops dirt. */
private val dirty = setOf(Material.DIRT, Material.GRASS_BLOCK, Material.PODZOL, Material.MYCELIUM, Material.FARMLAND, Material.DIRT_PATH)

internal fun Block.at() = BlockPosition(world.key.toString(), x, y, z)

/** A block that goes: it is taken only while one of this [type] is there. [yours]: a player may have put it there. */
internal data class Taken(val type: Material, val yours: Boolean) {
    /** Grass grows on dirt that has come to the light, and goes where something covers it. */
    fun isStill(block: Block) = block.type == type || Tag.SUBSTRATE_OVERWORLD.let { it.isTagged(type) && it.isTagged(block.type) }
}

/**
 * The blocks to [clear] away, and the places to [fill] with dirt after that. Both get less while the builder works. [hasGap]: the world has gone
 * on without the plugin since this was confirmed, so nobody knows what is a player's of what has come, and nothing is taken any more.
 */
internal class Groundwork(
    val clear: MutableMap<BlockPosition, Taken> = LinkedHashMap(),
    val fill: MutableSet<BlockPosition> = LinkedHashSet(),
    var hasGap: Boolean = false,
) {
    val isEmpty: Boolean get() = clear.isEmpty() && fill.isEmpty()

    /** How much dirt must come out of a chest, when all that is still to be dug is used. */
    val dirtNeeded: Int get() = max(0, fill.size - clear.values.count { it.type in dirty })

    /** What of it may be a player's. */
    private val yours get() = clear.filterValues { it.yours }

    /** Whether everything of a player's in here was in [shown] too. */
    fun isWithin(shown: Groundwork?): Boolean = yours.all { (at, taken) -> shown?.clear?.get(at) == taken }

    /** For the owner: "12 oak planks, 1 torch". */
    private fun counted(some: Collection<Taken>) = some.groupingBy { it.type }.eachCount().entries.sortedByDescending { it.value }
        .joinToString { (type, count) -> counted(count, type.key.key) }

    /** What may be a player's goes. All kinds of it, with their numbers. Null: nothing does. */
    val warning: String? get() = yours.values.takeIf { it.isNotEmpty() }?.let { "Will be taken down, and may be yours: ${counted(it)}." }

    /** The rest of what the builder does. Empty: nothing. */
    val outlook: List<String>
        get() = listOfNotNull(
            clear.values.filterNot { it.yours }.takeIf { it.isNotEmpty() }?.let { "Will be cleared away: ${counted(it)}." },
            fill.size.takeIf { it > 0 }?.let { "Will be filled with dirt: ${some(it, "block")}." },
        )

    /** Into the data of [world], for the building with this [id]. It is there until [forget], and after a crash too. */
    fun writeTo(world: World, id: UUID) {
        val types = clear.values.map { it.type }.distinct()
        val numbers = mutableListOf(clear.size)
        fun add(at: BlockPosition) = numbers.addAll(listOf(at.x, at.y, at.z))
        clear.forEach { (at, taken) ->
            numbers += 2 * types.indexOf(taken.type) + if (taken.yours) 1 else 0
            add(at)
        }
        fill.forEach(::add)
        world.persistentDataContainer.set(keyOf(id), PersistentDataType.INTEGER_ARRAY, numbers.toIntArray())
        world.persistentDataContainer.set(typesOf(id), PersistentDataType.STRING, types.joinToString(" ") { it.name })
        world.persistentDataContainer.set(watchedOf(id), PersistentDataType.LONG, world.gameTime)
        if (hasGap) world.persistentDataContainer.set(gapOf(id), PersistentDataType.BYTE, 1)
    }

    /** Something came to [block]. False: that is not on the list. Else it is not any more, and that outlasts a crash that brings an old list back. */
    fun cameIn(block: Block): Boolean {
        clear.remove(block.at()) ?: return false
        PlacedGround.came(block)
        return true
    }

    companion object {
        /** Worlds have them: never change these, nor what [writeTo] writes. */
        private fun keyOf(id: UUID) = NamespacedKey("graycolonycraft", "ground_$id")
        private fun typesOf(id: UUID) = NamespacedKey("graycolonycraft", "ground_types_$id")
        private fun gapOf(id: UUID) = NamespacedKey("graycolonycraft", "ground_gap_$id")

        /** When the plugin was there last, by the time of the game. */
        private fun watchedOf(id: UUID) = NamespacedKey("graycolonycraft", "ground_watched_$id")

        /** The ids of the buildings that have a list in [world]. */
        fun idsIn(world: World): List<UUID> = world.persistentDataContainer.keys.filter { it.namespace == "graycolonycraft" && it.key.startsWith("ground_") }
            .mapNotNull { key -> key.key.removePrefix("ground_").takeIf { "_" !in it }?.let(UUID::fromString) }

        /** Each time before [world] is saved, and at the end of the plugin. So after a crash too the time of the world and this one are the same. */
        fun watched(world: World) = idsIn(world).forEach { world.persistentDataContainer.set(watchedOf(it), PersistentDataType.LONG, world.gameTime) }

        /**
         * At the start of the plugin, or when [world] comes later. When it has gone on without the plugin, anything may have been put there. Then nothing is on the lists any more
         * that would be taken: the building waits and says what is in the way. The answer is for how many buildings that is so.
         */
        fun watchAgain(world: World): Int = idsIn(world).count { id ->
            val watched = world.persistentDataContainer.get(watchedOf(id), PersistentDataType.LONG)
            val work = readFrom(world, id)?.takeIf { watched != world.gameTime } ?: return@count false
            val isLost = work.clear.isNotEmpty()
            work.clear.clear()
            work.hasGap = true
            work.writeTo(world, id)
            isLost
        }

        /** Null: nothing is left to do, or it was never written. */
        fun readFrom(world: World, id: UUID): Groundwork? {
            val numbers = world.persistentDataContainer.get(keyOf(id), PersistentDataType.INTEGER_ARRAY) ?: return null
            val types = world.persistentDataContainer.get(typesOf(id), PersistentDataType.STRING).orEmpty()
                .split(' ').filter { it.isNotEmpty() }.map(Material::valueOf)
            var next = 0
            fun place() = BlockPosition(world.key.toString(), numbers[next++], numbers[next++], numbers[next++])
            val work = Groundwork(hasGap = world.persistentDataContainer.has(gapOf(id)))
            repeat(numbers[next++]) {
                val kind = numbers[next++]
                work.clear[place()] = Taken(types[kind / 2], kind % 2 == 1)
            }
            while (next < numbers.size) work.fill += place()
            return work
        }

        fun forget(world: World, id: UUID) {
            world.persistentDataContainer.remove(keyOf(id))
            world.persistentDataContainer.remove(typesOf(id))
            world.persistentDataContainer.remove(watchedOf(id))
            world.persistentDataContainer.remove(gapOf(id))
        }
    }
}

/** Whether dirt may go over [this] without a word: water, and what grows by itself and gives way. Who has put it there is another question. */
internal fun Block.isNothingToKeep(): Boolean = isEmpty || type == Material.WATER || type == Material.BUBBLE_COLUMN || type in waterPlants ||
    type in wildPlants && isReplaceable

/** Why [this] is never taken down, or null when it may be. */
internal fun Block.whyKept(): String? = when {
    type.hardness < 0 || type in portals -> "it cannot be taken down"
    type == Material.OBSIDIAN && (sides + BlockFace.UP + BlockFace.DOWN).any { getRelative(it).type == Material.NETHER_PORTAL } -> "it holds a portal"
    Tag.BEDS.isTagged(type) -> "it is somebody's bed"
    BuildingItem.blueprintOf(this) != null -> "a building begins with it"
    holdsThings() -> "things are in it"
    else -> when (val state = getState(false)) {
        is Beehive -> "bees live in it".takeIf { state.entityCount > 0 }
        // A name, a pattern, a face. The hands hold only plain things.
        is TileState -> "it is more than a plain block".takeIf { getDrops(ItemStack.of(Material.NETHERITE_PICKAXE)).any { !it.isSimilar(ItemStack.of(it.type)) } }
        else -> null
    }
}

/**
 * Looks at the place of a new building of [blueprint] at [site] and changes nothing. Everything it finds is in [work]; what may be a player's is
 * marked so. A block is nature's only when all of this holds: it is of a kind that nature puts there, nobody has put it down since that is
 * remembered, and it has the shape of land: earth and stone all the way down, and two blocks thick each way, as no wall, pillar or roof is.
 * The place must be loaded. [others] are the other buildings of the colony, whose ground is left alone.
 */
internal class Surveyor(
    private val world: World,
    private val site: Site,
    private val blueprint: Blueprint,
    private val others: List<Building>,
    private val claim: Claim,
    /** A road of the colony: it gives way, and its blocks come back. */
    private val isRoad: (Block) -> Boolean = { false },
) {
    val work = Groundwork()
    private val floor = site.corner.y
    private val box: Map<BlockPosition, Cell> = blueprint.cells.associateBy(site::at)

    /** By x and z: how much dirt goes under the floor there. */
    private val depths = HashMap<Pair<Int, Int>, Int>()
    private val logs = HashMap<Block, List<Block>?>()
    private val marks = HashMap<Long, (Block) -> Boolean>()
    private val tops = HashMap<Pair<Int, Int>, Int>()

    private fun Block.isPlaced() = marks.getOrPut(chunk.chunkKey) { PlacedGround.inChunk(chunk) }(this)

    private fun otherAt(x: Int, z: Int): Building? = others.find { other ->
        val design = other.design ?: return@find false
        val one = other.site.at(Cell(0, 0, 0))
        val two = other.site.at(Cell(design.width - 1, 0, design.depth - 1))
        x in minOf(one.x, two.x)..maxOf(one.x, two.x) && z in minOf(one.z, two.z)..maxOf(one.z, two.z)
    }

    private fun noRoom(block: Block) = "There is no room for the ${blueprint.title}: ${block.describe()} is in the way."

    /** Why the building cannot be here, or null. Call it once; [work] is complete after null only. */
    fun refusal(): String? {
        world.getNearbyEntities(boxOf().expand(0.05)) { it is Hanging }.firstOrNull()?.let {
            return "There is no room for the ${blueprint.title}: something hangs there (${withArticle(it)}) at ${it.location.block.place()}."
        }
        for ((at, cell) in box) whyNotIn(world.blockAt(at), cell)?.let { return it }
        (aboveBox() ?: liquidBeside() ?: underFloor() ?: harmInPen())?.let { return it }
        stepsOut()
        return reach()
    }

    /** What would hurt the animals of a hut in its pen, and stays there: nobody builds anything in it. */
    private fun harmInPen(): String? {
        val pen = Pen.of(blueprint)?.placesAt(site) ?: return null
        val harm = pen.flatMap { listOf(it, it.copy(y = it.y - 1), it.copy(y = it.y + 1)) }.filter { it !in work.clear && it !in work.fill }
            .map(world::blockAt).find { it.harmsAnimals() } ?: return null
        return "The ${blueprint.title} cannot stand here: ${harm.describe()} would hurt the animals in its pen."
    }

    /** What would happen outside the place, and is not only one more block to take: the builder would wait for ever. */
    private fun reach(): String? {
        fun isFilled(block: Block) = block.at() in work.fill
        work.clear.keys.map(world::blockAt).forEach { block ->
            block.floodedBy(::isFilled)?.let { return tooClose(it) }
            block.hangsOn()?.let { return "There is no room for the ${blueprint.title}: something hangs on ${block.describe()}." }
        }
        work.fill.map(world::blockAt).forEach { block ->
            block.stuckIn()?.let { return "There is no room for the ${blueprint.title}: ${withArticle(it)} is in the way at ${block.place()}." }
            block.driedBy(::isFilled)?.takeIf { it.at() !in work.clear }?.let {
                return "The ${blueprint.title} cannot stand here: ${it.describe()} would lose its water."
            }
        }
        return null
    }

    private fun boxOf() = site.at(Cell(0, 0, 0)).let { one ->
        val other = site.at(Cell(blueprint.width - 1, blueprint.height - 1, blueprint.depth - 1))
        BoundingBox.of(world.blockAt(one), world.blockAt(other))
    }

    private fun whyNotIn(block: Block, cell: Cell): String? {
        if (block.isEmpty || block.isHutSign()) return null
        // The core is put down by the player, so what stands there is somebody's.
        if (cell == blueprint.core?.cell) return if (block.isFree()) null else noRoom(block)
        // Right blocks may stand there already, as after a cancelled build.
        if (block.isOf(blueprint.parts[cell])) return null
        if (block.holdsLiquid()) return noRoom(block)
        if (block.isFree()) return if (cell in blueprint.parts && (block.isPlaced() || block.type !in wildPlants)) take(block) else null
        return take(block)
    }

    /** Puts [block] on the list, with what belongs to it. The answer is why it must stay. */
    private fun take(block: Block): String? {
        val isDouble = Tag.DOORS.isTagged(block.type) || block.type in tallPlants
        val isUpper = isDouble && (block.blockData as? Bisected)?.half == Bisected.Half.TOP
        val lower = block.getRelative(BlockFace.DOWN)
        // The upper half goes with the lower one, and only that one drops.
        if (isUpper && lower.type == block.type) return take(lower)
        if (block.at() in work.clear) return null
        if (isRoad(block)) {
            work.clear[block.at()] = Taken(block.type, yours = false)
            return takeCarried(block)
        }
        val tree = treeOf(block)
        if (tree != null) {
            tree.filter { it == block || it.at() in box || claim.containsBlock(site.world, it.x, it.z) && otherAt(it.x, it.z) == null }
                .onEach { work.clear[it.at()] = Taken(it.type, yours = false) }
                .forEach { log -> takeCarried(log)?.let { return it } }
            return null
        }
        // What hangs on something in the place, and belongs to the building beside it.
        if (block.at() !in box && (otherAt(block.x, block.z) != null || !claim.containsBlock(site.world, block.x, block.z))) return noRoom(block)
        block.whyKept()?.let { return "${noRoom(block)} It is not taken down, because $it." }
        work.clear[block.at()] = Taken(block.type, yours = !isNatures(block))
        return takeCarried(block)
    }

    /** What would break off with [block], in an empty cell of the building too. */
    private fun takeCarried(block: Block): String? = block.loosened { it.at() in work.clear }.firstNotNullOfOrNull(::take)

    /** All logs of the tree that [block] is a log of. Null: it is none, or somebody may have built with it. */
    private fun treeOf(block: Block): List<Block>? {
        if (TreeKind.of(block.type) == null) return null
        if (block in logs) return logs[block]
        if (!world.isLoadedAround(block.x, block.z, JUDGED)) return null
        val judgement = judge(block) { if (it in PlacedLogs) "somebody has put it there" else null }
        val all = judgement.tree?.logs
        judgement.logs.forEach { logs[it] = all }
        return all
    }

    private fun isNatures(block: Block): Boolean = when {
        Tag.LEAVES.isTagged(block.type) -> (block.blockData as? Leaves)?.isPersistent == false
        block.type in wildPlants -> !block.isPlaced()
        block.type in hillBlocks -> !block.isPlaced() && block.y <= topOfHill(block) && isThick(block)
        else -> false
    }

    /** So high it is earth and stone without a gap, from below the floor on. */
    private fun topOfHill(block: Block): Int = tops.getOrPut(block.x to block.z) {
        generateSequence(floor - 1) { it + 1 }.first { world.getBlockAt(block.x, it, block.z).type !in hillBlocks } - 1
    }

    private fun isThick(block: Block) = listOf(-1, 1).any { x ->
        listOf(-1, 1).any { z ->
            listOf(x to 0, 0 to z, x to z).all { (dx, dz) -> block.getRelative(dx, 0, dz).type in hillBlocks }
        }
    }

    /** What stands on the top layer would drop when that goes, and sand and gravel would fall in. */
    private fun aboveBox(): String? {
        for (cell in blueprint.cells.filter { it.y == blueprint.height - 1 }) {
            var below = world.blockAt(site.at(cell))
            while (below.y + 1 < world.maxHeight) {
                val block = below.getRelative(BlockFace.UP)
                if (block.isEmpty || block.holdsLiquid()) break
                val isLoose = !block.type.isSolid && block.holder().let { it == null || it == BlockFace.DOWN } || block.type in columns
                if (!block.type.hasGravity() && !(isLoose && below.at() in work.clear)) break
                take(block)?.let { return it }
                sides.map(block::getRelative).find { it.holdsLiquid() }?.let { return tooClose(it) }
                below = block
            }
        }
        return null
    }

    private fun tooClose(block: Block) = "The ${blueprint.title} cannot stand right beside water or lava: ${block.describe()} is too close."

    /** Lava, and water that would run in, because the block between goes or there is none. */
    private fun liquidBeside(): String? {
        fun isOpen(block: Block) = box[block.at()]?.let { block.at() in work.clear || !block.type.isSolid } == true
        return blueprint.surroundings.map(site::at).filter { it.y < world.maxHeight }.map(world::blockAt).filter { it.holdsLiquid() }
            .find { it.type == Material.LAVA || (sides + BlockFace.DOWN).any { side -> isOpen(it.getRelative(side)) } }?.let(::tooClose)
    }

    /** Sand over nothing falls as soon as something beside it changes. */
    private fun Block.isFirm(): Boolean =
        type.isSolid && !isTilled() && !Tag.LEAVES.isTagged(type) && treeOf(this) == null && !(type.hasGravity() && !getRelative(BlockFace.DOWN).type.isSolid)

    private fun underFloor(): String? {
        for (cell in blueprint.cells.filter { it.y == 0 }) {
            var block = world.blockAt(site.at(cell + BELOW))
            var depth = 0
            var water = 0
            while (!block.isFirm()) {
                otherAt(block.x, block.z)?.let {
                    return "There is no room for the ${blueprint.title}: the place of the ${it.design?.title} is in the way."
                }
                if (depth == DEEPEST || block.y <= world.minHeight) {
                    val top = "${block.x}, ${floor - 1}, ${block.z}"
                    return "The ${blueprint.title} needs ground within $DEEPEST blocks below its floor: there is none at $top."
                }
                if (block.type == Material.LAVA) return "The ${blueprint.title} cannot stand over lava: ${block.describe()} is under its floor."
                if (block.holdsLiquid() && ++water > SHALLOW) {
                    return "The ${blueprint.title} cannot stand in deep water: ${block.describe()} is more than $SHALLOW blocks deep."
                }
                // Water and what grows in it is filled over, but not what somebody has put there.
                if (!block.isEmpty && !block.isLiquid && (block.isPlaced() || !block.isNothingToKeep())) take(block)?.let { return it }
                work.fill += block.at()
                depth++
                block = block.getRelative(BlockFace.DOWN)
            }
            if (depth > 0) depths[block.x to block.z] = depth
        }
        return null
    }

    /** Around a floor that stands on a wall of dirt the ground goes down in steps, where nothing but nature is and no water near. */
    private fun stepsOut() {
        if (depths.isEmpty()) return
        val corners = box.keys.filter { it.y == floor }
        val (xs, zs) = corners.minOf { it.x }..corners.maxOf { it.x } to corners.minOf { it.z }..corners.maxOf { it.z }
        for (x in xs.first - STEPS_OUT..xs.last + STEPS_OUT) for (z in zs.first - STEPS_OUT..zs.last + STEPS_OUT) {
            val (nearX, nearZ) = x.coerceIn(xs) to z.coerceIn(zs)
            val away = max(kotlin.math.abs(x - nearX), kotlin.math.abs(z - nearZ))
            if (away == 0 || (depths[nearX to nearZ] ?: 0) <= away) continue
            work.fill += stepAt(x, z, floor - 1 - away)
        }
    }

    private fun stepAt(x: Int, z: Int, top: Int): List<BlockPosition> {
        if (!world.isLoadedAround(x, z, EDGE)) return emptyList()
        val around = (-1..1).flatMap { dx -> (-1..1).map { dz -> x + dx to z + dz } }
        if (around.any { (ax, az) -> !claim.containsBlock(site.world, ax, az) || otherAt(ax, az) != null }) return emptyList()
        val column = generateSequence(world.getBlockAt(x, top, z)) { it.getRelative(BlockFace.DOWN) }.take(DEEPEST + 1).takeWhile { it.isFree() }.toList()
        if (column.isEmpty() || column.size > DEEPEST || column.last().y <= world.minHeight) return emptyList()
        // From the block that it stands on to the one above it, on all sides.
        val near = (column.last().y - 1..top + 1).flatMap { y -> around.map { (ax, az) -> world.getBlockAt(ax, y, az) } }
        return if (near.all(::isNothingOfAPlayers)) column.map { it.at() } else emptyList()
    }

    private fun isNothingOfAPlayers(block: Block) = block.isEmpty || block.at() in work.clear ||
        !block.holdsLiquid() && !block.isPlaced() && (block.type in hillBlocks || block.type in wildPlants)
}
