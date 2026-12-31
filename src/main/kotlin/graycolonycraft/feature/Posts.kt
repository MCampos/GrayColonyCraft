package graycolonycraft.feature

import graycolonycraft.building.Building
import graycolonycraft.building.posts
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.ColonyService
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.persistence.PersistentDataType
import java.util.UUID

/**
 * Who has which post of a building where several work. A colonist keeps the one that he has, and a new one gets the one that is free: the things in
 * his hands are kept by the id of the post. The data of the world has who it was, for the next start. Server thread only.
 */
internal class Posts(private val colonies: ColonyService) {
    /** The id of the colonist, by that of the post. */
    private val holders = HashMap<UUID, UUID>()

    /** What the data of the world says, as far as it was written since the start. */
    private val noted = HashMap<UUID, UUID>()

    /** Call it in each look, before anybody works there. [building] is as it is now. The answer is which posts somebody has left or changed. */
    fun give(world: World, building: Building): List<UUID> {
        val ids = idsOf(building)
        val workers = colonies.workersOf(building).map { it.id }
        val kept = HashMap<UUID, UUID>()
        for (id in ids) {
            // Who has moved up when a post went is still named at his old one in the data of the world.
            (holders[id] ?: read(world, id))?.takeIf { it in workers && it !in kept.values }?.let { kept[id] = it }
        }
        val new = (workers - kept.values.toSet()).iterator()
        val left = ids.filter { it in holders && it !in kept }
        for (id in ids) {
            val now = kept[id] ?: if (new.hasNext()) new.next() else null
            holders.entries.removeIf { it.key == id || it.value == now }
            if (now != null) holders[id] = now
            if (ids.size == 1 || now == null || noted[id] == now) continue
            world.persistentDataContainer.set(keyOf(id), PersistentDataType.STRING, now.toString())
            noted[id] = now
        }
        return left
    }

    /** Null: the post is free. */
    fun workerAt(whose: UUID, building: Building): Colonist? = colonies.workersOf(building).find { it.id == holders[whose] }

    private fun read(world: World, whose: UUID): UUID? = world.persistentDataContainer.get(keyOf(whose), PersistentDataType.STRING)?.let(UUID::fromString)

    companion object {
        private fun keyOf(whose: UUID) = NamespacedKey("graycolonycraft", "post_$whose")

        /** What is kept for the worker of each post is kept under these. The first is the id of the building. Worlds hold them: never change it. */
        fun idsOf(building: Building): List<UUID> =
            listOf(building.id) + (2..building.posts).map { UUID.nameUUIDFromBytes("${building.id} $it".toByteArray()) }
    }
}
