package graycolonycraft.skill

import graycolonycraft.building.Job
import graycolonycraft.herd.Kind

/**
 * What a colonist can be good at. The database holds these names: never rename one. A new one needs a step in Migrations.kt, so that an older
 * version refuses the file.
 */
enum class Skill(val title: String) {
    ATHLETICS("Athletics"),
    DEXTERITY("Dexterity"),
    STRENGTH("Strength"),
    AGILITY("Agility"),
    STAMINA("Stamina"),
    MANA("Mana"),
    ADAPTABILITY("Adaptability"),
    FOCUS("Focus"),
    CREATIVITY("Creativity"),
    KNOWLEDGE("Knowledge"),

    /** It stands alone. Who has it learns everything faster. */
    INTELLIGENCE("Intelligence");

    /** It learns a little with this one. */
    val partner: Skill? get() = PAIRS[this]?.first

    /** It forgets a little when this one learns. */
    val opposite: Skill? get() = PAIRS[this]?.second

    private companion object {
        val PAIRS = mapOf(
            ATHLETICS to (STRENGTH to DEXTERITY),
            DEXTERITY to (AGILITY to ATHLETICS),
            STRENGTH to (ATHLETICS to AGILITY),
            AGILITY to (DEXTERITY to STRENGTH),
            STAMINA to (KNOWLEDGE to MANA),
            MANA to (FOCUS to STAMINA),
            ADAPTABILITY to (CREATIVITY to FOCUS),
            FOCUS to (MANA to ADAPTABILITY),
            CREATIVITY to (ADAPTABILITY to KNOWLEDGE),
            KNOWLEDGE to (STAMINA to CREATIVITY),
        )
    }
}

/** What a job asks for: the [main] skill makes its worker faster and decides on the tools, the [second] one helps. */
data class JobSkills(val main: Skill, val second: Skill)

private val BY_JOB = mapOf(
    "builder" to JobSkills(Skill.ADAPTABILITY, Skill.ATHLETICS),
    "lumberjack" to JobSkills(Skill.STRENGTH, Skill.FOCUS),
    "miner" to JobSkills(Skill.STRENGTH, Skill.STAMINA),
    "farmer" to JobSkills(Skill.STAMINA, Skill.ATHLETICS),
    "courier" to JobSkills(Skill.AGILITY, Skill.ADAPTABILITY),
    "fisher" to JobSkills(Skill.FOCUS, Skill.AGILITY),
    "cook" to JobSkills(Skill.ADAPTABILITY, Skill.KNOWLEDGE),
    "sawyer" to JobSkills(Skill.KNOWLEDGE, Skill.DEXTERITY),
    "stonemason" to JobSkills(Skill.CREATIVITY, Skill.DEXTERITY),
    "smelter" to JobSkills(Skill.ATHLETICS, Skill.STRENGTH),
    "blacksmith" to JobSkills(Skill.STRENGTH, Skill.FOCUS),
    "grinder" to JobSkills(Skill.STAMINA, Skill.STRENGTH),
    "gardener" to JobSkills(Skill.STAMINA, Skill.DEXTERITY),
    "teacher" to JobSkills(Skill.KNOWLEDGE, Skill.MANA),
    GUARD to JobSkills(Skill.STRENGTH, Skill.STAMINA),
)

private const val GUARD = "guard"
private val ARCHER = JobSkills(Skill.AGILITY, Skill.STAMINA)

/**
 * What the job with the id [job] asks for in a building of the type [hut]: the herders have one job, and each hut its own skills. With a [bow] in
 * the hand it is another one for a guard. Null: nobody has this job, or this version does not know it.
 */
fun skillsFor(job: String?, hut: String?, bow: Boolean = false): JobSkills? = when {
    job == GUARD && bow -> ARCHER
    job == Job.HERDER.id -> when (hut?.let(Kind::of)) {
        Kind.COWS -> JobSkills(Skill.ATHLETICS, Skill.STAMINA)
        Kind.SHEEP -> JobSkills(Skill.FOCUS, Skill.STRENGTH)
        Kind.CHICKENS -> JobSkills(Skill.ADAPTABILITY, Skill.AGILITY)
        Kind.PIGS -> JobSkills(Skill.STRENGTH, Skill.ATHLETICS)
        null -> null
    }
    else -> BY_JOB[job]
}
