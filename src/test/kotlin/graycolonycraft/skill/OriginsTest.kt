package graycolonycraft.skill

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

internal class OriginsTest {
    private fun goodAt(one: Skill, two: Skill) = Skills(Skill.entries.associateWith { pointsAt(5) } + mapOf(one to pointsAt(30), two to pointsAt(20)), Skill.MANA, Skill.FOCUS)
    private val father = goodAt(Skill.STAMINA, Skill.ATHLETICS)
    private val mother = goodAt(Skill.STRENGTH, Skill.FOCUS)

    private fun Skills.sum() = Skill.entries.sumOf(::levelOf)

    private fun show(title: String, all: List<Skills>) {
        println("$title, ${all.size} of them: mean, least, most")
        for (skill in Skill.entries) all.map { it.levelOf(skill) }.let { println("  %-13s %5.1f %3d %3d".format(java.util.Locale.ROOT, skill.title, it.average(), it.min(), it.max())) }
        all.map { one -> Skill.entries.maxOf(one::levelOf) }.let { println("  %-13s %5.1f %3d %3d".format(java.util.Locale.ROOT, "best skill", it.average(), it.min(), it.max())) }
    }

    @Test
    fun `a child is best at what its parents are good at, and no two are the same`() {
        val random = Random(1)
        val all = List(1000) { Skills.ofChild(listOf(father, mother), random) }
        show("Children of Stamina, Athletics and Strength, Focus", all)
        fun mean(skill: Skill) = all.map { it.levelOf(skill) }.average()
        val theirs = setOf(Skill.STAMINA, Skill.ATHLETICS, Skill.STRENGTH, Skill.FOCUS)
        assertTrue(theirs.minOf(::mean) > (Skill.entries - theirs).maxOf(::mean) + 4)
        assertEquals(1000, all.toSet().size)
        for (one in all) {
            assertTrue(one.sum() in 11 + 25..99 + 49)
            assertTrue(Skill.entries.all { one.levelOf(it) in 1..9 + 49 })
            assertNotEquals(one.gift, one.weakness)
            assertNull(one.hadWork)
        }
    }

    @Test
    fun `with one parent it takes after that one, and without any it can be good at everything`() {
        val random = Random(2)
        val ofOne = List(1000) { Skills.ofChild(listOf(father), random) }
        assertTrue(ofOne.map { it.levelOf(Skill.STAMINA) }.average() > ofOne.map { it.levelOf(Skill.STRENGTH) }.average() + 8)
        val ofNobody = List(1000) { Skills.ofChild(emptyList(), random) }
        show("Children without parents", ofNobody)
        for (skill in Skill.entries) assertEquals(5 + 37 / 11.0, ofNobody.map { it.levelOf(skill) }.average(), 0.5, skill.title)
    }

    @Test
    fun `travelers are better with a higher Town Hall, and most want bread`() {
        val random = Random(3)
        val means = (1..5).map { hall ->
            val all = List(1000) { Traveler.comingTo(hall, random) }
            show("Travelers to a Town Hall of level $hall", all.map { it.skills })
            println("  " + Price.entries.joinToString { price -> "${price.count} ${price.item}: %.1f%%".format(java.util.Locale.ROOT, all.count { it.price == price } / 10.0) })
            assertTrue(all.count { it.price == Price.BREAD } > 500, "level $hall")
            for (one in all) {
                val best = Skill.entries.maxOf(one.skills::levelOf)
                assertEquals(if (best < 15) Price.BREAD else if (best < 20) Price.IRON else if (best < 25) Price.GOLD else Price.MUCH_GOLD, one.price)
            }
            if (hall == 5) assertEquals(Price.entries.toSet(), all.map { it.price }.toSet())
            all.map { it.skills.sum() }.average()
        }
        assertEquals(means.sorted(), means)
    }

    @Test
    fun `the same number is the same traveler, and any number is somebody`() {
        for (number in listOf(0, -1, 7, Int.MIN_VALUE, Int.MAX_VALUE, 12345)) {
            assertEquals(Traveler(number).run { skills to price }, Traveler(number).run { skills to price })
        }
    }

    @Test
    fun `what travelers are best at is the main skill of a trade`() {
        assertTrue(allTrades().map { it.skills.main }.containsAll(Traveler.MAINS))
    }

    @Test
    fun `a lesson goes up to the limit and never takes anything away`() {
        val one = Skills(mapOf(Skill.INTELLIGENCE to pointsAt(5), Skill.FOCUS to pointsAt(30)), Skill.MANA, Skill.STAMINA)
        assertEquals(pointsAt(5) + 10, one.taught(Skill.INTELLIGENCE, 10.0, 20).points.getValue(Skill.INTELLIGENCE), 1e-9)
        assertEquals(10 * GIFT, one.taught(Skill.MANA, 10.0, 20).points.getValue(Skill.MANA), 1e-9)
        assertEquals(20, one.taught(Skill.INTELLIGENCE, 1e6, 20).levelOf(Skill.INTELLIGENCE))
        assertEquals(30, one.taught(Skill.FOCUS, 10.0, 20).levelOf(Skill.FOCUS))
    }
}
