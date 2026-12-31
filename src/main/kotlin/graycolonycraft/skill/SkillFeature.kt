package graycolonycraft.skill

import graycolonycraft.building.Building
import graycolonycraft.building.Job
import graycolonycraft.building.Tool
import graycolonycraft.building.hasLoaded
import graycolonycraft.building.worth
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.food.storeOf
import graycolonycraft.guard.Armoury
import graycolonycraft.guard.GuardFeature
import org.bukkit.World
import org.bukkit.inventory.ItemStack

/** What the owner reads of the skills of his colonists. How they learn is in [Learning]. */
internal object SkillFeature : Feature {
    override fun start(shared: Shared): Running = SkillsAtWork(shared)
}

/**
 * How many times faster [who] works for its main skill. Without a job it is 1, and for a courier too: he walks faster instead, see [walkFactorAt].
 */
internal fun Shared.workFactorOf(who: Colonist): Double {
    if (colonies.lifeOf(who).job == COURIER) return 1.0
    return neededNowBy(who)?.let { workFactorAt(colonies.skills.levelOf(who, it.main)) } ?: 1.0
}

/** The same for who takes blocks away. The builder has his second skill for that; all others do everything with their main one. */
internal fun Shared.diggingFactorOf(who: Colonist): Double {
    if (colonies.lifeOf(who).job != Job.BUILDER.id) return workFactorOf(who)
    return neededNowBy(who)?.let { workFactorAt(colonies.skills.levelOf(who, it.second)) } ?: 1.0
}

/** How many times faster [who] walks. Only a courier does, for his main skill. */
internal fun Shared.walkFactorOf(who: Colonist): Double {
    if (colonies.lifeOf(who).job != COURIER) return 1.0
    return neededNowBy(who)?.let { walkFactorAt(colonies.skills.levelOf(who, it.main)) } ?: 1.0
}

/** As [Learning.neededBy], with what a guard has in its hand. */
internal fun Shared.neededNowBy(who: Colonist): JobSkills? {
    val isGuard = colonies.lifeOf(who).job == GuardFeature.GUARD.id
    val bow = isGuard && running.firstNotNullOfOrNull { it.workOf(who) }?.tool?.let { Tool.BOW.all.isTagged(it.type) } == true
    return colonies.skills.neededBy(who, bow)
}

internal const val COURIER = "courier"

private class SkillsAtWork(private val shared: Shared) : Running {
    private val colonies = shared.colonies
    private val armoury = Armoury(shared.stores)

    /** For how many looks something waits to be stored, and how often something had been stored then. */
    private var waited = 0
    private var saved = colonies.skillsSaved

    init {
        shared.plugin.server.scheduler.runTaskTimer(shared.plugin, Runnable(::look), 20L, LOOK_TICKS)
    }

    private fun look() {
        for (colony in colonies.all()) for (who in colonies.colonistsOf(colony)) if (colonies.skills.of(who).hadWork != null) lookAtTool(who, colony)
        save()
    }

    /** What is learnt is stored with the hunger, once a minute. This is for when nobody gets hungrier. */
    private fun save() {
        if (!colonies.hasUnsavedSkills || colonies.skillsSaved != saved) waited = 0
        saved = colonies.skillsSaved
        if (!colonies.hasUnsavedSkills || ++waited < LOOKS) return
        waited = 0
        colonies.saveSkills()
    }

    // ---- Those who worked before there were skills

    /** Once for each, as soon as its hut is loaded: who works with netherite then is good enough for it. */
    private fun lookAtTool(who: Colonist, colony: Colony) {
        val before = colonies.skills.of(who)
        val life = colonies.lifeOf(who)
        val hut = life.workplace?.let { id -> colonies.buildingsOf(colony).find { it.id == id } }
        // It has another place by now, or none: what lies there is not what it had.
        val isElsewhere = before.hadWork != life.workplace?.toString() && before.hadWork != life.job
        val inUse = if (isElsewhere || hut == null) emptyList() else toolsOf(who, colony, hut) ?: return
        val hasNetherite = inUse.any { it.type.key.key.startsWith("netherite_") }
        val main = if (hasNetherite) listOf(false, true).mapNotNull { skillsFor(life.job, hut?.type, bow = it)?.main } else emptyList()
        colonies.skills.set(who, main.fold(before) { skills, skill -> skills.atLeast(skill, OLD_HAND_NETHERITE) }.copy(hadWork = null))
    }

    /** What [who] works with in its [hut], and wears. Null: that cannot be told now. */
    private fun toolsOf(who: Colonist, colony: Colony, hut: Building): List<ItemStack>? {
        val world = shared.plugin.server.worlds.find { it.key.toString() == hut.corner.world } ?: return null
        if (hut.design?.let { world.hasLoaded(hut.site, it) } != true) return null
        if (colonies.lifeOf(who).job == Job.BUILDER.id) return toolsOfBuilder(colony, hut, world)
        val work = shared.running.firstNotNullOfOrNull { it.workOf(who) } ?: return null
        val armour = if (hut.type == GuardFeature.TYPE) armoury.of(world, hut, colonies.workersOf(hut).indexOfFirst { it.id == who.id }).values else emptyList()
        return listOf(work.tool ?: return toFetch(hut, world)?.plus(armour)) + armour
    }

    /** With empty hands, as after its tool has broken: the best one that it finds in its store is what it works with. Null: the store cannot be used now. */
    private fun toFetch(hut: Building, world: World): List<ItemStack>? {
        val store = shared.stores.of(world, hut)?.takeIf { it.whyNot == null } ?: return null
        fun isIts(tool: ItemStack) = hut.type == GuardFeature.TYPE && Tool.SWORD.all.isTagged(tool.type) || shared.running.any { it.keepsTool(hut, tool) }
        return listOfNotNull(Tool.entries.mapNotNull(store::bestTool).filter(::isIts).maxByOrNull { it.worth })
    }

    /** He puts his tool back after each work, and takes the best one again. */
    private fun toolsOfBuilder(colony: Colony, hut: Building, world: World): List<ItemStack>? {
        val store = shared.storeOf(world, colony) ?: return null
        return listOfNotNull(shared.builds.handsAt(world, hut.site)?.tool) + listOf(Tool.PICKAXE, Tool.AXE, Tool.SHOVEL).mapNotNull(store::bestTool)
    }

    // ---- For the owner

    /** Those of its job first. */
    override fun about(colonist: Colonist): List<String> {
        val skills = colonies.skills.of(colonist)
        val needed = shared.neededNowBy(colonist)
        return Skill.entries.sortedBy { if (it == needed?.main) 0 else if (it == needed?.second) 1 else 2 }.map { skill ->
            val notes = listOfNotNull(
                "main skill".takeIf { skill == needed?.main }, "second skill".takeIf { skill == needed?.second },
                "gift".takeIf { skill == skills.gift }, "weakness".takeIf { skill == skills.weakness },
            )
            "${skill.title}: level ${skills.levelOf(skill)}" + if (notes.isEmpty()) "" else " (${notes.joinToString()})"
        }
    }

    private companion object {
        const val LOOK_TICKS = 100L

        /** A little more than a minute. */
        const val LOOKS = 13
    }
}
