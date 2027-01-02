package graycolonycraft.move

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Cell
import graycolonycraft.building.hasLoaded
import graycolonycraft.building.withoutNumbers
import graycolonycraft.colony.Colony
import graycolonycraft.colony.StoreResult
import graycolonycraft.colony.runnerOf
import graycolonycraft.colony.tell
import graycolonycraft.feature.Call
import graycolonycraft.feature.Feature
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.home.HomeFeature
import graycolonycraft.home.bedsOf
import graycolonycraft.mine.workingLevel
import graycolonycraft.repair.damageOf
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Chunk
import org.bukkit.World
import java.util.UUID
import java.util.function.Consumer
import java.util.logging.Level

/** After the first times, what lies at the old place goes over only once in so many ticks: 30 seconds. */
internal const val LATER_TICKS = 600

/** Moves a building to another place: it goes up there anew, then everything that belongs to the old one goes over, and the old one is taken down. */
internal object MoveFeature : Feature {
    override fun start(shared: Shared): Running = Moves(shared)
}

/**
 * Looks at each building that moves once a second, and does what comes next. What that is it finds in the rows of the database and in the world, see
 * [Building.replaces], so after a stop it goes on by itself. The building keeps its id, and so its workers, what they have learnt, its recipes and its settings.
 * Server thread only.
 */
internal class Moves(private val shared: Shared, private val raises: Raises = Raises(shared), private val pages: MovePages = MovePages(shared, raises)) : Running, PicksPlace by pages {
    private val plugin = shared.plugin
    private val server = plugin.server
    private val colonies = shared.colonies
    private val builds = shared.builds

    /** Why a new place that is finished has not taken over yet, by the id of its row. */
    private class Waiting(val reason: String, val needsOwner: Boolean, val brief: String, val isFar: Boolean)

    private val waiting = HashMap<UUID, Waiting>()

    /** The reasons that the owner has read, by the id of the row. */
    private val told = HashMap<UUID, String>()

    /** The level of a finished new place about which the owner has read how long it waits, by the id of the row. */
    private val announced = HashMap<UUID, Int>()

    /** The rows of old places where everybody knows by now that the building is elsewhere. */
    private val settled = HashMap<UUID, Set<Chunk>>()

    /** How often the world was saved for a move, and the tick of the last time: each time stops the server for a moment. */
    private class Saves(val times: Int, val last: Int)

    /** By the id of the row. */
    private val saves = HashMap<UUID, Saves>()

    /** The rows of old places from before the start, until somebody has looked whether what lies there is at the new place already. */
    private val unsure = HashSet<UUID>()
    private val warned = HashSet<UUID>()

    /** What is just on its way to the storage. */
    private val asked = HashSet<UUID>()
    private val failed = HashSet<UUID>()

    init {
        builds.whyNotMoved = { waiting[it.id]?.reason }
        server.scheduler.runTaskTimer(plugin, Runnable(::look), LOOK_TICKS, LOOK_TICKS)
        for (colony in colonies.all()) colonies.buildingsOf(colony).filter { it.state == BuildingState.TAKEN_DOWN }.mapTo(unsure) { it.id }
        // In the first tick in which both places are there, before somebody takes anything out of a chest.
        if (unsure.isNotEmpty()) server.scheduler.runTaskTimer(plugin, Consumer { if (unsure.isEmpty()) it.cancel() else lookForCopies() }, 1, 1)
    }

    private fun lookForCopies() {
        val rows = colonies.all().flatMap(colonies::buildingsOf)
        unsure.retainAll(rows.mapTo(HashSet()) { it.id })
        for (left in rows.filter { it.id in unsure }) {
            val now = rows.find { it.id == left.replaces }
            val world = worldOf(left)
            if (now == null) unsure -= left.id else if (world != null && isLoaded(world, now) && isLoaded(world, left)) takeBackCopies(world, now, left)
        }
    }

    /** See [takeBackCopies]. Once after each start, before anything is carried. */
    private fun takeBackCopies(world: World, now: Building, left: Building) {
        if (!unsure.remove(left.id)) return
        try {
            val count = takeBackCopies(world.heldBy(left, left.blueprint!!, alsoOvens = true), world.heldBy(now, now.blueprint!!), left.id) ?: return
            plugin.logger.info("The server broke off while the building ${now.id} moved. $count items at its old place were at the new one already, so they are gone from the old one")
            world.save(true)
        } catch (e: Exception) {
            plugin.logger.log(Level.SEVERE, "After a move of the building ${now.id} that broke off, its two places could not be compared, or that could not be saved", e)
        }
    }

    private fun worldOf(building: Building): World? = server.worlds.find { it.key.toString() == building.corner.world }

    private fun look() {
        val ids = HashSet<UUID>()
        val inUse = HashSet<UUID>()
        for (colony in colonies.all()) {
            val all = colonies.buildingsOf(colony)
            all.mapTo(inUse) { it.id }
            for (row in all.filter { it.replaces != null }) {
                ids += row.id
                val moving = all.find { it.id == row.replaces } ?: continue
                try {
                    look(colony, moving, row)
                } catch (e: Exception) {
                    if (failed.add(row.id)) plugin.logger.log(Level.SEVERE, "The move of the building ${moving.id} cannot go on. It is tried again; further errors are not logged", e)
                }
            }
            try {
                raises.look(colony, all)
            } catch (e: Exception) {
                if (failed.add(colony.id)) plugin.logger.log(Level.SEVERE, "The next levels of a building that has moved cannot be ordered in the colony ${colony.id}. It is tried again; further errors are not logged", e)
            }
            ids += colony.id
        }
        raises.retain(inUse)
        // What was carried is no question any more.
        for ((id, chunks) in settled.filterKeys { it !in ids }) Carried.forget(chunks.filter { it.isLoaded }.map { it.world.getChunkAt(it.x, it.z) }, id)
        for (known in listOf(waiting.keys, told.keys, announced.keys, settled.keys, saves.keys, failed, warned)) known.retainAll(ids)
    }

    private fun look(colony: Colony, moving: Building, row: Building) {
        if (row.state == BuildingState.TAKEN_DOWN) return leftAt(colony, moving, row)
        if (row.state != BuildingState.FINISHED || row.id in asked) {
            waiting -= row.id
            return
        }
        // The owner reads in the chat what happens, and without him nobody works.
        if (colonies.runnerOf(colony, server) == null) return waits(colony, row, "you are not on the server")
        val world = worldOf(row) ?: return waits(colony, row, "its world is not loaded")
        if (!builds.isWritten(row) || !builds.isWritten(moving)) return waitsForSaving(world, colony, moving, row)
        val far = if (!isLoaded(world, moving)) "old" else if (!isLoaded(world, row)) "new" else null
        if (far != null) return waits(colony, row, "nobody is near the $far place. Go there, and it moves", brief = "Go to $far place", isFar = true)
        if (moving.state != BuildingState.FINISHED) return waits(colony, row, "the builder is at the old place")
        val lost = world.damageOf(row.site, row.blueprint!!.steps).lost
        if (lost.isNotEmpty()) return waits(colony, row, "the new place is damaged. Order its repair at the Town Hall, under Repairs", needsOwner = true)
        val lacks = lackOf(world, colony, moving, row) ?: return changeOver(colony, moving, row)
        if (row.level < levelFor(moving, row)) return goesUp(world, colony, row)
        waits(colony, row, lacks, needsOwner = true)
    }

    /** The world is saved by the server at its own pace. The owner reads once how long that takes, and what he can do. */
    private fun waitsForSaving(world: World, colony: Colony, moving: Building, row: Building) {
        // Then no time runs, see [Builds.isWritten].
        if (!world.isAutoSave) return waits(colony, row, "the server has to save the new place first, but its automatic saving is off. Whoever runs the server can turn it on with /save-on")
        val minutes = listOfNotNull(builds.minutesUntilWritten(row), builds.minutesUntilWritten(moving)).maxOrNull()
        val about = minutes?.let { if (it == 1) " in about 1 minute" else " in about $it minutes" }.orEmpty()
        waits(colony, row, "the server saves the new place first, and then it moves$about", brief = if (minutes == null) "Moves soon" else "Moves in $minutes min")
        if (minutes == null || announced[row.id] == row.level) return
        val words = "The new place of the ${builds.title(moving)} is ready. The server has to save the world first, so everything is carried over$about. " +
            "The old one stays in use until then. Both places have to be loaded at that moment: stay on the server, and in or near your colony."
        tell(colony, words, NamedTextColor.GREEN) ?: return
        announced[row.id] = row.level
    }

    private fun isWhole(building: Building): Boolean =
        worldOf(building)?.takeIf { isLoaded(it, building) }?.damageOf(building.site, building.blueprint!!.steps)?.lost?.isEmpty() == true

    private fun isLoaded(world: World, building: Building) = world.key.toString() == building.corner.world && building.blueprint?.let { world.hasLoaded(building.site, it) } == true

    /** To which level the new place may go up: that of the old one, or the last one of its design. */
    private fun levelFor(moving: Building, row: Building): Int = levelIn(row.type, row.style, moving.workingLevel)

    /** What the new place still lacks to take over. Null: nothing. */
    private fun lackOf(world: World, colony: Colony, moving: Building, row: Building): String? {
        val design = row.blueprint!!
        val level = levelFor(moving, row)
        if (risesFirst(row.type) && row.level < level) return "it has to reach level $level first"
        if (row.type == HomeFeature.RESIDENCE) {
            val people = colonies.colonistsOf(colony).count { colonies.lifeOf(it).home == moving.id }
            val beds = bedsOf(design).size
            if (beds < people) return "$people people live at the old place, and the new one has $beds beds"
        }
        val into = world.heldBy(row, design)
        val without = stacksWithoutRoom(world.heldBy(moving, moving.blueprint!!, alsoOvens = true), into)
        if (without == 0) return null
        val slots = into.sumOf { it.inventory.size }
        return (if (without == 1) "1 stack" else "$without stacks") + " of what lies at the old place would find no room in the $slots slots of the new one. Take some of it out"
    }

    private fun goesUp(world: World, colony: Colony, row: Building) {
        builds.upgradeRefusal(world, row)?.let { return waits(colony, row, it, needsOwner = true) }
        waiting -= row.id
        asked += row.id
        builds.upgrade(world, row, {
            asked -= row.id
            waits(colony, row, it)
        }) {
            asked -= row.id
            plugin.logger.info("The new place ${row.id} of the building ${row.replaces} goes up to level ${row.level + 1}")
        }
    }

    private fun waits(colony: Colony, row: Building, reason: String, needsOwner: Boolean = false, brief: String = "Waits to move", isFar: Boolean = false) {
        waiting[row.id] = Waiting(reason, needsOwner, if (needsOwner) "Cannot move yet" else brief, isFar)
        if (!needsOwner) return
        val what = withoutNumbers(reason).filterNot(Char::isDigit)
        if (told[row.id] == what) return
        tell(colony, "The ${builds.title(row)} cannot take over yet: $reason. Nothing is taken down until then.", NamedTextColor.YELLOW) ?: return
        told[row.id] = what
    }

    private fun tell(colony: Colony, message: String, colour: NamedTextColor): Unit? {
        if (!colonies.tell(colony, server, text(message, colour))) return null
        plugin.logger.info("The owner of the colony ${colony.id} was told: $message")
        return Unit
    }

    // ---- The change-over

    /** First the storage, and then what lies there, all in the tick of its answer. When the server stops in between, the next look carries it over. */
    private fun changeOver(colony: Colony, moving: Building, row: Building) {
        waiting -= row.id
        asked += row.id
        val title = builds.title(moving)
        colonies.changeOver(row, builds.timeOfOrder()) { result ->
            asked -= row.id
            when (result) {
                StoreResult.STORED -> {
                    val (now, left) = colonies.buildingsOf(colony).let { all -> all.find { it.id == moving.id } to all.find { it.id == row.id } }
                    if (now == null || left == null) return@changeOver
                    plugin.logger.info("The building ${now.id} has moved from ${left.corner} to ${now.corner}")
                    // Somebody may have been at the new place while that was written.
                    if (!isWhole(now)) builds.holdBack(left, true)
                    val count = arrive(colony, now, left)
                    val things = if (count == null || count == 0) "" else " Everything that lay there is at the new place, $count items in all."
                    if (builds.isHeldBack(left)) tell(colony, "The $title has moved to its new place, but that was damaged just then.$things Order its repair at the Town Hall, under Repairs. The old one stays as it is until then.", NamedTextColor.YELLOW)
                    else tell(colony, "The $title has moved to its new place.$things The old one is taken down now.", NamedTextColor.GREEN)
                }
                StoreResult.FAILED -> waits(colony, row, "the move could not be saved just now")
                StoreResult.SWITCHED_OFF -> waits(colony, row, "the colony database cannot be used. Please tell an administrator", needsOwner = true)
            }
        }
    }

    /** What is [left] of the old place, or a new one that was called off. Whatever lies there goes to where the building is [now]. */
    private fun leftAt(colony: Colony, now: Building, left: Building) {
        val world = worldOf(left)?.takeIf { isLoaded(it, now) && isLoaded(it, left) } ?: return
        takeBackCopies(world, now, left)
        if (left.id !in settled) {
            arrive(colony, now, left)
        } else {
            sayWhatIsWrong(colony, world, now, left)
            carry(world, now, left)
        }
        if (builds.isHeldBack(left)) {
            if (!isWhole(now)) return
            builds.holdBack(left, false)
        }
        builds.takeDown(left)
    }

    /** Everybody hears that the building is elsewhere, and then its things go over. The answer is how many items. Null: one of the places is not loaded, so that comes later. */
    private fun arrive(colony: Colony, now: Building, left: Building): Int? {
        val world = worldOf(left)?.takeIf { isLoaded(it, now) && isLoaded(it, left) } ?: return null
        settled[left.id] = chunksOf(world, now, left)
        val before = now.copy(level = left.level, corner = left.corner, look = left.look, style = left.style)
        builds.hasMoved(colony)
        for (feature in shared.running) {
            try {
                feature.hasMoved(before, now)
            } catch (e: Exception) {
                plugin.logger.log(Level.SEVERE, "A part of the plugin could not follow the building ${now.id} to its new place", e)
            }
        }
        sayWhatIsWrong(colony, world, now, left)
        return carry(world, now, left)
    }

    /** See [Carried]. It is asked again until the owner is there to read it. */
    private fun sayWhatIsWrong(colony: Colony, world: World, now: Building, left: Building) {
        val chunks = chunksOf(world, now, left)
        val wrong = Carried.sum(chunks, left.id)
        if (wrong == 0) return
        val what = if (wrong > 0) "$wrong items may be there twice" else "${-wrong} items may be lost"
        if (warned.add(left.id)) plugin.logger.warning("The server broke off while it saved the move of the building ${now.id} in the colony ${colony.id}: $what")
        tell(colony, "The server broke off while the ${builds.title(now)} moved: $what.", NamedTextColor.RED) ?: return
        // In one chunk, so that it is on the disk as a whole or not at all.
        Carried.add(chunks.first(), left.id, -wrong)
    }

    private fun carry(world: World, now: Building, left: Building): Int {
        val before = saves[left.id]
        if (before != null && before.times >= MOST_SAVES && server.currentTick - before.last < LATER_TICKS) return 0
        val took = LongArray(2)
        val count = try {
            carryOver(world.heldBy(left, left.blueprint!!, alsoOvens = true), world.heldBy(now, now.blueprint!!), left.id) { waits ->
                val start = System.nanoTime()
                if (waits) world.save(true) else saveSoon(world)
                took[if (waits) 0 else 1] += (System.nanoTime() - start) / 1_000_000
            }
        } catch (e: Exception) {
            saves[left.id] = Saves(MOST_SAVES, server.currentTick)
            if (failed.add(left.id)) plugin.logger.log(Level.SEVERE, "What lies at the old place of the building ${now.id} could not be carried over. It is tried again; further errors are not logged", e)
            return 0
        }
        if (count == 0) return 0
        saves[left.id] = Saves((before?.times ?: 0) + 1, server.currentTick)
        plugin.logger.info("$count items went from the old place of the building ${now.id} to its new one. Saving the world took ${took[0]} ms with the copies, and ${took[1]} ms after that")
        return count
    }

    /** The things are safe at the new place by now. When this fails, the next saving of the server does it. */
    private fun saveSoon(world: World) {
        try {
            world.save()
        } catch (e: Exception) {
            plugin.logger.log(Level.WARNING, "The world ${world.name} could not be saved after a move", e)
        }
    }

    private fun chunksOf(world: World, vararg buildings: Building): Set<Chunk> = buildings.flatMap { building ->
        building.blueprint!!.boxCorners().map(building.site::at).let { corners ->
            ((corners.minOf { it.x } shr 4)..(corners.maxOf { it.x } shr 4)).flatMap { x -> ((corners.minOf { it.z } shr 4)..(corners.maxOf { it.z } shr 4)).map { z -> world.getChunkAt(x, z) } }
        }
    }.distinctBy { it.x to it.z }.toSet()

    private fun Blueprint.boxCorners() = listOf(Cell(0, 0, 0), Cell(width - 1, 0, depth - 1))

    // ---- For the owner

    override fun menu(colony: Colony): List<MenuEntry> = pages.menu(colony)

    override fun menuOf(building: Building): List<MenuEntry> = pages.menuOf(building)

    override fun callsOf(building: Building): List<Call> = if (building.replaces == null) waitsToMove(building) else listOfNotNull(
        waiting[building.id]?.takeIf { it.needsOwner }?.let { Call("${builds.title(building)}: cannot take over", "The ${builds.title(building)} cannot take over yet: ${it.reason}.", stops = false) },
    )

    /** At the building itself, which is in use until then: how long the move still waits, and why. It is urgent only when the owner has to go somewhere. */
    private fun waitsToMove(building: Building): List<Call> {
        val why = colonies.otherPlaceOf(building)?.let { waiting[it.id] } ?: return emptyList()
        val title = builds.title(building)
        return listOf(Call("$title: ${why.brief}", "The new place of the $title is ready, but it waits: ${why.reason}.", stops = why.isFar, over = "The $title no longer waits to move"))
    }

    override fun calls(colony: Colony): List<Call> = colonies.buildingsOf(colony).filter { it.replaces != null }.flatMap(::callsOf)

    private companion object {
        const val LOOK_TICKS = 20L

        /** So many times at once. Who lays things into the old chests again and again shall not stop the server each second. */
        const val MOST_SAVES = 2
    }
}
