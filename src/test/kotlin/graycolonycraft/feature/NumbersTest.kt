package graycolonycraft.feature

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.Cell
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Side
import graycolonycraft.building.Site
import graycolonycraft.building.Stores
import graycolonycraft.building.Styles
import graycolonycraft.building.designs.MINE_SHAFT
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import java.time.Instant
import java.util.UUID

/** How many buildings of a type a colony may have, and that each has a worker of its own. */
class NumbersTest {
    private lateinit var server: ServerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private val home = Colony(UUID.randomUUID(), UUID.randomUUID(), "Alpha", BlockPosition("minecraft:world", 0, 70, 0), 1, Instant.EPOCH)
    private val storage = MemoryStorage(home)

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
    }

    @AfterEach
    fun stop() = MockBukkit.unmock()

    private fun building(type: String, x: Int, style: String = "standard") =
        Building(UUID.randomUUID(), home.id, type, 1, BlockPosition("minecraft:world", x, 70, 10), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH, style)

    private fun service() = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)

    @ParameterizedTest
    @CsvSource("farm, 8, Farm", "lumberjacks_hut, 4, Lumberjack's Hut", "mine, 4, Mine")
    fun `up to so many of them, and small farms do not count`(type: String, most: Int, title: String) {
        val world = server.addSimpleWorld("world")
        repeat(most - 1) { storage.buildings += building(type, it) }
        if (type == "farm") repeat(3) { storage.buildings += building(type, 20 + it, Styles.SMALL) }
        val site = Site(BlockPosition(world.key.toString(), 40, 70, 40), Look.SOUTH)
        fun refusal(service: ColonyService): String {
            val builds = Builds(plugin, service, { 6000 }, Stores(service)) { _, _, _ -> InstantBuilder }
            return builds.refusal(world, site, Blueprints.all.getValue(type), home).orEmpty().also { service.close() }
        }
        assertFalse("already has" in refusal(service()))
        storage.buildings += building(type, most)
        assertEquals("Your colony already has $most of the $title. There can be no more.", refusal(service()))
    }

    @Test
    fun `each has a worker of its own`() {
        val types = listOf("farm", "farm", "mine", "mine", "lumberjacks_hut", "lumberjacks_hut")
        storage.buildings += types.mapIndexed { i, type -> building(type, i) }
        val people = (1..7).map { Colonist(UUID.randomUUID(), home.id, "Name$it", Instant.ofEpochMilli(it.toLong())) }
        storage.colonists += people
        storage.lives[people[0].id] = Life("builder")
        val service = service()
        val workers = service.buildingsOf(home).map { service.workerOf(it)?.id }
        assertEquals(6, workers.filterNotNull().toSet().size)
        assertTrue(people[0].id !in workers)
        service.close()
    }

    /** Two buildings never overlap, so two shafts never meet, with the wall that a miner puts around his. */
    @Test
    fun `the shaft of a mine and its wall are inside its ground`() {
        for (mine in Features.designs.getValue("mine")) {
            val wall = MINE_SHAFT.flatMap { cell -> Side.entries.map { cell + Cell(it.dx, 0, it.dz) } }
            assertTrue((MINE_SHAFT + wall).all { it.x in 0 until mine.width && it.z in 0 until mine.depth }, "${mine.style} ${mine.level}")
        }
    }
}
