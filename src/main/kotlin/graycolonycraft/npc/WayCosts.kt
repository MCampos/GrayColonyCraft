package graycolonycraft.npc

import org.bukkit.Location

/**
 * What the game's pathfinder reckons for each block of a way, by the kind of ground. Neither Paper nor the API of Citizens has a word for it, so
 * [walkers], what all walkers of Citizens are, is asked by reflection. It throws when anything is not as expected.
 */
internal class WayCosts(walkers: Class<*>) {
    private val setter = walkers.methods.single { it.name == "setPathfindingMalus" && it.parameterCount == 2 }
    private val navigation = walkers.getMethod("getNavigation")
    private val floats = navigation.returnType.getMethod("setCanFloat", Boolean::class.java)
    private val kinds = setter.parameterTypes[0].enumConstants.associateBy { (it as Enum<*>).name }

    init {
        val unknown = (of(NEVER, leaves = false).keys - kinds.keys)
        require(unknown.isEmpty()) { "the pathfinder does not know $unknown" }
    }

    /** For the next way of [walker]; see [of]. In water it leads along the surface, for they swim. */
    fun set(walker: Any, water: Float, leaves: Boolean) {
        of(water, leaves).forEach { (kind, cost) -> setter.invoke(walker, kinds.getValue(kind), cost) }
        floats.invoke(navigation.invoke(walker), true)
    }

    companion object {
        /** No way leads there. */
        const val NEVER = -1f

        /** A way round that is so many blocks longer is as good. */
        const val HARM = 16f
        const val BESIDE = 8f

        /** [water]: what each block of it costs. [leaves]: it stands in what hurts, and has to get out of it. */
        fun of(water: Float, leaves: Boolean): Map<String, Float> {
            val harm = if (leaves) HARM else NEVER
            return mapOf(
                // Also magma, lit campfires and the block above them.
                "FIRE" to harm,
                // Also when it stands in something else: who is in lava is put out of it, and does not walk.
                "LAVA" to NEVER,
                // Cactus and sweet berries.
                "DAMAGING" to harm,
                "POWDER_SNOW" to harm,
                "ON_TOP_OF_POWDER_SNOW" to harm,
                // A wither rose or pointed dripstone, and all around them: the game does not tell the two apart.
                "DAMAGE_CAUTIOUS" to harm,
                "FIRE_IN_NEIGHBOR" to BESIDE,
                "DAMAGING_IN_NEIGHBOR" to BESIDE,
                "WATER" to water,
                // The bank is as good as any ground.
                "WATER_BORDER" to 0f,
            )
        }
    }
}

/** Whether a body is on its way out of what hurts it. Whoever else sends it somewhere meanwhile has to wait, for that way is a strict one. */
internal class Escape {
    private var leaves = false

    fun begin() {
        leaves = true
    }

    /** It is asked to walk somewhere else: true when it goes on out of it first. */
    fun goesOn(isHurt: Boolean, walking: Boolean): Boolean {
        leaves = leaves && isHurt && walking
        return leaves
    }
}

/** What water costs on the next walk of a body: less when the last walk to about the same place has not come there, and for who flees. */
internal class Wading {
    private var goal: Location? = null
    private var failed = false

    /** It has not got there last time, and tries it again. */
    val isCareful: Boolean get() = failed

    /** It is [here] and sets off to [place]. While it is still [walking] somewhere, nothing has failed. */
    fun next(here: Location, place: Location, walking: Boolean, flees: Boolean): Float {
        val last = goal
        if (!walking) failed = last != null && !last.isWithin(NEAR, here) && last.isWithin(SAME, place)
        goal = place.clone()
        return if (flees || failed) CHEAP else DEAR
    }

    /** Who has not got there in a hurry, because of a door or a corner, tries it again at the usual pace. */
    fun paceOf(hurry: Float): Float = if (failed) 1f else hurry

    /** Its last walk leads to about [place] already, and it is not to stop [here]. */
    fun leadsTo(place: Location, here: Location): Boolean = goal?.isWithin(SAME, place) == true && !here.isWithin(HERE, place)

    private fun Location.isWithin(blocks: Double, other: Location) = world == other.world && distance(other) <= blocks

    /** It was put somewhere, or only strolls. */
    fun forget() {
        goal = null
        failed = false
    }

    companion object {
        /** A way ends up to one block short. */
        private const val NEAR = 2.0

        /** A foe that it goes after has moved a little since. For any other place the dry way is tried first. */
        private const val SAME = 5.0
        private const val HERE = 1.0

        /**
         * In blocks of a dry way that would be about as good. The pathfinder looks at a certain number of blocks at most, and the dearer the water is, the more of
         * them are on land: so behind wide water it finds a place only when water is cheaper. The cheap one is the game's own.
         */
        const val DEAR = 40f
        const val CHEAP = 8f
    }
}
