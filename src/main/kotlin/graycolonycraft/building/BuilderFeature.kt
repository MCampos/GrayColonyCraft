package graycolonycraft.building

import graycolonycraft.building.designs.styledLevelsOf
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.feature.Call
import graycolonycraft.feature.Carried
import graycolonycraft.feature.CoreRecipe
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.WorkNow
import graycolonycraft.feature.plainest
import graycolonycraft.skill.anyOf
import graycolonycraft.skill.tierOf
import org.bukkit.Tag
import org.bukkit.inventory.RecipeChoice

/** The Town Hall and the builder. What the builder does is in [Builds] and [WalkingBuilder]. */
internal object BuilderFeature : Feature {
    override val designs = listOf(Blueprints.HUT, Blueprints.TOWN_HALL, Blueprints.BUILDERS_HUT) +
        listOf(Blueprints.TOWN_HALL, Blueprints.BUILDERS_HUT).flatMap { styledLevelsOf(it.name) }
    override val most = mapOf(Blueprints.BUILDERS_HUT.name to 4)
    override val workplaces = listOf(Workplace(Blueprints.BUILDERS_HUT.name, Job.BUILDER))

    override fun recipes() = listOf(Blueprints.BUILDERS_HUT, Blueprints.TOWN_HALL).map { CoreRecipe(it, RecipeChoice.MaterialChoice(Tag.PLANKS)) }

    /** It only answers: the work itself begins with [Builds.resume]. */
    override fun start(shared: Shared): Running = object : Running {
        override fun carriedBy(who: Colonist): Carried? {
            val colony = shared.colonies.all().find { it.id == who.colony } ?: return null
            // Without a building nothing was ever fetched.
            return if (shared.colonies.buildingsOf(colony).isEmpty()) null else shared.builds.handsOf(who)?.let(::Carried)
        }

        override fun requests(colony: Colony): List<Request> = shared.builds.lackingTools(colony).map { (hut, kind, level, why) ->
            Request(plainest(kind), 1, "the ${shared.builds.title(hut)}, to clear the ground. ${anyOf(kind, level)}.$why".removeSuffix("."), hut, kind, level = tierOf(level))
        }

        override fun handsOver(who: Colonist) = shared.builds.handsOver(who)

        override fun workOf(who: Colonist): WorkNow? {
            if (shared.colonies.lifeOf(who).job != Job.BUILDER.id) return null
            val colony = shared.colonies.all().find { it.id == who.colony } ?: return null
            val post = shared.builds.postOf(who) ?: return null
            val now = shared.builds.progress(colony).find { it.post?.id == post.id } ?: return WorkNow(shared.builds.bringsBack(post) ?: "the builder has nothing to build")
            // Its own reasons begin with it already, as in "the builder sleeps".
            val waits = now.waits?.let { if (it.startsWith("the builder ")) it else "the builder waits: $it" }
            return WorkNow(waits ?: now.doing?.let { "the builder $it" } ?: (if (now.building.isRoad) "the builder works at " else "the builder builds ") + shared.builds.named(now.building), needs = shared.builds.callFor(now))
        }
    }
}

/** In [hut] there is no tool of this [kind] that the builder may use, who is at [level]. [why] he does not use those that are there, in whole sentences. */
internal data class LackingTool(val hut: Building, val kind: Tool, val level: Int, val why: String)

/** What the owner has to do so that the building of [now] goes on. Null: nothing. */
internal fun Builds.callFor(now: Progress): Call? {
    val waits = now.waits?.takeIf { now.needsOwner } ?: return null
    val words = "${named(now.building).replaceFirstChar(Char::uppercase)} waits: $waits."
    val (item, count) = now.lacks ?: return Call("Builder: needs you", words)
    return Call("Builder: no ${manyOf(item)}", words, "Put ${counted(count, item)} into the ${Blueprints.BUILDERS_HUT.title}")
}
