package graycolonycraft.food

import graycolonycraft.colony.Life
import graycolonycraft.skill.FASTEST

/** Something that makes a colonist happier, or less happy when [points] is below 0. */
internal class Reason(val points: Int, val what: String)

private const val HAPPY = 10.0

/** Only who has had something sweet gets happier than [HAPPY], up to here. */
private const val HAPPIEST = 12.0
private const val MIDDLE = 5

/** Who is hungry works at so much of its speed. */
private const val SLOWER = 0.7

/** A home always has a bed for whoever lives there, so the two are one reason. */
internal fun reasonsOf(life: Life): List<Reason> = listOfNotNull(
    when {
        life.food <= 0 -> Reason(-5, "nothing to eat for days")
        isHungry(life) -> Reason(-2, "hungry")
        else -> Reason(2, "enough to eat")
    },
    if (life.home != null) Reason(2, "a home with a bed") else Reason(-2, "no home and no bed"),
    if (life.job != null || life.childSince != null) Reason(1, "something to do") else Reason(-1, "no job"),
    if (Kind.SWEETS in kindsIn(life)) Reason(2, "something sweet") else null,
)

/** Where the happiness of [life] goes as long as nothing changes. */
internal fun aimOf(life: Life): Double = (MIDDLE + reasonsOf(life).sumOf { it.points }).toDouble().coerceIn(0.0, HAPPIEST)

/** The happiness of [life] after one more step of [by] towards its aim. */
internal fun happinessAfter(life: Life, by: Double): Double = life.happiness + (aimOf(life) - life.happiness).coerceIn(-by, by)

/** The best that [life] can be now, for the owner: after sweets it comes down slowly. */
internal fun topOf(life: Life): Double = if (Kind.SWEETS in kindsIn(life) || life.happiness > HAPPY) HAPPIEST else HAPPY

/** From 0.75 to 1.25 by happiness, to 1.35 with sweets; faster by what it has eaten, and slower when hungry. By its [skill] so many times as fast, and never above [FASTEST]. */
internal fun speedOf(life: Life, skill: Double = 1.0): Double =
    minOf(FASTEST, (0.75 + life.happiness.coerceIn(0.0, HAPPIEST) / 20) * (1 + fasterBy(life)) * (if (isHungry(life)) SLOWER else 1.0) * skill)
