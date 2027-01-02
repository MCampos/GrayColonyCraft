package graycolonycraft.home

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.Cell
import graycolonycraft.building.Rooms
import graycolonycraft.building.Side
import graycolonycraft.building.blockAt
import graycolonycraft.building.hasLoaded
import graycolonycraft.building.isUsable
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.feature.Shared
import graycolonycraft.npc.Area
import graycolonycraft.npc.Haunt
import graycolonycraft.npc.Pastime
import graycolonycraft.npc.Spot
import org.bukkit.Location
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.inventory.ItemStack
import java.util.IdentityHashMap
import java.util.UUID
import kotlin.random.Random

/** What is heard of somebody at a block, and what flies about there. */
private class Show(val sound: Sound?, val loud: Float = 0.25f, val pitch: Float = 1f, val dust: Particle? = null)

/** What people go to in a building, by the names of the blocks in its design. Null: they only look at it. A building without any of these is fine too. */
private val shows: Map<String, Show?> = mapOf(
    "anvil" to Show(Sound.BLOCK_ANVIL_USE, 0.12f, 1.2f, Particle.CRIT),
    "grindstone" to Show(Sound.BLOCK_GRINDSTONE_USE, 0.15f, dust = Particle.CRIT),
    "smithing_table" to Show(Sound.BLOCK_SMITHING_TABLE_USE, 0.2f),
    "stonecutter" to Show(Sound.UI_STONECUTTER_TAKE_RESULT, 0.2f),
    "furnace" to Show(Sound.BLOCK_FURNACE_FIRE_CRACKLE, 0.5f, dust = Particle.SMOKE),
    "blast_furnace" to Show(Sound.BLOCK_BLASTFURNACE_FIRE_CRACKLE, 0.5f, dust = Particle.SMOKE),
    "smoker" to Show(Sound.BLOCK_SMOKER_SMOKE, 0.5f, dust = Particle.SMOKE),
    "crafting_table" to Show(Sound.BLOCK_WOOD_HIT),
    "fletching_table" to Show(Sound.BLOCK_WOOD_HIT, pitch = 1.3f),
    "cartography_table" to Show(Sound.UI_CARTOGRAPHY_TABLE_TAKE_RESULT, 0.2f),
    "loom" to Show(Sound.UI_LOOM_TAKE_RESULT, 0.2f),
    "composter" to Show(Sound.BLOCK_COMPOSTER_FILL),
    "chest" to Show(Sound.ITEM_BUNDLE_INSERT, 0.4f),
    "barrel" to Show(Sound.ITEM_BUNDLE_INSERT, 0.4f),
    "hay_block" to Show(Sound.BLOCK_GRASS_HIT),
    "cauldron" to null,
    "bookshelf" to null,
    "lectern" to null,
)

/** Who works in one type of building and is at home in another one, if there is one. */
private val elsewhere = mapOf("couriers_hut" to "warehouse")

/** Whose workers have a round of their own. */
private val without = setOf("guard_tower")

/**
 * Who has a job and nothing to do in it stays at his own building: he goes from one workplace to another, looks at it, and now and then is seen at work. Nothing is
 * made, used up, opened or changed by that, and nobody learns anything. Server thread only.
 */
internal class AtWorkplace(private val shared: Shared) : Pastime {
    /** By the id of the building. */
    private val known = HashMap<UUID, Workplace>()

    /** Who has chosen which place. */
    private val taken = HashMap<Body, BlockPosition>()

    override fun hauntOf(who: Colonist, colony: Colony, world: World): Haunt? {
        val workplace = shared.colonies.lifeOf(who).workplace ?: return null
        val all = shared.colonies.buildingsOf(colony)
        val own = all.find { it.id == workplace }?.takeUnless { it.type in without } ?: return null
        fun away(it: Building) = it.corner.run { (x - own.corner.x).toLong() * (x - own.corner.x) + (z - own.corner.z).toLong() * (z - own.corner.z) }
        val other = elsewhere[own.type]?.let { type -> all.filter { it.type == type && it.isInUse && it.corner.world == own.corner.world }.minByOrNull(::away) }
        val building = other ?: own
        val design = homeDesignOf(building) ?: building.design ?: return null
        if (building.corner.world != world.key.toString() || !world.hasLoaded(building.site, design)) return null
        return known[building.id]?.takeIf { it.building.isAtPlaceOf(building) && it.design === design } ?: Workplace(building, design).also {
            known.keys.retainAll(shared.colonies.all().flatMap(shared.colonies::buildingsOf).mapTo(HashSet()) { one -> one.id })
            known[building.id] = it
        }
    }

    private inner class Workplace(val building: Building, val design: Blueprint) : Haunt {
        override val area: Area = listOf(Cell(0, 0, 0), Cell(design.width - 1, 0, design.depth - 1)).map(building.site::at).let { (one, two) ->
            Area(minOf(one.x, two.x) - AROUND..maxOf(one.x, two.x) + AROUND, one.y, minOf(one.z, two.z) - AROUND..maxOf(one.z, two.z) + AROUND)
        }

        /** What he carries about only as its picture, and no tool that his work has laid aside. */
        override fun toolOf(who: Colonist): ItemStack? =
            shared.running.firstNotNullOfOrNull { it.workOf(who) }?.takeIf { it.kind != null }?.tool?.takeIf { it.isUsable }?.clone()

        override fun next(body: Body, world: World, inOpen: Boolean): Spot? {
            leaves(body)
            val sights = sightsOf(design)
            repeat(TRIES) {
                // Without anything to go to he goes about inside.
                val sight = if (sights.isEmpty() || Random.nextInt(minOf(sights.size + 1, ALL)) == 0) null else sights.random()
                if (sight == null && (inOpen || sights.isNotEmpty() && Random.nextBoolean())) return null
                if (sight != null && !isThere(world, sight)) return@repeat
                val places = shared.entrances.quietPlacesAt(world, sight, building, body, inOpen).filter { it !in taken.values }
                // The best ones are before it, and the others far to the side.
                val place = (if (sight == null) places.firstOrNull() else places.take(BEST).toList().randomOrNull()) ?: return@repeat
                taken.keys.removeIf { it.location == null }
                taken[body] = place
                val middle = Location(world, place.x + 0.5, place.y.toDouble(), place.z + 0.5)
                val block = sight?.let { design.parts[it]?.block }
                // Over a fence, and not at it.
                val at = sight?.let(building.site::at)?.let { Location(world, it.x + 0.5, it.y + if (block == null || block in shows) 0.5 else 1.0, it.z + 0.5) }
                return Spot(middle, at, block?.let(shows::get)?.let(::actOf))
            }
            return null
        }

        /** A player may have taken it away. */
        private fun isThere(world: World, sight: Cell): Boolean {
            val part = design.parts[sight] ?: return true
            val block = world.blockAt(building.site.at(sight)).type.key.key
            return block == part.block || block in part.alsoFine
        }

        override fun isNeeded(spot: Spot, body: Body) = shared.entrances.isTaken(spot.place, body)

        override fun leaves(body: Body) {
            taken.remove(body)
        }
    }

    private fun actOf(show: Show) = Spot.Act { at ->
        show.sound?.let { at.world.playSound(at, it, show.loud, show.pitch) }
        show.dust?.let { at.world.spawnParticle(it, at.clone().add(0.0, 0.6, 0.0), 3, 0.15, 0.05, 0.15, 0.0) }
    }

    companion object {
        // In blocks.
        private const val AROUND = 3

        private const val TRIES = 4

        /** One of so many walks leads to no workplace, but about inside or around the building. More often where there is only one or two. */
        private const val ALL = 4
        private const val BEST = 3
        private const val YARD = 4

        private val sights = IdentityHashMap<Blueprint, List<Cell>>()

        /** What he goes to: the blocks that [shows] has, and what he sees of a pen or a field from outside, over the fence. Worked out once for each design. */
        fun sightsOf(design: Blueprint): List<Cell> = sights.getOrPut(design) {
            val rooms = Rooms.of(design)
            val yard = rooms.yard?.cells.orEmpty()
            val inside = yard.filter { rooms.placesAt(it).any { place -> place !in yard && !rooms.isWay(place) } }
            val fences = design.parts.filterValues { it.block.endsWith("_fence") || it.block.endsWith("_wall") }.keys
                .filter { fence -> Side.entries.any { fence + Cell(it.dx, 0, it.dz) in yard } && rooms.placesAt(fence).any { it !in yard && !rooms.isWay(it) } }
            val blocks = design.parts.filterValues { it.block in shows }.keys.filter { rooms.placesAt(it).isNotEmpty() }
            // A yard is large, and it counts for no more than all the rest.
            blocks + (inside + fences).shuffled(Random(0)).take(maxOf(blocks.size, YARD))
        }
    }
}
