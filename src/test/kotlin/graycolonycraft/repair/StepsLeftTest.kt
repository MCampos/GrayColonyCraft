package graycolonycraft.repair

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Step
import graycolonycraft.building.Stores
import graycolonycraft.building.blockAt
import graycolonycraft.building.stands
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.feature.Features
import graycolonycraft.feature.Shared
import graycolonycraft.npc.Population
import org.bukkit.Location
import org.bukkit.Material
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import kotlin.random.Random

/** What the builder still has to do, and that everybody who deals with material goes by the same number. */
internal class StepsLeftTest {
    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var shared: Shared
    private lateinit var home: Colony
    private val storage = MemoryStorage()

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        server.scheduler.cancelTasks(plugin)
        world = object : WorldMock(Material.GRASS_BLOCK, 69) {
            override fun save() = Unit
        }
        server.addWorld(world)
        for (x in -4..4) for (z in -4..4) world.loadChunk(x, z)
        val player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 5.5)
        home = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", at(0, 8), 1, Instant.EPOCH)
        storage.stored += home
    }

    @AfterEach
    fun stop() {
        try {
            if (::service.isInitialized) service.close()
        } finally {
            MockBukkit.unmock()
        }
    }

    private fun at(x: Int, z: Int) = BlockPosition(world.key.toString(), x, 70, z)

    private fun building(type: String, x: Int, z: Int, state: BuildingState, level: Int = 1) =
        Building(UUID.randomUUID(), home.id, type, level, at(x, z), Look.SOUTH, state, Instant.EPOCH.plusMillis(storage.buildings.size.toLong()))

    private fun begin(vararg buildings: Building) {
        storage.buildings += buildings
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        val people = Population(plugin, service, { emptyList() }) { _, _, _ -> null }
        val stores = Stores(service)
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }, stores) { _, _, _ -> InstantBuilder }, stores, people, { emptyList() }) { _, _ -> }
    }

    private fun put(building: Building, step: Step) = step.parts.forEach { (cell, part) ->
        world.blockAt(building.site.at(cell)).type = Material.matchMaterial(part.block)!!
    }

    @Test
    fun `for constructions and upgrades every design gets the same answer as before, whatever stands in the way`() {
        begin()
        val random = Random(51)
        var others = 0
        for (design in Features.designs.values.flatten()) {
            val building = Building(UUID.randomUUID(), home.id, design.name, design.level, at(20, 0), Look.SOUTH, BuildingState.UNDER_CONSTRUCTION, Instant.EPOCH, design.style)
            for (step in design.steps) when (random.nextInt(4)) {
                0, 1 -> put(building, step)
                2 -> step.parts.keys.forEach { world.blockAt(building.site.at(it)).type = Material.AIR }
                else -> step.parts.keys.forEach { world.blockAt(building.site.at(it)).type = Material.BOOKSHELF }.also { others++ }
            }
            // As it was before there were repairs.
            val before = design.steps.filter { it !== design.core && !world.stands(building.site, it) }.map { it.item }
            assertEquals(before, shared.builds.missingItems(world, building), "${design.name} ${design.level} ${design.style}")
            assertEquals(before.groupingBy { it }.eachCount(), shared.builds.needs(world, building)!!.associate { it.item to it.needed })
        }
        assertTrue(others > 1000)
    }

    @Test
    fun `a repair in land that is not loaded holds nothing back, a construction there all of it`() {
        val hut = building(Blueprints.BUILDERS_HUT.name, 0, 30, BuildingState.FINISHED)
        val hall = building(Blueprints.TOWN_HALL.name, 3000, 0, BuildingState.UNDER_REPAIR)
        begin(hut, hall)
        hut.blueprint!!.steps.forEach { put(hut, it) }
        shared.stores.ofColony(world, home)!!.put(Material.GLASS, 3)
        assertEquals(3, shared.goods.spare(world, hut)[Material.GLASS])
        assertEquals(emptyList<String>(), shared.wanted.toMake(home).map { it.item })
        var isStored = false
        service.replace(hall.copy(state = BuildingState.UNDER_CONSTRUCTION)) { isStored = true }
        for (i in 1..500) if (!isStored) {
            Thread.sleep(10)
            server.scheduler.performTicks(1)
        }
        assertTrue(isStored)
        assertEquals(null, shared.goods.spare(world, hut)[Material.GLASS])
        assertFalse(world.isChunkLoaded(3000 shr 4, 0))
    }

    @Test
    fun `courier, builder, page and makers name the same number when the owner has put something into a gap`() {
        val hut = building(Blueprints.BUILDERS_HUT.name, 0, 30, BuildingState.FINISHED)
        val hall = building(Blueprints.TOWN_HALL.name, 20, 0, BuildingState.UNDER_REPAIR)
        begin(hut, hall)
        for (one in listOf(hut, hall)) one.blueprint!!.steps.forEach { put(one, it) }
        val glass = hall.blueprint!!.steps.filter { it.item == "glass" }.take(4).map { world.blockAt(hall.site.at(it.cell)) }
        glass.forEach { it.type = Material.AIR }
        glass[0].type = Material.BOOKSHELF
        val three = listOf("glass" to 3)
        assertEquals(three, shared.goods.orders(world, home).single().map { it.item to it.count }, "courier")
        assertEquals(three, shared.builds.needs(world, hall)!!.map { it.item to it.missing }, "page")
        assertEquals(three, shared.wanted.missing(home).requests.map { it.item to it.count }, "requests")
        assertEquals(three, shared.wanted.toMake(home).map { it.item to it.count }, "makers")
        shared.stores.ofColony(world, home)!!.put(Material.GLASS, 5)
        assertEquals(2, shared.goods.spare(world, hut)[Material.GLASS], "what the hut gives away")
        shared.stores.ofColony(world, home)!!.take("glass", 5)
        shared.builds.resume()
        server.scheduler.performTicks(60)
        assertEquals(three.single(), shared.builds.progress(home).single().lacks, "builder")
    }
}
