package graycolonycraft.fuel

import graycolonycraft.building.Building
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Settings
import graycolonycraft.colony.StoreResult
import graycolonycraft.feature.Goods
import graycolonycraft.feature.Purpose
import graycolonycraft.lumber.TreeKind
import org.bukkit.Material
import java.util.UUID

/** What a building may burn a fuel for. */
internal enum class Burns { EVERYTHING, ONLY_CHARCOAL, NOTHING }

/**
 * What the owner lets burn in each building of one kind. As long as he has said nothing about a fuel, coal and charcoal burn there for everything and planks and
 * logs as [wood] says, and nothing else does. Only what the game knows is asked for, so what is stored of anything else does no harm. Server thread only.
 */
internal class Fuels(private val colonies: ColonyService, private val wood: Burns) {
    private class Seen(val settings: Map<String, Int>, val on: List<Pair<Fuel, Burns>>)

    /** By the id of the building. Workers ask at each look, and there are hundreds of fuels. */
    private val seen = HashMap<UUID, Seen>()

    private fun atFirst(fuel: Fuel): Burns = if (fuel.type in FIRE) Burns.EVERYTHING else if (fuel.isWood) wood else Burns.NOTHING

    private fun stateOf(settings: Map<String, Int>, fuel: Fuel): Burns = when (settings[nameOf(fuel)]) {
        0 -> Burns.NOTHING
        1 -> Burns.EVERYTHING
        else -> atFirst(fuel)
    }

    fun stateOf(building: Building, fuel: Fuel): Burns = stateOf(colonies.settingsIn(building), fuel)

    private fun on(building: Building): List<Pair<Fuel, Burns>> {
        val settings = colonies.settingsIn(building)
        seen[building.id]?.takeIf { it.settings == settings }?.let { return it.on }
        return Fuel.all.map { it to stateOf(settings, it) }.filter { (_, burns) -> burns != Burns.NOTHING }.also { seen[building.id] = Seen(settings, it) }
    }

    /** Everything that is switched on in [building], for whatever it is. The first is burnt first. */
    fun of(building: Building): List<Fuel> = on(building).map { it.first }

    /** What may burn in [building] to make [product]. */
    fun of(building: Building, product: Material): List<Fuel> =
        on(building).filter { (_, burns) -> burns == Burns.EVERYTHING || product == Material.CHARCOAL }.map { it.first }

    /** What a click makes of [fuel] when it is as [burns]. */
    fun after(fuel: Fuel, burns: Burns): Burns = when (burns) {
        Burns.ONLY_CHARCOAL -> Burns.NOTHING
        Burns.NOTHING -> Burns.EVERYTHING
        Burns.EVERYTHING -> if (atFirst(fuel) == Burns.ONLY_CHARCOAL) Burns.ONLY_CHARCOAL else Burns.NOTHING
    }

    /** It counts at once, and no more when it cannot be stored. */
    fun set(building: Building, fuel: Fuel, burns: Burns, answer: (StoreResult) -> Unit) {
        val value = if (burns == atFirst(fuel)) null else if (burns == Burns.NOTHING) 0 else 1
        colonies.setIn(building, nameOf(fuel), value, answer)
    }

    private fun nameOf(fuel: Fuel) = names.getOrPut(fuel.type) { Settings.BURNS + fuel.type.key }

    companion object {
        private val names = HashMap<Material, String>()

        /** So many saplings of each kind stay for planting. */
        private const val SAPLINGS = 16

        /**
         * How much of another fuel than coal and charcoal who works in [building] may burn: only what nobody in the colony needs or keeps in store, and not the
         * last saplings.
         */
        fun spare(tally: Goods.Tally, building: Building, type: Material): Int =
            maxOf(0, tally.free(building, type, Purpose.SURPLUS) - if (TreeKind.entries.any { it.sapling == type }) SAPLINGS else 0)
    }
}
