package graycolonycraft.skill

import graycolonycraft.colony.Colonist
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.building
import graycolonycraft.colony.colony
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.logging.Logger

/** Who suits what, and which exchange is worth it. */
internal class TradesTest {
    private val home = colony()
    private val people = Colonist.firstOf(home)
    private val service = ColonyService(MemoryStorage(home).also { it.colonists += people }, Runnable::run, Logger.getAnonymousLogger().apply { useParentHandlers = false })
    private val skills = service.skills
    private val farmer = people[0]
    private val miner = people[1]
    private val idle = people[2]
    private val farm = Held(building(home, "farm"), farmer, skillsFor("farmer", "farm")!!)
    private val mine = Held(building(home, "mine"), miner, skillsFor("miner", "mine")!!)

    @AfterEach
    fun stop() = service.close()

    private fun give(who: Colonist, vararg levels: Pair<Skill, Int>) =
        skills.set(who, Skills(levels.associate { (skill, level) -> skill to pointsAt(level) }, Skill.MANA, Skill.CREATIVITY))

    private fun best(vararg free: Colonist) = skills.bestExchange(listOf(farm, mine), free.toList())?.let { listOf(it.who, it.to, it.from) }

    @Test
    fun `each level begins at its points`() {
        assertEquals(1, levelAt(0.0))
        for (level in 2..TOP_LEVEL) assertEquals(listOf(level - 1, level, level), listOf(-1e-6, 0.0, 1e-6).map { levelAt(pointsAt(level) + it) })
        assertEquals(TOP_LEVEL, levelAt(1e12))
    }

    @Test
    fun `the stars go by the main skill`() {
        val rows = listOf(1 to 1, 7 to 1, 8 to 2, 19 to 2, 20 to 3, 34 to 3, 35 to 4, 49 to 4, 50 to 5, 99 to 5)
        for ((level, stars) in rows) assertEquals("★".repeat(stars) + "☆".repeat(5 - stars), starsFor(level), "level $level")
    }

    @Test
    fun `every workplace has a trade with a title of its own`() {
        val titles = allTrades().map { it.title }
        assertEquals(titles.toSet().size, titles.size)
        assertEquals(listOf("Shepherd"), tradesAt("shepherds_hut").map { it.title })
        assertEquals(emptyList<Trade>(), tradesAt("residence"))
    }

    @Test
    fun `the main skill decides, then the second one, then who came first`() {
        val work = JobSkills(Skill.STRENGTH, Skill.FOCUS)
        assertEquals(farmer, skills.bestOf(people, work))
        give(idle, Skill.FOCUS to 5)
        assertEquals(idle, skills.bestOf(people, work))
        give(miner, Skill.STRENGTH to 2)
        assertEquals(miner, skills.bestOf(people, work))
        assertEquals(farmer, skills.bestOf(people, null))
        assertNull(skills.bestOf(emptyList(), work))
    }

    @Test
    fun `an exchange has to be worth it for both posts together, and to make neither worse`() {
        assertNull(best(idle))
        give(farmer, Skill.STRENGTH to 6, Skill.STAMINA to 2)
        give(miner, Skill.STRENGTH to 1, Skill.STAMINA to 6)
        assertNull(best(idle), "9 levels")
        give(miner, Skill.STRENGTH to 1, Skill.STAMINA to 7)
        assertEquals(listOf(miner, farm, mine), best(idle), "10 levels, half of them each")
        give(farmer, Skill.STRENGTH to 60, Skill.STAMINA to 8)
        assertNull(best(idle), "the Farm would get somebody worse")
        give(idle, Skill.STAMINA to 18)
        assertEquals(listOf(idle, farm, null), best(idle))
        assertNull(best())
    }
}
