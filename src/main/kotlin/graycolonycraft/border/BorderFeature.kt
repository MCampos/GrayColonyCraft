package graycolonycraft.border

import graycolonycraft.building.BuildingItem
import graycolonycraft.colony.Colony
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Display
import org.bukkit.entity.Player
import org.bukkit.persistence.PersistentDataType
import org.bukkit.util.Transformation
import org.joml.Quaternionf
import org.joml.Vector3f
import java.util.UUID
import java.util.logging.Level

/** A player sees where the land of a colony ends. */
internal object BorderFeature : Feature {
    override fun start(shared: Shared): Running = Borders(shared)
}

/**
 * Shows the borders near a player to that player alone, while he holds a building block and from one `/colony border` to the next. They are made of
 * display entities, as an outline is: no body, never saved, and no block changes for anybody. It hears no event of the game, so it can
 * be in nobody's way. Server thread only.
 */
internal class Borders(private val shared: Shared) : Running {
    /** What one player sees. */
    private class View(val player: Player) {
        /** By `/colony border`. */
        var asked = false
        val shown = HashMap<Pair<Bar, Boolean>, BlockDisplay>()

        /** Where it was drawn for, when, and which colonies there were. Null: nothing is drawn. */
        var at: Location? = null
        var drawn = 0
        var lands: List<Colony> = emptyList()
    }

    private val views = HashMap<UUID, View>()
    private val plugin = shared.plugin
    private val server = plugin.server
    private val mark = NamespacedKey(plugin, "border")
    private val task = server.scheduler.runTaskTimer(plugin, Runnable(::guardedLook), LOOK_TICKS, LOOK_TICKS)

    /** True: from now on [player] sees the borders, whatever he holds. */
    fun toggle(player: Player): Boolean {
        val view = viewOf(player)
        view.asked = !view.asked
        look(player)
        return view.asked
    }

    private fun viewOf(player: Player): View {
        // Whoever comes back is another one, and has not asked.
        views[player.uniqueId]?.let { if (it.player === player) return it else clear(it) }
        return View(player).also { views[player.uniqueId] = it }
    }

    /** After an error nobody sees a border any more, and all else goes on. */
    private fun guardedLook() {
        try {
            val here = server.onlinePlayers.toList()
            views.values.filter { view -> here.none { it === view.player } }.forEach {
                clear(it)
                views -= it.player.uniqueId
            }
            here.forEach(::look)
        } catch (e: Exception) {
            plugin.logger.log(Level.SEVERE, "The borders of the colonies cannot be shown any more", e)
            task.cancel()
            close()
        }
    }

    private fun look(player: Player) {
        val view = views[player.uniqueId]?.takeIf { it.player === player }
        val hands = player.inventory
        val sees = view?.asked == true || BuildingItem.blueprintOf(hands.itemInMainHand) != null || BuildingItem.blueprintOf(hands.itemInOffHand) != null
        if (sees) draw(view ?: viewOf(player)) else if (view != null) clear(view)
    }

    private fun draw(view: View) {
        val here = view.player.location
        val world = here.world
        val lands = shared.colonies.all().filter { it.centre.world == world.key.toString() }
        val now = server.currentTick
        val last = view.at
        val isSame = last != null && last.world == world && last.distanceSquared(here) < STEP * STEP && view.lands == lands
        // From time to time for one who stands still too: land was loaded or dug away, or another plugin has cleared displays away.
        if (isSame && now - view.drawn < AGAIN_TICKS) return
        val bars = lands.flatMap { colony ->
            world.border(colony.claim, colony.centre, here).map { (away, bar) -> away to (bar to shared.colonies.friends.runs(view.player.uniqueId, colony)) }
        }.sortedBy { it.first }.take(MOST).map { it.second }.toSet()
        view.shown.entries.removeIf { (bar, display) ->
            val goes = bar !in bars || !display.isValid || display.world != world
            if (goes) display.remove()
            goes
        }
        for (bar in bars) if (bar !in view.shown) view.shown[bar] = show(view.player, bar.first, bar.second)
        view.at = here
        view.drawn = now
        view.lands = lands
    }

    private fun show(player: Player, bar: Bar, isOwn: Boolean): BlockDisplay {
        val display = player.world.spawn(Location(player.world, bar.x, bar.y, bar.z), BlockDisplay::class.java) {
            // Before it is in the world, so that nobody else ever sees it and it is never saved.
            it.isVisibleByDefault = false
            it.isPersistent = false
            it.persistentDataContainer.set(mark, PersistentDataType.BOOLEAN, true)
            it.block = (if (isOwn) Material.ORANGE_CONCRETE else Material.LIGHT_GRAY_CONCRETE).createBlockData()
            it.transformation = Transformation(Vector3f(), Quaternionf(), Vector3f(bar.dx, bar.dy, bar.dz), Quaternionf())
            it.brightness = Display.Brightness(15, 15)
            it.isGlowing = true
            it.glowColorOverride = if (isOwn) Color.ORANGE else Color.SILVER
        }
        player.showEntity(plugin, display)
        return display
    }

    /** Only what is its own. */
    private fun clear(view: View) {
        view.shown.values.forEach { it.remove() }
        view.shown.clear()
        view.at = null
    }

    override fun close() {
        views.values.forEach(::clear)
        views.clear()
    }

    internal companion object {
        const val LOOK_TICKS = 10L

        /** So many displays at most for one player. */
        const val MOST = 300

        /** So many blocks he goes before they are looked at again. */
        const val STEP = 4.0
        const val AGAIN_TICKS = 100
    }
}
