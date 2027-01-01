package graycolonycraft.building

import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Colony

/** What the owner reads for [building]: "Sawmill", and where the colony has more than one of them "Sawmill #2", see [ColonyService.numberOf]. */
internal fun ColonyService.titleOf(building: Building): String =
    (Blueprints.all[building.type]?.title ?: building.type) + numberOf(building)?.let { " #$it" }.orEmpty()

/** Whether [colony] has more than one building of this [type], finished or not: then a text must not speak of the only one. */
internal fun ColonyService.hasSeveral(colony: Colony, type: String): Boolean = buildingsOf(colony).count { it.type == type } > 1

private val number = Regex(" #\\d+")

/** [words] as they are while there is one building of each kind. What was told once is no news only because a second building has given the first one its number. */
internal fun withoutNumbers(words: String): String = words.replace(number, "")

/** A title for where there is little room: "Blacksmith #2" for "Blacksmith's Hut #2". */
internal fun shortened(title: String): String = title.replace("'s Hut", "")
