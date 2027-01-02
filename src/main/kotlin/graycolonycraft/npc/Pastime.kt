package graycolonycraft.npc

import graycolonycraft.building.Body
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.inventory.ItemStack

/** Places where colonists spend the time in which they have nothing to do. Who has some adds itself to [Population.pastimes]. Server thread only. */
internal interface Pastime {
    /**
     * Where [who] goes now. Null: it knows nothing for him, and the next one is asked. Every second for each one who is free, so be quick and give the same
     * [Haunt] as long as it is the same place. All of that place must be loaded.
     */
    fun hauntOf(who: Colonist, colony: Colony, world: World): Haunt?
}

/** One such place. Who is there goes from one [Spot] to the next, and now and then somewhere into the open around it. */
internal interface Haunt {
    /** Who is outside of it comes back first. */
    val area: Area

    /** What [who] has in his hand there. It is a picture only. */
    fun toolOf(who: Colonist): ItemStack?

    /** Where [body] goes next: [inOpen] only where no door and no ladder leads to. Null: to some free place of the [area]. */
    fun next(body: Body, world: World, inOpen: Boolean): Spot?

    /** Whether somebody who works needs the place at which [body] is or to which it goes. */
    fun isNeeded(spot: Spot, body: Body): Boolean

    /** [body] does something else now. */
    fun leaves(body: Body) = Unit
}

/** Where somebody stands, and what he does there: nothing that changes anything. He looks at [sight], if there is one, and [act] is for that. */
internal class Spot(val place: Location, val sight: Location? = null, val act: Act? = null) {
    /** He swings his arm, and then it is [seen], with what is heard and what flies about. */
    class Act(val seen: (Location) -> Unit)
}

/** Blocks from [xs] and [zs] on the ground, which is about as high as [y]. */
internal class Area(val xs: IntRange, val y: Int, val zs: IntRange) {
    fun isFar(here: Location) = here.x < xs.first - MARGIN || here.x > xs.last + MARGIN || here.z < zs.first - MARGIN || here.z > zs.last + MARGIN

    private companion object {
        const val MARGIN = 2
    }
}
