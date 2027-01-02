package graycolonycraft.repair

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Step
import graycolonycraft.building.counted
import graycolonycraft.building.hasLoaded
import graycolonycraft.building.isOwnersBox
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Right
import graycolonycraft.colony.runnerOf
import graycolonycraft.colony.tell
import graycolonycraft.command.refuse
import graycolonycraft.feature.Call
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
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.persistence.PersistentDataType
import java.util.UUID
import java.util.logging.Level

/** So many steps of a design are compared in one tick, for all colonies together. */
internal const val STEPS_A_TICK = 32

/** So often it is asked which building is next, in ticks: to go over all of them costs more than to compare some blocks. */
internal const val LIST_TICKS = 5

/** So long after one look at a building the next one comes at the earliest: 10 seconds. */
internal const val AGAIN_TICKS = 200

/** A second click sooner than this belongs to a double click and confirms nothing: half a second. */
private const val DOUBLE_CLICK_TICKS = 10

private const val HOW = "Order the repair at the Town Hall, under Repairs"

/**
 * Compares the finished buildings with their designs, a few blocks in each tick, tells their owner once what is missing, and shows the page on which
 * a repair is ordered. It changes no block and loads no chunk. Server thread only.
 */
internal class Repairs(private val shared: Shared) : Running {
    private val builds = shared.builds
    private val server = shared.plugin.server

    /** One look at a [building], which takes some ticks. */
    private class Look(val building: Building, val world: World, val design: Blueprint) {
        var next = 0
        val lost = mutableListOf<Step>()
        var others = 0
    }

    private var look: Look? = null

    /** What the last look at a building has found, and when that was. */
    private class Seen(val building: Building, val lost: List<Step>, val tick: Int)

    /** By the id of the building. */
    private val seen = HashMap<UUID, Seen>()

    /** Damage that was the same in two looks: nothing burns any more, and nobody is just building there. By the id of the building. */
    private val known = HashMap<UUID, Damage>()
    private var failed = false

    init {
        server.scheduler.runTaskTimer(shared.plugin, Runnable(::guardedStep), 1, 1)
    }

    /** What was missing at the old place is not missing at the new one. */
    override fun hasMoved(before: Building, now: Building) {
        if (look?.building?.id == now.id) look = null
        seen -= now.id
        known -= now.id
        server.worlds.find { it.key.toString() == now.corner.world }?.let { setTold(it, now.id, false) }
    }

    private fun guardedStep() = try {
        step()
    } catch (e: Exception) {
        look = null
        if (!failed) shared.plugin.logger.log(Level.SEVERE, "Looking for damaged buildings has failed. It is tried again; further errors are not logged", e)
        failed = true
    }

    private fun step() {
        val now = look ?: nextLook()?.also { look = it } ?: return
        val steps = now.design.steps
        // It may be ordered, gone or unloaded since the last tick. Later it begins anew.
        if (now.building !in shared.colonies.buildingsOf(builds.colonyOf(now.building)) || !now.world.hasLoaded(now.building.site, now.design)) {
            look = null
            return
        }
        val end = minOf(now.next + STEPS_A_TICK, steps.size)
        val found = now.world.damageOf(now.building.site, steps.subList(now.next, end))
        now.lost += found.lost
        now.others += found.others
        now.next = end
        if (end < steps.size) return
        look = null
        done(now)
    }

    /** The building that was not looked at for the longest time, of an owner who is there. */
    private fun nextLook(): Look? {
        val now = server.currentTick
        if (now % LIST_TICKS != 0) return null
        val ids = HashSet<UUID>()
        val open = mutableListOf<Building>()
        for (colony in shared.colonies.all()) {
            val isThere = shared.colonies.runnerOf(colony, server) != null
            for (building in shared.colonies.buildingsOf(colony)) {
                ids += building.id
                if (!isThere || building.state != BuildingState.FINISHED || !canBeMended(building)) continue
                if (seen[building.id].let { it == null || now - it.tick >= AGAIN_TICKS }) open += building
            }
        }
        seen.keys.retainAll(ids)
        known.keys.retainAll(ids)
        return open.sortedBy { seen[it.id]?.tick ?: Int.MIN_VALUE }.firstNotNullOfOrNull { building ->
            loadedWorldOf(building)?.let { Look(building, it, building.blueprint!!) }
        }
    }

    /** One without a core comes from an old database and is free: it would give its blocks away. A box is there or it is gone. */
    private fun canBeMended(building: Building) = building.blueprint?.core != null && !building.isOwnersBox

    private fun done(look: Look) {
        val building = look.building
        val before = seen.put(building.id, Seen(building, look.lost, server.currentTick))
        if (look.lost.isEmpty()) {
            known -= building.id
            setTold(look.world, building.id, false)
            return
        }
        if (before?.building != building || before.lost != look.lost) return
        val damage = Damage(look.lost, look.others)
        known[building.id] = damage
        if (isTold(look.world, building.id)) return
        val words = "${wordsOf(building, damage)} $HOW."
        if (!shared.colonies.tell(builds.colonyOf(building), server, text(words, NamedTextColor.YELLOW))) return
        setTold(look.world, building.id, true)
        shared.plugin.logger.info("The owner of the colony ${building.colony} was told: $words")
    }

    // In the data of the world, so that a wall that the owner took out on purpose is not told at each start.

    private fun keyOf(id: UUID) = NamespacedKey("graycolonycraft", "damage_told_$id")

    private fun isTold(world: World, id: UUID) = world.persistentDataContainer.has(keyOf(id))

    private fun setTold(world: World, id: UUID, told: Boolean) {
        if (told == isTold(world, id)) return
        if (told) world.persistentDataContainer.set(keyOf(id), PersistentDataType.BYTE, 1) else world.persistentDataContainer.remove(keyOf(id))
    }

    private fun wordsOf(building: Building, damage: Damage) = "The ${builds.title(building)} is damaged: ${missingBlocks(damage.blocks)}."

    private fun worldOf(building: Building) = server.worlds.find { it.key.toString() == building.corner.world }

    /** Null: its place is not loaded. */
    private fun loadedWorldOf(building: Building) = worldOf(building)?.takeIf { it.hasLoaded(building.site, building.blueprint!!) }

    /** The finished ones with the damage that is [known]. */
    private fun damaged(colony: Colony): List<Pair<Building, Damage>> =
        shared.colonies.buildingsOf(colony).filter { it.state == BuildingState.FINISHED }.mapNotNull { building -> known[building.id]?.let { building to it } }

    override fun info(colony: Colony): List<String> = damaged(colony).map { (building, damage) -> "${wordsOf(building, damage)} $HOW." }

    override fun calls(colony: Colony): List<Call> = shared.colonies.buildingsOf(colony).flatMap(::callsOf)

    override fun callsOf(building: Building): List<Call> = listOfNotNull(known[building.id].takeIf { building.state == BuildingState.FINISHED }).map { damage ->
        Call("${builds.title(building)}: ${damage.blocks} missing", wordsOf(building, damage), HOW, stops = false, over = "The damage was repaired")
    }

    // ---- The page

    override fun menu(colony: Colony): List<MenuEntry> {
        if (onPage(colony).isEmpty()) return emptyList()
        val lines = "Shows each damaged building, what is missing and what the repair costs.".inLines()
        return listOf(MenuEntry(picture(Material.BRICKS, "Repairs", lines), Right.BUILD) { player -> shared.open(player, page(colony)) })
    }

    /** Its last look is enough for the picture: the page looks anew. */
    override fun menuOf(building: Building): List<MenuEntry> = if (building.id !in known || building.state != BuildingState.FINISHED) emptyList() else menu(builds.colonyOf(building))

    /** As it is now, without waiting for the next look. Null beside a building that is mended already. */
    private fun onPage(colony: Colony): List<Pair<Building, Damage?>> = shared.colonies.buildingsOf(colony).mapNotNull { building ->
        when (building.state) {
            BuildingState.UNDER_CONSTRUCTION, BuildingState.TAKEN_DOWN -> null
            BuildingState.UNDER_REPAIR -> building to null
            BuildingState.FINISHED -> damageNow(building)?.takeIf { it.lost.isNotEmpty() }?.let { building to it }
        }
    }

    private fun damageNow(building: Building): Damage? = when {
        !canBeMended(building) -> null
        else -> loadedWorldOf(building)?.damageOf(building.site, building.blueprint!!.steps) ?: known[building.id]
    }

    /** What the last click has chosen. The next one on the same picture confirms it. */
    private class Choice {
        var building: UUID? = null
        var tick = 0
    }

    private fun page(colony: Colony): ClickMenu {
        val choice = Choice()
        return ClickMenu(server, "Repairs", colony) {
            onPage(colony).map { (building, damage) -> entry(colony, building, damage, choice) }
                .ifEmpty { listOf(MenuEntry(picture(Material.PAPER, "Nothing is damaged", emptyList()))) }
        }
    }

    private fun entry(colony: Colony, building: Building, damage: Damage?, choice: Choice): MenuEntry {
        val icon = Blueprints.all[building.type]?.core?.let { Material.matchMaterial(it.item) } ?: Material.OAK_DOOR
        val name = "${builds.title(building)}, level ${building.level}"
        if (damage == null) {
            val lines = "It is ${builds.state(building)}. /colony build cancel stops the builder's current work."
            return MenuEntry(picture(icon, name, lines.inLines()))
        }
        val world = worldOf(building)
        val refusal = refusal(world, building)
        val last = when {
            refusal != null -> refusal.inLines().map { it.color(NamedTextColor.RED) }
            choice.building == building.id -> listOf(line("Click again to confirm the order.", NamedTextColor.GREEN))
            else -> listOf(line("Click to order the repair.", NamedTextColor.YELLOW))
        }
        val lines = listOf(line(missingBlocks(damage.blocks).replaceFirstChar(Char::uppercase) + ".", NamedTextColor.RED)) + price(world, building) +
            wordsOfOthers(damage.others)?.inLines().orEmpty() +
            "Blocks that you have taken out yourself count as missing too, and will be put back.".inLines() + last
        return MenuEntry(picture(icon, name, lines), Right.BUILD) { player -> clicked(player, colony, building, choice) }
    }

    private fun price(world: World?, building: Building): List<Component> {
        // As it is while the builder is at it.
        val needs = world?.let { builds.needs(it, building.copy(state = BuildingState.UNDER_REPAIR)) }.orEmpty().ifEmpty { return emptyList() }
        return "What the repair costs, and what is already in store:".inLines() + needs.map {
            line("${counted(it.needed, it.item)}, in store: ${it.inChest}", if (it.missing == 0) NamedTextColor.GREEN else NamedTextColor.GRAY)
        }
    }

    private fun refusal(world: World?, building: Building): String? =
        if (world == null) "The world of the ${builds.title(building)} is not loaded." else builds.repairRefusal(world, building)

    private fun clicked(player: Player, colony: Colony, building: Building, choice: Choice) {
        // It may have changed since the picture was drawn.
        val world = worldOf(building)
        refusal(world, building)?.let { return player.refuse(it) }
        if (choice.building != building.id) {
            choice.building = building.id
            choice.tick = server.currentTick
            return
        }
        if (server.currentTick - choice.tick < DOUBLE_CLICK_TICKS) return
        choice.building = null
        builds.repair(world!!, building, player::refuse) { job ->
            val words = "The ${builds.title(building)} will be repaired: ${job.outlook()}"
            player.sendMessage(text(words, NamedTextColor.GREEN))
        }
    }
}
