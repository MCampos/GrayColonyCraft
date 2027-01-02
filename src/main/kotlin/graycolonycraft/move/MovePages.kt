package graycolonycraft.move

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.commonBuildingsOf
import graycolonycraft.building.counted
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Right
import graycolonycraft.command.refuse
import graycolonycraft.cook.COOKHOUSE
import graycolonycraft.courier.CourierFeature
import graycolonycraft.feature.Features
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Shared
import graycolonycraft.fisher.FisherFeature
import graycolonycraft.guard.GuardFeature
import graycolonycraft.home.HomeFeature
import graycolonycraft.mine.workingLevel
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import graycolonycraft.warehouse.WAREHOUSE
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.entity.Player
import java.util.UUID

/** Who has said yes to a move shows with an empty hand where to, see [graycolonycraft.placing.Placing]. */
internal interface PicksPlace {
    /** The building that [player] is looking for a place for, as it is now. Null: he is not. */
    fun pickedBy(player: Player): Building?

    /** What he gets when [moving] goes where [design] is to stand. */
    fun offer(moving: Building, design: Blueprint): MoveOffer

    /** Whether [moving] goes up by itself already, from a move before this one. */
    fun rises(moving: Building): Boolean

    /** After its move [moving] goes up to this [level] by itself. Null: it does not. */
    fun goesUp(moving: Building, level: Int?)

    /** He has found one, or does not want to any more. */
    fun isDone(player: Player)
}

/** These stand for themselves: nothing of them is bound to their place. */
private val MOVABLE = setOf(
    WAREHOUSE, HomeFeature.RESIDENCE, Blueprints.BUILDERS_HUT.name, CourierFeature.TYPE, COOKHOUSE, "sawmill", "stonemasons_hut", "smeltery", "blacksmiths_hut",
    "crusher", "composter", "lumberjacks_hut", FisherFeature.TYPE, GuardFeature.TYPE,
)

/** Why a building of this [type] can never move, in a whole sentence. Null: it can. */
internal fun whyItStays(type: String): String? = when (type) {
    in MOVABLE -> null
    Blueprints.TOWN_HALL.name -> "It cannot be moved: it is the center of your land."
    "mine" -> "It cannot be moved: its shaft and its tunnels are here."
    "farm" -> "It cannot be moved: its fields are here."
    "chicken_hut", "cowhands_hut", "pig_hut", "shepherds_hut" -> "It cannot be moved: its animals live here."
    else -> "It cannot be moved."
}

/** All that [building] costs at another place, up to the level that it has: by the designs in its own style. */
internal fun costOfMoving(building: Building): Map<String, Int> {
    val designs = (1..building.workingLevel).mapNotNull { Blueprints.of(building.type, it, building.style) }
    return designs.withIndex().flatMap { (i, design) ->
        val lower: Blueprint? = designs.getOrNull(i - 1)
        design.steps.filter { step -> step !== design.core && step.parts.any { (cell, part) -> lower?.parts?.get(cell)?.block != part.block } }.map { it.item }
    }.groupingBy { it }.eachCount()
}

/** The question before a move, and the page with all buildings. Whoever says yes picks the place next. Server thread only. */
internal class MovePages(private val shared: Shared, private val raises: Raises) : PicksPlace {
    private val builds = shared.builds
    private val colonies = shared.colonies
    private val server = shared.plugin.server

    private class Picked(val building: UUID, val until: Int)

    /** By the id of the player. */
    private val picked = HashMap<UUID, Picked>()

    fun menu(colony: Colony): List<MenuEntry> {
        if (all(colony).isEmpty()) return emptyList()
        val lines = "Shows each building that can stand somewhere else, and what that costs.".inLines()
        return listOf(MenuEntry(picture(Material.ENDER_PEARL, "Move a building", lines), Right.BUILD) { player ->
            val choice = Choice()
            shared.open(player, ClickMenu(server, "Move a building", colony) {
                all(colony).map { entry(colony, it, choice, builds.title(it)) } + all(colony).mapNotNull { raises.entry(it, "${builds.title(it)}: ") }
            })
        })
    }

    fun menuOf(building: Building): List<MenuEntry> {
        if (building.replaces != null || builds.coreOf(building) == null) return emptyList()
        val colony = builds.colonyOf(building)
        whyItStays(building.type)?.let { return listOf(MenuEntry(picture(Material.ENDER_PEARL, NAME, it.inLines()))) }
        val about = colonies.otherPlaceOf(building)?.let { progressOf(it) } ?: "Shows what happens then, and what it costs."
        return listOfNotNull(MenuEntry(picture(Material.ENDER_PEARL, NAME, about.inLines()), Right.BUILD) { player ->
            val choice = Choice()
            shared.open(player, ClickMenu(server, NAME, colony) { listOfNotNull(now(colony, building.id)?.let { entry(colony, it, choice, builds.title(it)) }) })
        }, raises.entry(building))
    }

    private fun progressOf(other: Building) = (if (other.state == BuildingState.TAKEN_DOWN) "What is left at its other place: " else "It is moving. The new place: ") + builds.state(other) + "."

    override fun offer(moving: Building, design: Blueprint) = offerOf(moving, design, maxOf(moving.workingLevel, raises.levelOf(moving) ?: 1))

    override fun rises(moving: Building) = raises.levelOf(moving) != null

    override fun goesUp(moving: Building, level: Int?) = raises.choose(moving, level)

    private fun all(colony: Colony) = colonies.commonBuildingsOf(colony).filter { it.replaces == null && it.isInUse && builds.coreOf(it) != null }

    private fun now(colony: Colony, id: UUID) = all(colony).find { it.id == id }

    /** What the last click has chosen. The next one on the same picture confirms it, when it is still about the same. */
    private class Choice {
        var what: Any? = null
        var tick = 0
    }

    private fun entry(colony: Colony, building: Building, choice: Choice, name: String): MenuEntry {
        val icon = Blueprints.all[building.type]?.core?.let { Material.matchMaterial(it.item) } ?: Material.OAK_DOOR
        whyItStays(building.type)?.let { return MenuEntry(picture(icon, name, it.inLines())) }
        colonies.otherPlaceOf(building)?.let { return ends(building, it, icon, choice, name) }
        builds.whyNotMove(building)?.let { why -> return MenuEntry(picture(icon, name, why.inLines().map { it.color(NamedTextColor.RED) })) }
        val isChosen = choice.what == building.id
        val gain = Blueprints.of(building.type, 1, building.style)?.let { offer(building, it) }
        val lines = QUESTION.flatMap { it.inLines() } + gain?.lines.orEmpty().flatMap { it.inLines() } + costs(building) +
            (if (isChosen) line("Click again to choose the new place.", NamedTextColor.GREEN) else line("Click to move it.", NamedTextColor.YELLOW))
        return MenuEntry(picture(icon, name, lines), Right.BUILD) { player ->
            confirmed(choice, building.id) {
                val moving = now(colony, building.id) ?: return@confirmed player.refuse("The $name is no longer there.")
                builds.whyNotMove(moving)?.let { return@confirmed player.refuse(it) }
                picked[player.uniqueId] = Picked(building.id, server.currentTick + PICK_TICKS)
                // After this click the page is drawn once more.
                server.scheduler.runTask(shared.plugin, Runnable { if (player.openInventory.topInventory.holder is ClickMenu) player.closeInventory() })
                player.sendMessage(text("Right-click the ground with an empty hand where the $name shall stand. You see its outline there, and can still change your mind.", NamedTextColor.GREEN))
            }
        }
    }

    /** The move of [building] is under way, and [other] is its second place: the owner can end it. */
    private fun ends(building: Building, other: Building, icon: Material, choice: Choice, name: String): MenuEntry {
        val isGoing = other.state == BuildingState.TAKEN_DOWN
        val offer = if (isGoing) "leave what is left there as ordinary blocks" else "call the move off. What stands at the new place is taken down then"
        val isChosen = choice.what == other
        val last = if (isChosen) line("Click again to do it.", NamedTextColor.GREEN) else line("You can end that.", NamedTextColor.YELLOW)
        return MenuEntry(picture(icon, name, progressOf(other).inLines() + "Click to $offer.".inLines() + last), Right.BUILD) { player ->
            confirmed(choice, other) { builds.callOff(colonies.otherPlaceOf(building)?.takeIf { it.id == other.id } ?: other)?.let(player::refuse) }
        }
    }

    /** A second click that comes too soon belongs to a double click. */
    private fun confirmed(choice: Choice, what: Any, work: () -> Unit) {
        if (choice.what != what) {
            choice.what = what
            choice.tick = server.currentTick
            return
        }
        if (server.currentTick - choice.tick < DOUBLE_CLICK_TICKS) return
        choice.what = null
        work()
    }

    private fun costs(building: Building) =
        (if (building.workingLevel > 1) "Level 1 costs as much as a new one. All levels up to ${building.workingLevel} together cost:" else "It costs as much as a new one. In its style that is:").inLines() +
            costOfMoving(building).entries.sortedByDescending { it.value }.map { (item, count) -> line(counted(count, item)) }

    override fun pickedBy(player: Player): Building? {
        val its = picked[player.uniqueId] ?: return null
        val building = colonies.all().filter { colonies.friends.may(player.uniqueId, Right.BUILD, it) }.firstNotNullOfOrNull { now(it, its.building) }
        if (building == null || server.currentTick > its.until) {
            picked -= player.uniqueId
            return null
        }
        return building
    }

    override fun isDone(player: Player) {
        picked -= player.uniqueId
    }

    private companion object {
        const val NAME = "Move this building"
        const val DOUBLE_CLICK_TICKS = 10

        /** So long the place can be chosen: 5 minutes, as long as an outline stays. */
        const val PICK_TICKS = 5 * 60 * 20
        val QUESTION = listOf(
            "It is built anew at another place, and stays in use here until that is ready.",
            "Then everything in its chests goes over, and who works or lives here goes along. Recipes and settings stay.",
            "Last the builder takes down what stands here, and brings the blocks back. What you have added yourself stays.",
            "You can end it at any time.",
        )
    }
}

/** Every kind that can move is one that there is. */
internal fun movableTypes(): Set<String> = MOVABLE.filterTo(HashSet()) { it in Features.designs }
