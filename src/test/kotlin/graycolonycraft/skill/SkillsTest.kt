package graycolonycraft.skill

import graycolonycraft.building.Job
import graycolonycraft.feature.Features
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class SkillsTest {
    private val miner = JobSkills(Skill.STRENGTH, Skill.STAMINA)

    /** All skills at [level], with a gift and a weakness that no test here learns by chance. */
    private fun somebody(level: Int, gift: Skill = Skill.INTELLIGENCE, weakness: Skill = Skill.CREATIVITY) =
        Skills(Skill.entries.associateWith { pointsAt(level) }, gift, weakness)

    private fun Skills.gained(before: Skills) = Skill.entries.associateWith { points.getValue(it) - before.points.getValue(it) }.filterValues { it != 0.0 }

    @Test
    fun `the way from one level to the next gets longer, up to the last`() {
        assertEquals(0.0, pointsAt(1))
        assertEquals(6.005, pointsAt(2), 1e-9)
        for (level in 1..<TOP_LEVEL) assertEquals(1 + 5.0 * level + 0.005 * level * level * level, pointsAt(level + 1) - pointsAt(level), 1e-6)
        // At 2 points in a minute: hours.
        for ((level, hours) in listOf(8 to 1.3, 20 to 9.6, 50 to 114.0, 99 to 1184.0)) assertEquals(hours, pointsAt(level) / 120, hours / 20, "$level")
    }

    @Test
    fun `a level begins at its points, and there is none beyond the last`() {
        for (level in 1..TOP_LEVEL) assertEquals(level, levelAt(pointsAt(level)))
        for (level in 2..TOP_LEVEL) assertEquals(level - 1, levelAt(pointsAt(level) - 0.001))
        assertEquals(1, levelAt(-5.0))
        assertEquals(TOP_LEVEL, levelAt(1e12))
    }

    @Test
    fun `ten skills have a partner and an opposite, each for each other, and one stands alone`() {
        for (skill in Skill.entries - Skill.INTELLIGENCE) {
            assertNotEquals(skill.partner, skill.opposite)
            assertEquals(skill, skill.opposite!!.opposite, "$skill")
        }
        assertEquals(10, Skill.entries.mapNotNull { it.partner }.toSet().size)
        assertNull(Skill.INTELLIGENCE.partner ?: Skill.INTELLIGENCE.opposite)
        assertTrue(Skill.entries.none { it.partner == Skill.INTELLIGENCE || it.opposite == Skill.INTELLIGENCE })
    }

    @Test
    fun `every job at every workplace has its two skills`() {
        for (place in Features.workplaces.values) {
            val skills = checkNotNull(skillsFor(place.job.id, place.type)) { "${place.job.id} in ${place.type}" }
            assertNotEquals(skills.main, skills.second)
        }
        assertEquals(4, Features.workplaces.values.filter { it.job == Job.HERDER }.map { skillsFor(it.job.id, it.type) }.toSet().size)
        assertEquals(Skill.STRENGTH to Skill.AGILITY, skillsFor("guard", "guard_tower")!!.main to skillsFor("guard", "guard_tower", bow = true)!!.main)
        assertNull(skillsFor(null, "mine") ?: skillsFor("baker", "bakery") ?: skillsFor("herder", null))
    }

    @Test
    fun `the main skill learns all, the second half, their partners a little, and their opposites forget a little`() {
        val before = somebody(20)
        val gained = before.after(10.0, miner, limit = 99).gained(before)
        val expected = mapOf(
            Skill.STRENGTH to 10.0, Skill.STAMINA to 5.0, Skill.ATHLETICS to 1.0, Skill.KNOWLEDGE to 0.5, Skill.AGILITY to -1.0, Skill.MANA to -0.5,
        )
        assertEquals(expected.keys, gained.keys)
        expected.forEach { (skill, points) -> assertEquals(points, gained.getValue(skill), 1e-6, "$skill") }
    }

    @Test
    fun `a gift learns faster and a weakness slower`() {
        val before = somebody(20, gift = Skill.STRENGTH, weakness = Skill.STAMINA)
        val gained = before.after(10.0, miner, limit = 99).gained(before)
        assertEquals(15.0, gained.getValue(Skill.STRENGTH), 1e-6)
        assertEquals(3.75, gained.getValue(Skill.STAMINA), 1e-6)
    }

    @Test
    fun `nothing goes beyond the limit, who is there keeps what he has, and then nothing is forgotten for it either`() {
        val near = somebody(29).after(1e6, miner, limit = 30)
        assertEquals(30, near.levelOf(Skill.STRENGTH))
        assertEquals(pointsAt(30), near.points.getValue(Skill.STRENGTH))
        val above = somebody(35)
        assertEquals(above, above.after(50.0, miner, limit = 30))
        assertEquals(TOP_LEVEL, somebody(98).after(1e9, miner, limit = 99).levelOf(Skill.STRENGTH))
    }

    @Test
    fun `nothing is forgotten below nothing`() {
        assertEquals(0.0, somebody(1).after(1000.0, miner, limit = 99).points.getValue(Skill.AGILITY))
    }

    @Test
    fun `the home sets the limit, and one of the last level none`() {
        assertEquals(listOf(10, 20, 30, 40, 50, 99), (0..5).map { limitWith(it, 5) })
        assertEquals(10, limitWith(0, 0))
    }

    @Test
    fun `huts, homes and Intelligence make it faster to learn`() {
        assertEquals(1.6, fasterWith(hut = 3, home = 3), 1e-9)
        assertEquals(1.0, fasterWith(hut = 0, home = 0), 1e-9)
        assertEquals(1.2, fasterWith(intelligence = 20), 1e-9)
    }

    @Test
    fun `nobody works slower than without a level, and the last one is twice as fast`() {
        for ((level, factor) in listOf(1 to 1.04, 10 to 1.21, 20 to 1.38, 50 to 1.76, 99 to 2.0)) assertEquals(factor, workFactorAt(level), 0.005, "$level")
        for (level in 1..<TOP_LEVEL) assertTrue(workFactorAt(level) < workFactorAt(level + 1))
        assertEquals(1.3, walkFactorAt(99), 1e-9)
    }

    @Test
    fun `tools last longer with each level, and at the first one as long as ever`() {
        for ((level, factor) in listOf(1 to 1.0, 20 to 1.2, 50 to 1.5, 99 to 1.99)) assertEquals(factor, lastingFactorAt(level), 1e-9, "$level")
        for (level in 1..<TOP_LEVEL) assertTrue(lastingFactorAt(level) < lastingFactorAt(level + 1))
    }

    @Test
    fun `new people begin low, each with one gift and another weakness`() {
        val all = List(300) { Skills.ofSomebody(Random(it)) }
        for (one in all) {
            assertEquals(Skill.entries.toSet(), one.points.keys)
            assertTrue(Skill.entries.all { one.levelOf(it) in 1..9 })
            assertNotEquals(one.gift, one.weakness)
            assertNull(one.hadWork)
        }
        assertEquals((1..9).toSet(), all.map { it.levelOf(Skill.FOCUS) }.toSet())
        assertEquals(Skill.entries.toSet(), all.map { it.gift }.toSet())
    }

    @Test
    fun `who had work before begins better in its trade only`() {
        val farmer = Skills.ofOldHand("farmer", "farm", hadWork = "x", random = Random(1))
        assertEquals(20 to 10, farmer.levelOf(Skill.STAMINA) to farmer.levelOf(Skill.ATHLETICS))
        assertTrue((Skill.entries - Skill.STAMINA - Skill.ATHLETICS).all { farmer.levelOf(it) in 1..9 })
        assertEquals("x", farmer.hadWork)
        val guard = Skills.ofOldHand("guard", "guard_tower", hadWork = "x")
        assertEquals(listOf(20, 20, 10), listOf(Skill.STRENGTH, Skill.AGILITY, Skill.STAMINA).map(guard::levelOf))
        assertTrue(Skill.entries.all { Skills.ofOldHand("baker", "bakery", hadWork = "x").levelOf(it) in 1..9 })
    }
}
