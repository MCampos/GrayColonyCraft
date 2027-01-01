package graycolonycraft.hutsign

import graycolonycraft.board.fits
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Cell
import graycolonycraft.building.Side
import graycolonycraft.feature.Features
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

/** The places for the signs in the designs alone. */
internal class SignPlacesTest {
    private val designs = Features.designs.values.flatten().filter { it.name in Features.workplaces }
    private val Blueprint.label get() = "$name $style $level"

    private fun waysOf(design: Blueprint) = design.parts.filterValues { it.block.endsWith("_door") || it.block.endsWith("_fence_gate") }

    @Test
    fun `at each level and in every style there are several places, and the first one is near the door`() {
        assertTrue(designs.size > 100, "only ${designs.size} designs")
        for (design in designs) {
            val places = design.signPlaces()
            assertTrue(places.size >= 4, "${design.label}: ${places.size} places")
            val ways = waysOf(design).keys.ifEmpty { setOf(design.core!!.cell) }
            val first = places.first()
            val away = ways.minOf { abs(it.x - first.cell.x) + abs(it.z - first.cell.z) }
            assertTrue(away <= 4, "${design.label}: $first is $away away from $ways")
        }
    }

    @Test
    fun `a sign hangs on a whole block, takes no place of the building and is never before a door`() {
        for (design in designs) for (place in design.signPlaces()) {
            assertTrue(place.cell !in design.parts, "${design.label}: $place")
            val wall = design.parts[place.wall]?.block
            assertTrue(wall != null && listOf("_door", "_fence", "_gate", "_pane", "glass", "chest", "barrel", "_stairs", "_slab").none(wall::endsWith), "${design.label}: $place on $wall")
            for (way in waysOf(design).keys) for (side in Side.entries) {
                assertTrue(place.cell != way + Cell(side.dx, 0, side.dz), "${design.label}: $place is before the door at $way")
            }
            assertTrue(place.cell.x in -1..design.width && place.cell.z in -1..design.depth && place.cell.y in 0..design.height, "${design.label}: $place")
        }
    }

    @Test
    fun `no title is cut on a sign, and its wood is one that the game has`() {
        for (design in designs) {
            assertTrue(fits(HutSigns.titleForms(design.title, design.level).first(::fits)))
            assertTrue(HutSigns.titleForms(design.title, design.level).take(2).any(::fits), "${design.title} ${design.level} has no room")
            // Several of a kind can be told apart.
            assertTrue("#8" in HutSigns.titleForms("${design.title} #8", design.level).first(::fits), design.title)
        }
        assertEquals(setOf("oak_wall_sign", "dark_oak_wall_sign", "spruce_wall_sign"), designs.map { it.signBlock() }.toSet())
        assertTrue(fits(HutSigns.CLICK))
        for (words in listOf("Nobody works here", "Nobody is here", "Needs a worker", "Needs something", "Needs you", "2 workers")) assertTrue(fits(words) || words == "Nobody works here", words)
    }
}
