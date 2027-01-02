package graycolonycraft.skill

import org.bukkit.Material

// Every number of the skills is in this file.

/** The levels go from 1 to this. */
const val TOP_LEVEL = 99

/**
 * Something done, for which its worker learns; so many [points] each time. They are set so that steady work at the usual speed gives about 2 in a
 * minute, whatever the job is; behind each stands how often it is done in a minute. It counts when it is done: not when it is refused, undone or in
 * vain, and never for waiting. A new act goes in here, with its points. Some give no more than [most] points in a minute, all of these together: the ones
 * that come many at once, and those of which somebody could arrange as many as he likes.
 */
enum class Act(val points: Double, val most: Double? = null) {
    /** The builder puts a block down, or mends one: about 25. */
    BLOCK_PLACED(0.08),

    /** The builder takes a block of the level below down, which has no place in the next one: about 25. */
    BLOCK_TAKEN_DOWN(0.08),

    /** The builder takes a block of the ground away, or fills a hole: about 60. */
    GROUND_MOVED(0.03),

    /** About 27, with the ways and the saplings. */
    LOG_FELLED(0.07),

    /** The miner takes a block out of the rock: about 40, with the ways and what he builds in. */
    BLOCK_MINED(0.05),

    /** The miner finds something in the rock around when there is nothing left to dig: about 11. */
    ROCK_SEARCHED(0.18),

    // A farmer waits for his crops. In a minute of a whole day there are about 5 tended, and 3 sown and harvested.
    CROP_TENDED(0.12),
    CROP_PLANTED(0.15),
    CROP_HARVESTED(0.3),

    /** Whatever was on the hook, when it is kept: about 2.6. */
    FISH_CAUGHT(0.75),

    /** The courier has put a stack, or what there was of it, where it belongs: about 4. At a large hut he carries 45 at once. */
    STACK_DELIVERED(0.5, most = 3.0),

    /** One step at the table of a trade, however many pieces come out of it: about 12. */
    PIECE_MADE(0.17),

    /** One step at the grindstone of a Crusher, however many pieces come out of it: about 6. */
    STONE_CRUSHED(0.3),

    /** The gardener has taken bone meal out of a composter: from about 16 a day at level 1 to 80 at level 5. */
    BONE_MEAL_MADE(0.4, most = 3.0),

    /** A piece that the smelter has taken out of an oven: from 6 at level 1, with one oven, to about 45 at level 5, with five. */
    PIECE_SMELTED(0.1, most = 3.0),

    /**
     * The cook has made a dish, or taken a piece out of an oven. He makes no more than is eaten, for ten people about one in two minutes. Eight, what one
     * coal cooks, count in full when they come out together; of a larger batch only as many.
     */
    MEAL_COOKED(1.5, most = 12.0),

    // A herder waits for his animals. At a hut of level 3 there are in a minute about one fed, half a one slaughtered, and a few shorn.
    ANIMAL_FED(1.5),
    ANIMAL_SLAUGHTERED(1.0),
    ANIMAL_SHORN(0.2),

    /** A teacher has taught for a third of a minute, however many children were there. */
    LESSON_GIVEN(0.67, most = 3.0),

    /** A blow of a guard that has hurt a foe. There are many in a fight, and none on most days. A spawner of monsters is no school. */
    BLOW(0.5, most = 4.0),

    /** An arrow of a guard that has hurt a foe. This one is for Agility, the blow for Strength. */
    ARROW_HIT(0.7, most = 4.0),
}

/** So long is the minute of [Act.most], in ticks. */
internal const val MINUTE = 20 * 60

/** What goes from one level [n] to the next. */
private fun stepFrom(n: Int): Double = 1 + 5.0 * n + 0.005 * n * n * n

/** By the level: the points at which it begins. */
private val BEGINS = DoubleArray(TOP_LEVEL + 1).also { for (level in 2..TOP_LEVEL) it[level] = it[level - 1] + stepFrom(level - 1) }

/** The points at which [level] begins. */
fun pointsAt(level: Int): Double = BEGINS[level.coerceIn(1, TOP_LEVEL)]

/** The level of who has so many [points]. */
fun levelAt(points: Double): Int = BEGINS.binarySearch(points, 1, TOP_LEVEL + 1).let { if (it >= 0) it else -it - 2 }.coerceAtLeast(1)

/** Of what the main skill learns the others get so much, and the opposite ones lose it. */
internal const val FOR_SECOND = 0.5
internal const val BESIDE_MAIN = 0.1
internal const val BESIDE_SECOND = 0.05

/** The gift of somebody learns so much faster, and his weakness so much slower. */
internal const val GIFT = 1.5
internal const val WEAKNESS = 0.75

/** One learns so much faster at a hut and with a home of these levels; 0 is none. */
internal fun fasterWith(hut: Int, home: Int): Double = 1 + (hut + home) / 10.0

/** One learns so much faster with this level of Intelligence. */
internal fun fasterWith(intelligence: Int): Double = 1 + intelligence / 100.0

/** Up to this level one can learn with a home of the level [home], of which there are [levels]; 0 is no home. */
fun limitWith(home: Int, levels: Int): Int = if (home > 0 && home >= levels) TOP_LEVEL else minOf(TOP_LEVEL, (home + 1) * 10)

/** So good are new people, in each skill. */
internal val NEW_PEOPLE = 1..9

/** A child begins as new people do, and has so many levels more, spread over its skills one by one. */
internal val CHILD_MORE = 25..49

/** So many of these go to what its parents are good at: to one of the two best skills of one of them. The others go anywhere. */
internal const val FROM_PARENTS = 0.7

/** A traveler begins as new people do too, and has more levels: so many at most, with a Town Hall of this level. Few have many of them. */
internal fun travelerMore(hall: Int): Int = 8 + 8 * hall

/** So many of these go to the skill that a traveler is best at, and to the second one. The others go anywhere. */
internal const val TO_MAIN = 0.5
internal const val TO_SECOND = 0.25

/** Whoever had a job before there were skills begins with these levels in its two skills, and with the last one in the main skill when it works with netherite. */
internal const val OLD_HAND_MAIN = 20
internal const val OLD_HAND_SECOND = 10
internal const val OLD_HAND_NETHERITE = 35

/** From each of these levels in the main skill on somebody has one star more for a trade. */
private val STARS = listOf(1, 8, 20, 35, 50)

/** How well a trade suits who has [level] in its main skill, as in "★★★☆☆". */
fun starsFor(level: Int): String = STARS.count { level >= it }.let { "★".repeat(it) + "☆".repeat(STARS.size - it) }

/** Below this level in the main skill of a trade somebody has only one star, and the owner is warned before he sends him there. */
internal val BEGINNER = STARS[1]

/** An exchange is proposed when the main skills of those at work are higher by so many levels after it. */
internal const val CLEARLY = 10

/** What tools and armour are made of, and from which level in the main skill on somebody may use them. Everything else is for everybody. */
private val EQUIPMENT = listOf("iron" to 8, "diamond" to 20, "netherite" to 35)

/** From this level on somebody may use [item], a tool or a piece of armour. */
internal fun levelFor(item: Material): Int = EQUIPMENT.find { (of, _) -> item.key.key.startsWith("${of}_") }?.second ?: 1

/** All that [level] allows is allowed at this one too, which is the lowest such. So two who may use the same have the same one. */
internal fun tierOf(level: Int): Int = EQUIPMENT.lastOrNull { level >= it.second }?.second ?: 1

/** What [bestMaterialAt] says when it is none of [EQUIPMENT]. */
internal const val SIMPLE = "simple"

/** The best material that somebody may use at [level]. Null: there is no better one. */
internal fun bestMaterialAt(level: Int): String? = if (level >= EQUIPMENT.last().second) null else EQUIPMENT.lastOrNull { level >= it.second }?.first ?: SIMPLE

/** The next better material than those that [level] allows, and from which level on. Null: there is none. */
internal fun nextMaterialAfter(level: Int): Pair<String, Int>? = EQUIPMENT.find { it.second > level }

/** From 4 at level 1 to 100 at level 99, faster at first. */
private fun percentAt(level: Int): Double = (level + 1).let { 2.0 * it - (it / 10.0) * (it / 10.0) }

/** So fast works who has [level] in the skill that counts: from 1.04 to 2. */
fun workFactorAt(level: Int): Double = 1 + percentAt(level) / 100

/** So fast walks a courier who has [level] in his main skill, instead of working faster: up to 1.3. */
fun walkFactorAt(level: Int): Double = 1 + 0.3 * percentAt(level) / 100

/** A tool lasts so many times as long for who has [level] in the main skill of his work: 1 % longer for each level, and at level 1 as long as for anybody. */
fun lastingFactorAt(level: Int): Double = if (level <= 1) 1.0 else 1 + level / 100.0

/** Nobody works faster than so many times the usual speed, whatever comes together: each step is work for the server. */
internal const val FASTEST = 2.5
