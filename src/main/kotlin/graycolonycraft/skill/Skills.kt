package graycolonycraft.skill

import kotlin.random.Random

/**
 * What somebody can, as it is stored: the [points] of each skill, who has none has 0. The [gift] learns faster than the others and the [weakness]
 * slower, for good. [hadWork] is only there for who had work before there were skills, until its tool has been looked at once: the id of its
 * workplace, or of its job.
 */
data class Skills(val points: Map<Skill, Double>, val gift: Skill, val weakness: Skill, val hadWork: String? = null) {
    fun levelOf(skill: Skill): Int = levelAt(points[skill] ?: 0.0)

    /** With [level] in [skill] at least. */
    fun atLeast(skill: Skill, level: Int): Skills = copy(points = points + (skill to maxOf(points[skill] ?: 0.0, pointsAt(level))))

    /** The higher, the better somebody suits work that asks for these [skills]: the main one decides, and the second one only between equals. */
    internal fun suitFor(skills: JobSkills): Int = levelOf(skills.main) * (TOP_LEVEL + 1) + levelOf(skills.second)

    /** So many skills that are higher than the others, the highest first. */
    internal fun best(count: Int): List<Skill> = Skill.entries.sortedByDescending { points[it] ?: 0.0 }.take(count)

    private fun speedOf(skill: Skill) = if (skill == gift) GIFT else if (skill == weakness) WEAKNESS else 1.0

    /** After a lesson in [skill] that is worth so many [points]. It goes up to the level [limit]; who is there already keeps what he has. */
    internal fun taught(skill: Skill, points: Double, limit: Int): Skills {
        val has = this.points[skill] ?: 0.0
        return copy(points = this.points + (skill to maxOf(has, minOf(pointsAt(limit), has + points * speedOf(skill)))))
    }

    /**
     * After something that is worth so many [points] to a worker with these [skills]. Nothing goes beyond the level [limit]; who is there already
     * keeps what he has. An opposite skill only forgets while the other one learns.
     */
    internal fun after(points: Double, skills: JobSkills, limit: Int): Skills {
        val now = this.points.toMutableMap()
        val top = pointsAt(limit)
        fun has(skill: Skill) = now[skill] ?: 0.0
        fun learn(skill: Skill, some: Double): Boolean {
            if (has(skill) >= top) return false
            now[skill] = minOf(top, has(skill) + some * speedOf(skill))
            return true
        }
        fun use(skill: Skill, share: Double, beside: Double) {
            val learns = learn(skill, points * share)
            skill.partner?.let { learn(it, points * beside) }
            if (learns) skill.opposite?.let { now[it] = maxOf(0.0, has(it) - points * beside) }
        }
        use(skills.main, 1.0, BESIDE_MAIN)
        use(skills.second, FOR_SECOND, BESIDE_SECOND)
        return copy(points = now)
    }

    companion object {
        /** Somebody new. */
        fun ofSomebody(random: Random = Random): Skills {
            val (gift, weakness) = Skill.entries.shuffled(random)
            return Skills(Skill.entries.associateWith { pointsAt(NEW_PEOPLE.random(random)) }, gift, weakness)
        }

        /** Somebody who had this [job] in a [hut] before there were skills, see [Skills.hadWork]. */
        internal fun ofOldHand(job: String?, hut: String?, hadWork: String, random: Random = Random): Skills {
            // A guard may have had a sword or a bow.
            val both = listOfNotNull(skillsFor(job, hut), skillsFor(job, hut, bow = true)).distinct()
            val begun = both.fold(ofSomebody(random)) { skills, (main, second) -> skills.atLeast(main, OLD_HAND_MAIN).atLeast(second, OLD_HAND_SECOND) }
            return begun.copy(hadWork = hadWork)
        }
    }
}
