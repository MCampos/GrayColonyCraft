package graycolonycraft.feature

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.board.Diary
import graycolonycraft.board.Topics
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Stores
import graycolonycraft.building.blockAt
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.npc.Population
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Container
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID

/** A workplace without a colonist says so, and asks for nothing: no tool, no fuel, no seeds. Of every kind of worker. */
internal class NobodyTest {
    /** Stands where it is. */
    private class StillBody(private val at: Location) : Body {
        override val location get() = at.clone()
        override val walking = false
        override fun walkTo(place: Location, slowly: Boolean) = Unit
        override fun putAt(place: Location) = Unit
        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit
        override fun remove() = Unit
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var shared: Shared
    private lateinit var running: Running
    private lateinit var colony: Colony
    private lateinit var place: Building
    private val storage = MemoryStorage()

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        // Its own crews know nothing of the building here.
        server.scheduler.cancelTasks(plugin)
        world = object : WorldMock(Material.GRASS_BLOCK, 69) {
            override fun save() = Unit
            override fun getHumidity(x: Int, y: Int, z: Int) = 0.4
        }
        server.addWorld(world)
        for (x in -4..4) for (z in -4..4) world.loadChunk(x, z)
        world.time = 1000
        val player = server.addPlayer()
        player.location = Location(world, 5.5, 70.0, -8.5)
        colony = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", BlockPosition(world.key.toString(), 5, 70, -12), 1, Instant.EPOCH)
        storage.stored += colony
    }

    @AfterEach
    fun stop() {
        try {
            if (::service.isInitialized) service.close()
        } finally {
            MockBukkit.unmock()
        }
    }

    /** A builder, who does no other work, and [others]. */
    private fun begin(type: String, others: Int, vararg inside: Material) {
        place = Building(UUID.randomUUID(), colony.id, type, 1, BlockPosition(world.key.toString(), 0, 70, 0), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
        storage.buildings += place
        for ((cell, part) in place.design!!.parts) world.blockAt(place.site.at(cell)).type = Material.matchMaterial(part.block)!!
        val box = world.blockAt(place.site.at(place.design!!.core!!.cell)).getState(false) as Container
        inside.forEach { box.inventory.addItem(ItemStack.of(it, if (it.maxStackSize > 1) 16 else 1)) }
        val all = (0..others).map { Colonist(UUID.randomUUID(), colony.id, "Name$it", Instant.ofEpochMilli(it.toLong())) }
        storage.colonists += all
        storage.lives[all[0].id] = Life("builder")
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        val people = Population(plugin, service, { emptyList() }) { _, _, at -> StillBody(at) }
        val stores = Stores(service)
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }, stores) { _, _, _ -> InstantBuilder }, stores, people, { listOf(running) }) { _, _ -> }
        running = Features.all.single { feature -> feature.workplaces.any { it.type == type } }.start(shared)!!
        people.start()
        server.scheduler.performTicks(200)
    }

    /** What the board of the colony says under [title], all of it. */
    private fun sign(title: String) =
        Topics(shared).front(colony, world, Diary.of(world, colony.id), 6) { null }.single { it.title == title }.entries.joinToString(" ") { it.words }

    private fun saysNobody(title: String) {
        val job = Features.workplaces.getValue(place.type).job.title.lowercase()
        assertNull(service.workerOf(place))
        assertEquals("the $job waits: $NOBODY", running.stateOf(place))
        assertEquals("Nothing is missing", sign("Missing"))
        assertTrue("Nobody works in the $title" in sign("Attention"), sign("Attention"))
        assertTrue(listOf("Put ", "barrel", "tool").none { it in sign("Attention") }, sign("Attention"))
    }

    @ParameterizedTest
    @CsvSource(
        "fishers_hut, Fisher's Hut, FISHING_ROD", "cookhouse, Cookhouse, BEEF", "guard_tower, Guard Tower, IRON_SWORD",
        "farm, Farm, IRON_HOE", "mine, Mine, IRON_PICKAXE", "lumberjacks_hut, Lumberjack's Hut, IRON_AXE",
        "couriers_hut, Courier's Hut, BREAD",
    )
    fun `without a colonist it says that, with a tool in its barrel`(type: String, title: String, inside: Material) {
        begin(type, 0, inside)
        saysNobody(title)
    }

    /** That of the cook, who needs an oven for it, is in the test of the cook. */
    @ParameterizedTest
    @CsvSource(
        "fishers_hut, Fisher's Hut, fishing rod", "guard_tower, Guard Tower, iron sword",
        "farm, Farm, wheat seeds", "farm, Farm, wooden hoe", "mine, Mine, wooden pickaxe", "lumberjacks_hut, Lumberjack's Hut, wooden axe",
    )
    fun `what its worker has asked for nobody needs once he is gone`(type: String, title: String, asked: String) {
        begin(type, 1)
        assertTrue(asked in sign("Missing"), "${sign("Missing")}, ${running.stateOf(place)}")
        service.lose(service.workerOf(place)!!) {}
        // The answer comes from the thread of the storage.
        repeat(100) {
            if (service.workerOf(place) != null) Thread.sleep(20)
            server.scheduler.performTicks(20)
        }
        saysNobody(title)
    }
}
