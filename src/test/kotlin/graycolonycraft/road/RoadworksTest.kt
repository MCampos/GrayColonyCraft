package graycolonycraft.road

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Builder
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.Hands
import graycolonycraft.building.Job
import graycolonycraft.building.Look
import graycolonycraft.building.NobodyBuilds
import graycolonycraft.building.Several
import graycolonycraft.building.Site
import graycolonycraft.building.Stores
import graycolonycraft.building.at
import graycolonycraft.building.blockAt
import graycolonycraft.building.isOf
import graycolonycraft.board.widthOf
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.untilStored
import graycolonycraft.feature.Shared
import graycolonycraft.npc.Population
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.ShownBlock
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.BlockFace
import org.bukkit.block.Chest
import org.bukkit.block.data.type.Fence
import org.bukkit.block.data.type.Stairs
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Entity
import org.bukkit.entity.Item
import org.bukkit.event.Event
import org.bukkit.event.block.Action
import org.bukkit.event.entity.CreatureSpawnEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import java.util.function.Consumer
import java.util.logging.Handler
import java.util.logging.LogRecord

/** Roads on a server: from the order to the last block, with what it costs and what comes back. */
internal class RoadworksTest {
    private inner class Carrier(override val hands: Hands?) : Builder {
        override val ticksOnTheWay = 0
        override val remark = ""
        private var released = false

        override fun goTo(place: BlockPosition, answer: (Boolean) -> Unit) {
            server.scheduler.runTaskLater(plugin, Runnable { if (!released) answer(true) }, 1)
        }

        override fun goToChest(chest: BlockPosition, building: Building, answer: (Boolean) -> Unit) = goTo(chest, answer)

        override fun release() {
            released = true
        }
    }

    /** The mock cannot save. */
    private class SavingWorld(private val mock: ServerMock) : WorldMock(Material.GRASS_BLOCK, TOP) {
        override fun save() = Unit

        override fun <T : Entity> spawn(location: Location, clazz: Class<T>, function: Consumer<in T>?, reason: CreatureSpawnEvent.SpawnReason): T {
            if (clazz != BlockDisplay::class.java) return super.spawn(location, clazz, function, reason)
            val display = ShownBlock(mock)
            display.setLocation(location)
            function?.accept(clazz.cast(display))
            mock.registerEntity(display)
            return clazz.cast(display)
        }
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var builds: Builds
    private lateinit var colony: Colony
    private lateinit var storage: MemoryStorage
    private lateinit var huts: List<Building>
    private val works get() = builds.roadworks
    private val log = mutableListOf<Throwable>()
    private var created = 0L

    private fun building(type: Blueprint, x: Int, z: Int, state: BuildingState) = Building(
        UUID.randomUUID(), colony.id, type.name, 1, BlockPosition(world.key.toString(), x, TOP + 1, z), Look.SOUTH, state, Instant.EPOCH.plusSeconds(created++),
    ).also { world.blockAt(it.site.at(type.core!!.cell)).type = Material.CHEST }

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        plugin.logger.addHandler(object : Handler() {
            override fun publish(record: LogRecord) {
                record.thrown?.let(log::add)
            }

            override fun flush() = Unit
            override fun close() = Unit
        })
        world = SavingWorld(server)
        server.addWorld(world)
        for (x in -5..5) for (z in -5..5) world.loadChunk(x, z)
        player = server.addPlayer()
        player.location = Location(world, 0.5, TOP + 1.0, 40.5)
        colony = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", BlockPosition(world.key.toString(), 0, TOP + 1, 0), 1, Instant.EPOCH)
        storage = MemoryStorage(colony)
        begin(1)
    }

    @AfterEach
    fun stop() {
        service.close()
        MockBukkit.unmock()
        assertEquals(emptyList<Throwable>(), log)
    }

    private fun begin(builders: Int) {
        huts = List(builders) { building(Blueprints.BUILDERS_HUT, -40 + 10 * it, -40, BuildingState.FINISHED) }
        storage.buildings += huts
        huts.forEachIndexed { i, hut ->
            val who = Colonist(UUID(0, i.toLong()), colony.id, "P$i", Instant.EPOCH.plusSeconds(i.toLong()))
            storage.colonists += who
            storage.lives[who.id] = Life(job = Job.BUILDER.id, workplace = hut.id)
        }
        load()
    }

    private fun load() {
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        val stores = Stores(service)
        stores.instead = { building, own ->
            Several(own.name, own, { own.from + service.buildingsOf(colony).filter { it.type == Blueprints.BUILDERS_HUT.name && it.isInUse && it.id != building.id }.flatMap { stores.containersOf(world, it) } })
        }
        builds = Builds(plugin, service, { 600 }, stores) { world, site, _ -> if (builds.builderAt(site) == null) NobodyBuilds else Carrier(builds.handsAt(world, site)) }
        builds.resume()
    }

    private fun restart() {
        builds.close()
        server.scheduler.cancelTasks(plugin)
        service.untilStored(storage)
        service.close()
        load()
    }

    private val chest: Inventory get() = (world.blockAt(huts[0].site.at(huts[0].blueprint!!.core!!.cell)).state as Chest).blockInventory

    private fun give(type: Material, count: Int = 1) {
        var left = count
        while (left > 0) minOf(left, type.maxStackSize).let {
            assertTrue(chest.addItem(ItemStack.of(type, it)).isEmpty())
            left -= it
        }
    }

    /** In the chest and in all hands. Nothing may lie about. */
    private fun has(type: Material): Int {
        assertEquals(0, world.entities.count { it is Item })
        return chest.contents.filterNotNull().filter { it.type == type }.sumOf { it.amount } + builds.allHands(world, colony).sumOf { it.count(type) }
    }

    private fun placed(road: Road, vararg types: Material) =
        world.run { road.shape.rows.flatMap { it.row.cells + listOfNotNull(it.row.left, it.row.right) }.toSet().sumOf { at -> (0..TOP + 8).count { y -> getBlockAt(at.x, y, at.z).type in types } } }

    private fun points(vararg all: Pair<Int, Int>) = all.map { (x, z) -> Spot(x, TOP, z) }
    private fun course(points: List<Spot>, width: Int = 3): Course = works.survey(colony, world, points, width)

    private fun order(kind: RoadKind, width: Int, vararg points: Pair<Int, Int>): Road {
        val course = course(points(*points), width)
        val fits = assertInstanceOf(Course.Fits::class.java, course, (course as? Course.Not)?.reason)
        var road: Road? = null
        works.order(colony, world, fits.points, width, kind, { throw AssertionError(it) }) { road = it }
        until("the order") { road != null }
        return road!!
    }

    private fun now(road: Road): Road? = works.of(colony).find { it.id == road.id }

    private fun until(what: String, ticks: Int = 60_000, done: () -> Boolean) {
        repeat(ticks) {
            if (done()) return
            server.scheduler.performOneTick()
            if (it % 20 == 0) service.untilStored(storage)
        }
        throw AssertionError("$what: ${chest.contents.filterNotNull()} ${builds.allHands(world, colony).map { it.tool to it.contents }} ${builds.progress(colony).map { "${it.done} of ${it.all}, ${it.doing}, ${it.waits}" }}")
    }

    private fun finish(road: Road, ticks: Int = 60_000) = until("the road", ticks) { now(road)?.isUnfinished != true }
    private fun surface(road: Road) = road.shape.surface.values.map { (at, _) -> world.getBlockAt(at.x, at.y, at.z) }
    private fun waits() = builds.progress(colony).first().waits.orEmpty()

    /** All blocks of the whole place. */
    private fun fill(xs: IntRange, ys: IntRange, zs: IntRange, type: Material) {
        for (x in xs) for (y in ys) for (z in zs) world.getBlockAt(x, y, z).type = type
    }

    @Test
    fun `a road of cobblestone lies in the ground, is paid block by block, and is stored as finished later`() {
        give(Material.COBBLESTONE, 128)
        give(Material.TORCH, 10)
        val road = order(RoadKind.COBBLESTONE, 3, 0 to 0, 20 to 0)
        assertEquals(1, builds.progress(colony).size)
        assertEquals("Road 1", builds.title(builds.inTurn(colony).single()))
        finish(road)
        assertEquals(63, surface(road).count { it.type == Material.COBBLESTONE })
        assertEquals(128 - 63, has(Material.COBBLESTONE))
        assertEquals(road.shape.torches.size, placed(road, Material.TORCH))
        assertTrue(road.shape.torches.size in 2..4)
        assertEquals(10 - road.shape.torches.size, has(Material.TORCH))
        assertEquals(RoadState.LAYING, storage.roads.single().state)
        repeat(4000) { server.scheduler.performOneTick() }
        service.untilStored(storage)
        assertEquals(RoadState.FINISHED, storage.roads.single().state)
        assertEquals(0, works.missingAt(now(road)!!))
        assertTrue(builds.inTurn(colony).isEmpty())
    }

    @Test
    fun `a path takes a shovel and no material, and waits without one`() {
        val road = order(RoadKind.PATH, 3, 0 to 0, 12 to 0)
        give(Material.TORCH, 5)
        until("the shovel") { "shovel" in waits() }
        assertEquals(0, placed(road, Material.DIRT_PATH))
        give(Material.IRON_SHOVEL)
        finish(road)
        assertEquals(39, placed(road, Material.DIRT_PATH))
        // Once for each block, and it is back in the chest.
        assertEquals(39, (chest.contents.single { it?.type == Material.IRON_SHOVEL }!!.itemMeta as Damageable).damage)
    }

    @Test
    fun `without material it waits, and goes on when somebody brings it`() {
        val road = order(RoadKind.COBBLESTONE, 1, 0 to 0, 9 to 0)
        until("the cobblestone") { "cobblestone" in waits() }
        assertTrue("needs 10" in waits(), waits())
        give(Material.COBBLESTONE, 10)
        give(Material.TORCH, 3)
        finish(road)
        assertEquals(0, has(Material.COBBLESTONE))
    }

    @Test
    fun `up a hill it has stairs that lead up, and nothing is over its head`() {
        fill(10..30, TOP + 1..TOP + 1, -10..10, Material.GRASS_BLOCK)
        fill(11..30, TOP + 2..TOP + 2, -10..10, Material.GRASS_BLOCK)
        fill(12..30, TOP + 3..TOP + 3, -10..10, Material.GRASS_BLOCK)
        give(Material.COBBLESTONE, 128)
        give(Material.COBBLESTONE_STAIRS, 32)
        give(Material.COBBLESTONE_SLAB, 32)
        give(Material.TORCH, 10)
        val road = order(RoadKind.COBBLESTONE, 3, 0 to 0, 20 to 0)
        finish(road)
        val stairs = surface(road).filter { it.type == Material.COBBLESTONE_STAIRS }
        assertEquals(9, stairs.size)
        assertEquals(setOf(org.bukkit.block.BlockFace.EAST), stairs.map { (it.blockData as Stairs).facing }.toSet())
        assertTrue(surface(road).all { block -> (1..HEADROOM).all { !block.getRelative(0, it, 0).type.isSolid } })
        assertTrue(surface(road).all { it.getRelative(0, -1, 0).type.isSolid })
    }

    @Test
    fun `a bend at the border of chunks is whole, and a hole in the ground is filled first`() {
        fill(4..4, TOP - 1..TOP, 1..1, Material.AIR)
        give(Material.COBBLESTONE, 192)
        give(Material.TORCH, 10)
        give(Material.DIRT, 64)
        val road = order(RoadKind.COBBLESTONE, 3, 0 to 0, 16 to 0, 16 to 16)
        finish(road)
        assertTrue(surface(road).all { it.type == Material.COBBLESTONE && it.getRelative(0, -1, 0).type.isSolid })
        assertEquals(6, surface(road).map { it.x.shr(4) to it.z.shr(4) }.toSet().size)
        assertEquals(192 - surface(road).size, has(Material.COBBLESTONE))
        assertEquals(0, works.missingAt(now(road)!!))
    }

    @Test
    fun `what the roads lack is asked for, the first road first`() {
        give(Material.COBBLESTONE, 10)
        order(RoadKind.COBBLESTONE, 3, 0 to 0, 9 to 0)
        order(RoadKind.GRAVEL, 1, 0 to 9, 9 to 9)
        val people = Population(plugin, service, { emptyList() }) { _, _, _ -> throw AssertionError("nobody is asked for") }
        val shared = Shared(plugin, service, builds, Stores(service), people, { emptyList() }) { _, _ -> }
        val all = shared.wanted.missing(colony).requests
        assertEquals(20, all.single { it.item == "cobblestone" }.count)
        assertEquals(10, all.single { it.item == "gravel" }.count)
        assertTrue(all.indexOfFirst { it.item == "cobblestone" } < all.indexOfFirst { it.item == "gravel" })
        assertEquals(setOf("Road 1", "Road 2"), all.filter { it.item in setOf("cobblestone", "gravel", "torch") }.map { it.who }.toSet())
    }

    private fun lake() {
        fill(6..13, TOP..TOP, -20..20, Material.WATER)
    }

    @Test
    fun `over water there is a bridge with a fence on each side, and taking it up leaves what a player has changed`() {
        lake()
        give(Material.COBBLESTONE, 128)
        give(Material.COBBLESTONE_STAIRS, 6)
        give(Material.OAK_PLANKS, 128)
        give(Material.OAK_FENCE, 64)
        give(Material.TORCH, 10)
        val road = order(RoadKind.COBBLESTONE, 3, 0 to 0, 20 to 0)
        finish(road)
        assertEquals(8 * 3 + 8 * 2, placed(road, Material.OAK_PLANKS))
        assertEquals(16, placed(road, Material.OAK_FENCE))
        assertEquals(8 * 5, (6..13).sumOf { x -> (-2..2).count { world.getBlockAt(x, TOP, it).type == Material.WATER } })
        val fence = (-2..2).map { world.getBlockAt(8, TOP + 2, it) }.first { it.type == Material.OAK_FENCE }
        assertTrue((fence.blockData as Fence).faces.isNotEmpty())
        // Somebody has put another wood there, and stone.
        fence.type = Material.SPRUCE_FENCE
        val other = (-2..2).map { world.getBlockAt(10, TOP + 2, it) }.first { it.type == Material.OAK_FENCE }.also { it.type = Material.STONE }
        works.takeUp(now(road)!!, { throw AssertionError(it) }) {}
        give(Material.DIRT, 64)
        until("taking it up") { now(road) == null }
        assertEquals(0, placed(road, Material.COBBLESTONE, Material.COBBLESTONE_STAIRS, Material.COBBLESTONE_SLAB, Material.OAK_PLANKS, Material.OAK_FENCE, Material.TORCH))
        assertEquals(Material.STONE, other.type)
        assertEquals(128, has(Material.COBBLESTONE))
        assertEquals(128, has(Material.OAK_PLANKS))
        assertEquals(62, has(Material.OAK_FENCE))
        assertEquals(1, has(Material.SPRUCE_FENCE))
        assertEquals(10, has(Material.TORCH))
        repeat(4000) { server.scheduler.performOneTick() }
        service.untilStored(storage)
        assertTrue(storage.roads.isEmpty())
    }

    @Test
    fun `a better kind takes the place of the old one, which comes back, and a plainer one is refused`() {
        give(Material.GRAVEL, 64)
        give(Material.TORCH, 10)
        val road = order(RoadKind.GRAVEL, 3, 0 to 0, 12 to 0)
        finish(road)
        assertEquals(39, placed(road, Material.GRAVEL))
        assertNotNull(works.whyNotBetter(now(road)!!, RoadKind.PATH))
        give(Material.STONE_BRICKS, 64)
        works.better(now(road)!!, RoadKind.STONE_BRICKS, { throw AssertionError(it) }) {}
        until("the order") { now(road)!!.isUnfinished }
        assertEquals(RoadKind.GRAVEL, now(road)!!.builtKind)
        finish(road)
        assertEquals(39, placed(road, Material.STONE_BRICKS))
        assertEquals(64, has(Material.GRAVEL))
        assertEquals(64 - 39, has(Material.STONE_BRICKS))
        assertEquals(RoadKind.STONE_BRICKS to null, now(road)!!.run { kind to builtKind })
    }

    @Test
    fun `after a stop in the middle it goes on, and nothing is lost or there twice`() {
        give(Material.COBBLESTONE, 128)
        give(Material.TORCH, 10)
        val road = order(RoadKind.COBBLESTONE, 3, 0 to 0, 20 to 0)
        repeat(4) { i ->
            until("some of it") { placed(road, Material.COBBLESTONE) >= 12 * (i + 1) }
            assertEquals(128, placed(road, Material.COBBLESTONE) + has(Material.COBBLESTONE))
            restart()
            assertEquals(128, placed(road, Material.COBBLESTONE) + has(Material.COBBLESTONE))
        }
        finish(road)
        assertEquals(63, placed(road, Material.COBBLESTONE))
        assertEquals(65, has(Material.COBBLESTONE))
    }

    @Test
    fun `where two roads cross the better one stays, whichever is there first`() {
        give(Material.GRAVEL, 128)
        give(Material.COBBLESTONE, 128)
        give(Material.TORCH, 20)
        val gravel = order(RoadKind.GRAVEL, 3, 0 to 0, 20 to 0)
        finish(gravel)
        val stone = order(RoadKind.COBBLESTONE, 3, 10 to -10, 10 to 10)
        finish(stone)
        fun crossing() = (9..11).flatMap { x -> (-1..1).map { world.getBlockAt(x, TOP, it).type } }.toSet()
        assertEquals(setOf(Material.COBBLESTONE), crossing())
        assertEquals(128 - 63 + 9, has(Material.GRAVEL))
        assertEquals(0, works.missingAt(now(gravel)!!))
        val late = order(RoadKind.GRAVEL, 3, 4 to 6, 16 to 6)
        finish(late)
        assertEquals(Material.COBBLESTONE, world.getBlockAt(10, TOP, 6).type)
        assertEquals(0, works.missingAt(now(stone)!!))
        // The plain one is taken up, and the other keeps what is its own.
        works.takeUp(now(gravel)!!, { throw AssertionError(it) }) {}
        give(Material.DIRT, 64)
        until("taking it up") { now(gravel) == null }
        assertEquals(setOf(Material.COBBLESTONE), crossing())
        assertEquals(0, works.missingAt(now(stone)!!))
    }

    @Test
    fun `mending puts back what is missing, and leaves what somebody has put there`() {
        give(Material.COBBLESTONE, 128)
        give(Material.TORCH, 10)
        val road = order(RoadKind.COBBLESTONE, 3, 0 to 0, 20 to 0)
        finish(road)
        world.getBlockAt(5, TOP, 0).type = Material.AIR
        world.getBlockAt(6, TOP, 0).type = Material.GOLD_BLOCK
        assertEquals(1, works.missingAt(now(road)!!))
        assertTrue("saved" in works.whyNotMend(now(road)!!)!!)
        repeat(4000) { server.scheduler.performOneTick() }
        works.mend(now(road)!!, { throw AssertionError(it) }) {}
        until("the order") { now(road)!!.isUnfinished }
        finish(road)
        assertEquals(Material.COBBLESTONE, world.getBlockAt(5, TOP, 0).type)
        assertEquals(Material.GOLD_BLOCK, world.getBlockAt(6, TOP, 0).type)
        assertEquals(128 - 64, has(Material.COBBLESTONE))
        assertTrue("Nothing is missing" in works.whyNotMend(now(road)!!)!! || "saved" in works.whyNotMend(now(road)!!)!!)
    }

    @Test
    fun `what a player has built is refused, and so are a building, the edge of the land, and lava`() {
        fun why(vararg points: Pair<Int, Int>) = assertInstanceOf(Course.Not::class.java, course(points(*points))).reason
        for (type in listOf(Material.CHEST, Material.OAK_FENCE, Material.COBBLESTONE, Material.OAK_PLANKS, Material.FARMLAND, Material.RAIL)) {
            world.getBlockAt(5, TOP + 1, 1).type = type
            assertTrue("in the way" in why(0 to 0, 12 to 0), "$type: ${why(0 to 0, 12 to 0)}")
        }
        world.getBlockAt(5, TOP + 1, 1).type = Material.AIR
        world.getBlockAt(5, TOP, 1).type = Material.LAVA
        assertTrue("lava" in why(0 to 0, 12 to 0))
        world.getBlockAt(5, TOP, 1).type = Material.GRASS_BLOCK
        assertInstanceOf(Course.Fits::class.java, course(points(0 to 0, 12 to 0)))
        assertTrue("Builder's Hut" in why(-42 to -30, -42 to -50), why(-42 to -30, -42 to -50))
        val edge = (0..200).first { !colony.claim.containsBlock(world.key.toString(), it, 0) }
        for (x in (edge - 30 shr 4)..(edge + 20 shr 4)) for (z in -2..2) world.loadChunk(x, z)
        assertTrue("your land" in why(edge - 10 to 0, edge - 1 to 0), why(edge - 10 to 0, edge - 1 to 0))
    }

    @Test
    fun `a road that is not loaded waits, and the builder works where somebody is`() {
        give(Material.COBBLESTONE, 128)
        give(Material.TORCH, 10)
        val road = order(RoadKind.COBBLESTONE, 1, -20 to 0, 30 to 0)
        until("some of it") { placed(road, Material.COBBLESTONE) >= 4 }
        world.unloadChunk(-2, 0)
        world.unloadChunk(-1, 0)
        world.unloadChunk(-2, -1)
        world.unloadChunk(-1, -1)
        until("the rest") { (4..30).all { world.getBlockAt(it, TOP, 0).type == Material.COBBLESTONE } }
        assertTrue(now(road)!!.isUnfinished)
        for (x in -2..-1) for (z in -1..0) world.loadChunk(x, z)
        finish(road)
        assertEquals(128 - 51, has(Material.COBBLESTONE))
    }

    @Test
    fun `a building that is ordered over a road takes its blocks away, and the rest stays`() {
        give(Material.COBBLESTONE, 128)
        give(Material.TORCH, 10)
        // A low terrace, and the road lies in the top of it.
        fill(-5..35, TOP + 1..TOP + 1, -1..20, Material.GRASS_BLOCK)
        val road = order(RoadKind.COBBLESTONE, 3, 0 to 3, 30 to 3)
        assertEquals(TOP + 1, road.shape.start.y)
        finish(road)
        val type = Blueprints.LUMBERJACKS_HUT
        val site = Site(BlockPosition(world.key.toString(), 12, TOP + 1, -2), Look.SOUTH)
        val (refusal, ground) = builds.look(world, site, type, colony)
        assertNull(refusal)
        assertTrue(ground.clear.isNotEmpty() && ground.clear.values.none { it.yours })
        service.add(building(type, 12, -2, BuildingState.FINISHED)) {}
        service.untilStored(storage)
        assertEquals(0, works.missingAt(now(road)!!))
        world.getBlockAt(11, TOP + 1, 3).type = Material.AIR
        assertEquals(0, works.missingAt(now(road)!!))
    }

    @Test
    fun `a building takes nothing that somebody has put in the place of a road`() {
        give(Material.COBBLESTONE, 128)
        give(Material.TORCH, 20)
        finish(order(RoadKind.COBBLESTONE, 3, 0 to 3, 30 to 3))
        fun owns(x: Int, z: Int) = works.owns(colony, world.getBlockAt(x, TOP, z))
        assertTrue(owns(12, 3))
        assertFalse(owns(12, 6))
        for (type in listOf(Material.CHEST, Material.OAK_PLANKS, Material.DIAMOND_BLOCK)) {
            world.getBlockAt(12, TOP, 3).type = type
            assertFalse(owns(12, 3), "$type")
        }
    }

    /** After a crash the world may be older than what is stored: then a part of the road does not lie there yet, and its blocks are in the chest. */
    @Test
    fun `a better kind and taking up go well when a part of the old road is not there after a crash`() {
        give(Material.GRAVEL, 64)
        give(Material.COBBLESTONE, 64)
        give(Material.TORCH, 20)
        give(Material.DIRT, 64)
        val road = order(RoadKind.GRAVEL, 1, 0 to 0, 20 to 0)
        finish(road)
        fun goesBack(from: Int, type: Material) {
            fill(from..20, TOP..TOP, 0..0, Material.GRASS_BLOCK)
            give(type, 21 - from)
        }
        goesBack(9, Material.GRAVEL)
        works.better(now(road)!!, RoadKind.COBBLESTONE, { throw AssertionError(it) }) {}
        until("the better road") { now(road)!!.run { !isUnfinished && kind == RoadKind.COBBLESTONE } }
        assertEquals(21, placed(road, Material.COBBLESTONE))
        assertEquals(64 to 43, has(Material.GRAVEL) to has(Material.COBBLESTONE))
        goesBack(9, Material.COBBLESTONE)
        works.takeUp(now(road)!!, { throw AssertionError(it) }) {}
        until("taking it up") { now(road) == null }
        assertEquals(0, placed(road, Material.COBBLESTONE))
        assertEquals(64 to 64, has(Material.GRAVEL) to has(Material.COBBLESTONE))
        assertTrue((0..20).all { world.getBlockAt(it, TOP, 0).type in setOf(Material.DIRT, Material.GRASS_BLOCK) })
    }

    @Test
    fun `it can be canceled, and then its blocks stay`() {
        give(Material.COBBLESTONE, 128)
        give(Material.TORCH, 10)
        val road = order(RoadKind.COBBLESTONE, 3, 0 to 0, 20 to 0)
        until("some of it") { placed(road, Material.COBBLESTONE) >= 10 }
        assertNull(builds.cancel(colony))
        until("the end") { now(road) == null }
        val there = placed(road, Material.COBBLESTONE)
        repeat(400) { server.scheduler.performOneTick() }
        assertEquals(there, placed(road, Material.COBBLESTONE))
        assertEquals(128, there + has(Material.COBBLESTONE))
        assertTrue(builds.inTurn(colony).isEmpty())
    }

    @Test
    fun `a canceled better kind leaves the road as the old kind`() {
        give(Material.GRAVEL, 64)
        give(Material.TORCH, 10)
        val road = order(RoadKind.GRAVEL, 3, 0 to 0, 12 to 0)
        finish(road)
        give(Material.COBBLESTONE, 64)
        works.better(now(road)!!, RoadKind.COBBLESTONE, { throw AssertionError(it) }) {}
        until("some of it") { placed(road, Material.COBBLESTONE) >= 5 }
        builds.cancel(colony)
        until("the end") { now(road)!!.state == RoadState.FINISHED }
        assertEquals(RoadKind.GRAVEL, now(road)!!.kind)
        assertEquals(0, works.missingAt(now(road)!!))
        assertEquals(128, placed(road, Material.COBBLESTONE, Material.GRAVEL) + has(Material.COBBLESTONE) + has(Material.GRAVEL))
    }

    @Test
    fun `two builders are at two roads at once, in the order of the list`() {
        service.close()
        server.scheduler.cancelTasks(plugin)
        storage = MemoryStorage(colony)
        begin(2)
        give(Material.COBBLESTONE, 256)
        give(Material.TORCH, 20)
        val one = order(RoadKind.COBBLESTONE, 3, 0 to 0, 20 to 0)
        val two = order(RoadKind.COBBLESTONE, 3, 0 to 10, 20 to 10)
        until("both") { placed(one, Material.COBBLESTONE) > 5 && placed(two, Material.COBBLESTONE) > 5 }
        assertEquals(listOf(one.id, two.id), builds.inTurn(colony).map { it.id })
        finish(one)
        finish(two)
        assertEquals(256 - 126, has(Material.COBBLESTONE))
    }

    @Test
    fun `what it takes for the longest road and for a look at thirty of them`() {
        val course = course(listOf(Spot(-70, TOP, 60), Spot(70, TOP, 60), Spot(70, TOP, 2)), 5)
        val from = System.nanoTime()
        repeat(5) { course(listOf(Spot(-70, TOP, 60), Spot(70, TOP, 60), Spot(70, TOP, 2)), 5) }
        val survey = (System.nanoTime() - from) / 5e6
        val fits = assertInstanceOf(Course.Fits::class.java, course, (course as? Course.Not)?.reason)
        val then = System.nanoTime()
        val cost = works.costOf(colony, world, fits.points, 5, RoadKind.COBBLESTONE)
        println("ROADX longest: course $survey ms, cost ${(System.nanoTime() - then) / 1e6} ms, ${cost.items}")
    }

    // ---- The pages

    private lateinit var pages: RoadPages
    private var page: ClickMenu? = null

    private fun openPages() {
        val stores = Stores(service)
        val people = Population(plugin, service, { emptyList() }) { _, _, _ -> throw AssertionError("nobody is asked for") }
        pages = RoadPages(Shared(plugin, service, builds, stores, people, { emptyList() }) { _, menu -> page = menu as ClickMenu })
        page = pages.list(colony)
    }

    private fun names() = page!!.inventory.contents.filterNotNull().map { PlainTextComponentSerializer.plainText().serialize(it.itemMeta.itemName()) }
    private fun lines(name: String) =
        page!!.inventory.contents.filterNotNull()[names().indexOf(name)].itemMeta.lore().orEmpty().joinToString(" ") { PlainTextComponentSerializer.plainText().serialize(it) }

    /** As [graycolonycraft.placing.Placing] does it: one tick later, and then the page is drawn again. */
    private fun click(name: String) {
        val before = page!!
        val slot = names().indexOf(name).also { assertTrue(it >= 0, "$name is not in ${names()}") }
        server.scheduler.performOneTick()
        before.at(slot)!!(player)
        if (page === before) page = before.again() as ClickMenu
    }

    private fun clickOn(x: Int, z: Int, y: Int = TOP, hand: EquipmentSlot = EquipmentSlot.HAND): Boolean =
        PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, null, world.getBlockAt(x, y, z), BlockFace.UP, hand).also(server.pluginManager::callEvent).useInteractedBlock() == Event.Result.DENY

    private fun shown() = world.entities.filterIsInstance<BlockDisplay>()

    @Test
    fun `a road is ordered with clicks alone, and its picture goes then`() {
        openPages()
        assertEquals(listOf("New road"), names())
        assertFalse(clickOn(0, 0))
        click("New road")
        assertTrue(clickOn(0, 0))
        assertTrue(clickOn(0, 0, hand = EquipmentSlot.OFF_HAND))
        clickOn(12, 0)
        clickOn(12, 9)
        repeat(20) { server.scheduler.performOneTick() }
        assertTrue(shown().size > 60)
        assertTrue(shown().none { it.isVisibleByDefault || it.isPersistent })
        clickOn(12, 9)
        assertEquals(listOf("Order this road", "Undo the last point", "Width: 3", "Dirt path", "Gravel", "Cobblestone", "Stone bricks", "Give it up"), names())
        assertTrue("22 blocks long" in lines("Order this road"), lines("Order this road"))
        assertTrue("66 cobblestone" in lines("Order this road"), lines("Order this road"))
        click("Undo the last point")
        assertTrue("13 blocks long" in lines("Order this road"))
        click("Gravel")
        assertTrue("39 gravel" in lines("Order this road"), lines("Order this road"))
        click("Width: 3")
        assertTrue("65 gravel" in lines("Order this road"))
        click("Width: 5")
        assertTrue("13 gravel" in lines("Order this road"))
        click("Dirt path")
        assertTrue("A shovel" in lines("Order this road"))
        click("Order this road")
        until("the order") { works.of(colony).isNotEmpty() && shown().isEmpty() }
        val road = works.of(colony).single()
        assertEquals(RoadKind.PATH to 1, road.kind to road.width)
        assertFalse(clickOn(3, 3))
        page = pages.list(colony)
        assertEquals(listOf("New road", "Road 1"), names())
        assertTrue("13 blocks long" in lines("Road 1"), lines("Road 1"))
    }

    @Test
    fun `where it does not fit the page says why and where, and nothing can be ordered`() {
        openPages()
        click("New road")
        world.getBlockAt(5, TOP + 1, 0).type = Material.CHEST
        clickOn(0, 0)
        clickOn(12, 0)
        clickOn(12, 0)
        assertTrue("is in the way" in lines("Order this road") && "5, 0" in lines("Order this road"), lines("Order this road"))
        assertNull(page!!.at(0))
        click("Give it up")
        assertTrue(names().isEmpty())
        assertTrue(shown().isEmpty())
        assertFalse(clickOn(0, 0))
    }

    @Test
    fun `on the page of a road a second click is needed, and not too soon`() {
        openPages()
        give(Material.GRAVEL, 64)
        give(Material.TORCH, 10)
        val road = order(RoadKind.GRAVEL, 3, 0 to 0, 12 to 0)
        page = pages.list(colony)
        click("Road 1")
        assertEquals(listOf("Road 1", "Stop the work"), names())
        finish(road)
        page = pages.list(colony)
        assertTrue("Finished" in lines("Road 1"))
        click("Road 1")
        assertEquals(listOf("Road 1", "Better: Cobblestone", "Better: Stone bricks", "Repair it", "Take it up"), names())
        assertTrue("39 cobblestone" in lines("Better: Cobblestone"), lines("Better: Cobblestone"))
        click("Better: Cobblestone")
        click("Better: Cobblestone")
        assertFalse(now(road)!!.isUnfinished)
        repeat(20) { server.scheduler.performOneTick() }
        click("Better: Cobblestone")
        until("the order") { now(road)!!.isUnfinished }
        assertEquals(RoadKind.COBBLESTONE, now(road)!!.kind)
    }

    @Test
    fun `all texts fit on a page, and a look at thirty roads is quick`() {
        openPages()
        repeat(RoadLimits.ROADS) { order(RoadKind.GRAVEL, 5, -70 to -30 + 3 * it, 60 to -30 + 3 * it) }
        val from = System.nanoTime()
        repeat(20) { page = pages.list(colony) }
        println("ROADX list of ${works.of(colony).size}, all unfinished: ${(System.nanoTime() - from) / 20e6} ms")
        val then = System.nanoTime()
        repeat(200) { works.look(colony) }
        println("ROADX look each second, all unfinished: ${(System.nanoTime() - then) / 200e6} ms")
        assertEquals(31, names().size)
        assertNull(page!!.at(0))
        for (name in names()) assertTrue(widthOf(name) <= 160, name)
    }

    private companion object {
        /** The top block of the ground. */
        const val TOP = 4
    }
}
