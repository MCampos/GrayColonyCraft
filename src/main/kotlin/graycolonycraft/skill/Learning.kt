package graycolonycraft.skill

import graycolonycraft.building.Blueprint
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.ColonyService
import graycolonycraft.feature.Features
import graycolonycraft.mine.workingLevel
import org.bukkit.Bukkit
import java.util.UUID
import kotlin.random.Random

/**
 * The skills of all colonists of the running server, see [ColonyService.skills]. What is learnt counts at once and is stored within about a minute.
 * [changed] hears of everything that has to be stored. Server thread only.
 */
class Learning internal constructor(private val colonies: ColonyService, known: Map<UUID, Skills>, private val changed: (UUID, Skills) -> Unit) {
    private val all = known.toMutableMap()

    /** By the id of the colonist: what it has got in the last minute for acts with a limit, and in which tick. */
    private val limited = HashMap<UUID, ArrayDeque<Pair<Int, Double>>>()

    /** Hears of what somebody has learnt at work: how it was before, and how it is now. */
    internal var learnt: (who: Colonist, before: Skills, after: Skills) -> Unit = { _, _, _ -> }

    /** Says at each use of a tool whether Unbreaking or the skill saves it, see [toolsLastFor]. */
    internal var chance: Random = Random

    /** Who is not there any more has begun nothing. */
    fun of(who: Colonist): Skills = all[who.id] ?: NOBODY

    /** From 1 to [TOP_LEVEL]. */
    fun levelOf(who: Colonist, skill: Skill): Int = of(who).levelOf(skill)

    /** The higher, the better [who] suits work that asks for these [skills]: the main one decides, and the second one only between equals. */
    internal fun suitOf(who: Colonist, skills: JobSkills): Int = of(who).suitFor(skills)

    /** Who of [people] suits best. Of several alike it is the first, and also when nobody knows what the work asks for. */
    internal fun bestOf(people: List<Colonist>, skills: JobSkills?): Colonist? =
        if (skills == null) people.firstOrNull() else people.maxByOrNull { suitOf(it, skills) }

    /** What the work that [who] has asks for, with a [bow] in the hand or without. Null: it has none. */
    fun neededBy(who: Colonist, bow: Boolean = false): JobSkills? {
        val life = colonies.lifeOf(who)
        return skillsFor(life.job, life.workplace?.let { buildingOf(who, it) }?.type, bow)
    }

    /**
     * [who] has done [act] so many [times], and learns for it in the skills of its job. Call it only for what is really done, see [Act]; while the
     * owner is away nobody works, so nobody learns. Without a job or with an empty stomach nothing happens.
     */
    fun learns(who: Colonist, act: Act, times: Int = 1) {
        val before = all[who.id] ?: return
        val life = colonies.lifeOf(who)
        if (times < 1 || life.food <= 0) return
        val needed = neededBy(who, bow = act == Act.ARROW_HIT) ?: return
        val points = withinLimit(who, act, act.points * times)
        if (points <= 0) return
        val hut = life.workplace?.let { buildingOf(who, it) }?.workingLevel ?: 0
        val faster = fasterWith(hut, homeOf(who)) * fasterWith(before.levelOf(Skill.INTELLIGENCE))
        val after = before.after(points * faster, needed, limitOf(who))
        set(who, after)
        learnt(who, before, after)
    }

    /**
     * The [child] gets so many [points] of [skill] without any work, as at a school. The levels of the building where that is count through [hut], and its home
     * and its Intelligence as they do at work; it gets no further than its home allows. Nothing happens to somebody who is grown up.
     */
    fun teach(child: Colonist, skill: Skill, points: Double, hut: Int = 0) {
        val before = all[child.id] ?: return
        if (points <= 0 || colonies.lifeOf(child).childSince == null) return
        val after = before.taught(skill, points * fasterWith(hut, homeOf(child)) * fasterWith(before.levelOf(Skill.INTELLIGENCE)), limitOf(child))
        set(child, after)
        learnt(child, before, after)
    }

    /** What of these [points] for [act] still counts in this minute, see [Act.most]. */
    private fun withinLimit(who: Colonist, act: Act, points: Double): Double {
        val most = act.most ?: return points
        val now = Bukkit.getCurrentTick()
        val last = limited.getOrPut(who.id, ::ArrayDeque)
        while (last.isNotEmpty() && now - last.first().first >= MINUTE) last.removeFirst()
        val left = minOf(points, most - last.sumOf { it.second })
        // Less than this is only what is lost in adding up.
        if (left < 1e-9) return 0.0
        last += now to left
        return left
    }

    /** Up to this level [who] can learn in its home. */
    fun limitOf(who: Colonist): Int {
        val home = colonies.lifeOf(who).home?.let { buildingOf(who, it) }
        return limitWith(homeOf(who), home?.let { Features.designs[it.type]?.maxOf(Blueprint::level) } ?: 0)
    }

    /** The level of its home, 0: it has none. */
    private fun homeOf(who: Colonist): Int = colonies.lifeOf(who).home?.let { buildingOf(who, it) }?.workingLevel ?: 0

    private fun buildingOf(who: Colonist, id: UUID) = colonies.all().find { it.id == who.colony }?.let(colonies::buildingsOf)?.find { it.id == id }

    /** [who] has these [skills] from now on. */
    internal fun set(who: Colonist, skills: Skills) {
        if (all[who.id] == skills) return
        all[who.id] = skills
        changed(who.id, skills)
    }

    /** [who] is new, and is stored with these [skills] already. */
    internal fun begin(who: Colonist, skills: Skills) {
        all[who.id] = skills
    }

    internal fun forget(who: Colonist) {
        all -= who.id
        limited -= who.id
    }

    private companion object {
        val NOBODY = Skills(emptyMap(), Skill.INTELLIGENCE, Skill.MANA)
    }
}
