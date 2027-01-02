package graycolonycraft.feature

import graycolonycraft.building.Hands
import graycolonycraft.colony.BlockPosition
import graycolonycraft.lumber.Load
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.entity.Item
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import java.util.UUID
import java.util.logging.Level

private const val NAMESPACE = "graycolonycraft"
private const val PLACE = "place_"

/** Until the next start. A plugin that refuses what drops and keeps it for itself gets it so often at most: an endless doubling would be worse. */
private const val MOST_TRIES = 4

/** In ticks. */
private const val AGAIN_AFTER = 1200

/**
 * What a worker had in its hands when its building went or when it died, while that place is not loaded. It is in the data of the world, by the id
 * of the building, of a further post there (see [Posts]) or of the colonist, and drops as soon as the place is loaded, also after the next start. Server thread only.
 */
internal object LeftBehind {
    private class Failure {
        var count = 0
        var next = 0
    }

    /** What could not drop since the start, by its key. */
    private val failures = HashMap<String, Failure>()

    /** [hands] are empty then. They drop on [place], or go to whoever takes them up with [takeUp] before. When it throws they still have all of it. */
    fun leave(world: World, whose: UUID, place: BlockPosition, hands: Hands) {
        val key = NamespacedKey(NAMESPACE, "$PLACE$whose")
        world.persistentDataContainer.set(key, PersistentDataType.STRING, "${place.x} ${place.y} ${place.z}")
        try {
            hands.saveTo(world, whose)
        } catch (e: Exception) {
            world.persistentDataContainer.remove(key)
            throw e
        }
    }

    /**
     * [Hands.keepTool], and the [place] beside it: a copy, the hands still have it. When the building is gone after a crash, the tool drops there.
     * True: save the world at once.
     */
    fun keepTool(world: World, whose: UUID, place: BlockPosition, hands: Hands): Boolean {
        keepPlace(world, whose, place, hands)
        return hands.keepTool(world, whose)
    }

    /** The [place] beside what the data of [world] have of the [hands], for as long as they have anything. */
    fun keepPlace(world: World, whose: UUID, place: BlockPosition, hands: Hands) {
        val key = NamespacedKey(NAMESPACE, "$PLACE$whose")
        if (hands.tool == null && !Hands.areIn(world, whose)) world.persistentDataContainer.remove(key)
        else world.persistentDataContainer.set(key, PersistentDataType.STRING, "${place.x} ${place.y} ${place.z}")
    }

    /**
     * What [leave] or [keepTool] has put into the data of [world] for [whose], which is out of there then. Save the world before any of it can get
     * into a chest. With [keepsTool] the tool stays in there too, as after [keepTool].
     */
    fun takeUp(plugin: Plugin, world: World, whose: UUID, keepsTool: Boolean = false): Hands? {
        val hands = try {
            Hands.takeFrom(world, whose, keepsTool)
        } catch (e: RuntimeException) {
            plugin.logger.log(Level.WARNING, "What the worker of the building $whose had in its hands cannot be read, and is lost", e)
            null
        }
        if (!keepsTool || hands?.tool == null) world.persistentDataContainer.remove(NamespacedKey(NAMESPACE, "$PLACE$whose"))
        return hands
    }

    /**
     * Everything whose building is not there any more, or which a dead one has left. What a worker still has in its hands does not drop: its own
     * crew has not yet heard that the building is gone. Once a second is often enough.
     */
    fun drop(shared: Shared) {
        val plugin = shared.plugin
        for (world in plugin.server.worlds) {
            val places = world.persistentDataContainer.keys.filter { it.namespace == NAMESPACE && it.key.startsWith(PLACE) }
                .filter { key -> failures[key.key]?.run { count < MOST_TRIES && next <= plugin.server.currentTick } ?: true }
            if (places.isEmpty()) continue
            val known = shared.colonies.all().flatMap(shared.colonies::buildingsOf).flatMap(Posts::idsOf).toSet() + shared.atWork
            for (key in places) {
                try {
                    drop(plugin, world, key, known)
                } catch (e: Exception) {
                    // What cannot be read stays in the data of the world, what has dropped lies there, and everything else goes on.
                    fails(plugin, key.key, "What $key in the world ${world.name} stands for could not drop, or the world not be saved after it", e)
                }
            }
        }
    }

    private fun drop(plugin: Plugin, world: World, key: NamespacedKey, known: Set<UUID>) {
        val whose = UUID.fromString(key.key.removePrefix(PLACE))
        if (whose in known || known.any { Load.woodOf(it) == whose }) return
        val (x, y, z) = world.persistentDataContainer.get(key, PersistentDataType.STRING)!!.split(' ').map(String::toInt)
        if (!world.isChunkLoaded(x shr 4, z shr 4)) return
        // First, so that all of it stays there when some of it cannot be read.
        val hands = Hands.readFrom(world, whose)
        world.persistentDataContainer.remove(key)
        Hands.removeFrom(world, whose)
        if (hands == null) return
        // Out of the data and on the ground in one tick and one saving: after a crash it is there once.
        if (dropOrLeave(plugin, Location(world, x + 0.5, y + 1.0, z + 0.5), whose, hands)) world.save()
    }

    /**
     * [hands] are empty then. What they had lies at [at], or waits in the data of the world: all of it while [at] is not loaded, else only what
     * cannot drop, which [drop] tries again a few times. True: something has dropped.
     */
    fun dropOrLeave(plugin: Plugin, at: Location, whose: UUID, hands: Hands): Boolean {
        val world = at.world
        val isLoaded = world.isChunkLoaded(at.blockX shr 4, at.blockZ shr 4)
        val some = isLoaded && dropAll(plugin, at, whose, hands)
        if (hands.isEmpty && hands.tool == null) return some
        try {
            leave(world, whose, BlockPosition(world.key.toString(), at.blockX, at.blockY - 1, at.blockZ), hands)
        } catch (e: Exception) {
            plugin.logger.log(Level.SEVERE, "${hands.contents} ${hands.tool} of $whose cannot be written into the data of the world ${world.name}", e)
            // Then it drops, though nobody is near.
            if (!isLoaded) return dropAll(plugin, at, whose, hands)
        }
        return some
    }

    /** What cannot drop stays in the [hands]. True: something has dropped. */
    private fun dropAll(plugin: Plugin, at: Location, whose: UUID, hands: Hands): Boolean {
        var some = false
        hands.layDown(BlockPosition(at.world.key.toString(), at.blockX, at.blockY, at.blockZ)) { item ->
            // The game shows it before it is in the world. So it can be told whether it lies there: after an error, and when another plugin
            // has cancelled it, which is no error.
            var shown: Item? = null
            var cause: Exception? = null
            try {
                at.world.dropItemNaturally(at, item) { shown = it }
            } catch (e: Exception) {
                cause = e
            }
            val lies = shown?.isInWorld == true
            if (lies) some = true
            if (!lies || cause != null) fails(plugin, "$PLACE$whose", "${item.amount} ${item.type} that $whose had failed to drop at $at", cause)
            lies
        }
        return some
    }

    /** However much fails in one tick is one try. */
    private fun fails(plugin: Plugin, key: String, what: String, cause: Exception?) {
        val failure = failures.getOrPut(key, ::Failure)
        val again = plugin.server.currentTick + AGAIN_AFTER
        if (failure.next == again) return
        failure.next = again
        failure.count++
        if (failure.count == 1) plugin.logger.log(Level.SEVERE, "$what. It is tried again, and further errors are not logged", cause)
        if (failure.count == MOST_TRIES) plugin.logger.severe("$key could not drop $MOST_TRIES times. It stays in the data of the world until the next start")
    }
}
