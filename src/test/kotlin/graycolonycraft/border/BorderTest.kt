package graycolonycraft.border

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Builds
import graycolonycraft.building.BuildingItem
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Stores
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.LandChunk
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.WonLand
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.npc.Population
import graycolonycraft.placing.SeeingPlayer
import graycolonycraft.placing.SeeingWorld
import graycolonycraft.placing.ShownBlock
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.entity.BlockDisplay
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID

/** The top block of the ground in a [SeeingWorld]. */
private const val GROUND = 4

/** The border of a colony with its centre in chunk 5, 5: from block 0 to 175 along x and z. */
class BorderTest {
    private lateinit var server: ServerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var service: ColonyService
    private lateinit var borders: Borders
    private val storage = MemoryStorage()

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        server.scheduler.cancelTasks(plugin)
        world = SeeingWorld(server).also(server::addWorld)
        for (x in -6..16) for (z in -6..16) world.loadChunk(x, z)
        player = SeeingPlayer(server, "Owner").also(server::addPlayer)
        player.goTo(88, 5)
    }

    private fun begin() {
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        val people = Population(plugin, service) { _, _, _ -> null }
        val builds = Builds(plugin, service, { 6000 }) { _, _, _ -> InstantBuilder }
        borders = Borders(Shared(plugin, service, builds, Stores(service), people, { emptyList<Running>() }) { _, _ -> })
    }

    @AfterEach
    fun stop() {
        try {
            if (::service.isInitialized) service.close()
        } finally {
            MockBukkit.unmock()
        }
    }

    private fun colony(owner: UUID, chunkX: Int = 5, chunkZ: Int = 5) =
        Colony(UUID.randomUUID(), owner, "Colony $chunkX $chunkZ", BlockPosition(world.key.toString(), chunkX * 16 + 8, GROUND + 1, chunkZ * 16 + 8), 1, Instant.EPOCH)
            .also { storage.stored += it }

    private fun PlayerMock.goTo(x: Int, z: Int, to: WorldMock = this@BorderTest.world) {
        location = Location(to, x + 0.5, GROUND + 1.0, z + 0.5)
    }

    private fun ticks(count: Long) = server.scheduler.performTicks(count)
    private fun bars(): List<BlockDisplay> = server.worlds.flatMap { it.entities }.filterIsInstance<BlockDisplay>()
    private fun BlockDisplay.size() = transformation.scale
    private fun BlockDisplay.isPost() = size().y == 16f
    private fun BlockDisplay.isLine() = size().y < 0.2f

    /** The blocks that the line lies on, with the height of the block under it. */
    private fun line(): Map<Pair<Int, Int>, Int> = bars().filter { it.isLine() }.flatMap { bar ->
        val long = maxOf(bar.size().x, bar.size().z).toInt()
        (0 until long).map { i ->
            val x = bar.location.blockX + if (bar.size().x > bar.size().z) i else 0
            val z = bar.location.blockZ + if (bar.size().z > bar.size().x) i else 0
            (x to z) to bar.location.blockY - 1
        }
    }.toMap()

    @Test
    fun `it is seen near the player only, along the edge, by nobody else, and is never saved`() {
        colony(player.uniqueId)
        SeeingPlayer(server, "Other").also(server::addPlayer).goTo(88, 5)
        begin()
        ticks(40)
        assertEquals(0, bars().size)
        assertTrue(borders.toggle(player))
        val line = line()
        assertEquals(setOf(0), line.keys.map { it.second }.toSet())
        // Every block within 48 of him, in whole chunks, and none far away.
        assertTrue(line.keys.containsAll((88 - 47..88 + 47).map { it to 0 }))
        assertTrue(line.keys.all { it.first in 88 - 64..88 + 64 })
        assertEquals(setOf(GROUND), line.values.toSet())
        for (bar in bars()) {
            assertEquals(setOf(player.uniqueId), (bar as ShownBlock).seenBy)
            assertTrue(!bar.isVisibleByDefault && !bar.isPersistent && bar.isGlowing)
            assertTrue(bar.persistentDataContainer.has(NamespacedKey("graycolonycraft", "border")))
            assertEquals(Material.ORANGE_CONCRETE, bar.block.material)
        }
        assertFalse(borders.toggle(player))
        assertEquals(0, bars().size)
        ticks(40)
        assertEquals(0, bars().size)
    }

    @Test
    fun `it goes along with the player, and what he still sees stays as it is`() {
        colony(player.uniqueId)
        begin()
        borders.toggle(player)
        val before = bars().toSet()
        player.goTo(90, 5)
        ticks(10)
        assertEquals(before, bars().toSet())
        player.goTo(120, 5)
        ticks(10)
        assertTrue(line().keys.containsAll((120 - 47..120 + 47).map { it to 0 }))
        assertTrue(bars().any { it in before } && bars().any { it !in before })
        assertEquals(line().size, bars().filter { it.isLine() }.sumOf { maxOf(it.size().x, it.size().z).toInt() })
        // In the middle of the land no edge is near.
        player.goTo(88, 88)
        ticks(10)
        assertEquals(0, bars().size)
    }

    @Test
    fun `it goes up and down with the ground, over water, and not up a tree`() {
        colony(player.uniqueId)
        for (x in 80..83) for (y in 1..3) world.getBlockAt(x, GROUND + y, 0).type = Material.STONE
        world.getBlockAt(90, GROUND, 0).type = Material.WATER
        for (y in 1..5) world.getBlockAt(95, GROUND + y, 0).type = Material.OAK_LOG
        world.getBlockAt(96, GROUND + 5, 0).type = Material.OAK_LOG
        begin()
        borders.toggle(player)
        val line = line()
        assertEquals(setOf(80, 81, 82, 83), line.filterValues { it == GROUND + 3 }.keys.map { it.first }.toSet())
        assertEquals(setOf(GROUND, GROUND + 3), line.values.toSet())
        // One upright bar on each side of the hill, in the open.
        val steps = bars().filter { !it.isLine() && !it.isPost() }
        assertEquals(listOf(79, 84), steps.map { it.location.blockX }.sorted())
        for (step in steps) {
            assertEquals(GROUND + 1, step.location.blockY)
            assertTrue(step.size().y in 3f..3.3f)
        }
    }

    @Test
    fun `each corner has a high post, inside the land`() {
        colony(player.uniqueId)
        begin()
        borders.toggle(player)
        val posts = listOf(5 to 5, 170 to 5, 5 to 170, 170 to 170).map { (x, z) ->
            player.goTo(x, z)
            ticks(10)
            bars().single { it.isPost() }.let { it.location.blockX to it.location.blockZ }
        }
        assertEquals(listOf(0 to 0, 175 to 0, 0 to 175, 175 to 175), posts)
        // And the line on both sides of the last one, at the far edges.
        assertEquals(setOf(175), line().keys.filter { it.second != 175 }.map { it.first }.toSet())
        assertEquals(setOf(175), line().keys.filter { it.first != 175 }.map { it.second }.toSet())
    }

    @Test
    fun `another colony nearby is grey`() {
        colony(player.uniqueId)
        colony(UUID.randomUUID(), chunkZ = -6)
        begin()
        borders.toggle(player)
        assertEquals(mapOf(0 to Material.ORANGE_CONCRETE, -1 to Material.LIGHT_GRAY_CONCRETE), bars().associate { it.location.blockZ to it.block.material })
    }

    @Test
    fun `it is there while a building block is in one of the hands`() {
        colony(UUID.randomUUID())
        begin()
        for (type in listOf(Material.CHEST, Material.GOLDEN_SHOVEL, Material.STICK)) {
            player.inventory.setItemInMainHand(ItemStack.of(type))
            ticks(10)
            assertEquals(0, bars().size, "$type")
        }
        player.inventory.setItemInMainHand(BuildingItem.of(Blueprints.TOWN_HALL))
        ticks(10)
        assertTrue(bars().isNotEmpty())
        player.inventory.setItemInMainHand(null)
        ticks(10)
        assertEquals(0, bars().size)
        player.inventory.setItemInOffHand(BuildingItem.of(Blueprints.BUILDERS_HUT))
        ticks(10)
        assertTrue(bars().isNotEmpty())
        // Asked for, it stays without the block.
        borders.toggle(player)
        player.inventory.setItemInOffHand(null)
        ticks(10)
        assertTrue(bars().isNotEmpty())
    }

    @Test
    fun `it loads no chunk`() {
        colony(player.uniqueId)
        for (x in 3..4) world.unloadChunk(x, 0)
        begin()
        borders.toggle(player)
        ticks(10)
        assertFalse(world.isChunkLoaded(3, 0) || world.isChunkLoaded(4, 0))
        assertTrue(line().keys.none { it.first in 48..79 } && line().keys.any { it.first == 47 } && line().keys.any { it.first == 80 })
        // When it is loaded, he need not move to see the line there, and what he saw stays as it is.
        val before = bars().toSet()
        for (x in 3..4) world.loadChunk(x, 0)
        ticks(100)
        assertTrue(line().keys.containsAll((48..79).map { it to 0 }) && bars().containsAll(before))
    }

    @Test
    fun `on rough land there are never more than 300, and the nearest are there`() {
        for (chunkX in listOf(5, -6)) for (chunkZ in listOf(5, -6)) colony(UUID.randomUUID(), chunkX, chunkZ)
        // Every second block is higher, along all the edges that meet at 0, 0.
        for (i in -96..96) if (i % 2 == 0) for (edge in listOf(-1, 0)) {
            world.getBlockAt(i, GROUND + 1, edge).type = Material.STONE
            world.getBlockAt(edge, GROUND + 1, i).type = Material.STONE
        }
        player.goTo(5, 5)
        begin()
        borders.toggle(player)
        assertEquals(300, bars().size)
        assertTrue(line().keys.containsAll((0..15).map { it to 0 } + (0..15).map { 0 to it }))
    }

    @Test
    fun `what somebody has cleared away comes back, and only its own displays are removed`() {
        colony(player.uniqueId)
        val foreign = world.spawn(Location(world, 88.0, 6.0, 0.0), BlockDisplay::class.java) {
            it.isVisibleByDefault = false
            it.isPersistent = false
        }
        begin()
        borders.toggle(player)
        val count = bars().size
        // Not at once: somebody may clear them all the time.
        bars().filter { it != foreign }.take(3).forEach { it.remove() }
        ticks(50)
        assertEquals(count - 3, bars().size)
        ticks(60)
        assertEquals(count, bars().size)
        borders.toggle(player)
        assertEquals(listOf(foreign), bars())
    }

    @Test
    fun `it goes with the player who leaves, into another world and when the plugin stops`() {
        colony(player.uniqueId)
        // Every world of MockBukkit has the same key.
        val elsewhere = object : WorldMock() {
            override fun getKey() = NamespacedKey.minecraft("elsewhere")
        }.also(server::addWorld)
        for (x in 2..8) elsewhere.loadChunk(x, 0)
        begin()
        borders.toggle(player)
        assertTrue(bars().isNotEmpty())
        player.goTo(88, 5, elsewhere)
        ticks(10)
        assertEquals(0, bars().size)
        player.goTo(88, 5)
        ticks(10)
        assertTrue(bars().isNotEmpty())
        player.disconnect()
        ticks(10)
        assertEquals(0, bars().size)
        // He has to ask again.
        player.reconnect()
        val again = server.getPlayer(player.uniqueId) as PlayerMock
        again.goTo(88, 5)
        ticks(10)
        assertEquals(0, bars().size)
        borders.toggle(again)
        assertTrue(bars().isNotEmpty())
        borders.close()
        assertEquals(0, bars().size)
    }

    @Test
    fun `a new colony is seen at once`() {
        begin()
        borders.toggle(player)
        assertEquals(0, bars().size)
        service.create(colony(UUID.randomUUID(), chunkZ = -6).also { storage.stored -= it }) { }
        val until = System.nanoTime() + 10_000_000_000
        while (service.all().isEmpty() && System.nanoTime() < until) {
            ticks(1)
            Thread.sleep(1)
        }
        ticks(10)
        assertTrue(bars().isNotEmpty())
    }

    @Test
    fun `the command shows and hides it, and tells what the colours are`() {
        MockBukkit.unmock()
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        player = server.addPlayer()
        fun answer(): String {
            assertTrue(player.performCommand("colony border"))
            return PlainTextComponentSerializer.plainText().serialize(player.nextComponentMessage()!!)
        }
        val shown = "You see the borders of the colonies near you now: yours is orange, those of others are grey. Use /colony border again to hide them."
        assertEquals(shown, answer())
        assertEquals("The borders are hidden again. You still see them while you hold a building block.", answer())
        assertEquals(shown, answer())
        player.addAttachment(plugin, "graycolonycraft.command.border", false)
        assertEquals("You do not have permission to use /colony border (graycolonycraft.command.border).", answer())
    }

    /** Two arms to the north of the square with a gap between them, and a chunk that hangs on a corner only. */
    @Test
    fun `it follows won land, with posts at the corners that point inwards, and without the edges between`() {
        val won = setOf(4 to -1, 4 to -2, 6 to -1, 6 to -2, 7 to -1)
        val id = colony(player.uniqueId).id
        storage.stored.replaceAll { if (it.id == id) it.copy(won = WonLand(won.map { (x, z) -> LandChunk(x, z) })) else it }
        begin()
        player.goTo(88, -5)
        borders.toggle(player)
        fun isLand(x: Int, z: Int) = x in 0..175 && z in 0..175 || (x shr 4) to (z shr 4) in won
        fun isEdge(x: Int, z: Int) = isLand(x, z) && !(isLand(x - 1, z) && isLand(x + 1, z) && isLand(x, z - 1) && isLand(x, z + 1))
        val line = line().keys
        assertEquals(emptyList<Pair<Int, Int>>(), line.filter { (x, z) -> !isEdge(x, z) })
        val near = (88 - 33..88 + 33).flatMap { x -> (-5 - 33..-5 + 33).map { z -> x to z } }
        assertEquals(emptyList<Pair<Int, Int>>(), near.filter { (x, z) -> isEdge(x, z) && (x to z) !in line })
        val posts = bars().filter { it.isPost() }.map { it.location.blockX to it.location.blockZ }.sortedWith(compareBy({ it.second }, { it.first }))
        // At the heads of the arms, where the shorter one begins, where they stand on the square, and where the border of that goes on.
        val corners = listOf(64 to -32, 79 to -32, 96 to -32, 111 to -32, 111 to -16, 127 to -16, 64 to 0, 79 to 0, 96 to 0, 127 to 0)
        assertEquals(corners.map { (x, z) -> x to if (x to z == 111 to -16) -16 else z }.sortedWith(compareBy({ it.second }, { it.first })), posts)
    }
}
