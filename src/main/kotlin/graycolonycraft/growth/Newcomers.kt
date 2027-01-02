package graycolonycraft.growth

import graycolonycraft.building.Building
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.StoreResult
import graycolonycraft.home.HomeFeature
import graycolonycraft.home.bedsOf
import graycolonycraft.home.homeDesignOf
import graycolonycraft.skill.Skills
import java.util.UUID

/** However many beds there are. */
internal const val MOST_COLONISTS = 40

/**
 * The only way into a colony that stands. It keeps the limit: whoever joins is let in one after the other, so that two at the same moment
 * cannot both take the last place. Server thread only.
 */
internal class Newcomers(private val colonies: ColonyService) {
    /** By the id of the colony: somebody is on the way to the storage. */
    private val joining = mutableSetOf<UUID>()

    /** As many as there are beds, but never less than a new colony has. */
    fun limitOf(colony: Colony): Int = colonies.bedsOf(colony).all.coerceIn(Colonist.FIRST, MOST_COLONISTS)

    fun isBusy(colony: Colony): Boolean = colony.id in joining

    fun hasRoom(colony: Colony): Boolean = colonies.colonistsOf(colony).size < limitOf(colony)

    /** Whether there is a bed that nobody needs, and room. */
    fun hasBed(colony: Colony): Boolean = hasRoom(colony) && colonies.bedsOf(colony).free > 0

    /** Of whom a child would be, and the id of the home where it would live with them; null: they live apart, and it is given a home as everybody is. */
    class Family(val parents: List<Colonist>, val home: UUID?)

    /** Two grown people of a home with a free bed. When there is none with two: two of the colony, or as many as there are. */
    fun familyIn(colony: Colony): Family {
        val people = colonies.colonistsOf(colony)
        val grown = people.filter { colonies.lifeOf(it).childSince == null }
        fun List<Colonist>.at(home: UUID) = filter { colonies.lifeOf(it).home == home }
        val home = colonies.buildingsOf(colony).filter { it.type == HomeFeature.RESIDENCE }.filter { home ->
            val beds = homeDesignOf(home)?.let(::bedsOf)?.size ?: 0
            beds > people.at(home.id).size && grown.at(home.id).size >= PARENTS
        }.randomOrNull()?.id
        return Family((if (home == null) grown else grown.at(home)).shuffled().take(PARENTS), home)
    }

    /**
     * One more for [colony]. False, and nothing happens, when it is full or somebody else is joining just now. Otherwise [answer] runs on the
     * server thread, with null when nobody has come. [failed], [skills], [home] and [waitedAt] as in [ColonyService.settle].
     */
    fun join(
        colony: Colony,
        child: Boolean,
        failed: (StoreResult) -> Unit = {},
        skills: Skills = Skills.ofSomebody(),
        home: UUID? = null,
        waitedAt: Building? = null,
        answer: (Colonist?) -> Unit,
    ): Boolean {
        if (isBusy(colony) || !hasRoom(colony)) return false
        joining += colony.id
        colonies.settle(colony, child, failed, skills, home, waitedAt) { new ->
            joining -= colony.id
            answer(new)
        }
        return true
    }

    private companion object {
        const val PARENTS = 2
    }
}
