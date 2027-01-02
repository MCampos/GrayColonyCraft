package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import graycolonycraft.feature.plainest
import graycolonycraft.lumber.isLoadedAround
import graycolonycraft.skill.Act
import graycolonycraft.skill.TOP_LEVEL
import graycolonycraft.skill.ToolLimit
import graycolonycraft.skill.fits
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.entity.Player
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.inventory.ItemStack
import java.util.UUID
import kotlin.math.roundToInt

/** Ticks for one block of dirt that is put down. */
private const val FILL_TICKS = 10

/** So much dirt he keeps in his hands at most: 16 stacks. */
private const val MOST_DIRT = 1024

/** So often he looks what tools he lacks. */
private const val TOOL_TICKS = 100

private const val DIRT = "dirt"
private const val PATH = "dirt_path"
private val dirtStep = Step(mapOf(Cell(0, 0, 0) to Part(DIRT)), DIRT, BELOW)

/** No reason to wait: this place is not to be done, or not any more. */
private const val NOT_LISTED = ""

/**
 * The work on the ground before the first block of the building with this [id]: what its [Groundwork] says and nothing else, but for sand that has
 * fallen in since. Its measure of progress is the world, as for the building itself. A [BuildJob] asks it for the [next] piece and lets it [work]
 * on that, until nothing is left. Then the list is gone from the data of the world, and what a player puts there later is not looked at any more.
 */
internal class GroundJob(
    private val id: UUID,
    private val site: Site,
    private val blueprint: Blueprint,
    private val keepTools: () -> Unit,
    /** The ground of a road. Null: that of a building. */
    private val bed: Bed? = null,
) {
    /**
     * The ground of something for which no list is in the data of the world, because nothing of a player's is ever taken there: it is looked at anew as often as the
     * last list is done. The place is loaded.
     */
    internal interface Bed {
        fun look(world: World): Groundwork

        /** What is made out of the ground with a shovel, and into what. */
        fun toShape(world: World): Map<Block, Part>

        /** Why nothing can be done to it just now, or null. */
        fun whyNot(world: World): String?

        /** Whether the same builder goes on with the next part, and keeps his tool for that. */
        val goesOn: Boolean
    }

    /** What to do next. */
    internal sealed interface Piece {
        class Clear(val block: Block) : Piece
        class Fill(val block: Block) : Piece
        class Shape(val block: Block, val into: Part) : Piece
        class Waits(val reason: String) : Piece

        /** All is ready, and only the tool has to go back. */
        data object Tidy : Piece

        /** What is left is further away than the building, and nobody is near. */
        data object Unloaded : Piece
    }

    private var isRead = false
    private var left: Groundwork? = null
    private var allToClear = 0
    private var allToFill = 0

    /** Where the builder has learnt already. Who digs out again what is filled teaches him nothing. */
    private val taught = mutableSetOf<BlockPosition>()

    /** What kinds of tools the owner knows that he lacks. */
    private val lacks = mutableSetOf<Tool>()

    /** What the builder has no tool for in the rest of the ground, up to which level he may use one, and what is to be said of those that are there. */
    var lacking: Map<Tool, Pair<Int, String>> = emptyMap()
        private set
        get() = if (left?.clear.isNullOrEmpty() && !shapes) emptyMap() else field

    /** There is something for a shovel to do that nobody does by hand. */
    private var shapes = false
    private var lookedFor: Int? = null

    /** The world has the list: it is read once. Null: there is none, or it is done. */
    fun read(world: World): Groundwork? {
        if (bed != null) {
            if (left?.isEmpty != false && world.hasLoaded(site, blueprint)) {
                left = bed.look(world)
                allToClear = left!!.clear.size
                allToFill = left!!.fill.size
            }
            return left
        }
        if (!isRead) {
            isRead = true
            left = Groundwork.readFrom(world, id)
            allToClear = left?.clear?.size ?: 0
            allToFill = left?.fill?.size ?: 0
        }
        return left
    }

    /** [world] has come back, and with it the list as it was saved there. The one that was read before is not looked at any more. */
    fun readAgain(world: World) {
        if (world.key.toString() == site.at(Cell(0, 0, 0)).world) isRead = false
    }

    /** For the owner, without a "the builder" before it. Null: the ground is ready. */
    val doing: String?
        get() = left?.takeUnless { it.isEmpty }?.let {
            if (it.clear.isNotEmpty()) "clears the ground, ${allToClear - it.clear.size} of $allToClear blocks"
            else "fills the ground, ${allToFill - it.fill.size} of $allToFill blocks"
        }

    /** Whether there is still something to clear away, which costs nothing. */
    fun clears(world: World): Boolean = read(world)?.clear?.isNotEmpty() == true

    /** How much dirt it takes out of a chest or out of the hands. */
    fun dirtNeeded(world: World): Int = read(world)?.dirtNeeded ?: 0

    fun outlook(world: World): String = read(world)?.takeUnless { it.isEmpty }?.let {
        "First the builder prepares the ground: ${some(it.clear.size, "block")} to clear away, ${it.fill.size} to fill with dirt. Then "
    }.orEmpty()

    /** Something else came to [block], maybe of the same kind. It was not confirmed, so it is not taken. */
    fun changed(block: Block) {
        if (block.world.key.toString() != site.at(Cell(0, 0, 0)).world) return
        if ((if (bed != null) left else read(block.world))?.cameIn(block) == true) save(block.world)
    }

    /** What is still to be done is in the data of the world after this. */
    fun save(world: World) {
        if (bed == null) left?.writeTo(world, id)
    }

    private fun World.reaches(at: BlockPosition) = isLoadedAround(at.x, at.z, EDGE)

    /** Null when the ground is ready. The place of the building must be loaded. */
    fun next(world: World, hands: Hands?): Piece? {
        bed?.whyNot(world)?.let { return Piece.Waits(it) }
        val now = read(world) ?: return null
        if (now.clear.entries.removeIf { (at, taken) -> world.reaches(at) && !isStill(world.blockAt(at), taken) }) save(world)
        if (bed == null && now.clear.isEmpty() && !now.hasGap) fallenIn(world).forEach {
            PlacedGround.confirm(it)
            now.clear[it.at()] = Taken(it.type, yours = false)
            allToClear++
        }
        if (now.clear.isNotEmpty()) return nextToClear(world, now, hands)?.let(Piece::Clear) ?: Piece.Unloaded
        now.fill.removeIf { world.reaches(it) && world.blockAt(it).type.isSolid }
        if (now.fill.isNotEmpty()) return now.fill.filter { world.reaches(it) }.minByOrNull { it.y }?.let { Piece.Fill(world.blockAt(it)) } ?: Piece.Unloaded
        if (bed != null) {
            val open = bed.toShape(world)
            shapes = open.isNotEmpty()
            open.entries.firstOrNull()?.let { (block, into) -> return Piece.Shape(block, into) }
            return if (hands?.tool != null && !bed.goesOn) Piece.Tidy else null
        }
        if (hands?.tool != null) return Piece.Tidy
        left = null
        // With the blocks, in one go: after a crash neither is older than the other.
        Groundwork.forget(world, id)
        world.save()
        return null
    }

    private fun fallenIn(world: World) = blueprint.cells.associateBy { world.blockAt(site.at(it)) }
        .filter { (it, cell) -> it.type.hasGravity() && it.type in hillBlocks && !it.isOf(blueprint.parts[cell]) && it !in PlacedGround }.keys

    /** From the top down. First what hangs or stands on others, then what the tool in the [hands] is for, so that he seldom goes for another one. */
    private fun nextToClear(world: World, now: Groundwork, hands: Hands?): Block? {
        val near = now.clear.keys.filter { world.reaches(it) }
        near.filter { !now.clear.getValue(it).type.isSolid || world.blockAt(it).holder() != null }.maxByOrNull { it.y }?.let { return world.blockAt(it) }
        val open = near.filter { it.copy(y = it.y + 1) !in now.clear }
        val fits = hands?.tool?.let { tool -> open.filter { kindFor(now.clear.getValue(it).type)?.all?.isTagged(tool.type) == true } }.orEmpty()
        // In rows, so that the ways are short.
        return fits.ifEmpty { open }.minWithOrNull(compareBy({ -it.y }, { it.z }, { if (it.z % 2 == 0) it.x else -it.x }))?.let(world::blockAt)
    }

    private fun isListed(block: Block) = left?.clear?.containsKey(block.at()) == true
    private fun isFilled(block: Block) = left?.fill?.contains(block.at()) == true

    private fun isStill(block: Block, taken: Taken) = taken.isStill(block) && !PlacedGround.cameSince(block)

    /**
     * The one question before a block is taken. It is asked before he sets off, right before the game's event and right after it, and nothing is taken without it.
     * [confirmed] is what the list said when he set off. Null: yes, it may go. [NOT_LISTED]: it is not what was confirmed, so it stays and
     * the work goes on elsewhere. Else what to wait for.
     */
    private fun whyNotTake(block: Block, confirmed: Taken?): String? = when {
        confirmed == null || left?.clear?.get(block.at()) !== confirmed || !isStill(block, confirmed) -> NOT_LISTED
        !confirmed.yours && block in PlacedGround -> "${block.describe()} is in the way, and somebody has put it there since"
        else -> block.whyKept()?.let { "${block.describe()} is in the way, and $it" } ?: block.whyNotLoosen(::isListed, ::isFilled)
    }

    /** The one question before dirt goes into [block], asked before the game's event and after it. The answers are as for [whyNotTake]. */
    private fun whyNotFill(world: World, block: Block, player: Player): String? {
        if (left?.fill?.contains(block.at()) != true || block.type.isSolid) return NOT_LISTED
        if (block in PlacedGround) return "${block.describe()} is in the way, and somebody has put it there since"
        if (!block.isNothingToKeep()) return "${block.describe()} is in the way"
        block.whyNotCover(::isFilled)?.let { return it }
        return world.livingIn(Site(block.at(), Look.SOUTH), dirtStep)?.let { (being, at) ->
            "${if (being == player) "you are" else "${being.describe()} is"} in the way at $at"
        }
    }

    private fun kindFor(type: Material): Tool? = when {
        Tag.MINEABLE_PICKAXE.isTagged(type) -> Tool.PICKAXE
        Tag.MINEABLE_SHOVEL.isTagged(type) -> Tool.SHOVEL
        Tag.MINEABLE_AXE.isTagged(type) -> Tool.AXE
        else -> null
    }

    /** What of the tool in [hands] is of use for [block]. Null: he takes that away by hand. */
    private fun toolFor(block: Block, hands: Hands?): ItemStack? {
        val kind = kindFor(block.type) ?: return null
        // One that leaves nothing of the block is no help.
        return hands?.tool?.takeIf { it.isUsable && kind.all.isTagged(it.type) }
            ?.takeUnless { kind == Tool.PICKAXE && dropsOf(block, it, kind).isEmpty() && dropsOf(block, null, kind).isNotEmpty() }
    }

    /** Before he stands there, for all that is still to be cleared. His own tool may be worn out, and somebody may bring one, so he looks again and again. */
    private fun looksForTools(job: BuildJob, store: Store) {
        val now = Bukkit.getCurrentTick()
        if (lookedFor?.let { now - it < TOOL_TICKS } == true) return
        lookedFor = now
        val hands = job.builder?.hands
        val limit = limitOf(job)
        val kinds = left?.clear?.values.orEmpty().mapNotNullTo(LinkedHashSet()) { kindFor(it.type) }.also { if (shapes) it += Tool.SHOVEL }
        lacking = if (hands == null) emptyMap() else kinds
            .filter { kind -> hands.tool?.let { kind.fits(it, TOP_LEVEL) } != true && store.bestTool(kind, limit.level) == null }
            .associateWith { kind -> limit.level to whyNone(limit, kind, store) }
    }

    /** What is to be said of the tools of this [kind] that are there, each a sentence with a space before it. */
    private fun whyNone(limit: ToolLimit, kind: Tool, store: Store): String =
        listOfNotNull(limit.tooGoodIn(store, kind, null), store.keptTool(kind)?.whyKept).joinToString("") { " $it." }

    /** One [piece]. [job] has a builder who is free, and the store of [from] pays and takes. */
    fun work(job: BuildJob, piece: Piece, from: Supply.From) {
        val store = from.store
        looksForTools(job, store)
        job.builder?.run { hold(if (piece is Piece.Clear) toolFor(piece.block, hands) else if (piece is Piece.Shape) hands?.tool else null) }
        when (piece) {
            is Piece.Clear -> clear(job, piece.block, store)
            is Piece.Fill -> fill(job, piece.block, from)
            is Piece.Shape -> shape(job, piece, store)
            is Piece.Waits -> job.waitFor(piece.reason)
            Piece.Tidy -> tidy(job, store)
            Piece.Unloaded -> job.waitFor("nobody is near and the place is not loaded")
        }
    }

    // ---- Away with it

    private fun clear(job: BuildJob, block: Block, store: Store) {
        val confirmed = left?.clear?.get(block.at())
        // He does not go there for nothing. It is asked again when he is there.
        whyNotTake(block, confirmed)?.let { return job.goOnOrWait(it) }
        val hands = job.builder?.hands
        val kind = kindFor(block.type)
        // Even with a pickaxe of iron nothing would be left of it.
        val isHard = kind == Tool.PICKAXE && dropsOf(block, null, kind).isEmpty() && block.getDrops(ItemStack.of(Material.NETHERITE_PICKAXE)).any { !it.isEmpty }
        if (hands != null && changesTool(job, hands, kind, store, block.takeIf { isHard })) return
        val tool = toolFor(block, hands)
        if (tool == null && kind != null) saysByHand(job, kind, store)
        val drops = dropsOf(block, tool, kind)
        // Leaves drop something now and then only.
        if (isHard && drops.isEmpty()) {
            return job.waitFor("the builder needs a better pickaxe for the ${block.describe()}, or it will be lost")
        }
        if (drops.any { if (hands != null) !hands.hasRoom(it.type) else !store.hasRoom(it.type) }) {
            if (hands == null) return job.waitForRoom(store)
            return unload(job, hands, store)
        }
        val ticks = ticksFor(block, tool)
        job.send({ goTo(block.at(), it) }) { _, player, there ->
            if (!there) return@send job.waitFor("the builder cannot get to ${block.place()}")
            takeAway(job, block, confirmed, player, tool, drops, store, ticks)
        }
    }

    /** By hand it is slow, but nothing is lost: it is as with a tool of iron, as for the miner. */
    private fun dropsOf(block: Block, tool: ItemStack?, kind: Tool?): List<ItemStack> {
        val with = tool ?: when (kind) {
            Tool.PICKAXE -> ItemStack.of(Material.IRON_PICKAXE)
            Tool.SHOVEL -> ItemStack.of(Material.IRON_SHOVEL)
            else -> null
        }
        return (if (with == null) block.drops else block.getDrops(with)).filterNot { it.isEmpty }
    }

    private fun takeAway(job: BuildJob, block: Block, confirmed: Taken?, player: Player, tool: ItemStack?, drops: List<ItemStack>, store: Store, ticks: Int) {
        val now = left ?: return
        whyNotTake(block, confirmed)?.let { return job.goOnOrWait(it) }
        val before = block.blockData
        val hands = job.builder?.hands
        val event = BlockBreakEvent(block, player).apply { isDropItems = false }
        player.server.pluginManager.callEvent(event)
        // A listener may have stopped the plugin. Then the hands are saved already.
        if (job.isOver) return
        // A listener may have put something else there, maybe of the same kind, or something into it.
        whyNotTake(block, confirmed)?.let { return job.goOnOrWait(it) }
        if (event.isCancelled || block.blockData != before) {
            val isOutside = blueprint.cells.none { site.at(it) == block.at() }
            // A log of a tree that reaches over somebody else's land stays there.
            if (isOutside && confirmed?.yours == false) now.clear.remove(block.at()).also { return job.nextTryIn(1) }
            return job.waitFor("another plugin or a protected area does not allow the block at ${block.place()} to be removed", SLOW_TICKS)
        }
        // Before the neighbours hear that it is gone: one of them may stop the plugin, and that saves the hands.
        hands?.add(drops, block.at())
        if (tool != null && before.material.hardness > 0) wear(job, block, hands!!, tool)
        now.clear.remove(block.at())
        // It is saved with the blocks: what a player puts here later is not on any list, also after a crash.
        save(block.world)
        try {
            block.type = Material.AIR
        } catch (e: Throwable) {
            if (block.blockData == before) drops.forEach { hands?.take(it.type, it.amount, block.at()) }
            throw e
        }
        if (hands == null) drops.forEach { stack ->
            val over = store.put(stack.type, stack.amount)
            if (over > 0) block.world.dropItemNaturally(block.location, ItemStack.of(stack.type, over))
        }
        if (job.isOver) return
        job.wentWell()
        teach(job, block)
        job.nextTryIn(maxOf(1, (ticks / (job.builder?.diggingSpeed ?: 1.0)).roundToInt()))
    }

    private fun teach(job: BuildJob, block: Block) {
        if (taught.add(block.at())) job.builder?.learns(Act.GROUND_MOVED)
    }

    private fun BuildJob.goOnOrWait(why: String) = if (why == NOT_LISTED) nextTryIn(1) else waitFor(why)

    private fun wear(job: BuildJob, block: Block, hands: Hands, tool: ItemStack) {
        hands.wear(tool.worn(lasting = job.builder?.toolsLast ?: 1.0))
        if (hands.tool == null) block.world.playSound(block.location, Sound.ENTITY_ITEM_BREAK, 1f, 1f)
    }

    // ---- His tool, and the chests

    /**
     * Goes for the best tool of this [kind] that he may use when he has another one, or none. For a [hard] block, which only a better one can take away, he
     * may use any: else the building would wait for years. True: he is busy with that.
     */
    private fun changesTool(job: BuildJob, hands: Hands, kind: Tool?, store: Store, hard: Block?): Boolean {
        val mine = hands.tool
        val fits = kind != null && mine != null && mine.isUsable && kind.all.isTagged(mine.type)
        if (kind == null || fits && (hard == null || dropsOf(hard, mine, kind).isNotEmpty())) return false
        val level = if (hard != null) TOP_LEVEL else limitOf(job).level
        val place = store.placeWith(kind, level) ?: return false
        // Another one that is no better would only be carried to and fro.
        if (fits && dropsOf(hard!!, place.bestTool(kind, level), kind).isEmpty()) return false
        goTo(job, place, store) { world ->
            val best = place.takeTool(kind, level)
            if (best != null) {
                hands.tool = best
                // There is room: that one has just left its slot.
                if (mine != null && !place.putTool(mine)) world.dropItem(world.blockAt(place.chest).location.add(0.5, 1.0, 0.5), mine)
                lacks -= kind
                keepTools()
            }
            hands.exchange(place, kept(job, hands))
        }
        return true
    }

    private fun limitOf(job: BuildJob): ToolLimit = job.builder?.toolLimit ?: ToolLimit.NONE

    private fun saysByHand(job: BuildJob, kind: Tool, store: Store) {
        if (job.builder?.hands == null || !lacks.add(kind)) return
        val name = kind.name.lowercase()
        val why = whyNone(limitOf(job), kind, store)
        job.tellOwner(text("The builder has no $name and digs by hand, which is slow.$why Put ${limitOf(job).one} into the chest of the Builder's Hut.", NamedTextColor.YELLOW))
    }

    /** What he has of the dirt that is needed here. The rest he does not carry about, but for a stack on a road, whose next part may need it. */
    private fun kept(job: BuildJob, hands: Hands): List<String> =
        List(minOf(dirtToHave(), hands.count(Material.DIRT), MOST_DIRT)) { DIRT } + job.keeps()

    private fun dirtToHave(): Int = (left?.fill?.size ?: 0).let { if (bed?.goesOn == true) maxOf(it, 64) else it }

    private fun unload(job: BuildJob, hands: Hands, store: Store) {
        val over = hands.beyond(kept(job, hands))
        val place = store.into.find { over.any(it::hasRoom) } ?: return job.waitForRoom(store)
        goTo(job, place, store) { hands.exchange(place, kept(job, hands)) }
    }

    /** At [place], one container of [store], he does [what]. */
    private fun goTo(job: BuildJob, place: Store, store: Store, what: (World) -> Unit) =
        job.send({ goToChest(place.chest, place.building, it) }) { world, _, there ->
            if (!there) return@send job.waitFor("the builder cannot get to ${store.name}")
            if (place.whyNot == null) what(world)
            job.nextTryIn(CHEST_TICKS)
        }

    private fun tidy(job: BuildJob, store: Store) {
        val hands = job.builder?.hands ?: return
        val place = store.into.find { it.hasRoom() } ?: return job.waitForRoom(store, ", and the builder has a tool to put away")
        goTo(job, place, store) {
            if (hands.tool?.let(place::putTool) != true) return@goTo
            hands.tool = null
            job.builder?.hold(null)
            keepTools()
        }
    }

    // ---- A path

    /** It takes no material, but a shovel. Without hands nobody asks for one. */
    private fun shape(job: BuildJob, piece: Piece.Shape, store: Store) {
        val block = piece.block
        val hands = job.builder?.hands
        // Earth again is no work for a tool.
        val isWork = piece.into.block == PATH
        if (isWork && hands != null) {
            if (changesTool(job, hands, Tool.SHOVEL, store, null)) return
            if (hands.tool?.let { it.isUsable && Tool.SHOVEL.all.isTagged(it.type) } != true) {
                return job.waitForItem(plainest(Tool.SHOVEL), 1, "the builder needs a shovel to make the path.${whyNone(limitOf(job), Tool.SHOVEL, store)}".removeSuffix("."))
            }
        }
        job.send({ goTo(block.at(), it) }) { world, player, there ->
            if (!there) return@send job.waitFor("the builder cannot get to ${block.place()}")
            if (bed?.toShape(world)?.containsKey(block) != true) return@send job.nextTryIn(1)
            val step = Step(mapOf(Cell(0, 0, 0) to piece.into), DIRT, BELOW)
            world.livingIn(Site(block.at(), Look.SOUTH), step)?.let { (being, at) ->
                return@send if (job.makesWay(being)) job.nextTryIn(1) else job.waitFor("${if (being == player) "you are" else "${being.describe()} is"} in the way at $at")
            }
            val wasPlaced = block in PlacedGround
            val failure = world.place(Site(block.at(), Look.SOUTH), step, player)
            if (!wasPlaced) PlacedGround.forget(block)
            if (failure == null && isWork) hands?.tool?.let { wear(job, block, hands, it) }
            if (job.isOver) return@send
            if (failure != null) return@send job.waitFor(failure, SLOW_TICKS)
            job.wentWell()
            teach(job, block)
            job.nextTryIn((FILL_TICKS / (job.builder?.diggingSpeed ?: 1.0)).roundToInt())
        }
    }

    // ---- Dirt

    private fun fill(job: BuildJob, block: Block, from: Supply.From) {
        val store = from.store
        val hands = job.builder?.hands
        if ((hands?.count(Material.DIRT) ?: 0) == 0) {
            val there = store.placeWith(DIRT)
            // Without hands he pays out of what is there.
            if ((there == null || hands != null) && job.isBrought(from, there, DIRT)) return
            val place = there ?: return (left?.fill?.size ?: 0).let { job.waitForItem(DIRT, it, "${store.name} has no dirt, and the ground needs $it") }
            if (hands != null) return goTo(job, place, store) { hands.exchange(place, List(minOf(dirtToHave(), MOST_DIRT)) { DIRT } + job.keeps()) }
        }
        job.send({ goTo(block.at(), it) }) { world, player, there ->
            if (!there) return@send job.waitFor("the builder cannot get to ${block.place()}")
            putDirt(job, world, block, player, hands ?: store)
        }
    }

    private fun putDirt(job: BuildJob, world: World, block: Block, player: Player, payer: Payer) {
        world.livingIn(Site(block.at(), Look.SOUTH), dirtStep)?.let { (being, _) -> if (job.makesWay(being)) return job.nextTryIn(1) }
        whyNotFill(world, block, player)?.let { return job.goOnOrWait(it) }
        val before = block.blockData
        val failure = world.place(Site(block.at(), Look.SOUTH), dirtStep, player, payer) {
            // The event has marked this dirt as somebody's. It is back out, and what was there before had no mark.
            PlacedGround.forget(block)
            whyNotFill(world, block, player)
        }
        // It is ground now, and nobody's. Or what was there is back: a refusal that does not cancel the event leaves the mark too.
        if (failure == null || block.blockData == before) PlacedGround.forget(block)
        if (job.isOver) return
        when (failure) {
            null -> {
                job.wentWell()
                teach(job, block)
                job.nextTryIn((FILL_TICKS / (job.builder?.speed ?: 1.0)).roundToInt())
            }
            ITEM_GONE, NOT_LISTED -> job.nextTryIn(1)
            else -> job.waitFor(failure, SLOW_TICKS)
        }
    }
}
