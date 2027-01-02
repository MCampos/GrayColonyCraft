package graycolonycraft.worlddata

import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Right
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.world.WorldInitEvent
import org.bukkit.event.world.WorldSaveEvent
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import java.nio.file.Path
import java.time.Instant
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.logging.Level

/** When something was put back into the data of a world, in milliseconds. The same number in the data of a player says that he knows of it. */
internal val PUT_BACK = NamespacedKey(NAMESPACE, "put_back")

/** The same for when it was lost and nothing could be put back. */
internal val NOT_PUT_BACK = NamespacedKey(NAMESPACE, "not_put_back")

/** In milliseconds: how long after a save it looks for the first time whether the server has written it, and at most between two looks. */
private const val FIRST_LOOK = 50L
private const val LAST_LOOK = 2_000L

/** In milliseconds. After this the server will not write it any more. */
private const val PATIENCE = 120_000L

/** In ticks. The age of the world and its data are written in the same save, but not read in the same moment. */
private const val SLACK = 20L

/** So many times the time between two saves a copy may be older than the world. */
private const val SAVES_APART = 3L

/** Set for as long as the server runs: the plugin has run in it already, so a world that is there may have changed since its last save. */
internal const val HAS_RUN = "graycolonycraft.has_run"

internal const val TOLD_PUT_BACK = "The server broke off while it saved the world, and what it had noted about your colony could not be read. It was put " +
    "back from a copy of the save before: what your people had in their hands, their news, and building work that was going on. What was moved in the " +
    "last minutes before that may be there twice, or be missing."
internal const val TOLD_LOST = "What the server had noted about your colony in this world is gone or could not be read, and there is no copy that surely belongs " +
    "to the world as it is now. What your people had in their hands, their news, and notes about building work may be missing. The log of the server says more."

/**
 * Keeps a copy of all that the plugin has in the data of the worlds, and puts it back when a crash has broken the server's own file.
 *
 * The server writes that file in place, and the chunks after it. So while the file is only half there, the chunks on the disk are still those of the
 * save before, and the copy has to be of that save too: it is written only after the server's file is whole on the disk with the same [SAVE_MARK].
 *
 * An older copy over good data would double things. So it is used only when the server's file is there and broken, and the age of the world fits. In
 * any other case it is set aside. [autosave] is how many ticks lie between two saves.
 */
internal class WorldCopies(
    private val plugin: Plugin,
    private val autosave: () -> Int,
    private val folderOf: (World) -> Path = World::getWorldPath,
) : Listener {
    /** The server thread and the one that writes use it, so only while holding it. */
    private class Kept(val files: CopyFiles, val name: String) {
        /** What was in the data at the last save. */
        var entries: ByteArray = Entries.NONE

        /** Saves that the server was told of, by their mark, until it has written them. */
        val awaited = TreeMap<Long, Copy>()
        var isLooking = false
        var giveUpAt = 0L
        var hasFailed = false
    }

    private val kept = HashMap<UUID, Kept>()
    private val writer = ScheduledThreadPoolExecutor(1) { Thread(it, "GrayColonyCraft world data").apply { isDaemon = true } }.apply {
        executeExistingDelayedTasksAfterShutdownPolicy = false
    }

    private var colonies: ColonyService? = null

    /** Before anything reads the data of the worlds that are there already. */
    fun start() {
        // After a /reload the files on the disk do not say what is in the world now.
        val isFromDisk = System.getProperty(HAS_RUN) == null
        System.setProperty(HAS_RUN, "true")
        plugin.server.worlds.forEach { open(it, isFromDisk) }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun on(event: WorldInitEvent) = open(event.world, isFromDisk = true)

    /** After everybody who still changes something for this save. */
    @EventHandler(priority = EventPriority.MONITOR)
    fun on(event: WorldSaveEvent) = saved(event.world)

    private fun open(world: World, isFromDisk: Boolean) {
        // It was unloaded and comes again: nobody else may write its files from now on.
        kept.remove(world.uid)?.let { synchronized(it) { it.awaited.clear() } }
        try {
            val one = Kept(CopyFiles(folderOf(world)), world.name)
            synchronized(one) { if (isFromDisk) look(world, one) else goOn(world, one) }
            kept[world.uid] = one
        } catch (e: Exception) {
            plugin.logger.info("There is no copy of what the plugin keeps in the data of the world ${world.name}: $e")
        }
    }

    private fun look(world: World, one: Kept) {
        val data = world.persistentDataContainer
        val copies = one.files.read()
        if (Entries.keysIn(data).isNotEmpty()) return follow(world, one, copies)
        val isBroken = one.files.isOriginalBroken()
        if (!one.files.hasAny()) {
            if (isBroken) lost(world, "the server cannot read its file, and there is no copy")
            return
        }
        // When its file is broken too, the world begins with 0 again.
        val isAgeKnown = world.gameTime > 0 || !one.files.isAgeBroken()
        val most = SAVES_APART * maxOf(autosave(), DEFAULT_AUTOSAVE)
        val copy = copies.firstOrNull { !isAgeKnown || world.gameTime - it.time in -SLACK..most }
        if (isBroken && copy != null) return putBack(world, one, copy, isAgeKnown)
        val why = when {
            !isBroken -> "nothing of the plugin is in there, but the server's file is not broken, so this may be another world"
            copies.isEmpty() -> "the server cannot read its file, and the copy is broken too"
            else -> "the server cannot read its file, but the copy is of ${copies.map { it.time }} ticks and the world of ${world.gameTime}"
        }
        // First the files: when it breaks off here, the next start finds no copy, and tells of it too.
        lost(world, "$why. The copy is set aside in ${one.files.setAside()}")
    }

    /** The last copy stays until the server has written the next save. */
    private fun goOn(world: World, one: Kept) {
        val mark = world.persistentDataContainer.get(SAVE_MARK, PersistentDataType.LONG)
        one.files.read().firstOrNull()?.takeIf { it.mark == mark }?.let { one.entries = it.entries }
    }

    /** The server could read its file. What is in there counts, and the copy is made to follow it. */
    private fun follow(world: World, one: Kept, copies: List<Copy>) {
        val data = world.persistentDataContainer
        val mark = data.get(SAVE_MARK, PersistentDataType.LONG)
        one.entries = Entries.of(data)
        if (copies.firstOrNull()?.let { it.mark == mark && it.entries.contentEquals(one.entries) } == true) return
        // Others are usual: the last save of a server that stops comes after us, with the mark of the one before. Newer ones are of a world that
        // was put back.
        if (copies.any { mark == null || it.mark > mark }) {
            plugin.logger.info("The copy of the data of the world ${world.name} is of a later time than the world. It is not used, and set aside in ${one.files.setAside()}")
        }
        val now = mark ?: nextMark(world).also { data.set(SAVE_MARK, PersistentDataType.LONG, it) }
        one.files.write(Copy(now, world.gameTime, one.entries), alone = true)
    }

    private fun putBack(world: World, one: Kept, copy: Copy, isAgeKnown: Boolean) {
        val data = world.persistentDataContainer
        // From here on the world is young again, and the copy has to fit to it when the next save breaks off too.
        if (!isAgeKnown) one.files.write(Copy(copy.mark, world.gameTime, copy.entries), alone = true)
        val keys = Entries.putInto(data, copy.entries)
        data.set(SAVE_MARK, PersistentDataType.LONG, copy.mark)
        data.set(PUT_BACK, PersistentDataType.LONG, System.currentTimeMillis())
        one.entries = copy.entries
        val kinds = keys.groupingBy { it.replace(ID, "") }.eachCount().toSortedMap().entries.joinToString { "${it.value} ${it.key}" }
        plugin.logger.warning("The server cannot read the data of the world ${world.name}. Put back from the copy of ${Instant.ofEpochMilli(copy.mark)}: ${kinds.ifEmpty { "nothing" }}")
        saveSoon(world)
    }

    private fun lost(world: World, why: String) {
        plugin.logger.severe("Nothing was put back into the data of the world ${world.name}: $why")
        world.persistentDataContainer.set(NOT_PUT_BACK, PersistentDataType.LONG, System.currentTimeMillis())
    }

    /** As soon as the world is ready. Until the server has written it the copy stays as it is. */
    private fun saveSoon(world: World) {
        plugin.server.scheduler.runTask(plugin, Runnable { world.save() })
    }

    /** The clock of the computer may have been put back since the last one. */
    private fun nextMark(world: World): Long =
        maxOf(System.currentTimeMillis(), (world.persistentDataContainer.get(SAVE_MARK, PersistentDataType.LONG) ?: 0) + 1)

    private fun saved(world: World) {
        val one = kept[world.uid] ?: return
        try {
            val data = world.persistentDataContainer
            val entries = Entries.of(data)
            synchronized(one) {
                val last = data.get(SAVE_MARK, PersistentDataType.LONG)
                if (last == null && entries.contentEquals(Entries.NONE)) return
                // With the same entries the server does not write its file, and only the age of the copy is new.
                val mark = if (last != null && entries.contentEquals(one.entries)) last else nextMark(world)
                data.set(SAVE_MARK, PersistentDataType.LONG, mark)
                one.entries = entries
                one.awaited[mark] = Copy(mark, world.gameTime, entries)
                one.giveUpAt = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(PATIENCE)
                if (!one.isLooking) lookLater(one, FIRST_LOOK)
            }
        } catch (e: Exception) {
            failed(one, e)
        }
    }

    /** Saves all of [world] now, and has the copy of it when this is done. For a plugin that is off: it does not hear of saves any more. */
    fun saveAll(world: World) {
        saved(world)
        world.save(true)
        kept[world.uid]?.let { write(it, LAST_LOOK) }
    }

    private fun lookLater(one: Kept, wait: Long) {
        // The server thread comes here too, and the last saves of a server that stops are after the end of the writer.
        if (writer.isShutdown) return
        writer.schedule({ write(one, wait) }, wait, TimeUnit.MILLISECONDS)
        one.isLooking = true
    }

    private fun write(one: Kept, waited: Long) = synchronized(one) {
        one.isLooking = false
        try {
            one.files.markOnDisk()?.let { mark ->
                one.awaited[mark]?.let {
                    one.files.write(it)
                    one.hasFailed = false
                }
                one.awaited.headMap(mark, true).clear()
            }
        } catch (e: Exception) {
            failed(one, e)
        }
        if (one.awaited.isEmpty()) return@synchronized
        if (System.nanoTime() - one.giveUpAt < 0) return@synchronized lookLater(one, minOf(waited * 2, LAST_LOOK))
        one.awaited.clear()
        failed(one, null)
    }

    /** Once, until it works again. */
    private fun failed(one: Kept, cause: Exception?) {
        if (one.hasFailed) return
        one.hasFailed = true
        val why = if (cause == null) ", because the server has not written its own file" else ""
        plugin.logger.log(Level.WARNING, "The copy of what the plugin keeps in the data of the world ${one.name} could not be renewed$why. The older one stays", cause)
    }

    /** Their owners hear once what was put back or lost: those who are here now, and the others when they come. */
    fun tellOwners(all: ColonyService) {
        colonies = all
        plugin.server.onlinePlayers.forEach(::tell)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun on(event: PlayerJoinEvent) = tell(event.player)

    private fun tell(player: Player) {
        for (colony in colonies?.run { all().filter { friends.may(player.uniqueId, Right.MESSAGES, it) } }.orEmpty()) tell(player, colony)
    }

    private fun tell(player: Player, colony: Colony) {
        val world = plugin.server.worlds.find { it.key.toString() == colony.centre.world } ?: return
        for ((key, words) in listOf(PUT_BACK to TOLD_PUT_BACK, NOT_PUT_BACK to TOLD_LOST)) {
            val since = world.persistentDataContainer.get(key, PersistentDataType.LONG) ?: continue
            if (colony.createdAt.toEpochMilli() > since || player.persistentDataContainer.get(key, PersistentDataType.LONG) == since) continue
            player.persistentDataContainer.set(key, PersistentDataType.LONG, since)
            player.sendMessage(text(words, NamedTextColor.YELLOW))
        }
    }

    /** What the server writes after this is seen at the next start. */
    fun close() {
        writer.shutdown()
        // So that no write goes on while the next start reads.
        writer.awaitTermination(5, TimeUnit.SECONDS)
    }

    private companion object {
        /** In ticks. Shorter ones than this do not make the rule stricter. */
        const val DEFAULT_AUTOSAVE = 6000

        /** Ids and places in the keys, which say nothing to a reader. */
        val ID = Regex("_[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$|(_-?\\d+)+$")
    }
}
