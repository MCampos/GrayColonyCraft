package graycolonycraft.repair

import graycolonycraft.feature.Feature
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared

/** The builder mends a damaged building when its owner orders it. The work on it is that of [graycolonycraft.building.Builds]. */
internal object RepairFeature : Feature {
    override fun start(shared: Shared): Running = Repairs(shared)
}
