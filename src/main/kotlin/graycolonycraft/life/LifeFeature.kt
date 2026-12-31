package graycolonycraft.life

import graycolonycraft.feature.Feature
import graycolonycraft.feature.Shared

/** Colonists can be hurt, heal, run away and die, and they hurt nobody but foes. */
internal object LifeFeature : Feature {
    override fun start(shared: Shared): Mortals {
        shared.plugin.server.pluginManager.registerEvents(Restraint(shared.people, shared.leaves), shared.plugin)
        return Mortals(shared)
    }
}
