package graycolonycraft.mine

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Body
import graycolonycraft.building.BodyRegistry
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.PlacedGround
import graycolonycraft.building.Job
import graycolonycraft.building.Look
import graycolonycraft.building.Side
import graycolonycraft.building.Site
import graycolonycraft.building.Stores
import graycolonycraft.building.blockAt
import graycolonycraft.building.holdsLiquid
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.npc.Population
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.LookOnly
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.Container
import org.bukkit.block.data.BlockData
import org.bukkit.event.Cancellable
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.block.BlockMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID

/**
 * The mine is at 0, 70, 0 as in [MinerTest], and its shaft is dug out already, to height 47. All below is stone. At each block that is broken
 * [checkBreak] looks at everything around it. Bodies are fakes.
 */
internal class TunnelTest {
    private inner class FakeBody(private val who: UUID, start: Location) : Body {
        var at: Location? = start.clone()
        var target: Location? = null

        init {
            registry.add(who)
        }

        override val location get() = at?.clone()
        override val walking get() = target != null

        override fun walkTo(place: Location, slowly: Boolean) {
            if (at?.let(shaft::holds) == true) wrong += "it walks away from the ladder at $at"
            target = place.clone()
        }

        override fun putAt(place: Location) {
            target = null
            at = place.clone()
        }

        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit

        override fun remove() {
            registry.remove(who)
            at = null
            target = null
        }

        fun tick() {
            val here = at ?: return
            sinks(here)
            val to = target ?: return
            val way = to.toVector().subtract(here.toVector())
            if (way.length() < 0.01) target = null else here.add(way.multiply(minOf(0.25, way.length()) / way.length()))
        }
    }

    /** As on a real server: who stands on nothing falls, and on a ladder slides down. */
    private fun sinks(here: Location) {
        if (!shaft.holds(here) || here.clone().subtract(0.0, 0.01, 0.0).block.type.isOccluding) return
        val way = if (here.block.type == Material.LADDER) 0.15 else 0.3
        here.y = maxOf(here.y - way, if (here.clone().subtract(0.0, way, 0.0).block.type.isOccluding) here.blockY.toDouble() else here.y - way)
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var people: Population
    private lateinit var shared: Shared
    private lateinit var running: Running
    private lateinit var mine: Building
    private lateinit var shaft: Shaft
    private val storage = MemoryStorage()
    private val registry = BodyRegistry()
    private val bodies = mutableListOf<FakeBody>()
    private val broken = linkedSetOf<Block>()
    private val placed = mutableListOf<Pair<Block, Material>>()
    private val wrong = mutableListOf<String>()
    private var others = emptyList<Running>()

    /** How often somebody has looked at the barrel of the mine. */
    private var reads = 0
    private var opened: (LookOnly) -> Unit = {}
    private var refuses: (Cancellable, Block) -> Boolean = { _, _ -> false }

    @BeforeEach
    fun start() {
        // The mock does not know that a ladder has a side.
        server = MockBukkit.mock(object : ServerMock() {
            override fun createBlockData(data: String): BlockData = super.createBlockData(data.replace(Regex("(?<=:ladder)\\[.*"), ""))
        })
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        world = object : WorldMock(Material.STONE, 69) {
            override fun save() = Unit
            override fun getHumidity(x: Int, y: Int, z: Int) = 0.4
            override fun getBlockAt(x: Int, y: Int, z: Int): BlockMock {
                if (x == -7 && y == 70 && z == 0) reads++
                return super.getBlockAt(x, y, z)
            }
        }
        server.addWorld(world)
        for (x in -3..2) for (z in -3..2) world.loadChunk(x, z)
        player = server.addPlayer()
        player.location = Location(world, 5.5, 70.0, -5.5)
        server.pluginManager.registerEvents(
            object : Listener {
                @EventHandler
                fun on(event: BlockBreakEvent) {
                    if (event.player != player) wrong += "not in the name of the owner"
                    if (refuses(event, event.block)) event.isCancelled = true else checkBreak(event.block)
                }

                @EventHandler
                fun on(event: BlockPlaceEvent) {
                    if (refuses(event, event.block)) event.isCancelled = true else placed += event.block to event.block.type
                }
            },
            plugin,
        )
    }

    /** Nothing around a block that goes may be open but what the miner has dug itself, and that holds no water and no lava. */
    private fun checkBreak(block: Block) {
        for (side in listOf(BlockFace.UP, BlockFace.DOWN, BlockFace.EAST, BlockFace.WEST, BlockFace.NORTH, BlockFace.SOUTH)) {
            val next = block.getRelative(side)
            if (next.holdsLiquid() || !next.type.isOccluding && next !in broken && !isInShaft(next)) wrong += "${next.type} beside ${block.x}, ${block.y}, ${block.z}"
        }
        broken += block
    }

    private fun isInShaft(block: Block) = block.x in -5..-3 && block.z in 3..5 && block.y < 70

    private fun begin(level: Int = 1, state: BuildingState = BuildingState.FINISHED, second: BlockPosition? = null, depth: Int = 23) {
        val corner = BlockPosition(world.key.toString(), 0, 70, 0)
        val home = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", corner.copy(x = 10, z = -10), 1, Instant.EPOCH)
        mine = Building(UUID.randomUUID(), home.id, MineFeature.TYPE, level, corner, Look.SOUTH, state, Instant.EPOCH)
        storage.stored += home
        storage.buildings += mine
        second?.let { storage.buildings += mine.copy(id = UUID.randomUUID(), corner = it) }
        for ((cell, part) in MineFeature.designs[level - 1].parts) {
            // The mock does not know the states of every block of the design.
            world.blockAt(mine.site.at(cell)).type = Material.matchMaterial(part.block)!!
        }
        shaft = Shaft(world, mine.site)
        shaftIsDug(depth = depth)
        for (x in -34..26) for (z in -26..34) for (y in 43..53) world.getBlockAt(x, y, z).setDrops(listOf(ItemStack.of(Material.COBBLESTONE)))
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        startWork()
    }

    private fun shaftIsDug(of: Shaft = shaft, depth: Int = 23) {
        for (d in 1..depth) {
            of.rest(d).forEach { it.type = if (d % 4 == 0) Material.COBBLESTONE else Material.AIR }
            if (d % 4 == 0) of.rest(d).forEach(OwnStones::add)
            of.ladder(d).type = Material.LADDER
            if (d % 4 == 2) of.torch(d).type = Material.WALL_TORCH
        }
        of.opened = depth
        of.ladders = depth
        of.torches = depth - 1
    }

    private fun startWork() {
        server.scheduler.runTaskTimer(plugin, Runnable { bodies.forEach { it.tick() } }, 1, 1)
        people = Population(plugin, service, { others.flatMap { it.activities } }) { who, _, place -> FakeBody(who.id, place).also { bodies += it } }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }) { _, _, _ -> InstantBuilder }, Stores(service), people, { others + running }) { _, menu -> opened(menu) }
        running = MineFeature.start(shared)
        people.start()
        server.scheduler.performTicks(2)
        people.workerOf(mine)!!.speed = 16.0
    }

    @AfterEach
    fun stop() {
        try {
            service.close()
        } finally {
            MockBukkit.unmock()
        }
        registry.assertNoError()
        assertEquals(emptyList<String>(), wrong)
    }

    private val state get() = running.stateOf(mine)!!
    private val barrel get() = (world.getBlockAt(-7, 70, 0).getState(false) as Container).inventory
    private fun inBarrel(type: Material) = barrel.contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private val body get() = people.workerOf(mine)?.body?.location
    private fun seconds(count: Int) = server.scheduler.performTicks(count * 20L)

    private fun until(what: String, most: Int = 900, done: () -> Boolean) {
        repeat(most * 10) {
            if (done()) return
            server.scheduler.performTicks(2)
        }
        assertTrue(done(), "$what: ${all.map { "${it.side} ${it.told}" }}, $state")
    }

    /** Without what it says about its tool. That has its own tests, see [graycolonycraft.feature.ContainersTest]. */
    private fun messages(): List<String> =
        generateSequence { player.nextComponentMessage() }.map { PlainTextComponentSerializer.plainText().serialize(it) }
            .filterNot { "by hand, which is slow" in it }.toList()

    private fun fill(xs: IntRange, ys: IntRange, zs: IntRange, type: Material) {
        for (x in xs) for (y in ys) for (z in zs) world.getBlockAt(x, y, z).type = type
    }

    private fun volume(xs: IntRange = -36..28, ys: IntRange = 40..56, zs: IntRange = -28..36) =
        xs.flatMap { x -> ys.flatMap { y -> zs.map { z -> world.getBlockAt(x, y, z) } } }.associateWith { it.type }

    /** Stops the work and starts it again. What was in the hands meanwhile. */
    private fun restart(): Int {
        running.close()
        people.close()
        server.scheduler.cancelTasks(plugin)
        val data = world.persistentDataContainer
        val saved = data.keys.filter { it.key.startsWith("hands_") }.sumOf { key -> data.get(key, PersistentDataType.STRING)!!.split(' ').sumOf { it.substringAfter('=').toInt() } }
        server.scheduler.performTicks(5)
        startWork()
        return saved
    }

    private fun tunnel(side: Side, depth: Int = 23) = Tunnel(shaft, depth, side)
    private val all get() = Side.entries.map(::tunnel)
    private fun cellsOf(tunnel: Tunnel, length: Int = 24) = (1..length).flatMap(tunnel::cells)

    /** Material for so many supports. */
    private fun give(supports: Int, cobblestone: Int = 0) {
        fun some(type: Material, count: Int) = (1..count).chunked(64).forEach { barrel.addItem(ItemStack.of(type, it.size)) }
        some(Material.OAK_FENCE, supports * 4)
        some(Material.OAK_SLAB, supports * 3)
        some(Material.TORCH, supports)
        some(Material.COBBLESTONE, cobblestone)
    }

    /** Only the tunnel to this [side] is still to be dug. */
    private fun only(side: Side) = all.filter { it.side != side }.forEach { it.told = LEFT_OUT }

    private fun placedOf(type: Material) = placed.count { it.second == type }

    /** It has ended, and all is closed. */
    private fun hasEnded(tunnel: Tunnel) = tunnel.told.endedAt > 0 && tunnel.told.isShut

    @Test
    fun `four tunnels with paid supports and light, and nothing outside of them goes`() {
        begin()
        give(24)
        val before = volume()
        until("all are dug", 4000) { all.all { it.told.length == 24 } && all.all { it.lacking().isEmpty() } }
        val cells = all.flatMap { cellsOf(it) }.toSet()
        assertEquals(4 * 24 * 9 - 6, cells.size)
        assertEquals(cells, broken)
        val changed = volume().filter { (block, type) -> type != before[block] }.keys
        assertEquals(cells, changed)
        // So many are needed for four full tunnels.
        assertEquals(listOf(96, 72, 24, 0), listOf(Material.OAK_FENCE, Material.OAK_SLAB, Material.WALL_TORCH, Material.COBBLESTONE).map(::placedOf))
        restart()
        assertEquals(listOf(0, 0, 0), listOf(Material.OAK_FENCE, Material.OAK_SLAB, Material.TORCH).map(::inBarrel))
        for (d in 1..23) assertTrue(shaft.ladder(d).type == Material.LADDER && shaft.holder(d).type.isOccluding, "$d")
        assertEquals(Material.WALL_TORCH, shaft.torch(22).type)
        assertTrue(shaft.torch(22).getRelative(0, 0, 1).type.isOccluding)
        until("it finds as before") { state.contains("at the bottom") }
        assertEquals(emptyList<String>(), messages())
        // Two slabs beside each other and somebody still walks through below them.
        for (tunnel in all) for (block in tunnel.path.drop(2)) assertTrue(block.isEmpty && block.getRelative(0, 1, 0).isEmpty, "$block")
    }

    @Test
    fun `the way it goes in a tunnel has no jumps`() {
        begin()
        give(24)
        var last: Location? = null
        val steps = mutableListOf<Double>()
        until("all are dug", 4000) {
            val now = body
            val before = last
            if (now != null && before != null && shaft.holds(now) && shaft.holds(before)) steps += now.distance(before)
            last = now
            all.all { it.told.length == 24 }
        }
        assertTrue(steps.max() <= 0.81, "${steps.max()}")
        assertTrue(steps.size > 500)
    }

    @Test
    fun `where the ladder goes further down it does not slide past the room, and comes out again`() {
        begin(level = 2, depth = 47)
        shaft.tunnels().filter { it.key != tunnel(Side.LEFT).key }.forEach { it.told = LEFT_OUT }
        give(1)
        until("it is dug", 200) { tunnel(Side.LEFT).let { it.told.length == 4 && it.lacking().isEmpty() } }
        until("it says at once what is lacking", 10) { "The tunnel needs 4 oak fences" in state }
        until("it finds at the bottom", 100) { state.contains("at the bottom") && body!!.y < 24 }
    }

    @Test
    fun `without material nothing is dug, it says what is lacking, and it begins by itself when it is there`() {
        begin()
        until("it says so") { state.contains("tunnel needs") }
        assertEquals("the miner digs at the bottom, at height 47. The shaft ends there: that is as deep as a mine of level 1 goes. " +
            "The tunnel needs 4 oak fences, 3 oak slabs and 1 torch for the next support", state)
        val call = running.calls(service.all().single()).single()
        assertEquals("Put 4 oak fences, 3 oak slabs and 1 torch into the Mine", call.todo)
        assertFalse(call.stops)
        seconds(100)
        assertTrue(broken.isEmpty())
        assertTrue(barrel.contents.filterNotNull().isNotEmpty() || state.contains("at the bottom"))
        barrel.addItem(ItemStack.of(Material.OAK_FENCE, 3), ItemStack.of(Material.OAK_SLAB, 3), ItemStack.of(Material.TORCH, 1))
        until("only one is lacking") { state.contains("The tunnel needs 1 oak fence for") }
        assertTrue(broken.isEmpty())
        barrel.addItem(ItemStack.of(Material.OAK_FENCE, 1))
        until("it digs", 60) { broken.isNotEmpty() }
        assertTrue(running.calls(service.all().single()).isEmpty())
        until("four slices") { all.any { it.told.length == 4 && it.lacking().isEmpty() } }
        seconds(60)
        // Not one block for which there is no support.
        assertEquals(cellsOf(all.first { it.told.length == 4 }, 4).toSet(), broken)
        assertTrue(state.contains("needs 4 oak fences"))
        assertEquals(emptyList<String>(), messages())
    }

    @ParameterizedTest
    @EnumSource(Material::class, names = ["WATER", "CAVE_AIR"])
    fun `at a cave or water it ends before it opens it, with a wall of cobblestone`(what: Material) {
        val it = Side.LEFT
        fill(12..14, 44..52, 0..9, what)
        begin()
        only(it)
        give(6, cobblestone = 64)
        val before = volume()
        until("it ends") { hasEnded(tunnel(it)) }
        val told = tunnel(it).told
        assertTrue(told.why.startsWith("there is a hole at 12") || told.why.startsWith("there is water at 12"), told.why)
        // x = -4 is the middle of the shaft, so the slice a is at x = a - 3. The last one that touches nothing open is at 10, and its end at 11.
        assertEquals(13, told.length)
        val changed = volume().filter { (block, type) -> type != before[block] }.keys
        assertEquals(cellsOf(tunnel(it), 13).toSet(), changed.filter { it.x <= 10 }.toSet())
        assertTrue(changed.all { it.x <= 11 && it.x > -3 })
        assertTrue((46..50).all { y -> (2..6).all { z -> world.getBlockAt(11, y, z).type.isOccluding } })
        assertEquals(what, world.getBlockAt(12, 48, 4).type)
        val count = broken.size
        seconds(200)
        assertEquals(count, broken.size)
    }

    @Test
    fun `a hole beside one block of a slice stops it before the first block of that slice goes`() {
        // Under the floor of the slice 6, so only its lowest block touches it.
        world.getBlockAt(3, 46, 4).type = Material.CAVE_AIR
        begin()
        only(Side.LEFT)
        give(6, cobblestone = 64)
        // Before its wall becomes cobblestone.
        until("it ends") { tunnel(Side.LEFT).told.isOver(1) }
        assertEquals("there is a hole at 3, 46, 4", tunnel(Side.LEFT).told.why)
        assertEquals(cellsOf(tunnel(Side.LEFT), 5).toSet(), broken)
    }

    @Test
    fun `stone that somebody has put down stays`() {
        val his = world.getBlockAt(3, 48, 4)
        begin()
        PlacedGround.on(BlockPlaceEvent(his, his.state, his.getRelative(0, -1, 0), ItemStack.of(Material.STONE), player, true, EquipmentSlot.HAND))
        assertTrue(his in PlacedGround)
        only(Side.LEFT)
        give(6, cobblestone = 64)
        until("it ends") { hasEnded(tunnel(Side.LEFT)) }
        assertTrue("stone at 3, 48, 4 is in the way" in tunnel(Side.LEFT).told.why, tunnel(Side.LEFT).told.why)
        assertEquals(Material.STONE, his.type)
        assertFalse(his in broken)
    }

    private fun assertEndsBecause(side: Side, why: String, length: Int? = null) {
        until("it ends") { hasEnded(tunnel(side)) }
        val told = tunnel(side).told
        assertTrue(why in told.why, told.why)
        if (length != null) assertEquals(length, told.length)
        // Nothing is open at its end.
        if (told.length < 24) assertTrue(tunnel(side).cells(told.length + 1).all { it.type.isOccluding })
    }

    @Test
    fun `where nothing is wrong but the wall is rock its end becomes cobblestone`() {
        // Ten blocks away, so nothing at the end is open.
        world.getBlockAt(22, 48, 4).type = Material.OAK_PLANKS
        begin()
        only(Side.LEFT)
        give(6)
        assertEndsBecause(Side.LEFT, "oak planks at 22, 48, 4 is nearby")
        val told = tunnel(Side.LEFT).told
        assertTrue(told.length - 3 + 10 < 22, "$told")
        assertTrue(tunnel(Side.LEFT).cells(told.length + 1).all { it.type == Material.COBBLESTONE && it in OwnStones })
        assertEquals(Material.OAK_PLANKS, world.getBlockAt(22, 48, 4).type)
    }

    @Test
    fun `a cellar above it ends it, ten blocks of ground stay between`() {
        fill(6..8, 60..62, 3..5, Material.OAK_PLANKS)
        begin()
        only(Side.LEFT)
        give(6)
        // The tunnel reaches up to 52 when it takes ore, so 60 is too near.
        assertEndsBecause(Side.LEFT, "oak planks")
        assertTrue(tunnel(Side.LEFT).told.length < 5)
    }

    @Test
    fun `lava three blocks away ends it, because of the wood`() {
        fill(12..12, 47..47, 8..8, Material.LAVA)
        begin()
        only(Side.LEFT)
        give(6)
        assertEndsBecause(Side.LEFT, "lava at 12, 47, 8 would set the wood on fire", length = 10)
    }

    @Test
    fun `under a valley ten blocks of ground stay above all that it touches`() {
        fill(12..30, 60..69, -20..30, Material.AIR)
        begin()
        only(Side.LEFT)
        give(6)
        // The ground is at 59 there, and it takes ore up to 52.
        assertEndsBecause(Side.LEFT, "less than 10 blocks of ground", length = 11)
    }

    @Test
    fun `a building that is only ordered ends it too, and one ten blocks above does not`() {
        val corner = BlockPosition(world.key.toString(), 20, 57, 0)
        storage.buildings += Building(UUID.randomUUID(), UUID.randomUUID(), MineFeature.TYPE, 1, corner, Look.SOUTH, BuildingState.UNDER_CONSTRUCTION, Instant.EPOCH)
        begin()
        val low = storage.buildings.first().copy(colony = service.all().single().id)
        fun why(y: Int) = tunnel(Side.LEFT).whyNotAt(20, service.all().single().claim, listOf(low.copy(corner = corner.copy(y = y))))
        assertTrue("less than 10 blocks away" in why(62).orEmpty(), why(62))
        assertEquals(null, why(63))
    }

    @Test
    fun `it never leaves the claim`() {
        begin()
        only(Side.LEFT)
        val east = tunnel(Side.LEFT)
        // Its last block is at x = 15.
        val claim = service.all().single().claim.copy(chunkX = -5)
        val (a, why) = (1..24).firstNotNullOf { a -> east.whyNotAt(a, claim, emptyList())?.let { a to it } }
        assertEquals("the land of the colony ends there", why)
        // Three blocks further it would take ore.
        assertEquals(16, a - 3 + 3)
        assertEquals("the land of the colony ends there", east.whyNotOpen(world.getBlockAt(16, 48, 4), claim))
    }

    @Test
    fun `ore in the walls and what hangs together with it is taken up to three blocks away, and the hole is closed`() {
        // The slice 5 is at x = 2. The wall is at z = 2, and a vein goes away from it.
        val vein = (2 downTo -2).map { z -> world.getBlockAt(2, 48, z) }
        val above = world.getBlockAt(2, 50, 4)
        val apart = world.getBlockAt(2, 48, 9)
        begin()
        (vein + above + apart).forEach {
            it.type = Material.IRON_ORE
            it.setDrops(listOf(ItemStack.of(Material.RAW_IRON)))
        }
        only(Side.LEFT)
        give(6, cobblestone = 64)
        until("it is past it") { tunnel(Side.LEFT).told.length >= 9 }
        assertEquals(listOf(true, true, true, false, false), vein.map { it.type == Material.COBBLESTONE })
        assertTrue(vein.take(3).all { it in OwnStones })
        assertEquals(Material.COBBLESTONE, above.type)
        assertEquals(Material.IRON_ORE, apart.type)
        assertTrue(tunnel(Side.LEFT).holes().isEmpty())
        val carried = running.lost(service.workerOf(mine)!!)!!.contents[Material.RAW_IRON] ?: 0
        assertEquals(4, carried + inBarrel(Material.RAW_IRON))
    }

    @Test
    fun `ore that holds back a cave, sand or somebody's torch stays`() {
        val beside = listOf(world.getBlockAt(2, 48, 2), world.getBlockAt(4, 48, 2), world.getBlockAt(6, 50, 4))
        begin()
        beside.forEach { it.type = Material.COAL_ORE }
        world.getBlockAt(2, 48, 1).type = Material.CAVE_AIR
        world.getBlockAt(4, 49, 2).type = Material.GRAVEL
        world.getBlockAt(6, 51, 4).type = Material.SAND
        only(Side.LEFT)
        give(6, cobblestone = 64)
        until("it is past it") { tunnel(Side.LEFT).told.length >= 13 }
        assertTrue(beside.all { it.type == Material.COAL_ORE })
    }

    @ParameterizedTest
    @EnumSource(Material::class, names = ["SAND", "GRAVEL"])
    fun `sand above is changed for cobblestone before anything goes under it`(what: Material) {
        fill(5..7, 50..53, 0..8, what)
        begin()
        only(Side.LEFT)
        give(6, cobblestone = 64)
        until("it is past it") { tunnel(Side.LEFT).told.length >= 13 }
        assertTrue((5..7).all { x -> (3..5).all { z -> world.getBlockAt(x, 50, z).type == Material.COBBLESTONE } })
        assertTrue((5..7).all { x -> (3..5).all { z -> world.getBlockAt(x, 51, z).type == what } })
        assertTrue(tunnel(Side.LEFT).holes().isEmpty())
    }

    @Test
    fun `an ended tunnel is not tried again until the mine is at a higher level or the owner wants it`() {
        world.getBlockAt(22, 48, 4).type = Material.OAK_PLANKS
        begin()
        only(Side.LEFT)
        give(6)
        until("it ends") { hasEnded(tunnel(Side.LEFT)) }
        val length = tunnel(Side.LEFT).told.length
        world.getBlockAt(22, 48, 4).type = Material.STONE
        seconds(200)
        assertEquals(length, tunnel(Side.LEFT).told.length)
        assertFalse(tunnel(Side.LEFT).told.isOver(2))
        var page: List<MenuEntry> = emptyList()
        opened = { menu -> page = (menu as ClickMenu).let { shown -> (0 until 4).map { MenuEntry(shown.inventory.getItem(it)!!, click = shown.at(it)) } } }
        running.menu(service.all().single()).single().click!!(player)
        val lines = page.map { entry -> entry.picture.itemMeta.lore()!!.joinToString(" ") { PlainTextComponentSerializer.plainText().serialize(it) } }
        val ended = lines.indexOfFirst { "oak planks at 22, 48, 4 is nearby" in it }
        assertTrue("$length of 24 blocks long" in lines[ended], lines[ended])
        page[ended].click!!(player)
        until("it is dug out") { tunnel(Side.LEFT).told.length == 24 }
        assertEquals(cellsOf(tunnel(Side.LEFT)).size, cellsOf(tunnel(Side.LEFT)).count { it in Dug })
        running.menu(service.all().single()).single().click!!(player)
        assertEquals(null, page[ended].click)
    }

    @Test
    fun `whoever waits in a tunnel is above the ground, and goes on there`() {
        begin()
        only(Side.TOWARDS)
        give(6)
        until("it is far in") { tunnel(Side.TOWARDS).told.length == 9 && body!!.z < -4 }
        assertTrue(shaft.holds(body!!))
        people.workerOf(mine)!!.calledAway = "sleeps"
        until("it is out", 5) { body!!.y > 69 }
        until("it is dug out") { tunnel(Side.TOWARDS).told.length == 24 }
    }

    @Test
    fun `after a stop in any moment it goes on, and nothing is lost`() {
        begin()
        only(Side.RIGHT)
        give(6, cobblestone = 64)
        world.getBlockAt(-12, 48, 2).type = Material.COAL_ORE
        repeat(60) {
            server.scheduler.performTicks(14)
            restart()
        }
        until("it is dug out") { tunnel(Side.RIGHT).told.length == 24 && tunnel(Side.RIGHT).lacking().isEmpty() }
        restart()
        val stones = barrel.contents.filterNotNull().filter { it.type == Material.COBBLESTONE }.sumOf { it.amount }
        assertEquals(64 + broken.size - placedOf(Material.COBBLESTONE), stones + inHands(Material.COBBLESTONE))
        assertEquals(listOf(24, 18, 6), listOf(Material.OAK_FENCE, Material.OAK_SLAB, Material.WALL_TORCH).map(::placedOf))
    }

    private fun inHands(type: Material) = running.lost(service.workerOf(mine)!!)?.contents?.get(type) ?: 0

    @Test
    fun `after a crash with rock back in the tunnel it begins again there`() {
        begin()
        only(Side.LEFT)
        tunnel(Side.LEFT).told = Tunnel.Told(8)
        give(6)
        until("it is dug out") { tunnel(Side.LEFT).told.length == 24 }
        assertEquals(cellsOf(tunnel(Side.LEFT)).toSet(), broken)
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 2])
    fun `a finished or ended tunnel with rock back in it is dug again`(endedAt: Int) {
        begin()
        only(Side.LEFT)
        tunnel(Side.LEFT).told = Tunnel.Told(24, endedAt, endedAt > 0)
        give(6)
        until("it is dug out") { cellsOf(tunnel(Side.LEFT)).toSet() == broken }
        until("it says so") { tunnel(Side.LEFT).told == Tunnel.Told(24) }
    }

    @Test
    fun `the length is put right also while material is missing`() {
        begin()
        only(Side.LEFT)
        tunnel(Side.LEFT).told = Tunnel.Told(8)
        until("it says what is lacking") { "The tunnel needs" in state }
        assertEquals(Tunnel.Told(), tunnel(Side.LEFT).told)
    }

    @Test
    fun `where the land is not loaded it takes another tunnel, and loads nothing`() {
        begin()
        world.unloadChunk(2, 0)
        give(24)
        until("the others are dug", 4000) { listOf(Side.TOWARDS, Side.AWAY, Side.RIGHT).all { tunnel(it).told.length == 24 } }
        // The slice 18 is at x = 15, and 16 blocks around it have to be loaded.
        until("it is as far as it may be, and finds meanwhile") { tunnel(Side.LEFT).told.length == 18 && state.contains("at the bottom") }
        seconds(100)
        assertEquals(Tunnel.Told(18), tunnel(Side.LEFT).told)
        assertFalse(world.isChunkLoaded(2, 0))
        world.loadChunk(2, 0)
        until("it goes on") { tunnel(Side.LEFT).told.length == 24 }
    }

    @Test
    fun `what somebody puts into a tunnel stays, and the miner leaves that one`() {
        begin()
        give(24)
        until("it is some way in", 3000) { tunnel(Side.TOWARDS).told.length >= 9 }
        val chest = tunnel(Side.TOWARDS).at(5, 0, 0)
        chest.type = Material.CHEST
        until("it works in another one") { all.any { it.side != Side.TOWARDS && it.told.length >= 4 } }
        assertEquals(Material.CHEST, chest.type)
        assertTrue(tunnel(Side.TOWARDS).told.length < 24)
    }

    @Test
    fun `a support that is taken away is paid and put there again`() {
        begin()
        only(Side.LEFT)
        give(7)
        until("it is dug out") { tunnel(Side.LEFT).told.length == 24 && tunnel(Side.LEFT).lacking().isEmpty() }
        // By then it has left the tunnel.
        seconds(30)
        val post = tunnel(Side.LEFT).at(8, 1, 0)
        assertEquals(Material.OAK_FENCE, post.type)
        post.type = Material.AIR
        until("it is there again") { post.type == Material.OAK_FENCE }
        assertEquals(25, placedOf(Material.OAK_FENCE))
    }

    @Test
    fun `however many supports are lacking, one look asks its chest a few times only, and what comes into it is seen`() {
        begin()
        for (tunnel in all) {
            cellsOf(tunnel, 8).forEach { it.type = Material.AIR; Dug.add(it) }
            // Nothing more is dug there.
            tunnel.told = Tunnel.Told(8, 1, true)
        }
        assertEquals(4 * 2 * 8, all.sumOf { it.lacking().size })
        var most = 0
        repeat(600) {
            reads = 0
            server.scheduler.performTicks(2)
            most = maxOf(most, reads)
        }
        assertTrue(most in 1..40, "$most")
        assertEquals(0, placed.size)
        give(8)
        until("all supports are there") { all.all { it.lacking().isEmpty() } }
    }

    @Test
    fun `it does not go through what stands in a tunnel, and comes when that is gone`() {
        begin()
        only(Side.LEFT)
        give(7)
        until("it is dug out") { tunnel(Side.LEFT).told.length == 24 && tunnel(Side.LEFT).lacking().isEmpty() }
        seconds(30)
        val chest = tunnel(Side.LEFT).at(5, 0, 0)
        val post = tunnel(Side.LEFT).at(8, 1, 0)
        chest.type = Material.CHEST
        post.type = Material.AIR
        seconds(100)
        assertEquals(Material.AIR, post.type)
        assertEquals(Material.CHEST, chest.type)
        chest.type = Material.AIR
        until("it is there again") { post.type == Material.OAK_FENCE }
    }

    @Test
    fun `where a support is refused it ends, and does not try without end`() {
        refuses = { event, block -> event is BlockPlaceEvent && block.type == Material.OAK_SLAB && ++asked > 0 }
        begin()
        only(Side.LEFT)
        give(6)
        until("it ends") { hasEnded(tunnel(Side.LEFT)) }
        seconds(100)
        assertTrue(asked <= 4, "$asked")
        assertTrue(cellsOf(tunnel(Side.LEFT), 24).count { it.isEmpty } < 5 * 9)
    }

    private var asked = 0

    @Test
    fun `of two mines side by side none comes nearer than five blocks to the shaft or a tunnel of the other`() {
        val next = Building(UUID.randomUUID(), UUID.randomUUID(), MineFeature.TYPE, 1, BlockPosition(world.key.toString(), 24, 70, 0), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
        begin(second = next.corner)
        val other = Shaft(world, next.site)
        // Its shaft is from x = 19 to 21, and its tunnel comes towards this one.
        shaftIsDug(other)
        only(Side.LEFT)
        give(6)
        assertEndsBecause(Side.LEFT, "the shaft of another mine is too close")
        // It touches nothing further than three blocks away, and five stay.
        assertEquals(19 - 1 - 5 - 3 + 3, tunnel(Side.LEFT).told.length)
        val mines = { service.all().flatMap(service::buildingsOf) }
        val towards = Tunnel(Shaft(world, next.site, mines), 23, Side.RIGHT)
        val why = (1..24).firstNotNullOf { towards.whyNotAt(it, service.all().single().claim, emptyList()) }
        assertEquals("a tunnel of another mine is too close", why)
        assertEquals("a tunnel of another mine is too close", Shaft(world, BlockPosition(world.key.toString(), 10, 70, 0).let { Site(it, Look.SOUTH) }, mines).layerNearTunnel(20))
        // The ladder and the torches of the other one are no signs of a player, nor what stands in its tunnels.
        assertEquals(null, Shaft(world, mine.site, mines).signOfPlayers(world.getBlockAt(17, 50, 4)))
        assertEquals(Material.WALL_TORCH, shaft.signOfPlayers(world.getBlockAt(17, 50, 4))!!.type)
    }

    @Test
    fun `who is sent to another place out of a tunnel stands before the gate, and gets to his new work`() {
        val corner = BlockPosition(world.key.toString(), 24, 70, 0)
        begin(second = corner)
        val next = service.buildingsOf(service.all().single()).single { it.corner == corner }
        val other = Shaft(world, next.site)
        shaftIsDug(other)
        for ((cell, part) in MineFeature.designs[0].parts) world.blockAt(next.site.at(cell)).type = Material.matchMaterial(part.block)!!
        only(Side.RIGHT)
        give(6)
        until("it is in the tunnel") { tunnel(Side.RIGHT).told.length >= 6 && shaft.tunnelAt(body!!) != null }
        val who = service.workerOf(mine)!!
        val person = people.personOf(who)!!
        assertEquals(null, service.send(who, next, service.workerOf(next)) { running.handsOver(it) })
        // In the same tick, so that it also counts for who has no work after it.
        assertEquals(shaft.onRim().toVector(), person.body!!.location!!.toVector())
        until("he is in the other shaft") { person.body!!.location!!.let(other::holds) }
    }

    @Test
    fun `whose work somebody else gets stands before the gate too, also when he has none after it`() {
        begin()
        only(Side.LEFT)
        give(6)
        until("it is in the tunnel") { tunnel(Side.LEFT).told.length >= 6 && shaft.tunnelAt(body!!) != null }
        val who = service.workerOf(mine)!!
        val free = service.colonistsOf(service.all().single()).first { service.lifeOf(it).workplace == null && service.lifeOf(it).job != Job.BUILDER.id }
        assertEquals(null, service.send(free, mine, who) { running.handsOver(it) })
        assertEquals(null, service.lifeOf(who).workplace)
        assertEquals(shaft.onRim().toVector(), people.personOf(who)!!.body!!.location!!.toVector())
    }

    @Test
    fun `who is in another world at the same place is not in the mine, and stays where he is`() {
        begin()
        val far = object : WorldMock(Material.STONE, 69) {
            override fun getKey() = NamespacedKey("test", "far")
        }
        server.addWorld(far)
        val who = service.workerOf(mine)!!
        // The highest part of a shaft counts also where nothing is dug.
        val there = Shaft(far, mine.site).onLadder(1.0)
        assertTrue(Shaft(far, mine.site).holds(there))
        people.personOf(who)!!.body!!.putAt(there)
        running.handsOver(who)
        assertEquals(there, people.personOf(who)!!.body!!.location)
    }

    @Test
    fun `who is in a tunnel is in the mine, and who is in the rock beside it is not`() {
        begin()
        val tunnel = tunnel(Side.LEFT)
        tunnel.told = Tunnel.Told(6)
        fun holds(a: Int, b: Int, h: Int) = shaft.holds(tunnel.at(a, b, h).location.add(0.5, 0.0, 0.5))
        assertTrue(holds(6, 1, 0) && holds(7, -1, 2) && holds(1, 0, 0))
        assertFalse(holds(8, 0, 0) || holds(6, 2, 0) || holds(6, 0, 3) || holds(6, 0, -1))
    }

    @Test
    fun `a hole that comes while it digs is closed, and the tunnel ends`() {
        begin()
        only(Side.LEFT)
        give(6, cobblestone = 64)
        val tunnel = tunnel(Side.LEFT)
        until("it is in the middle of a slice") { tunnel.told.length == 6 && tunnel.cells(7).count { it in Dug } in 3..6 }
        world.getBlockAt(4, 48, 6).type = Material.CAVE_AIR
        assertEndsBecause(Side.LEFT, "there is a hole at 4, 48, 6", length = 6)
        assertTrue(tunnel.cells(7).none { it in Dug })
    }

    /** In the middle of the slice 7. */
    private fun isHalfDug() = tunnel(Side.LEFT).told.length == 6 && tunnel(Side.LEFT).openCells().size in 3..6

    private fun goesUp() {
        mine = mine.copy(level = 2)
        service.finish(mine)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `a slice that is begun is finished before the shaft goes on at the next level`(stops: Boolean) {
        begin()
        only(Side.LEFT)
        give(6, cobblestone = 64)
        until("it is in the middle of a slice", done = ::isHalfDug)
        goesUp()
        if (stops) restart()
        until("the shaft goes on") { shaft.opened > 23 }
        assertEquals(Tunnel.Told(7), tunnel(Side.LEFT).told)
        assertFalse(tunnel(Side.LEFT).isOpen())
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `the hole of an ore is closed before the shaft goes on at the next level`(stops: Boolean) {
        begin()
        only(Side.LEFT)
        give(6, cobblestone = 64)
        world.getBlockAt(3, 48, 6).type = Material.COAL_ORE
        until("the hole is open") { tunnel(Side.LEFT).holes().isNotEmpty() }
        goesUp()
        if (stops) restart()
        until("the shaft goes on") { shaft.opened > 23 }
        assertEquals(Material.COBBLESTONE, world.getBlockAt(3, 48, 6).type)
        assertFalse(tunnel(Side.LEFT).isOpen())
    }

    @Test
    fun `a slice that is begun is finished also when the material is gone`() {
        begin()
        only(Side.LEFT)
        give(2, cobblestone = 64)
        until("it is in the middle of a slice", done = ::isHalfDug)
        // As after a crash: what was in the hands is lost.
        running.close()
        people.close()
        server.scheduler.cancelTasks(plugin)
        world.persistentDataContainer.let { data -> data.keys.filter { it.key.startsWith("hands_") }.forEach(data::remove) }
        barrel.clear()
        startWork()
        until("the slice is finished") { tunnel(Side.LEFT).told.length == 7 }
        assertFalse(tunnel(Side.LEFT).isOpen())
    }

    @Test
    fun `a tunnel that was left open comes before the others as soon as it can be reached`() {
        begin()
        val first = tunnel(Side.entries.first())
        val open = tunnel(Side.entries.last())
        only(open.side)
        give(12, cobblestone = 64)
        until("it is in the middle of a slice") { open.told.length == 6 && open.openCells().size in 3..6 }
        val stone = open.at(3, 0, 0)
        stone.type = Material.STONE
        until("it has left it") { "digs a tunnel" !in state }
        first.told = Tunnel.Told()
        until("it digs in the other one") { first.told.length >= 1 }
        assertTrue(open.isOpen())
        // So slow that the other one takes far longer than it stays away.
        people.workerOf(mine)!!.speed = 2.0
        stone.type = Material.AIR
        until("it has come back", 500) { !open.isOpen() }
        assertTrue(first.told.length < 24, "${first.told}")
        assertEquals(7, open.told.length)
    }

    @Test
    fun `of an open tunnel and one before it the open one is chosen`() {
        begin()
        val open = tunnel(Side.entries.last())
        only(open.side)
        give(12, cobblestone = 64)
        until("it is in the middle of a slice") { open.told.length == 6 && open.openCells().size in 3..6 }
        // It begins anew with a find, and chooses after that.
        tunnel(Side.entries.first()).told = Tunnel.Told()
        restart()
        until("it is finished") { open.told.length == 7 }
        assertEquals(Tunnel.Told(), tunnel(Side.entries.first()).told)
    }

    @Test
    fun `when it chooses, an open tunnel comes before one that stands before it in the order`() {
        begin()
        val first = tunnel(Side.entries.first())
        val open = tunnel(Side.entries.last())
        only(open.side)
        give(12, cobblestone = 64)
        until("it is in the middle of a slice") { open.told.length == 6 && open.openCells().size in 3..6 }
        val stone = open.at(3, 0, 0)
        stone.type = Material.STONE
        until("it has left it") { "digs a tunnel" !in state }
        stone.type = Material.AIR
        // It looked for open ones when it left, and does that again after 30 seconds. The owner calls it back before that: then it chooses after a find.
        seconds(3)
        open.told = Tunnel.Told(6, 99, true)
        opened = { menu -> (menu as ClickMenu).at(shaft.tunnels(1).indexOfFirst { it.key == open.key })!!(player) }
        running.menu(service.all().single()).single().click!!(player)
        assertEquals(Tunnel.Told(6), open.told)
        first.told = Tunnel.Told()
        until("it is finished") { open.told.length == 7 }
        assertEquals(null, first.box)
    }

    @Test
    fun `after a new level the shaft goes on before another tunnel, also when the open one cannot be reached`() {
        begin()
        val first = tunnel(Side.entries.first())
        val open = tunnel(Side.entries.last())
        only(open.side)
        give(12, cobblestone = 64)
        until("it is in the middle of a slice") { open.told.length == 6 && open.openCells().size in 3..6 }
        goesUp()
        first.told = Tunnel.Told()
        open.at(3, 0, 0).type = Material.STONE
        until("the shaft goes on") { shaft.opened > 23 }
        assertEquals(null, first.box)
        assertTrue(open.isOpen())
    }

    @Test
    fun `a support that is refused keeps no hole open`() {
        begin()
        only(Side.LEFT)
        give(6, cobblestone = 64)
        until("it is in the middle of a slice", done = ::isHalfDug)
        refuses = { event, block -> event is BlockPlaceEvent && block.type == Material.OAK_FENCE }
        tunnel(Side.LEFT).at(4, 1, 0).type = Material.AIR
        world.getBlockAt(4, 48, 6).type = Material.CAVE_AIR
        until("it is closed") { tunnel(Side.LEFT).told.isOver(1) && !tunnel(Side.LEFT).isOpen() }
        assertTrue(tunnel(Side.LEFT).cells(7).all(Shaft::isWall))
    }

    @Test
    fun `where the cobblestone at its end is refused it says so, comes back and closes it when it may`() {
        begin()
        only(Side.LEFT)
        give(6, cobblestone = 64)
        until("it is in the middle of a slice", done = ::isHalfDug)
        refuses = { event, block -> event is BlockPlaceEvent && block.type == Material.COBBLESTONE && ++asked > 0 }
        world.getBlockAt(4, 48, 6).type = Material.CAVE_AIR
        until("it ends") { tunnel(Side.LEFT).told.isOver(1) }
        until("it is refused") { asked > 0 }
        seconds(200)
        assertTrue(asked <= 2, "$asked")
        assertTrue(tunnel(Side.LEFT).isOpen())
        assertFalse(tunnel(Side.LEFT).told.isShut)
        var page: List<ItemStack> = emptyList()
        opened = { menu -> page = (menu as ClickMenu).let { shown -> (0 until 4).map { shown.inventory.getItem(it)!! } } }
        running.menu(service.all().single()).single().click!!(player)
        val lines = page.map { entry -> entry.itemMeta.lore()!!.joinToString(" ") { PlainTextComponentSerializer.plainText().serialize(it) } }
        assertTrue(lines.any { "It ends there" in it && "The miner will come back to it" in it }, "$lines")
        refuses = { _, _ -> false }
        until("it is closed") { hasEnded(tunnel(Side.LEFT)) }
        assertFalse(tunnel(Side.LEFT).isOpen())
        assertTrue(tunnel(Side.LEFT).cells(7).all(Shaft::isWall))
    }

    @Test
    fun `the hut keeps and asks for the material of the next supports as long as there is something to dig`() {
        begin()
        fun asks() = running.requests(service.all().single()).filter { it.to?.id == mine.id && it.kind == null }.associate { it.item to it.count }
        // Before it has looked it asks for nothing, and what is there stays.
        assertTrue(asks().isEmpty())
        assertEquals(64, running.keeps(mine, Material.OAK_FENCE))
        until("it says what it needs") { state.contains("tunnel needs") }
        assertEquals(mapOf("oak_fence" to 16, "oak_slab" to 12, "torch" to 4), asks())
        assertEquals(16, running.keeps(mine, Material.OAK_FENCE))
        give(1)
        assertEquals(mapOf("oak_fence" to 12, "oak_slab" to 9, "torch" to 3), asks())
        all.forEach { it.told = LEFT_OUT }
        until("it knows") { asks().isEmpty() }
        assertEquals(0, running.keeps(mine, Material.OAK_FENCE))
    }

    @Test
    fun `a mine of a higher level has tunnels at each level`() {
        begin()
        fun depths(level: Int, opened: Int): List<Int> {
            shaft.opened = opened
            return shaft.tunnels(level).map { it.depth }.distinct()
        }
        assertEquals(listOf(23), depths(1, 23))
        assertEquals(listOf(23), depths(2, 46))
        assertEquals(listOf(23, 47), depths(2, 47))
        // This world ends at 0.
        assertEquals(listOf(23, 47, 63), depths(3, 63))
        assertEquals(listOf(23, 47, 63), depths(4, 63))
        assertEquals(listOf(23, 47, 55, 63), depths(5, 63))
        shaft.opened = 23
    }
}

/** A tunnel that this test is not about: the miner leaves it alone. */
private val LEFT_OUT = Tunnel.Told(0, 99, true)
