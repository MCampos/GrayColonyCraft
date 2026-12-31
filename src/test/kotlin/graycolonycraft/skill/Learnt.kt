package graycolonycraft.skill

import graycolonycraft.colony.Colonist
import graycolonycraft.colony.ColonyService
import graycolonycraft.mine.workingLevel
import org.junit.jupiter.api.Assertions.assertEquals

/** What [who] learns from here on: it begins with nothing, and has no home. */
internal class Learnt(private val service: ColonyService, private val who: Colonist, bow: Boolean = false) {
    private val needed = service.skills.neededBy(who, bow)!!
    private val nothing = Skills(emptyMap(), Skill.INTELLIGENCE, Skill.INTELLIGENCE)

    /** What the main skill gets for one point: a little more when it is the partner of the second one. */
    private val forOne = nothing.after(1.0, needed, TOP_LEVEL).points.getValue(needed.main)

    init {
        service.skills.set(who, nothing)
    }

    /** In the points of [Act]: without what its hut and its Intelligence add. */
    val points: Double
        get() {
            val life = service.lifeOf(who)
            val hut = service.all().flatMap(service::buildingsOf).find { it.id == life.workplace }?.workingLevel ?: 0
            return (service.skills.of(who).points[needed.main] ?: 0.0) / (forOne * fasterWith(hut, 0) * fasterWith(1))
        }

    fun assertIs(expected: Double) = assertEquals(expected, points, 1e-6)
}
