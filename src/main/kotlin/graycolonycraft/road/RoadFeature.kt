package graycolonycraft.road

import graycolonycraft.building.Progress
import graycolonycraft.building.counted
import graycolonycraft.building.some
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Right
import graycolonycraft.command.refuse
import graycolonycraft.feature.Feature
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot
import java.util.UUID

/** Roads are ordered with clicks on the ground, and kept in a list at the Town Hall. */
internal object RoadFeature : Feature {
    override fun start(shared: Shared): Running = RoadPages(shared)
}

private const val LIST = "Roads"
private const val NEW = "New road"

internal class RoadPages(private val shared: Shared) : Running, Listener {
    private val server = shared.plugin.server
    private val colonies = shared.colonies
    private val works = shared.builds.roadworks

    /** By the id of the player. */
    private val sketches = HashMap<UUID, Sketch>()
    private val task = server.scheduler.runTaskTimer(shared.plugin, Runnable(::tick), 1, 1)

    init {
        server.pluginManager.registerEvents(this, shared.plugin)
    }

    override fun close() {
        task.cancel()
        HandlerList.unregisterAll(this)
        sketches.values.forEach(Sketch::clear)
        sketches.clear()
    }

    private fun tick() {
        if (sketches.isEmpty()) return
        val now = server.currentTick
        for (sketch in sketches.values.toList()) {
            val isOver = !sketch.player.isOnline || sketch.player.world !== sketch.world || now - sketch.touched > KEPT_TICKS
            if (isOver) forget(sketch.player.uniqueId) else sketch.tick(now)
        }
    }

    private fun forget(player: UUID) {
        sketches.remove(player)?.clear()
    }

    @EventHandler
    fun on(event: PlayerQuitEvent) = forget(event.player.uniqueId)

    // ---- Clicks on the ground

    /** After those who ask whether something may be used, and after a building that has to get its place. */
    @EventHandler(priority = EventPriority.HIGH)
    fun on(event: PlayerInteractEvent) {
        val player = event.player
        val sketch = sketches[player.uniqueId] ?: return
        if (event.action != Action.RIGHT_CLICK_BLOCK || !player.inventory.itemInMainHand.isEmpty || event.useInteractedBlock() == Event.Result.DENY) return
        val block = event.clickedBlock!!
        @Suppress("DEPRECATION") // The game has no other word for it.
        if (block.type.isInteractable && !player.isSneaking || block.world !== sketch.world) return
        event.isCancelled = true
        // The game sends one for each hand.
        if (event.hand != EquipmentSlot.HAND || sketch.isOrdered) return
        val colony = colonies.where(player.uniqueId, Right.BUILD, sketch.colony) ?: return forget(player.uniqueId)
        sketch.touched = server.currentTick
        val at = (if (block.isReplaceable && !block.isLiquid) block.getRelative(0, -1, 0) else block).let { Spot(it.x, it.y, it.z) }
        if (player.isSneaking || sketch.points.lastOrNull()?.flat == at.flat) return shared.open(player, page(sketch, colony))
        if (sketch.points.size >= RoadLimits.POINTS) return player.refuse("A road can have ${RoadLimits.POINTS} points at most.")
        sketch.points += at
        survey(sketch, colony)
        when (val course = sketch.course) {
            null -> player.sendMessage(text("The road starts here. Now click each bend, and then the end.", NamedTextColor.GREEN))
            is Course.Fits -> player.sendMessage(text("${lengthOf(course, sketch.width)}. Click on, or click the last point again to order it.", NamedTextColor.GREEN))
            is Course.Not -> player.refuse("${course.reason} Click the last point again to undo it.")
        }
    }

    private fun survey(sketch: Sketch, colony: Colony) {
        val course = if (sketch.points.size < 2) null else works.survey(colony, sketch.world, sketch.points, sketch.width)
        sketch.isNow(course, (course as? Course.Fits)?.let { works.planOf(colony, sketch.world, it.points, sketch.width, sketch.kind) })
    }

    private fun lengthOf(course: Course.Fits, width: Int) = RoadShape(course.points, width).let {
        "The road is ${some(it.length, "block")} long" + if (it.bridgeLength == 0) "" else ", ${it.bridgeLength} of them a bridge"
    }

    // ---- The page of a new road

    private fun begin(player: Player, colony: Colony) {
        forget(player.uniqueId)
        if (player.world.key.toString() != colony.centre.world) return player.refuse("Your colony is in another world.")
        sketches[player.uniqueId] = Sketch(shared.plugin, player, colony.id, player.world).also { it.touched = server.currentTick }
        closeLater(player)
        player.sendMessage(text("Right-click the ground with an empty hand where the road starts, then at each bend, and at the end. Click the last point again to order it.", NamedTextColor.GREEN))
    }

    /** After a click the page is drawn once more, so it goes after that. */
    private fun closeLater(player: Player) {
        server.scheduler.runTask(shared.plugin, Runnable { if (player.openInventory.topInventory?.holder is ClickMenu) player.closeInventory() })
    }

    private fun page(sketch: Sketch, colony: Colony) = ClickMenu(server, NEW, colony) { entries(sketch, colony) }

    private fun entries(sketch: Sketch, shown: Colony): List<MenuEntry> {
        // A page that is still open when the road is ordered or given up.
        if (sketches[sketch.player.uniqueId] !== sketch) return emptyList()
        val colony = colonies.now(shown)
        val course = sketch.course
        fun changed(work: () -> Unit): (Player) -> Unit = {
            if (!sketch.isOrdered) {
                work()
                sketch.touched = server.currentTick
                survey(sketch, colony)
            }
        }
        val about = when (course) {
            null -> "Click where the road ends first.".inLines()
            is Course.Not -> red(course.reason) + listOfNotNull(course.at?.let { line("At ${it.x}, ${it.z}", NamedTextColor.RED) })
            is Course.Fits -> "${lengthOf(course, sketch.width)}.".inLines() + costs(works.costOf(colony, sketch.world, course.points, sketch.width, sketch.kind)) +
                line("Click to order it", NamedTextColor.YELLOW)
        }
        val order = MenuEntry(picture(if (course is Course.Fits) Material.LIME_DYE else Material.GRAY_DYE, "Order this road", about), Right.BUILD, if (course !is Course.Fits) null else { player -> order(player, sketch, colony) })
        val undo = MenuEntry(picture(Material.ARROW, "Undo the last point", listOf(line("Points: ${sketch.points.size}"))), Right.BUILD, changed { sketch.points.removeLastOrNull() })
        val widths = MenuEntry(
            picture(Material.LADDER, "Width: ${sketch.width}", listOf(line("Click for another one: ${Road.WIDTHS.joinToString()}", NamedTextColor.YELLOW))), Right.BUILD,
            changed { sketch.width = Road.WIDTHS[(Road.WIDTHS.indexOf(sketch.width) + 1) % Road.WIDTHS.size] },
        )
        val kinds = RoadKind.entries.map { kind ->
            val state = if (kind == sketch.kind) line("Picked", NamedTextColor.GREEN) else line("Click to pick it", NamedTextColor.YELLOW)
            MenuEntry(picture(iconOf(kind), kind.title, listOf(state)), Right.BUILD, changed { sketch.kind = kind })
        }
        val end = MenuEntry(picture(Material.BARRIER, "Give it up", "Nothing is built.".inLines()), Right.BUILD) { player ->
            forget(player.uniqueId)
            closeLater(player)
        }
        return listOf(order, undo, widths) + kinds + end
    }

    private fun order(player: Player, sketch: Sketch, colony: Colony) {
        if (sketch.isOrdered || sketches[player.uniqueId] !== sketch) return
        // The land may have changed since he has seen it.
        val before = (sketch.course as? Course.Fits)?.points
        survey(sketch, colony)
        val course = sketch.course as? Course.Fits
        if (course == null || course.points != before) return player.refuse("Something has changed there. Look at the road again.")
        sketch.isOrdered = true
        works.order(colony, sketch.world, course.points, sketch.width, sketch.kind, {
            sketch.isOrdered = false
            player.refuse(it)
        }) { road ->
            if (sketches[player.uniqueId] === sketch) forget(player.uniqueId)
            player.sendMessage(text("${works.titleOf(road)} is ordered. The builder lays it when its turn comes.", NamedTextColor.GREEN))
        }
        closeLater(player)
    }

    // ---- The list

    override fun menu(colony: Colony): List<MenuEntry> {
        val lines = "Order a road, and see all roads of your colony.".inLines() + line("Roads: ${works.of(colony).size}")
        return listOf(MenuEntry(picture(Material.DIRT_PATH, LIST, lines), Right.BUILD) { player -> shared.open(player, list(colony)) })
    }

    internal fun list(colony: Colony) = ClickMenu(server, LIST, colony) {
        val now = colonies.now(colony)
        val all = works.of(now)
        // Once for all of them.
        val progress = if (all.any { it.isUnfinished }) shared.builds.progress(now).associateBy { it.building.id } else emptyMap()
        val new = if (all.size >= RoadLimits.ROADS) MenuEntry(picture(Material.GRAY_DYE, NEW, red("Your colony has ${all.size} roads. There can be no more.")))
        else MenuEntry(picture(Material.LIME_DYE, NEW, "You click on the ground where it goes, and see it there before you order it.".inLines()), Right.BUILD) { player -> begin(player, now) }
        listOf(new) + all.map { road ->
            MenuEntry(picture(iconOf(road.kind), works.titleOf(road), about(road, progress[road.id])), Right.BUILD) { player -> shared.open(player, pageOf(now, road.id)) }
        }
    }

    private fun about(road: Road, now: Progress?): List<Component> {
        val percent = if (now?.done == null || now.all == null) "" else ", ${now.done * 100 / now.all}%"
        val state = when (road.state) {
            RoadState.FINISHED -> "Finished"
            RoadState.LAYING -> if (road.builtKind == null) "Being built$percent" else "Gets better than ${road.builtKind.title.lowercase()}$percent"
            RoadState.MENDING -> "Being repaired$percent"
            RoadState.TAKING_UP -> "Being taken up$percent"
        }
        return listOf(line("${road.kind.title}, ${road.width} wide"), line("${some(road.shape.length, "block")} long")) + state.inLines() +
            now?.waits?.let { "Waits: $it".inLines() }.orEmpty()
    }

    // ---- The page of one road

    /** What the last click has chosen. The next one on the same picture confirms it. */
    private class Choice {
        var what: Any? = null
        var tick = 0
    }

    private fun pageOf(colony: Colony, id: UUID): ClickMenu {
        val choice = Choice()
        val title = works.of(colony).find { it.id == id }?.let(works::titleOf) ?: LIST
        return ClickMenu(server, title, colony) { works.of(colonies.now(colony)).find { it.id == id }?.let { entries(it, choice) }.orEmpty() }
    }

    private fun entries(road: Road, choice: Choice): List<MenuEntry> {
        val now = if (road.isUnfinished) shared.builds.progress(shared.builds.roadworks.colonyOf(road)).find { it.building.id == road.id } else null
        val missing = if (road.isUnfinished) null else works.missingAt(road)
        val damage = if (road.isUnfinished) emptyList() else listOf(line(if (missing == null) "Go there to see if blocks are missing" else "Missing blocks: $missing"))
        val about = MenuEntry(picture(iconOf(road.kind), works.titleOf(road), about(road, now) + line("From ${road.shape.start.run { "$x, $z" }} to ${road.shape.end.run { "$x, $z" }}") + damage))
        if (road.isUnfinished) {
            val stop = twice(choice, "stop", Material.BARRIER, "Stop the work", "The blocks that lie there stay.".inLines()) { player ->
                now?.let { works.cancel(it.building, player.uniqueId) }?.let(player::refuse)
            }
            return listOf(about, stop)
        }
        val answer = { player: Player -> { why: String -> player.refuse(why) } }
        val better = RoadKind.entries.filter { it > road.kind }.map { kind ->
            val why = works.whyNotBetter(road, kind)
            val name = "Better: ${kind.title}"
            if (why != null) MenuEntry(picture(iconOf(kind), name, red(why)))
            else twice(choice, kind, iconOf(kind), name, "The old blocks come back.".inLines() + works.costOfBetter(road, kind)?.let(::costs).orEmpty()) { player ->
                works.better(road, kind, answer(player)) { player.sendMessage(text("${works.titleOf(it)} gets ${kind.title.lowercase()}.", NamedTextColor.GREEN)) }
            }
        }
        val mend = works.whyNotMend(road).let { why ->
            if (why != null) MenuEntry(picture(Material.BRICK, "Repair it", why.inLines()))
            else twice(choice, "mend", Material.BRICK, "Repair it", "The builder puts back what is missing.".inLines()) { player ->
                works.mend(road, answer(player)) { player.sendMessage(text("${works.titleOf(it)} gets repaired.", NamedTextColor.GREEN)) }
            }
        }
        val up = works.whyNotTakeUp(road).let { why ->
            if (why != null) MenuEntry(picture(Material.IRON_SHOVEL, "Take it up", red(why)))
            else twice(choice, "up", Material.IRON_SHOVEL, "Take it up", "The blocks come back, and dirt takes their place. What you have added stays.".inLines()) { player ->
                works.takeUp(road, answer(player)) { player.sendMessage(text("${works.titleOf(it)} will be taken up.", NamedTextColor.GREEN)) }
            }
        }
        return listOf(about) + better + mend + up
    }

    /** A second click that comes too soon belongs to a double click. */
    private fun twice(choice: Choice, what: Any, icon: Material, name: String, lines: List<Component>, work: (Player) -> Unit): MenuEntry {
        val last = if (choice.what == what) line("Click again to do it", NamedTextColor.GREEN) else line("Click to do it", NamedTextColor.YELLOW)
        return MenuEntry(picture(icon, name, lines + last), Right.BUILD) { player ->
            if (choice.what != what) {
                choice.what = what
                choice.tick = server.currentTick
            } else if (server.currentTick - choice.tick >= DOUBLE_CLICK_TICKS) {
                choice.what = null
                work(player)
            }
        }
    }

    private fun costs(cost: RoadCost): List<Component> = (if (cost.items.isEmpty() && !cost.needsShovel) listOf(line("It costs nothing")) else listOf(line("It takes:"))) +
        cost.items.entries.sortedByDescending { it.value }.map { (item, count) -> line(counted(count, item)) } + if (cost.needsShovel) listOf(line("A shovel")) else emptyList()

    private fun red(words: String) = words.inLines().map { it.color(NamedTextColor.RED) }

    private fun iconOf(kind: RoadKind) = Material.matchMaterial(kind.block)!!

    private companion object {
        /** So long a road is thought of after the last click: 10 minutes. */
        const val KEPT_TICKS = 10 * 60 * 20
        const val DOUBLE_CLICK_TICKS = 10
    }
}
