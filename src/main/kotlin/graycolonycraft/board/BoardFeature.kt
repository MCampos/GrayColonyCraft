package graycolonycraft.board

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Building
import graycolonycraft.building.Cell
import graycolonycraft.building.Side
import graycolonycraft.building.blockAt
import graycolonycraft.building.designs.STATUS_BOARD
import graycolonycraft.building.designs.STATUS_BOARD_LEVELS
import graycolonycraft.building.designs.backSignsOf
import graycolonycraft.building.designs.frontSignsOf
import graycolonycraft.building.hasLoaded
import graycolonycraft.building.isOf
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Right
import graycolonycraft.colony.restsWithout
import graycolonycraft.feature.CoreRecipe
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.whyPaused
import graycolonycraft.food.worldOf
import graycolonycraft.home.homeDesignOf
import graycolonycraft.placing.ColonyMenu
import graycolonycraft.protection.Strangers
import graycolonycraft.request.Requests
import graycolonycraft.upgrade.Upgrades
import io.papermc.paper.event.player.PlayerOpenSignEvent
import net.kyori.adventure.text.Component.empty
import org.bukkit.DyeColor
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.Sign
import org.bukkit.block.sign.Side.FRONT
import org.bukkit.entity.Player
import org.bukkit.event.Cancellable
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockBurnEvent
import org.bukkit.event.block.BlockExplodeEvent
import org.bukkit.event.block.BlockPistonExtendEvent
import org.bukkit.event.block.BlockPistonRetractEvent
import org.bukkit.event.block.SignChangeEvent
import org.bukkit.event.entity.EntityChangeBlockEvent
import org.bukkit.event.entity.EntityExplodeEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.world.ChunkLoadEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.RecipeChoice
import java.time.Instant
import java.util.UUID
import java.util.logging.Level

/** The Status Board: signs that say what goes on in the colony. Nobody works there. */
internal object BoardFeature : Feature {
    override val designs = STATUS_BOARD_LEVELS
    override val most = mapOf(STATUS_BOARD to 4)

    override fun recipes() = designs.take(1).map { CoreRecipe(it, RecipeChoice.MaterialChoice(Tag.ITEMS_SIGNS)) }

    override fun start(shared: Shared): Running = Boards(shared)
}

/**
 * Looks at each colony that has a board, at some of its signs every [STEP_TICKS] and at each every [LOOK_TICKS], and writes those whose text has
 * changed. Several boards say the same, each as much as it has signs for, and that is worked out once. It keeps these signs from everybody and
 * loads no chunk. Server thread only.
 */
internal class Boards(private val shared: Shared) : Running, Listener {
    /** A board of [colony] as it stands: a level that is still being built does not count. */
    private class Board(val colony: Colony, val building: Building, val design: Blueprint, val world: World) {
        val front = frontSignsOf(design)
        val back = backSignsOf(design)
        fun block(cell: Cell) = world.blockAt(building.site.at(cell))
        val isLoaded get() = world.hasLoaded(building.site, design)
    }

    private data class Spot(val world: UUID, val x: Int, val z: Int)

    private val plugin = shared.plugin
    private val topics = Topics(shared)

    /** What the signs say now. While the colony pauses it does not [work]. [front] is for the largest board, and [back] for each number of signs in a back. */
    private class Shown(val works: Boolean, val front: List<SignText>, val back: Map<Int, List<SignText>>) {
        fun of(board: Board) = front.take(board.front.size) + back[board.back.size].orEmpty()
    }

    /** By the id of the colony. */
    private val shown = HashMap<UUID, Shown>()

    /** Counts the steps. */
    private var step = 0

    /** The colonies that work and of which a board tells what can be upgraded. */
    private val withUpgrades = HashSet<UUID>()

    /** The chunks of all boards. */
    private var spots: Map<Spot, UUID> = emptyMap()
    private var failed = false

    /** The colonies whose land was let go, until the owner is near again. Nobody knows how long the server takes to unload it. */
    private val letGo = HashSet<UUID>()

    /** How many signs were written since the start. */
    internal var written = 0
        private set

    init {
        shared.stores.brought = ::count
        plugin.server.pluginManager.registerEvents(this, plugin)
        plugin.server.scheduler.runTaskTimer(plugin, Runnable { step++; shared.colonies.all().forEach { look(it, some = step % STEPS) } }, 1, STEP_TICKS)
        // Never in the tick of a step.
        plugin.server.scheduler.runTaskTimer(plugin, Runnable { shared.colonies.all().filter { it.id in withUpgrades }.forEach { guarded(it) { topics.lookAtUpgrades(it) } } }, 6, UPGRADE_TICKS)
    }

    private fun count(colony: UUID, type: Material, count: Int) {
        val what = Goods.of(type) ?: return
        val world = shared.colonies.all().find { it.id == colony }?.let(shared::worldOf) ?: return
        Diary.count(world, colony, what, count)
    }

    private fun boardsOf(colony: Colony): List<Board> = shared.colonies.buildingsOf(colony).filter { it.type == STATUS_BOARD }.mapNotNull { boardAt(colony, it) }

    private fun boardAt(colony: Colony, building: Building): Board? {
        val world = plugin.server.worlds.find { it.key.toString() == building.corner.world } ?: return null
        return Board(colony, building, homeDesignOf(building) ?: return null, world)
    }

    /** Whether anybody works in [colony] now, wherever: as the workers decide it themselves. */
    private fun isAtWork(colony: Colony) =
        shared.colonies.buildingsOf(colony).any { it.type != STATUS_BOARD && plugin.server.whyPaused(shared.colonies, colony, it) == null }

    /** With [stops] nobody works any more in a moment. With [some] it asks only for that part of the signs, unless all of them say something else now. */
    private fun look(colony: Colony, stops: Boolean = false, some: Int? = null) {
        withUpgrades -= colony.id
        guarded(colony) {
            val world = shared.worldOf(colony) ?: return@guarded
            val boards = boardsOf(colony)
            // Another player may keep the land loaded, and then they work on.
            val goes = colony.id in letGo && watchers(colony).also { if (it.any { one -> shared.colonies.friends.runs(one, colony) }) letGo -= colony.id }.isEmpty()
            val works = !stops && !goes && isAtWork(colony)
            val now = Instant.now().toEpochMilli()
            // Also without a board: what has happened before it stood is on it at once.
            val diary = if (works) Diary.change(world, colony.id) { compare(shared.colonies, colony); seen = now } else Diary.of(world, colony.id)
            if (stops && isAtWork(colony)) Diary.change(world, colony.id) { seen = now }
            if (boards.isEmpty()) shown -= colony.id
            remember(colony, boards)
            val loaded = boards.filter { it.isLoaded }.ifEmpty { return@guarded }
            val size = loaded.maxOf { it.front.size }
            val backs = loaded.map { it.back.size }.distinct()
            if (works && topics.showsUpgrades(size)) withUpgrades += colony.id
            val last = shown[colony.id]?.takeIf { some != null && works && it.works && it.front.size == size && it.back.keys.containsAll(backs) }
            fun isNew(sign: Int) = last == null || sign % STEPS == some
            // The workers together cost less than most signs in front.
            val newBack = isNew(0)
            val (front, back) = if (works) {
                topics.front(colony, world, diary, size) { if (isNew(it)) null else last?.front?.get(it) } to
                    if (newBack) backs.associateWith { topics.back(colony, it) } else last!!.back
            } else {
                val since = Diary.of(world, colony.id).seen?.let(Instant::ofEpochMilli)
                topics.paused(colony, size, 0, since).first to backs.associateWith { topics.paused(colony, 0, it, since).second }
            }
            shown[colony.id] = Shown(works, front, back)
            for (board in loaded) {
                board.front.forEachIndexed { i, cell -> if (isNew(i)) write(board.block(cell), front.getOrNull(i)) }
                if (newBack) board.back.forEachIndexed { i, cell -> write(board.block(cell), back.getValue(board.back.size).getOrNull(i)) }
            }
        }
    }

    private fun guarded(colony: Colony, work: () -> Unit) {
        try {
            work()
        } catch (e: Exception) {
            if (!failed) plugin.logger.log(Level.SEVERE, "The board of the colony ${colony.id} cannot be written. Further errors are not logged", e)
            failed = true
        }
    }

    private fun remember(colony: Colony, boards: List<Board>) {
        spots = spots.filterValues { it != colony.id } + boards.flatMap { spotsOf(it.world, it.building, it.design) }.associateWith { colony.id }
    }

    private fun spotsOf(world: World, building: Building, design: Blueprint): List<Spot> {
        val corners = listOf(building.corner, building.site.at(Cell(design.width - 1, 0, design.depth - 1)))
        val xs = corners.minOf { it.x shr 4 }..corners.maxOf { it.x shr 4 }
        val zs = corners.minOf { it.z shr 4 }..corners.maxOf { it.z shr 4 }
        return xs.flatMap { x -> zs.map { z -> Spot(world.uid, x, z) } }
    }

    /** Who has a building of [colony] in view: by the same rule its land is held, see [graycolonycraft.feature.StayLoaded]. */
    private fun watchers(colony: Colony): Set<UUID> {
        val world = shared.worldOf(colony) ?: return emptySet()
        return shared.colonies.buildingsOf(colony).flatMap { building -> building.design?.let { spotsOf(world, building, it) }.orEmpty() }.toSet()
            .flatMap { world.getPlayersSeeingChunk(it.x, it.z) }.map { it.uniqueId }.toSet()
    }

    /** Only when it says something else: each writing is sent to everybody who sees the sign. A sign that is gone is left to its owner. */
    private fun write(block: Block, text: SignText?) {
        val sign = block.getState(false) as? Sign ?: return
        val lines = text?.lines ?: EMPTY
        val side = sign.getSide(FRONT)
        if (sign.isWaxed && side.isGlowingText && (0..LINES).all { side.line(it) == lines[it] }) return
        (0..LINES).forEach { side.line(it, lines[it]) }
        // The letters have colours of their own. With this one the game draws a dark edge around them: so they can be read on any wood and at night.
        side.color = DyeColor.GRAY
        side.isGlowingText = true
        sign.isWaxed = true
        sign.update(true, false)
        written++
    }

    /** The signs give the moment that the owner reads in the chat, however long the land stays loaded. */
    override fun letGo(colony: Colony) {
        look(colony, stops = true)
        letGo += colony.id
    }

    override fun stateOf(building: Building): String? {
        if (building.type != STATUS_BOARD) return null
        val board = shared.colonies.all().find { it.id == building.colony }?.let { boardAt(it, building) }?.takeIf { it.isLoaded } ?: return "nobody is near to read it"
        val gone = (board.front + board.back).filter { board.block(it).getState(false) !is Sign }
        if (gone.isEmpty()) return "it shows what is going on in the colony"
        val at = board.building.site.at(gone.first())
        return "missing signs: ${gone.size}. Please put them back, the first one at ${at.x}, ${at.y}, ${at.z}"
    }

    /** Nobody works while the plugin is off. */
    override fun close() = shared.colonies.all().forEach { look(it, stops = true) }

    // ---- When something changes at once

    @EventHandler(priority = EventPriority.MONITOR)
    fun on(event: PlayerQuitEvent) {
        strangers.forget(event.player)
        shared.colonies.all().filter { shared.colonies.restsWithout(event.player, it) }.forEach { look(it, stops = true) }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun on(event: PlayerJoinEvent) = soon { shared.colonies.friends.runs(event.player.uniqueId, it) }

    /** What stands on its signs is as old as the chunk. */
    @EventHandler(priority = EventPriority.MONITOR)
    fun on(event: ChunkLoadEvent) {
        val colony = spots[Spot(event.world.uid, event.chunk.x, event.chunk.z)] ?: return
        soon { it.id == colony }
    }

    private fun soon(which: (Colony) -> Boolean) {
        plugin.server.scheduler.runTask(plugin, Runnable { shared.colonies.all().filter(which).forEach { look(it) } })
    }

    // ---- The hand of the player

    /** Before `Placing`, which hears only what is not refused here. */
    @EventHandler(priority = EventPriority.HIGH)
    fun on(event: PlayerInteractEvent) {
        val block = event.clickedBlock ?: return
        if (event.action != Action.RIGHT_CLICK_BLOCK || !Tag.WALL_SIGNS.isTagged(block.type)) return
        val player = event.player
        // Who sneaks with something in the hand uses that beside it, as everywhere.
        if (player.isSneaking && !player.inventory.itemInMainHand.isEmpty) return
        if (event.useInteractedBlock() == Event.Result.DENY) return
        val board = at(block)?.let { (board) -> board } ?: return
        event.isCancelled = true
        if (event.hand != EquipmentSlot.HAND || !shared.colonies.friends.may(player.uniqueId, Right.MANAGE, board.colony)) return
        val index = (board.front + board.back).indexOfFirst { board.block(it) == block }
        // While it goes up it has signs of the new level that say nothing yet.
        val text = shown[board.colony.id]?.of(board)?.getOrNull(index) ?: return
        if (index >= board.front.size || !open(player, board.colony, topics.pageOf(index))) player.sendMessage(text.inFull)
    }

    /** For who may not break anything here: the guard of the land refuses his first blow already. */
    @EventHandler(priority = EventPriority.NORMAL)
    fun onBlow(event: PlayerInteractEvent) {
        val block = event.clickedBlock ?: return
        if (event.action != Action.LEFT_CLICK_BLOCK || !Tag.WALL_SIGNS.isTagged(block.type)) return
        val (board) = at(block) ?: return
        if (strangers.mayRead(event.player, board.colony)) refuse(event.player, board.building)
    }

    private val strangers = Strangers(plugin, shared.colonies)

    private fun refuse(player: Player, board: Building) = shared.builds.title(board).let { title ->
        player.sendMessage(SignText(title, Mood.NEEDS_OWNER, Entry("This belongs to the $title and cannot be broken.")).inFull)
    }

    private fun open(player: Player, colony: Colony, page: Page?): Boolean {
        when (page) {
            null -> return false
            Page.COLONY -> shared.open(player, ColonyMenu(plugin.server, shared.colonies, shared.builds, { shared.running }, colony, shared.worldOf(colony) ?: return false))
            Page.REQUESTS -> Requests(shared).menu(colony).first().click!!(player)
            Page.UPGRADES -> (Upgrades(shared).menu(colony).firstOrNull() ?: return false).click!!(player)
        }
        return true
    }

    // ---- Nobody changes them

    /** The board that [block] is a sign of, or the wall behind one, with its cell. While it goes up those of the new level count too. */
    private fun at(block: Block): Pair<Board, Cell>? {
        val place = BlockPosition(block.world.key.toString(), block.x, block.y, block.z)
        val colony = shared.colonies.at(place.world, place.x, place.z) ?: return null
        val (building, cell) = shared.colonies.buildingsOf(colony).filter { it.type == STATUS_BOARD && it.corner.world == place.world }
            .firstNotNullOfOrNull { one -> one.blueprint?.cells?.find { one.site.at(it) == place }?.let { one to it } } ?: return null
        val design = building.blueprint!!
        val board = Board(colony, building, design, block.world)
        val signs = board.front + board.back
        val holds = listOf(Side.TOWARDS, Side.AWAY).any { cell + Cell(it.dx, 0, it.dz) in signs }
        return if ((cell in signs || holds) && block.isOf(design.parts[cell])) board to cell else null
    }

    private fun isKept(block: Block) = at(block) != null

    private fun keep(event: Cancellable, vararg blocks: Block) {
        if (blocks.any(::isKept)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockBreakEvent) {
        val (board) = at(event.block) ?: return
        event.isCancelled = true
        refuse(event.player, board.building)
    }

    /** Somebody who can write on a waxed sign: another plugin helps, or the builder has just put it up. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: SignChangeEvent) = keep(event, event.block)

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: PlayerOpenSignEvent) = keep(event, event.sign.block)

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockBurnEvent) = keep(event, event.block)

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: EntityChangeBlockEvent) = keep(event, event.block)

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockPistonExtendEvent) = keep(event, *event.blocks.toTypedArray())

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockPistonRetractEvent) = keep(event, *event.blocks.toTypedArray())

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockExplodeEvent) {
        event.blockList().removeIf(::isKept)
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: EntityExplodeEvent) {
        event.blockList().removeIf(::isKept)
    }

    private companion object {
        /** 5 seconds. */
        const val LOOK_TICKS = 100L
        const val STEPS = 5
        const val STEP_TICKS = LOOK_TICKS / STEPS

        /** For half of the look at one building. */
        const val UPGRADE_TICKS = 10L
        val EMPTY = List(LINES + 1) { empty() }
    }
}
