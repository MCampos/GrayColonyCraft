package graycolonycraft.move

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.some
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Right
import graycolonycraft.colony.Settings
import graycolonycraft.colony.StoreResult
import graycolonycraft.colony.runnerOf
import graycolonycraft.colony.tell
import graycolonycraft.command.SWITCHED_OFF
import graycolonycraft.command.refuse
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Shared
import graycolonycraft.mine.workingLevel
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import graycolonycraft.upgrade.Upgrades
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import java.util.UUID

/**
 * Orders the next levels of a building that has moved, one after another, up to the one in [Settings.GOES_UP_TO]: each when all it costs is in store, and after all
 * that is ordered already. The owner has chosen that, and ends it by a click or by cancelling one of these upgrades. Server thread only.
 */
internal class Raises(private val shared: Shared) {
    private val plugin = shared.plugin
    private val builds = shared.builds
    private val colonies = shared.colonies

    /** The level to which a building goes up just now, by its id. */
    private val rising = HashMap<UUID, Int>()

    /** What is on its way to the storage, and the tick from which on it is tried again. */
    private val asked = HashSet<UUID>()
    private val next = HashMap<UUID, Int>()

    /** Why the next level is not ordered yet. */
    private val waits = HashMap<UUID, String>()

    /** Ended by its owner, also when that could not be stored. */
    private val ended = HashSet<UUID>()

    private fun upgrades() = shared.running.firstNotNullOfOrNull { it as? Upgrades }

    /** To which level [building] goes up by itself. Null: it does not. */
    fun levelOf(building: Building): Int? = if (building.id in ended) null else colonies.settingIn(building, Settings.GOES_UP_TO)

    /** [level] null: it does not go up by itself any more. What is ordered already goes on. */
    fun choose(building: Building, level: Int?) {
        if (level == null) ended += building.id else ended -= building.id
        waits -= building.id
        next -= building.id
        if (level == colonies.settingIn(building, Settings.GOES_UP_TO)) return
        colonies.setIn(building, Settings.GOES_UP_TO, level) { result ->
            if (result == StoreResult.STORED) return@setIn
            val colony = colonies.all().find { it.id == building.colony } ?: return@setIn
            fun say(words: String) = colonies.tell(colony, plugin.server, text(words, NamedTextColor.RED))
            if (level == null) say("This could not be saved. After the next start of the server the ${builds.title(building)} may go up by itself again; then turn it off once more.")
            else say(if (result == StoreResult.FAILED) "This could not be saved, so nothing has changed. Please try again later." else SWITCHED_OFF)
        }
    }

    private fun isStillMoving(building: Building) = colonies.otherPlaceOf(building)?.let { it.state != BuildingState.TAKEN_DOWN } == true

    fun look(colony: Colony, all: List<Building>) {
        for (building in all) if (building.replaces == null && levelOf(building) != null) look(colony, building)
    }

    private fun look(colony: Colony, building: Building) {
        val to = levelOf(building) ?: return
        if (isStillMoving(building)) return
        if (building.isUpgraded) {
            rising[building.id] = building.level
            return
        }
        if (building.state != BuildingState.FINISHED || building.id in asked) return
        // Without its owner nobody works, and he reads here what happens.
        if (colonies.runnerOf(colony, plugin.server) == null) return
        val title = builds.title(building)
        val was = rising.remove(building.id)
        if (was != null && building.level < was) {
            choose(building, null)
            colonies.tell(colony, plugin.server, text("The $title no longer goes up by itself, because its upgrade was cancelled.", NamedTextColor.YELLOW))
            return
        }
        if (building.level >= to) return choose(building, null)
        val now = plugin.server.currentTick
        if (now < (next[building.id] ?: 0)) return
        next[building.id] = now + TRY_TICKS
        val upgrades = upgrades() ?: return
        // What it costs is only known where its place is loaded, and the refusal says so before that.
        val why = upgrades.refusal(colony, building)
            ?: upgrades.missing(building).takeIf { it > 0 }?.let { "${some(it, "kind")} of material for level ${building.level + 1} ${if (it == 1) "is" else "are"} not in store yet" }
        if (why != null) {
            waits[building.id] = why
            return
        }
        val world = plugin.server.worlds.find { it.key.toString() == building.corner.world } ?: return
        waits -= building.id
        asked += building.id
        builds.upgrade(world, building, {
            asked -= building.id
            waits[building.id] = it
        }) { job ->
            asked -= building.id
            rising[building.id] = building.level + 1
            plugin.logger.info("The building ${building.id} goes up to level ${building.level + 1} by itself, as its owner has chosen")
            colonies.tell(colony, plugin.server, text("The $title goes up to level ${building.level + 1} by itself now: ${job.outlook()}", NamedTextColor.GREEN))
        }
    }

    /** Only these are still there. */
    fun retain(ids: Set<UUID>) {
        for (known in listOf(rising.keys, next.keys, waits.keys, ended)) known.retainAll(ids)
    }

    /** The switch, where there is something to choose: while [building] moves, and until it has reached its level. */
    fun entry(building: Building, name: String = ""): MenuEntry? {
        val level = levelOf(building)
        val other = colonies.otherPlaceOf(building)?.takeIf { it.state != BuildingState.TAKEN_DOWN }
        val to = level ?: other?.let { levelIn(building.type, it.style, building.workingLevel) }?.takeIf { it > 1 && !risesFirst(building.type) } ?: return null
        val about = if (level == null) "After the move it stays as it is at its new place. You can order its upgrades yourself."
        else "After the move the next levels are ordered one after another, each when its material is in store."
        val state = waits[building.id]?.takeIf { level != null && !isStillMoving(building) }?.let { "Now: ${it.removeSuffix(".")}." }.orEmpty()
        val rest = if (level != null) "What is ordered already goes on." else ""
        val click = line(if (level == null) "Click to turn it on" else "Click to turn it off", NamedTextColor.YELLOW)
        return MenuEntry(picture(RAISE_ICON, name + raiseTitle(to, level != null), about.inLines() + state.inLines() + rest.inLines() + click), Right.BUILD) {
            choose(building, if (levelOf(building) == null) to else null)
        }
    }

    private companion object {
        /** 10 seconds. */
        const val TRY_TICKS = 200
    }
}

internal val RAISE_ICON = Material.LADDER

internal fun raiseTitle(level: Int, isOn: Boolean) = "Go up to level $level again by itself: ${if (isOn) "on" else "off"}"
