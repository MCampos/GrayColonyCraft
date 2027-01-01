package graycolonycraft.building

import graycolonycraft.building.designs.styledLevelsOf
import graycolonycraft.colony.Colonist
import graycolonycraft.feature.Call
import graycolonycraft.feature.Carried
import graycolonycraft.feature.CoreRecipe
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.WorkNow
import org.bukkit.Tag
import org.bukkit.inventory.RecipeChoice

/** The Town Hall and the builder. What the builder does is in [Builds] and [WalkingBuilder]. */
internal object BuilderFeature : Feature {
    override val designs = listOf(Blueprints.HUT, Blueprints.TOWN_HALL, Blueprints.BUILDERS_HUT) +
        listOf(Blueprints.TOWN_HALL, Blueprints.BUILDERS_HUT).flatMap { styledLevelsOf(it.name) }
    override val workplaces = listOf(Workplace(Blueprints.BUILDERS_HUT.name, Job.BUILDER))

    override fun recipes() = listOf(Blueprints.BUILDERS_HUT, Blueprints.TOWN_HALL).map { CoreRecipe(it, RecipeChoice.MaterialChoice(Tag.PLANKS)) }

    /** It only answers: the work itself begins with [Builds.resume]. */
    override fun start(shared: Shared): Running = object : Running {
        override fun carriedBy(who: Colonist): Carried? {
            val colony = shared.colonies.all().find { it.id == who.colony } ?: return null
            if (shared.colonies.jobsOf(colony).find { it.first.id == who.id }?.second != Job.BUILDER) return null
            val world = shared.plugin.server.worlds.find { it.key.toString() == colony.centre.world } ?: return null
            // All buildings of the colony have the same builder.
            return shared.colonies.buildingsOf(colony).firstOrNull()?.let { shared.builds.handsAt(world, it.site) }?.let(::Carried)
        }

        override fun workOf(who: Colonist): WorkNow? {
            if (shared.colonies.lifeOf(who).job != Job.BUILDER.id) return null
            val colony = shared.colonies.all().find { it.id == who.colony } ?: return null
            val now = shared.builds.progress(colony).firstOrNull() ?: return WorkNow(shared.builds.bringsBack(colony) ?: "the builder has nothing to build")
            // Its own reasons begin with it already, as in "the builder sleeps".
            val waits = now.waits?.let { if (it.startsWith("the builder ")) it else "the builder waits: $it" }
            return WorkNow(waits ?: now.doing?.let { "the builder $it" } ?: "the builder builds the ${shared.builds.title(now.building)}", needs = shared.builds.callFor(now))
        }
    }
}

/** What the owner has to do so that the building of [now] goes on. Null: nothing. */
internal fun Builds.callFor(now: Progress): Call? {
    val waits = now.waits?.takeIf { now.needsOwner } ?: return null
    val words = "The ${title(now.building)} waits: $waits."
    val (item, count) = now.lacks ?: return Call("Builder: needs you", words)
    val name = item.replace('_', ' ')
    return Call("Builder: no $name", words, "Put $count $name into the ${Blueprints.BUILDERS_HUT.title}")
}
