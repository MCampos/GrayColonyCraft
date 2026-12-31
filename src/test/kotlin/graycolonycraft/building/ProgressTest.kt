package graycolonycraft.building

import graycolonycraft.command.STEP
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Features
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.placing.HALL_MATERIAL
import graycolonycraft.placing.HallTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What others can ask about the buildings that go up, and about their builder. */
internal class ProgressTest : HallTest() {
    private lateinit var shared: Shared
    private val colony get() = colonies.all().single()

    init {
        // Before the plugin is loaded.
        val listens = object : Feature {
            override fun start(shared: Shared): Running? {
                this@ProgressTest.shared = shared
                return null
            }
        }
        Features.use(Features.standard + listens)
    }

    @AfterEach
    fun back() = Features.use(Features.standard)

    @Test
    fun `it says how far each building is, in the order in which they are built, and what the owner has to bring`() {
        orderHall()
        orderHut2()
        tick(80)
        assertEquals(listOf("builders_hut", "town_hall"), builds.progress(colony).map { it.building.type })
        supply(hutSpot)
        tick(STEP * 75)
        val (hall) = builds.progress(colony).also { assertEquals(1, it.size) }
        // Its lectern stands already.
        assertEquals(1 to hall.building.blueprint!!.steps.size, hall.done to hall.all)
        val (item, count) = hall.lacks!!
        assertEquals(HALL_MATERIAL.mapKeys { it.key.key.key }[item], count)
        assertTrue(hall.needsOwner)
        val call = builds.callFor(hall)!!
        assertEquals("Put $count ${item.replace('_', ' ')} into the Builder's Hut", call.todo)
        assertEquals("The Town Hall waits: ${hall.waits}.", call.words)
        supplyHall()
        tick(STEP * 20)
        val later = builds.progress(colony).single()
        assertEquals(21, later.done)
        assertNull(later.lacks)
        assertNull(builds.callFor(later))
    }

    @Test
    fun `the builder answers for itself, and nobody else is a builder`() {
        found()
        finishHut()
        val builder = BuilderFeature.start(shared)
        val people = colonies.colonistsOf(colony)
        assertEquals("the builder has nothing to build", builder.workOf(people[0])!!.state)
        assertTrue(people.drop(1).all { builder.workOf(it) == null })
        confirm()
        answer()
        tick(80)
        val waits = builder.workOf(people[0])!!
        assertTrue(waits.state.startsWith("the builder waits: the chest of the Builder's Hut has no "), waits.state)
        assertTrue(waits.needs!!.todo!!.endsWith(" into the Builder's Hut"))
        supplyHall()
        tick(200)
        assertEquals("the builder builds the Town Hall", builder.workOf(people[0])!!.state)
        assertNull(builder.workOf(people[0])!!.needs)
    }
}
