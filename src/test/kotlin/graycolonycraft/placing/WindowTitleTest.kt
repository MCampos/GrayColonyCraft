package graycolonycraft.placing

import graycolonycraft.board.rightNow
import graycolonycraft.board.widthOf
import graycolonycraft.building.Job
import graycolonycraft.colony.Colonist
import graycolonycraft.feature.Features
import graycolonycraft.work.WHO_WORKS_WHERE
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The words of the menus alone. */
internal class WindowTitleTest {
    private val buildings = Features.designs.values.flatten().map { it.title }.distinct()

    @Test
    fun `the title of every window fits, also with the longest name of a building`() {
        assertTrue("Lumberjack's Hut" in buildings && "Blacksmith's Hut" in buildings && "Town Hall" in buildings, "$buildings")
        // With as many of them as a colony can have.
        val withBuilding = (buildings + buildings.map { "$it #8" }).flatMap { listOf(it, workerTitle(it), recipesTitle(it), materialTitle(it), useUpTitle(it), kindsTitle(it)) }
        assertTrue((buildings.map { "$it #8" }).all { "#8" in materialTitle(it) })
        assertEquals("Mine #2: recipes", recipesTitle("Mine #2"))
        val fixed = listOf(
            WHO_WORKS_WHERE, "A traveler", "Animals", "Building style", "Food", "Guards", "Mine tunnels", "People", "Repairs", "Requests", "Upgrades",
        )
        // The names of players have at most 16 letters.
        val colonies = listOf("Colony of ${"W".repeat(16)}")
        val people = Colonist.NAMES.flatMap { listOf(it, "$it carries") }
        for (title in withBuilding + fixed + colonies + people) assertTrue(widthOf(title) <= TITLE_PIXELS, "$title: ${widthOf(title)}")
    }

    @Test
    fun `what somebody does now is a whole sentence`() {
        val cook = Job("cook", "Cook", "Cook ", Material.BREAD)
        assertEquals("Right now Ada waits: there is nothing to cook", rightNow("Ada", cook, "the cook waits: there is nothing to cook"))
        assertEquals("Right now Ada lights a fire", rightNow("Ada", cook, "the cook lights a fire"))
        assertEquals("Right now: nobody works here", rightNow("Ada", cook, "nobody works here"))
    }
}
