package graycolonycraft.request

import graycolonycraft.feature.Feature
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared

/** What is missing in a colony, in the menu of the Town Hall. */
internal object RequestFeature : Feature {
    override fun start(shared: Shared): Running = Requests(shared)
}
