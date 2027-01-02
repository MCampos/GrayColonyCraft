package graycolonycraft.move

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.counted
import graycolonycraft.building.some
import graycolonycraft.feature.Features
import graycolonycraft.home.bedsOf
import graycolonycraft.mine.workingLevel
import graycolonycraft.warehouse.WAREHOUSE

/** What the owner reads and can choose before his yes to a move. [upTo]: to which level the building can go up again by itself afterwards. Null: there is nothing to choose. */
internal class MoveOffer(val lines: List<String>, val upTo: Int?)

/** So many stacks go into one chest or barrel. */
private const val SLOTS = 27

/** As in "level 4, 16 chests with room for 432 stacks, 2 workers". */
internal fun roomOf(design: Blueprint): String {
    val boxes = design.parts.values.filter { it.block == "chest" || it.block == "barrel" }
    val (halves, whole) = boxes.partition { it.block == "chest" && it.states["type"].let { type -> type == "left" || type == "right" } }
    val (chests, barrels) = whole.partition { it.block == "chest" }
    val doubles = halves.size / 2
    val parts = listOfNotNull(
        doubles.takeIf { it > 0 }?.let { some(it, "double chest") },
        chests.size.takeIf { it > 0 }?.let { counted(it, "chest") },
        barrels.size.takeIf { it > 0 }?.let { counted(it, "barrel") },
    )
    val room = if (parts.isEmpty()) null else "${parts.joinToString(" and ")} with room for ${boxes.size * SLOTS} stacks"
    val beds = bedsOf(design).size.takeIf { it > 0 }?.let { counted(it, "bed") }
    val workers = Features.workplaces[design.name]?.workers?.invoke(design.level)?.let { some(it, "worker") }
    return listOfNotNull("level ${design.level}", room, beds, workers).joinToString()
}

/** Whether it has to reach its old level before it takes over: who works there could not go on below that. */
internal fun risesFirst(type: String) = type in Features.workplaces && type != WAREHOUSE

/** To which level a building that is at [level] may go up in the [style] of its new place. */
internal fun levelIn(type: String, style: String, level: Int): Int = (level downTo 1).first { it == 1 || Blueprints.of(type, it, style) != null }

/** What the new place of [moving] is when it takes over, beside what the building is today. [design] is what goes up there, and [level] what it may reach again. */
internal fun offerOf(moving: Building, design: Blueprint, level: Int = moving.workingLevel): MoveOffer {
    val today = Blueprints.of(moving.type, moving.workingLevel, moving.style)
    val upTo = levelIn(moving.type, design.style, level)
    val first = risesFirst(moving.type) && upTo > 1
    val then = when {
        first -> "The builder takes it up to level $upTo before it takes over."
        upTo > 1 -> "It takes over as soon as all your things and people fit, so it may stay at level 1."
        else -> null
    }
    val lines = listOfNotNull(
        today?.let { "Today: ${roomOf(it)}." },
        "New place: ${roomOf(design)}.",
        then,
    )
    return MoveOffer(lines, upTo.takeIf { it > 1 && !first })
}
