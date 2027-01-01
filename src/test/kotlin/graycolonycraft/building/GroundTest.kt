package graycolonycraft.building

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.designs.FISHERS_HUT_LEVELS
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.untilStored
import graycolonycraft.placing.SeeingPlayer
import graycolonycraft.placing.SeeingWorld
import graycolonycraft.skill.Act
import graycolonycraft.skill.Skill
import graycolonycraft.skill.ToolLimit
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Barrel
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.Chest
import org.bukkit.block.data.Directional
import org.bukkit.block.data.MultipleFacing
import org.bukkit.block.data.type.Lantern
import org.bukkit.block.data.type.Leaves
import org.bukkit.entity.Enderman
import org.bukkit.entity.FallingBlock
import org.bukkit.entity.ArmorStand
import org.bukkit.entity.Item
import org.bukkit.entity.ItemFrame
import org.bukkit.entity.Minecart
import org.bukkit.entity.Sheep
import org.bukkit.event.EventHandler
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPistonExtendEvent
import org.bukkit.event.block.BlockPistonRetractEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityChangeBlockEvent
import org.bukkit.event.world.WorldLoadEvent
import org.bukkit.event.world.WorldSaveEvent
import org.bukkit.event.world.WorldUnloadEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.block.BlockMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID

/**
 * The ground of a Lumberjack's Hut in a land of grass whose top layer is at y = 30. The builder carries, and the chest that pays is far from it.
 * What the server alone can show, as real drops, is tried there.
 */
internal class GroundTest {
    private inner class Carrier(override val hands: Hands?) : Builder {
        override val ticksOnTheWay = 0
        override val remark = ""
        private var released = false
        override val speed get() = speeds.first
        override val diggingSpeed get() = speeds.second
        override val toolLimit get() = limit
        override val toolsLast get() = lasting
        override fun hold(tool: ItemStack?) {
            shown = tool?.type
        }

        override fun learns(act: Act) {
            learnt += act
        }

        private fun answer(answer: (Boolean) -> Unit) {
            server.scheduler.runTaskLater(plugin, Runnable { if (!released) answer(true) }, 2)
        }

        override fun goTo(place: BlockPosition, answer: (Boolean) -> Unit) = answer(answer)
        override fun goToChest(chest: BlockPosition, building: Building, answer: (Boolean) -> Unit) = answer(answer)
        override fun release() {
            released = true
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
    private val design = Blueprints.LUMBERJACKS_HUT

    private fun position(x: Int, z: Int) = BlockPosition(world.key.toString(), x, 31, z)
    private val main by lazy {
        Building(UUID.randomUUID(), colony.id, "builders_hut", 1, position(-20, 0), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
    }
    private val site by lazy { Site(position(6, 6), Look.SOUTH) }
    private val chest get() = (world.blockAt(Stores(service).chestOf(main)!!).state as Chest).blockInventory
    private val hands get() = builds.handsAt(world, site)!!

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        // The plugin has buildings of its own that watch the same worlds. Only those of the test are looked at here.
        HandlerList.getRegisteredListeners(plugin).map { it.listener }.filterIsInstance<GroundWatch>().forEach(HandlerList::unregisterAll)
        world = SeeingWorld(server, 30)
        server.addWorld(world)
        for (x in -5..5) for (z in -5..5) world.loadChunk(x, z)
        // It can be saved.
        player = SeeingPlayer(server, "Player0").also(server::addPlayer)
        player.location = Location(world, 0.5, 31.0, -20.5)
        colony = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", position(0, 0), 1, Instant.EPOCH)
        storage = MemoryStorage(colony)
        storage.buildings += main
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        world.blockAt(Stores(service).chestOf(main)!!).type = Material.CHEST
        startBuilds()
    }

    @AfterEach
    fun stop() {
        service.close()
        MockBukkit.unmock()
    }

    /** What the board counts as new in the colony. */
    private val broughtIn = HashMap<Pair<UUID, Material>, Int>()

    /** Whether a courier brings what is missing. */
    private var isBrought = false

    /** Whether the builder is the one with a body. It never gets anywhere on foot. */
    private var walks = false
    private val puts = mutableListOf<Location>()

    /** What is seen in the hand of the builder. */
    private var shown: Material? = null

    /** How fast the builder places and digs. */
    private var speeds = 1.0 to 1.0
    private val learnt = mutableListOf<Act>()

    /** Which tools the builder may use. */
    private var limit = ToolLimit.NONE

    /** How many times as long a tool lasts in the hands of the builder. */
    private var lasting = 1.0

    private inner class StuckBody(start: Location) : Body {
        private var at: Location? = start.clone().also { puts += it }
        override val location get() = at?.clone()
        override val walking = false
        override fun walkTo(place: Location, slowly: Boolean) = Unit
        override fun putAt(place: Location) {
            if (place != at) puts += place.clone()
            at = place.clone()
        }

        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit
        override fun remove() {
            at = null
        }
    }

    private fun startBuilds() {
        val stores = Stores(service).apply {
            carrier = object : graycolonycraft.building.Carrier {
                override fun brings(building: Building, item: String, count: Int) = isBrought
            }
            brought = { id, type, count -> broughtIn.merge(id to type, count, Int::plus) }
        }
        builds = Builds(plugin, service, { 6000 }, stores) { world, site, of ->
            val hands = builds.handsAt(world, site)
            if (walks) WalkingBuilder(plugin, world.uid, site, of, Person { StuckBody(it) }, hands) else Carrier(hands)
        }
        builds.resume()
    }

    /** The block at a cell of the place, below the floor when [y] is negative. */
    private fun at(x: Int, y: Int, z: Int): Block = world.blockAt(site.at(Cell(x, y, z)))

    private fun Block.set(type: Material, drop: Material? = type.takeIf { it.isItem }): Block = also {
        it.type = type
        (it as BlockMock).setDrops(listOfNotNull(drop).map(ItemStack::of))
    }

    /** As a player does it, with the event. */
    private fun Block.placed(type: Material): Block = also { it.placing(type).callEvent() }

    private fun Block.placing(type: Material): BlockPlaceEvent {
        set(type)
        return BlockPlaceEvent(this, state, getRelative(BlockFace.DOWN), ItemStack.of(type.takeIf { it.isItem } ?: Material.STONE), player, true, EquipmentSlot.HAND)
    }

    private val floor get() = design.cells.filter { it.y == 0 && it.z > 0 }

    /** Two layers of dirt over the place and one block around it, behind the first row, where the core comes: how many blocks are in the place. */
    private fun hill(): Int = (-1..design.width).flatMap { x -> (1..design.depth).map { z -> Cell(x, 0, z) } }
        .flatMap { listOf(at(it.x, 0, it.z), at(it.x, 1, it.z)) }.onEach { it.set(Material.DIRT) }.let { floor.size * 2 }

    /** [deep] blocks are missing under each cell of the first row. */
    private fun hollow(deep: Int): List<Block> = design.cells.filter { it.y == 0 && it.z == 0 }.flatMap { cell -> (1..deep).map { at(cell.x, -it, cell.z) } }
        .onEach { it.type = Material.AIR }

    private fun look(of: Blueprint = design) = builds.look(world, site, of, colony)
    private fun work(): Groundwork = look().let { (refusal, work) ->
        assertNull(refusal)
        work
    }

    private fun order(shown: Groundwork? = null): BuildJob {
        player.inventory.setItemInMainHand(BuildingItem.of(design))
        var job: BuildJob? = null
        builds.start(player, colony, design, site, shown, { throw AssertionError(it) }) { job = it }
        val end = System.nanoTime() + 10_000_000_000
        while (job == null && System.nanoTime() < end) {
            server.scheduler.performOneTick()
            Thread.sleep(1)
        }
        messages()
        return job!!
    }

    private val building get() = service.buildingsOf(colony).single { it.type == design.name }
    private val state get() = builds.state(building)
    private val record get() = world.persistentDataContainer.keys.filter { it.key.startsWith("ground_") }

    private fun messages() =
        generateSequence { player.nextComponentMessage() }.map { PlainTextComponentSerializer.plainText().serialize(it) }.toList()

    private fun count(type: Material, blocks: Collection<Block> = emptyList()): Int = hands.count(type) +
        chest.contents.filterNotNull().filter { it.type == type }.sumOf { it.amount } +
        world.entities.filterIsInstance<Item>().filter { it.itemStack.type == type }.sumOf { it.itemStack.amount } + blocks.count { it.type == type }

    private fun until(what: String, most: Int = 20000, each: () -> Unit = {}, done: () -> Boolean) {
        repeat(most) {
            if (done()) return
            server.scheduler.performOneTick()
            each()
        }
        assertTrue(done(), "$what: $state")
    }

    private fun onBreak(what: (BlockBreakEvent) -> Unit) = server.pluginManager.registerEvents(object : Listener {
        @EventHandler
        fun on(event: BlockBreakEvent) = what(event)
    }, plugin)

    // ---- What is found

    @Test
    fun `a flat place needs nothing, says nothing and writes nothing`() {
        val work = work()
        assertTrue(work.isEmpty)
        assertNull(work.warning)
        assertEquals(emptyList<String>(), work.outlook)
        val job = order()
        assertEquals(emptyList<Any>(), record)
        assertNull(job.doing)
        assertFalse("ground" in job.outlook())
        assertEquals("under construction, 0 of ${design.steps.size} steps", state)
    }

    @Test
    fun `a hill is nature's, but not a block of it that a player has put there`() {
        val count = hill()
        assertNull(work().warning)
        assertEquals(count, work().clear.size)
        at(1, 1, 1).set(Material.AIR).placed(Material.DIRT)
        assertEquals("Will be taken down, and may be yours: 1 dirt.", work().warning)
    }

    @ParameterizedTest
    @ValueSource(strings = ["a wall", "a pillar", "a roof"])
    fun `what is built of earth and stone may be a player's, also without a mark`(what: String) {
        val blocks = when (what) {
            "a wall" -> (0..3).flatMap { x -> (0..2).map { at(x, it, 3) } }
            "a pillar" -> (0..2).map { at(2, it, 2) }
            else -> (0..3).flatMap { x -> (1..3).map { at(x, 3, it) } }
        }.filter { it != at(design.core!!.cell.x, it.y - 31, design.core!!.cell.z) }.onEach { it.set(Material.STONE) }
        assertEquals("Will be taken down, and may be yours: ${blocks.size} stone.", work().warning)
    }

    @Test
    fun `whatever nature does not make is listed with its number`() {
        at(1, 0, 1).set(Material.OAK_PLANKS)
        at(2, 0, 1).set(Material.OAK_PLANKS)
        at(3, 0, 1).set(Material.BRICKS)
        at(1, 0, 2).set(Material.POPPY)
        val work = work()
        assertEquals("Will be taken down, and may be yours: 2 oak planks, 1 block of bricks.", work.warning)
        assertEquals(listOf("Will be cleared away: 1 poppy."), work.outlook)
    }

    @ParameterizedTest
    @ValueSource(strings = ["CHEST", "RED_BED", "BEDROCK", "NETHER_PORTAL", "END_PORTAL_FRAME"])
    fun `what is never taken refuses the place by its name`(type: Material) {
        at(1, 1, 1).set(type)
        if (type == Material.CHEST) (at(1, 1, 1).state as Chest).blockInventory.addItem(ItemStack.of(Material.DIAMOND))
        val name = type.key.key.replace('_', ' ')
        assertTrue(look().first!!.startsWith("There is no room for the Lumberjack's Hut: $name at ${at(1, 1, 1).place()} is in the way. It is not taken"), look().first)
    }

    @Test
    fun `what a player has put there since the menu was shown refuses the order`() {
        at(1, 0, 1).set(Material.OAK_PLANKS)
        val shown = work()
        at(2, 0, 1).set(Material.OAK_PLANKS)
        var refused: String? = null
        builds.start(player, colony, design, site, shown, { refused = it }) { throw AssertionError() }
        assertEquals("Something stands here now that may be yours. Look again at what will be taken down.", refused)
        assertEquals(emptyList<Any>(), record)
        assertTrue(shown.isWithin(shown))
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 10, 11])
    fun `a hollow is filled when it is ten deep at most`(deep: Int) {
        for (y in 1..deep) at(1, -y, 1).type = Material.AIR
        val (refusal, work) = look()
        if (deep < 11) assertEquals(null to deep, refusal to work.fill.count { it.x == at(1, 0, 1).x && it.z == at(1, 0, 1).z })
        else assertTrue(refusal!!.startsWith("The Lumberjack's Hut needs ground within 10 blocks below its floor"), refusal)
    }

    @Test
    fun `lava, deep water and the ground of another building refuse the place`() {
        at(1, -1, 1).type = Material.LAVA
        assertTrue("cannot stand over lava" in look().first!!, look().first)
        for (y in 1..4) at(1, -y, 1).type = Material.WATER
        assertTrue("cannot stand in deep water" in look().first!!, look().first)
        at(1, -4, 1).type = Material.STONE
        assertEquals(3, work().fill.size)
    }

    @Test
    fun `water beside the place refuses it only where it would run in`() {
        val beside = at(-1, 0, 2)
        beside.type = Material.WATER
        assertTrue("water or lava" in look().first!!, look().first)
        beside.type = Material.AIR
        beside.getRelative(BlockFace.DOWN).type = Material.WATER
        assertNull(look().first)
        // A block that belongs to the building stays, and holds the water back. Lava is too close all the same.
        at(0, 0, 2).type = Material.matchMaterial(design.parts.getValue(Cell(0, 0, 2)).block)!!
        beside.type = Material.WATER
        assertNull(look().first)
        beside.type = Material.LAVA
        assertTrue("water or lava" in look().first!!, look().first)
    }

    @Test
    fun `a Fisher's Hut stands at a shore, and the water in front of it stays`() {
        val fisher = FISHERS_HUT_LEVELS.first()
        val shore = fisher.cells.filter { it.y == 0 && it.z == 0 }.map { at(it.x, -1, it.z) }
        // Behind the first row all is land. The water is two deep, under the row and before it.
        val out = at(0, 0, 0).getFace(at(0, 0, 1))!!.oppositeFace
        val water = shore.flatMap { row -> (0..6).map { row.getRelative(out, it) } }.flatMap { listOf(it, it.getRelative(BlockFace.DOWN)) }.onEach { it.type = Material.WATER }
        val (refusal, work) = look(fisher)
        assertNull(refusal)
        val under = shore.flatMap { listOf(it, it.getRelative(BlockFace.DOWN)) }.map { it.at() }.toSet()
        assertEquals(under, work.fill)
        assertTrue(water.size > under.size)
    }

    @ParameterizedTest
    @ValueSource(strings = ["nothing", "OAK_PLANKS", "DIRT_PATH", "FARMLAND", "WATER", "placed", "OAK_DOOR"])
    fun `at the edge of a filled place steps lead down, but never at a player's things`(beside: String) {
        // The whole land here is three blocks lower.
        for (x in -12..18) for (z in -12..18) for (y in 28..30) world.getBlockAt(x, y, z).type = Material.AIR
        val under = design.cells.filter { it.y == 0 }.size * 3
        val all = work().fill.size
        assertTrue(all > under)
        val out = at(0, 0, 0).getFace(at(1, 0, 0))!!.oppositeFace
        val foot = at(0, -3, 2).getRelative(out, 2)
        when (beside) {
            "nothing" -> return assertTrue(foot.at() in work().fill)
            "placed" -> foot.placed(Material.DIRT)
            else -> foot.type = Material.valueOf(beside)
        }
        val fill = work().fill
        assertTrue(fill.size in under until all)
        for (dx in -1..1) for (dz in -1..1) for (y in 0..2) assertFalse(foot.getRelative(dx, y, dz).at() in fill && at(0, -1, 0).getRelative(out, 0) != foot.getRelative(dx, y, dz) && !isUnder(foot.getRelative(dx, y, dz)), "$dx $dz")
    }

    private fun isUnder(block: Block) = design.cells.any { it.y == 0 && at(it.x, 0, it.z).let { above -> above.x == block.x && above.z == block.z } }

    /** An oak of four logs with leaves of nature around its top. */
    private fun oak(foot: Block): List<Block> {
        val logs = (0..3).map { foot.getRelative(0, it, 0).set(Material.OAK_LOG) }
        for (dx in -2..2) for (dz in -2..2) for (y in 2..4) foot.getRelative(dx, y, dz).takeIf { it.isEmpty }?.let { leaf ->
            leaf.set(Material.OAK_LEAVES, null)
            leaf.blockData = (leaf.blockData as Leaves).apply {
                isPersistent = false
                distance = 1
            }
        }
        return logs
    }

    @Test
    fun `a tree in the place goes with all its logs, one outside only with the leaves that reach in`() {
        val inside = oak(at(2, 0, 2))
        val out = at(0, 0, 0).getFace(at(1, 0, 0))!!.oppositeFace
        val outside = oak(at(0, 0, 3).getRelative(out, 1))
        val work = work()
        assertNull(work.warning)
        assertTrue(work.clear.keys.containsAll(inside.map { it.at() }))
        assertEquals(emptyList<Any>(), work.clear.keys.filter { key -> outside.any { it.at() == key } })
        val leaves = work.clear.filterValues { it.type == Material.OAK_LEAVES }.keys
        assertTrue(leaves.isNotEmpty() && leaves.all { at -> design.cells.any { site.at(it) == at } })
    }

    @Test
    fun `a player's sand is still his where it lands, and no more when it is broken`() {
        val (high, low) = at(1, 3, 2) to at(1, 0, 2)
        high.type = Material.SAND
        BlockPlaceEvent(high, high.state, high.getRelative(BlockFace.DOWN), ItemStack.of(Material.SAND), player, true, EquipmentSlot.HAND).callEvent()
        assertTrue(high in PlacedGround)
        val falling = world.spawn(high.location, FallingBlock::class.java)
        EntityChangeBlockEvent(falling, high, Material.AIR.createBlockData()).callEvent()
        assertFalse(high in PlacedGround)
        EntityChangeBlockEvent(falling, low, Material.SAND.createBlockData()).callEvent()
        low.type = Material.SAND
        assertTrue(low in PlacedGround)
        BlockBreakEvent(low, player).callEvent()
        assertFalse(low in PlacedGround)
    }

    @Test
    fun `no log of a tree in the place is left in the air beside it`() {
        val out = at(0, 0, 0).getFace(at(1, 0, 0))!!.oppositeFace
        val branch = oak(at(0, 0, 3)).last().getRelative(out).set(Material.OAK_LOG)
        assertTrue(design.cells.none { site.at(it) == branch.at() })
        assertTrue(branch.at() in work().clear)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `a torch on a block in the place goes with it, but not when it is on the ground of another building`(isOthers: Boolean) {
        at(0, 0, 2).set(Material.OAK_PLANKS)
        val out = at(1, 0, 0).getFace(at(0, 0, 0))!!
        val torch = at(0, 0, 2).getRelative(out)
        torch.type = Material.WALL_TORCH
        torch.blockData = (torch.blockData as Directional).apply { facing = out }
        if (isOthers) {
            val home = Blueprints.all.getValue("residence")
            val place = BlockPosition(world.key.toString(), torch.x + home.width - 1, 31, torch.z - 1)
            service.add(Building(UUID.randomUUID(), colony.id, home.name, 1, place, Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)) {}
            assertEquals("There is no room for the Lumberjack's Hut: wall torch at ${torch.place()} is in the way.", look().first)
        } else {
            assertEquals("Will be taken down, and may be yours: 1 oak plank, 1 wall torch.", work().warning)
        }
    }

    /** The building has nothing in that cell, so what stands there would not be in its way. */
    @ParameterizedTest
    @ValueSource(strings = ["VINE", "GLOW_LICHEN"])
    fun `what a player has put on the side of a block that goes is named, also in an empty cell of the building`(type: Material) {
        val cell = design.cells.first { it !in design.parts && it.x > 0 && it.x < design.width - 1 && it.z > 1 && it != design.core?.cell }
        val (plant, planks) = at(cell.x, cell.y, cell.z) to at(cell.x + 1, cell.y, cell.z).set(Material.OAK_PLANKS)
        plant.placed(type)
        // The mock does not know the faces of lichen. Then it could hang on any block.
        val data = plant.blockData as? MultipleFacing
        if (data != null) plant.blockData = data.apply { setFace(plant.getFace(planks)!!, true) }
        assertEquals("1 ${type.key.key.replace('_', ' ')}, 1 oak plank".split(", ").toSet(), work().warning!!.substringAfter(": ").removeSuffix(".").split(", ").toSet())
        // On another one it is none of the builder's business.
        plant.blockData = (data ?: return).apply { setFace(plant.getFace(planks)!!, false) }
        assertEquals("1 oak plank", work().warning!!.substringAfter(": ").removeSuffix("."))
    }

    @ParameterizedTest
    @CsvSource("TORCH,0,1", "OAK_SIGN,0,1", "RAIL,0,1", "OAK_PRESSURE_PLATE,0,1", "WALL_TORCH,1,0", "OAK_WALL_SIGN,1,0", "LADDER,1,0", "POPPY,0,1",
        "OAK_DOOR,0,1", "WHITE_BANNER,0,1", "WHITE_WALL_BANNER,1,0", "WHITE_CARPET,0,1", "WHEAT,0,1", "OAK_SAPLING,0,1", "LEVER,1,0", "COCOA,1,0", "AMETHYST_CLUSTER,1,0",
        "BELL,0,1", "LANTERN,0,1", "LANTERN,0,-1", "ANVIL,0,1", "SAND,0,1", "WHITE_CONCRETE_POWDER,0,1", "SCAFFOLDING,1,0", "SCAFFOLDING,0,1")
    fun `a block stays while something is on it that a player has put there since`(type: Material, aside: Int, up: Int) {
        val planks = at(1, 1, 2).set(Material.OAK_PLANKS)
        order(work())
        val thing = at(1 + aside, 1 + up, 2).placed(type)
        val data = thing.blockData
        if (aside == 1 && data is Directional) thing.blockData = data.apply { facing = planks.getFace(thing)!!.let { if (type == Material.COCOA) it.oppositeFace else it } }
        if (data is Lantern) thing.blockData = data.apply { isHanging = up < 0 }
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(listOf(Material.OAK_PLANKS, type), listOf(planks.type, thing.type))
        assertTrue("${thing.describe()} is in the way: it would come loose" in state, state)
        BlockBreakEvent(thing, player).callEvent()
        thing.type = Material.AIR
        until("the planks are gone") { planks.type != Material.OAK_PLANKS }
        assertEquals(1, count(Material.OAK_PLANKS))
    }

    /** Nobody has put the sand there, so it may fall. But what is on it falls too. */
    @Test
    fun `an anvil on sand on a block keeps all of them`() {
        val planks = at(1, 0, 2).set(Material.OAK_PLANKS)
        order(work())
        val sand = at(1, 1, 2).set(Material.SAND)
        val anvil = at(1, 2, 2).placed(Material.ANVIL)
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(listOf(Material.OAK_PLANKS, Material.SAND, Material.ANVIL), listOf(planks, sand, anvil).map { it.type })
        assertTrue("${anvil.describe()} is in the way: it would come loose" in state, state)
    }

    /** It would run into the place, and from there on. */
    @ParameterizedTest
    @ValueSource(strings = ["WATER", "LAVA"])
    fun `a block stays while water or lava is beside it that came since`(liquid: Material) {
        val planks = at(1, 0, 2).set(Material.OAK_PLANKS)
        order(work())
        val beside = at(2, 0, 2).also { it.type = liquid }
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(Material.OAK_PLANKS, planks.type)
        assertTrue("${beside.describe()} would flow in" in state, state)
        beside.type = Material.AIR
        until("the planks are gone") { planks.type != Material.OAK_PLANKS }
    }

    @Test
    fun `dirt does not come over a cart in the hollow`() {
        val hollow = hollow(1)
        order(work())
        val cart = world.spawn(hollow.first().location.add(0.5, 0.0, 0.5), Minecart::class.java)
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        repeat(12000) { server.scheduler.performOneTick() }
        assertTrue(hollow.first().isEmpty)
        assertTrue("minecart is in the way" in state, state)
        cart.remove()
        until("the hollow is full") { hollow.all { it.type == Material.DIRT } }
    }

    /** The event marks the dirt as somebody's. That must not stick to the grass that comes back when there is no dirt after all. */
    @Test
    fun `grass is filled over also when the dirt was gone at the first try`() {
        val grass = hollow(1).first().also { it.type = Material.SHORT_GRASS }
        var happened = 0
        val listener = object : Listener {
            @EventHandler
            fun on(event: BlockPlaceEvent) {
                if (event.blockPlaced == grass && happened++ == 0) hands.take(Material.DIRT, hands.count(Material.DIRT))
            }
        }
        server.pluginManager.registerEvents(listener, plugin)
        order(work())
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        until("it was tried") { happened > 0 }
        assertEquals(Material.SHORT_GRASS, grass.type)
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        until("the grass is filled over") { grass.type == Material.DIRT }
    }

    /** Some protection plugins refuse so, and do not cancel the event. */
    @Test
    fun `grass is filled over when who refused the dirt allows it later`() {
        val grass = hollow(1).first().also { it.type = Material.SHORT_GRASS }
        var happened = 0
        val listener = object : Listener {
            @EventHandler
            fun on(event: BlockPlaceEvent) {
                if (event.blockPlaced == grass && happened++ == 0) event.setBuild(false)
            }
        }
        server.pluginManager.registerEvents(listener, plugin)
        order(work())
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        until("it was refused") { happened > 0 }
        assertEquals(Material.SHORT_GRASS, grass.type)
        assertFalse(grass in PlacedGround)
        until("the grass is filled over") { grass.type == Material.DIRT }
    }

    /** The question is asked again after the event, as it is when a block is taken. */
    @ParameterizedTest
    @ValueSource(strings = ["minecart", "farmland"])
    fun `dirt does not come over what a listener has brought while it is put down`(what: String) {
        val hollow = hollow(1)
        val first = hollow.first()
        var happened = 0
        val listener = object : Listener {
            @EventHandler
            fun on(event: BlockPlaceEvent) {
                if (event.blockPlaced != first || happened++ > 0) return
                if (what == "minecart") world.spawn(first.location.clone().add(0.5, 0.0, 0.5), Minecart::class.java)
                else first.getRelative(BlockFace.DOWN).type = Material.FARMLAND
            }
        }
        server.pluginManager.registerEvents(listener, plugin)
        order(work())
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(1, happened)
        assertTrue(first.isEmpty)
        assertTrue("$what" in state && "is in the way" in state, state)
        assertEquals(64, count(Material.DIRT, hollow))
    }

    /** Nobody is put beside what hurts. With 1 there is a good place further away, with 12 there is none at all. */
    @ParameterizedTest
    @ValueSource(ints = [1, 12])
    fun `with magma in the place and around it the builder gets on, and is put beside none of it`(wide: Int) {
        walks = true
        val hollow = hollow(1)
        for (x in -wide until design.width + wide) for (z in -wide until design.depth + wide) {
            if ((x !in 0 until design.width || z !in 0 until design.depth) && (wide == 1 || (x + z) % 2 == 0)) at(x, -1, z).type = Material.MAGMA_BLOCK
        }
        val magma = listOf(at(1, 0, 1), at(2, 0, 2)).onEach { it.set(Material.MAGMA_BLOCK) }
        order(work())
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        until("the ground is ready") { record.isEmpty() }
        assertTrue(hollow.all { it.type == Material.DIRT })
        assertTrue(magma.none { it.type == Material.MAGMA_BLOCK })
        assertEquals(2, count(Material.MAGMA_BLOCK))
        assertEquals(64, count(Material.DIRT, hollow))
        assertEquals(emptyList<Location>(), puts.filter { it.harmBeside() != null })
    }

    @Test
    fun `when lava comes beside the place the builder with a body says so, and goes on when it is gone`() {
        walks = true
        val stone = at(0, 0, 1).set(Material.STONE)
        order(work())
        val lava = at(-1, 0, 1).also { it.type = Material.LAVA }
        repeat(3000) { server.scheduler.performOneTick() }
        assertEquals(Material.STONE, stone.type)
        assertTrue("lava" in state, state)
        lava.type = Material.AIR
        until("the stone is gone") { stone.type != Material.STONE }
        assertEquals(emptyList<Location>(), puts.filter { it.harmBeside() != null })
    }

    @Test
    fun `an armour stand in the hollow is not buried`() {
        val hollow = hollow(1)
        order(work())
        world.spawn(hollow.first().location.add(0.5, 0.0, 0.5), ArmorStand::class.java)
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        repeat(12000) { server.scheduler.performOneTick() }
        assertTrue(hollow.first().isEmpty)
        assertTrue("armor stand" in state, state)
    }

    @ParameterizedTest
    @ValueSource(strings = ["FARMLAND", "DIRT_PATH"])
    fun `a field or a path under the floor is named, because it would turn to dirt`(type: Material) {
        val field = at(1, -1, 1).set(type, Material.DIRT)
        assertEquals("Will be taken down, and may be yours: 1 ${type.key.key.replace('_', ' ')}.", work().warning)
        order(work())
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        until("it is dirt") { field.type == Material.DIRT }
    }

    @Test
    fun `dirt does not come over a field that was made in the hollow since`() {
        val hollow = hollow(1).first()
        order(work())
        val field = hollow.getRelative(BlockFace.DOWN).also { it.type = Material.FARMLAND }
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        repeat(12000) { server.scheduler.performOneTick() }
        assertTrue(hollow.isEmpty)
        assertTrue("${field.describe()} is in the way: it would turn to dirt" in state, state)
    }

    @ParameterizedTest
    @CsvSource("FARMLAND,false", "FARMLAND,true", "SUGAR_CANE,false", "SUGAR_CANE,true")
    fun `water that a field or cane beside the place needs is not filled over, unless there is other water`(type: Material, hasOther: Boolean) {
        val water = at(0, -1, 0).also { it.type = Material.WATER }
        val out = at(1, 0, 0).getFace(at(0, 0, 0))!!
        val soil = water.getRelative(out)
        val dry = if (type == Material.FARMLAND) soil else soil.getRelative(BlockFace.UP)
        dry.type = type
        if (hasOther) soil.getRelative(out).type = Material.WATER
        assertEquals(if (hasOther) null else "The Lumberjack's Hut cannot stand here: ${dry.describe()} would lose its water.", look().first)
    }

    /** The torch goes with the planks, and is out of the place: nothing else asks what is beside it. */
    @Test
    fun `water that would run to where a torch beside the place was refuses it`() {
        at(0, 0, 2).set(Material.OAK_PLANKS)
        val out = at(1, 0, 0).getFace(at(0, 0, 0))!!
        val torch = at(0, 0, 2).getRelative(out)
        torch.type = Material.WALL_TORCH
        torch.blockData = (torch.blockData as Directional).apply { facing = out }
        assertNull(look().first)
        val water = torch.getRelative(out).also { it.type = Material.WATER }
        assertEquals("The Lumberjack's Hut cannot stand right beside water or lava: ${water.describe()} is too close.", look().first)
    }

    /** Sand over the place would fall in, so it goes too. */
    @Test
    fun `a frame on sand over the place refuses it`() {
        val sand = at(1, design.height, 2).set(Material.SAND)
        assertTrue(sand.at() in work().clear)
        val out = BlockFace.EAST
        val frame = world.spawn(sand.location.clone().add(0.5, 0.5, 0.5).add(out.direction.multiply(0.6)), ItemFrame::class.java)
        frame.setFacingDirection(out, true)
        assertEquals("There is no room for the Lumberjack's Hut: something hangs on ${sand.describe()}.", look().first)
    }

    @Test
    fun `a cart in the hollow refuses the place`() {
        val hollow = hollow(1).first()
        val cart = world.spawn(hollow.location.add(0.5, 0.0, 0.5), Minecart::class.java)
        assertEquals("There is no room for the Lumberjack's Hut: a minecart is in the way at ${hollow.place()}.", look().first)
        cart.remove()
        assertNull(look().first)
    }

    @Test
    fun `cane in the place goes, so it may lose its water`() {
        at(1, -1, 2).type = Material.WATER
        at(2, 0, 2).set(Material.SUGAR_CANE)
        assertEquals("Will be taken down, and may be yours: 1 sugar cane.", work().warning)
    }

    @Test
    fun `for dirt that a courier brings he waits without a word to the owner`() {
        val hollow = hollow(1)
        isBrought = true
        order(work())
        until("he waits") { "the courier brings dirt" in state }
        messages()
        repeat(2000) { server.scheduler.performOneTick() }
        val progress = builds.progress(colony).single()
        assertTrue("the courier brings dirt" in state, state)
        assertEquals(listOf(null, null), listOf(builds.callFor(progress), progress.lacks))
        assertEquals(emptyList<String>(), messages())
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        until("the hollow is full") { hollow.all { it.type == Material.DIRT } }
    }

    @Test
    fun `a block stays while a frame hangs on it`() {
        val planks = at(1, 1, 2).set(Material.OAK_PLANKS)
        order(work())
        val out = listOf(BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST).first { planks.getRelative(it) == at(2, 1, 2) }
        val frame = world.spawn(planks.location.clone().add(0.5, 0.5, 0.5).add(out.direction.multiply(0.6)), ItemFrame::class.java)
        frame.setFacingDirection(out, true)
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(Material.OAK_PLANKS, planks.type)
        assertTrue("item frame is in the way" in state, state)
        frame.remove()
        until("the planks are gone") { planks.type != Material.OAK_PLANKS }
    }

    @Test
    fun `grass that grew on a block does not keep it`() {
        val planks = at(1, 1, 2).set(Material.OAK_PLANKS)
        order(work())
        at(1, 2, 2).type = Material.SHORT_GRASS
        until("the planks are gone") { planks.type != Material.OAK_PLANKS }
    }

    @Test
    fun `the list is the same after it was written`() {
        hill()
        at(1, 0, 1).set(Material.OAK_PLANKS)
        at(3, -1, 3).type = Material.AIR
        val work = work()
        val id = UUID.randomUUID()
        work.writeTo(world, id)
        val read = Groundwork.readFrom(world, id)!!
        assertEquals(work.clear.toMap() to work.fill.toSet(), read.clear.toMap() to read.fill.toSet())
        Groundwork.forget(world, id)
        assertNull(Groundwork.readFrom(world, id))
        assertEquals(emptyList<Any>(), record)
    }

    // ---- What is done

    /** In every tick there is as much dirt as at the beginning: in the ground, in the chest, in the hands and on the ground. */
    @ParameterizedTest
    @ValueSource(strings = ["to the end", "a stop", "a crash in the list", "a cancel"])
    fun `hill and hollow become level, no dirt is made or lost, and it goes on after a stop`(what: String) {
        val hill = hill()
        val hollow = hollow(1)
        val place = design.cells.map { at(it.x, it.y, it.z) } + hollow
        val before = count(Material.DIRT, place)
        assertEquals(hill, before)
        chest.addItem(ItemStack.of(Material.IRON_SHOVEL))
        var job = order()
        assertEquals("clears the ground, 0 of $hill blocks", job.doing)
        fun check() = assertEquals(before, count(Material.DIRT, place))
        until("half of it is gone", each = ::check) { place.count { it.type == Material.DIRT } <= hill / 2 }
        assertTrue("the builder clears the ground, " in state, state)
        val all = place.filter { it.type == Material.DIRT }.toSet()
        when (what) {
            "a stop" -> {
                builds.close()
                server.scheduler.cancelTasks(plugin)
                // The places, the kinds, and when the plugin was there last.
                assertEquals(3, record.size)
                startBuilds()
                assertEquals(all, place.filter { it.type == Material.DIRT }.toSet())
            }
            // The list in the world is never longer than what is still there.
            "a crash in the list" -> assertTrue(Groundwork.readFrom(world, building.id)!!.clear.keys.all { world.blockAt(it).type == Material.DIRT })
            "a cancel" -> {
                builds.cancel(colony)
                service.untilStored(storage)
                until("it is given up") { service.buildingsOf(colony).none { it.type == design.name } }
                repeat(400) { server.scheduler.performOneTick().also { check() } }
                assertEquals(all, place.filter { it.type == Material.DIRT }.toSet())
                assertEquals(emptyList<Any>(), record)
                // All is back in the chest, the shovel too.
                assertTrue(hands.isBare)
                assertEquals(1, chest.contents.count { it?.type == Material.IRON_SHOVEL })
                return
            }
        }
        until("the hollow is filled", each = ::check) { hollow.all { it.type == Material.DIRT } }
        until("the shovel is back", each = ::check) { hands.tool == null && record.isEmpty() }
        val shovel = chest.contents.single { it?.type == Material.IRON_SHOVEL }!!
        assertEquals(hill, (shovel.itemMeta as Damageable).damage)
        assertTrue(design.cells.all { it == design.core!!.cell || at(it.x, it.y, it.z).type.isAir })
        design.steps.filter { it !== design.core }.forEach { chest.addItem(plain(it.item)) }
        until("the building stands") { building.state == BuildingState.FINISHED }
    }

    /** So long that it never feels a use. */
    @Test
    fun `the skill of the builder saves his tool`() {
        lasting = 1e12
        val hill = hill()
        chest.addItem(ItemStack.of(Material.IRON_SHOVEL))
        order()
        until("the hill is gone and the shovel is back") { count(Material.DIRT) >= hill && hands.tool == null && record.isEmpty() }
        assertEquals(0, (chest.contents.single { it?.type == Material.IRON_SHOVEL }!!.itemMeta as Damageable).damage)
    }

    @Test
    fun `dirt that is missing is asked for like any material, and the rest is not begun`() {
        val hollow = hollow(1)
        val job = order()
        design.steps.filter { it !== design.core }.forEach { chest.addItem(plain(it.item)) }
        repeat(400) { server.scheduler.performOneTick() }
        assertEquals("the chest of the Builder's Hut has no dirt, and the ground needs ${hollow.size}", job.waiting)
        assertEquals(1, messages().count { "has no dirt" in it })
        assertEquals(1, job.done)
        val need = builds.needs(world, building)!!.first()
        assertEquals(Triple("dirt", hollow.size, hollow.size), Triple(need.item, need.needed, need.missing))
        // The board says it too.
        val now = builds.progress(colony).first()
        assertEquals("dirt" to hollow.size, now.lacks)
        assertEquals("fills the ground, 0 of ${hollow.size} blocks", now.doing)
        assertEquals("Put ${hollow.size} dirt into the Builder's Hut", builds.callFor(now)!!.todo)
        chest.addItem(ItemStack.of(Material.DIRT, hollow.size))
        until("it is filled") { hollow.all { it.type == Material.DIRT } }
        assertEquals(0, count(Material.DIRT))
        assertFalse(hollow.any { it in PlacedGround })
    }

    /** What he digs is new in the colony when it gets into a store. What he has put into the ground again never got there, and dirt from the chest is not new. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `what he brings home counts once for the board, also with a stop`(isStopped: Boolean) {
        val stones = (1..3).map { at(it, 0, 1).set(Material.STONE, Material.COBBLESTONE) }
        val dirt = at(1, 0, 2).set(Material.DIRT)
        val hollow = hollow(1)
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        order(work())
        until("he has dug it") { (stones + dirt).all { it.isEmpty } && hands.count(Material.COBBLESTONE) == 3 }
        if (isStopped) {
            builds.close()
            server.scheduler.cancelTasks(plugin)
            startBuilds()
        }
        until("the hollow is full") { hollow.all { it.type == Material.DIRT } }
        design.steps.filter { it !== design.core }.forEach { chest.addItem(plain(it.item)) }
        until("the building stands") { building.state == BuildingState.FINISHED }
        until("all is home") { hands.isBare }
        assertEquals(3, broughtIn[colony.id to Material.COBBLESTONE])
        assertTrue(broughtIn.getOrDefault(colony.id to Material.DIRT, 0) <= 1, "$broughtIn")
        assertEquals(setOf(Material.COBBLESTONE), broughtIn.keys.map { it.second }.toSet() - Material.DIRT)
    }

    @Test
    fun `with full hands and full chests it waits and says so, and nothing is lost`() {
        hill()
        for (i in 0 until chest.size) chest.setItem(i, ItemStack.of(Material.GRAVEL, 64))
        val job = order()
        hands.add(Material.COBBLESTONE, 36 * 64)
        val before = design.cells.map { at(it.x, it.y, it.z).type }
        repeat(400) { server.scheduler.performOneTick() }
        assertEquals("the chest of the Builder's Hut is full", job.waiting)
        assertEquals(before, design.cells.map { at(it.x, it.y, it.z).type })
        assertEquals(36 * 64, hands.count(Material.COBBLESTONE))
    }

    @Test
    fun `what another plugin refuses stays, and the owner reads where`() {
        val block = at(1, 0, 1).set(Material.OAK_PLANKS)
        var refuses = true
        val by = mutableListOf<UUID>()
        onBreak {
            by += it.player.uniqueId
            it.isCancelled = refuses
        }
        val job = order(work())
        repeat(200) { server.scheduler.performOneTick() }
        assertEquals("another plugin or a protected area does not allow the block at ${block.place()} to be removed", job.waiting)
        assertEquals(Material.OAK_PLANKS to 0, block.type to count(Material.OAK_PLANKS))
        assertEquals(setOf(player.uniqueId), by.toSet())
        refuses = false
        until("it goes") { block.type.isAir }
        assertEquals(1, count(Material.OAK_PLANKS))
    }

    @Test
    fun `what a player puts into the place later is not taken, also where the list had the same`() {
        val first = at(1, 0, 1).set(Material.OAK_PLANKS)
        val dirt = at(2, 0, 2).also { hill() }
        first.set(Material.OAK_PLANKS)
        order(work())
        until("the planks are gone") { first.type.isAir }
        first.placed(Material.OAK_PLANKS)
        // Somebody digs one block of the hill away and puts one there.
        if (dirt.type == Material.DIRT) dirt.type = Material.AIR
        dirt.placed(Material.DIRT)
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(Material.OAK_PLANKS to Material.DIRT, first.type to dirt.type)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `earth that a piston pushes or pulls into a hill is still a player's`(isPushed: Boolean) {
        hill()
        // Two in a row: one comes to where the other was.
        val (first, second) = at(1, 1, 2) to at(2, 1, 2)
        val way = first.getFace(second)!!
        first.placed(Material.DIRT)
        assertEquals("Will be taken down, and may be yours: 1 dirt.", work().warning)
        val blocks = listOf(first, second)
        val piston = first.getRelative(way.oppositeFace)
        (if (isPushed) BlockPistonExtendEvent(piston, blocks, way) else BlockPistonRetractEvent(piston, blocks, way)).callEvent()
        assertFalse(first in PlacedGround)
        assertTrue(second in PlacedGround)
        assertFalse(second.getRelative(way) in PlacedGround)
        assertEquals("Will be taken down, and may be yours: 1 dirt.", work().warning)
    }

    @Test
    fun `a plant that a player puts into the place after the order is not built over`() {
        val cell = design.steps.first { it.cell.y == 0 && it.cell != design.core!!.cell && it.parts.size == 1 }.cell
        val job = order()
        val plant = at(cell.x, cell.y, cell.z).placed(Material.SHORT_GRASS)
        design.steps.forEach { step -> step.item?.let { item -> Material.matchMaterial(item)?.takeIf { it.isItem }?.let { chest.addItem(ItemStack.of(it)) } } }
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(Material.SHORT_GRASS, plant.type)
        assertTrue("short grass" in job.waiting.orEmpty() && "is in the way" in job.waiting.orEmpty(), job.waiting)
    }

    @Test
    fun `where water has washed a plant away dirt goes in`() {
        val hollow = hollow(1)
        order(work())
        hollow.first().placed(Material.SHORT_GRASS).type = Material.WATER
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        until("the hollow is full") { hollow.all { it.type == Material.DIRT } }
    }

    /** The player has confirmed the planks that stood there, and not the others. */
    @ParameterizedTest
    @ValueSource(strings = ["placed", "fallen", "pushed", "pulled", "enderman", "twice"])
    fun `another block of the same kind as the confirmed one is not taken`(how: String) {
        val planks = at(1, 0, 1).set(Material.OAK_PLANKS)
        order(work())
        when (how) {
            "placed" -> planks.set(Material.AIR).placed(Material.OAK_PLANKS)
            "fallen" -> EntityChangeBlockEvent(world.spawn(planks.location, FallingBlock::class.java), planks, planks.blockData).callEvent()
            "pushed" -> BlockPistonExtendEvent(planks.getRelative(-2, 0, 0), listOf(planks.getRelative(-1, 0, 0)), BlockFace.EAST).callEvent()
            "pulled" -> BlockPistonRetractEvent(planks.getRelative(-2, 0, 0), listOf(planks.getRelative(-1, 0, 0)), BlockFace.EAST).callEvent()
            "enderman" -> EntityChangeBlockEvent(world.spawn(planks.location, Enderman::class.java), planks, planks.blockData).callEvent()
            else -> repeat(2) {
                BlockBreakEvent(planks, player).callEvent()
                planks.set(Material.AIR).placed(Material.OAK_PLANKS)
            }
        }
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(Material.OAK_PLANKS, planks.type)
    }

    /** Water, fire, a tree that grows, moss from bone meal, an explosion, and what another plugin puts there without a word. */
    @ParameterizedTest
    @ValueSource(strings = ["AIR", "WATER", "FIRE", "OAK_LOG", "MOSS_BLOCK", "GOLD_BLOCK", "CHEST"])
    fun `where something else is than what was confirmed nothing is taken`(now: Material) {
        val planks = at(1, 0, 1).set(Material.OAK_PLANKS)
        order(work())
        planks.type = now
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(now, planks.type)
        assertEquals(0, count(Material.OAK_PLANKS))
    }

    @Test
    fun `a barrel that was empty when it was confirmed is not taken when things are in it`() {
        val barrel = at(1, 0, 1).set(Material.BARREL)
        val job = order(work())
        (barrel.getState(false) as Barrel).inventory.addItem(ItemStack.of(Material.DIAMOND))
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(Material.BARREL, barrel.type)
        assertTrue("things are in it" in job.waiting.orEmpty(), job.waiting)
    }

    /** The chunk was saved with the new planks, and the world before that with the old list. */
    @ParameterizedTest
    @ValueSource(ints = [1, 2])
    fun `a crash that brings the old list back does not take what came since`(times: Int) {
        val planks = at(1, 0, 1).set(Material.OAK_PLANKS)
        order(work())
        val old = Groundwork.readFrom(world, building.id)!!
        repeat(times) {
            BlockBreakEvent(planks, player).callEvent()
            planks.set(Material.AIR).placed(Material.OAK_PLANKS)
        }
        val id = building.id
        builds.close()
        server.scheduler.cancelTasks(plugin)
        Groundwork.forget(world, id)
        old.writeTo(world, id)
        startBuilds()
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(Material.OAK_PLANKS, planks.type)
    }

    @Test
    fun `what comes while nobody works on the building leaves its list in the world`() {
        val planks = at(1, 0, 1).set(Material.OAK_PLANKS)
        val id = UUID.randomUUID()
        work().writeTo(world, id)
        assertTrue(planks.at() in Groundwork.readFrom(world, id)!!.clear)
        planks.set(Material.AIR).placed(Material.OAK_PLANKS)
        assertFalse(planks.at() in Groundwork.readFrom(world, id)!!.clear)
        // The next order knows them again.
        order(work())
        until("the planks are gone") { planks.type.isAir }
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `after a time without the plugin nothing is taken, and after a clean stop it goes on`(isWithout: Boolean) {
        val planks = at(1, 0, 1).set(Material.OAK_PLANKS)
        order(work())
        builds.close()
        server.scheduler.cancelTasks(plugin)
        if (isWithout) (world as SeeingWorld).passed += 100
        startBuilds()
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(if (isWithout) Material.OAK_PLANKS else Material.AIR, planks.type.let { if (it == Material.OAK_PLANKS) it else Material.AIR })
        assertEquals(if (isWithout) 0 else 1, count(Material.OAK_PLANKS))
    }

    /** What a crash brings back is as old as the last save. So the time is written then, and not only at a stop. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `a world that comes later or back after a crash keeps its list only when it has not gone on without the plugin`(isSaved: Boolean) {
        val planks = at(1, 0, 1).set(Material.OAK_PLANKS)
        val id = UUID.randomUUID()
        work().writeTo(world, id)
        (world as SeeingWorld).passed += 100
        if (isSaved) WorldSaveEvent(world).callEvent()
        WorldLoadEvent(world).callEvent()
        assertEquals(isSaved, planks.at() in Groundwork.readFrom(world, id)!!.clear)
    }

    /** Sand that falls in is taken as part of the hill, but only while the plugin sees who puts it there. */
    @ParameterizedTest
    @CsvSource("true,true", "true,false", "false,true", "false,false")
    fun `sand that came while the plugin was away stays, also after one more start`(isWithout: Boolean, isCleared: Boolean) {
        if (!isCleared) at(1, 0, 1).set(Material.OAK_PLANKS)
        hollow(1)
        order(work())
        val sand = at(3, 0, 3)
        repeat(2) {
            builds.close()
            server.scheduler.cancelTasks(plugin)
            if (it == 0) {
                sand.set(Material.SAND)
                if (isWithout) (world as SeeingWorld).passed += 100
            }
            startBuilds()
        }
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(if (isWithout) 0 else 1, count(Material.SAND))
        assertEquals(isWithout, sand.type == Material.SAND)
        // The ground is done with, and the building goes on as far as it can.
        assertEquals(emptyList<Any>(), record)
        assertTrue("cobblestone stairs" in state, state)
    }

    /** The job lives on while its world is away. The one that comes back can have a player's planks where the old ones were. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `a job whose world comes back takes only what the list there says`(isWithout: Boolean) {
        val planks = at(1, 0, 1).set(Material.OAK_PLANKS)
        order(work())
        WorldSaveEvent(world).callEvent()
        if (isWithout) (world as SeeingWorld).passed += 100
        WorldLoadEvent(world).callEvent()
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(isWithout, planks.type == Material.OAK_PLANKS)
        assertEquals(if (isWithout) 0 else 1, count(Material.OAK_PLANKS))
        assertEquals(emptyList<Any>(), record)
    }

    @Test
    fun `while the place is not loaded nothing is taken, and then it goes on`() {
        val planks = at(1, 0, 1).set(Material.OAK_PLANKS)
        order(work())
        val chunks = world.loadedChunks.toList()
        chunks.forEach { it.unload() }
        repeat(2000) { server.scheduler.performOneTick() }
        chunks.forEach { it.load() }
        assertEquals(Material.OAK_PLANKS, planks.type)
        until("the planks are gone") { planks.type != Material.OAK_PLANKS }
        assertEquals(1, count(Material.OAK_PLANKS))
    }

    /** A log of a tree whose chunk is not there, while the place of the building is. */
    @Test
    fun `what is listed beside the place waits until its chunk is loaded`() {
        val log = at(40, 0, 0).set(Material.OAK_LOG)
        at(1, 0, 1).set(Material.OAK_PLANKS)
        order(work())
        builds.close()
        server.scheduler.cancelTasks(plugin)
        Groundwork.readFrom(world, building.id)!!.also { it.clear[log.at()] = Taken(Material.OAK_LOG, yours = false) }.writeTo(world, building.id)
        startBuilds()
        log.chunk.unload()
        repeat(4000) { server.scheduler.performOneTick() }
        assertFalse(world.isChunkLoaded(log.x shr 4, log.z shr 4))
        assertTrue(log.at() in Groundwork.readFrom(world, building.id)!!.clear)
        assertTrue("not loaded" in state, state)
        world.loadChunk(log.x shr 4, log.z shr 4)
        until("the log is gone") { log.type.isAir }
    }

    @Test
    fun `earth of a player's that an enderman carries off is still his where it puts it down`() {
        val (from, to) = at(1, 0, 1).placed(Material.DIRT) to at(3, 0, 3)
        val enderman = world.spawn(from.location, Enderman::class.java)
        EntityChangeBlockEvent(enderman, from, Material.AIR.createBlockData()).callEvent()
        from.type = Material.AIR
        EntityChangeBlockEvent(enderman, to, Material.DIRT.createBlockData()).callEvent()
        to.type = Material.DIRT
        assertTrue(to in PlacedGround)
        // It takes his again and loses it. The next one that it takes is nobody's.
        EntityChangeBlockEvent(enderman, to, Material.AIR.createBlockData()).callEvent()
        val wild = at(2, -1, 2)
        EntityChangeBlockEvent(enderman, wild, Material.AIR.createBlockData()).callEvent()
        EntityChangeBlockEvent(enderman, from, Material.DIRT.createBlockData()).callEvent()
        from.type = Material.DIRT
        assertFalse(from in PlacedGround)
    }

    @ParameterizedTest
    @ValueSource(strings = ["WATER", "KELP", "SHORT_GRASS"])
    fun `dirt goes over water and over what grew there`(there: Material) {
        val hollow = hollow(1)
        order(work())
        hollow.first().type = there
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        until("the hollow is full") { hollow.all { it.type == Material.DIRT } }
    }

    @ParameterizedTest
    @ValueSource(strings = ["LAVA", "TORCH", "RAIL", "FIRE", "GLOW_LICHEN", "LADDER", "POPPY"])
    fun `dirt goes over nothing else, also when nobody was seen to put it there`(there: Material) {
        val hollow = hollow(1)
        order(work())
        hollow.first().type = there
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(there, hollow.first().type)
        assertTrue("is in the way" in state, state)
    }

    @Test
    fun `a solid block that a player has put into the hollow stays, and the rest is filled`() {
        val hollow = hollow(1)
        order(work())
        hollow.first().placed(Material.GOLD_BLOCK)
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        until("the rest is full") { hollow.drop(1).all { it.type == Material.DIRT } }
        assertEquals(Material.GOLD_BLOCK, hollow.first().type)
    }

    @Test
    fun `dirt does not go over somebody who stands in the hollow`() {
        val hollow = hollow(1)
        val sheep = world.spawn(hollow.first().location.add(0.5, 0.0, 0.5), Sheep::class.java)
        order(work())
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        repeat(12000) { server.scheduler.performOneTick() }
        assertTrue(hollow.first().isEmpty)
        assertTrue("is in the way at" in state, state)
        sheep.remove()
        until("the hollow is full") { hollow.all { it.type == Material.DIRT } }
    }

    /** The hands are saved while the dirt is being put down, and are empty from then on. So it is taken back, not put there for nothing. */
    @ParameterizedTest
    @ValueSource(strings = ["stop", "unload", "cancel"])
    fun `a listener that ends the work while dirt goes in loses and doubles none`(what: String) {
        val hollow = hollow(1)
        var happened = 0
        val listener = object : Listener {
            @EventHandler
            fun on(event: BlockPlaceEvent) {
                if (event.blockPlaced !in hollow || happened++ > 0) return
                assertTrue(hands.count(Material.DIRT) > 0)
                when (what) {
                    "stop" -> builds.close()
                    "unload" -> WorldUnloadEvent(world).callEvent()
                    else -> builds.cancel(colony)
                }
            }
        }
        server.pluginManager.registerEvents(listener, plugin)
        order(work())
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        until("it has happened") { happened > 0 }
        if (what == "stop") {
            assertTrue(hollow.all { it.isEmpty })
            server.scheduler.cancelTasks(plugin)
            startBuilds()
        }
        assertEquals(64, count(Material.DIRT, hollow))
        if (what == "cancel") return
        until("the hollow is full") { hollow.all { it.type == Material.DIRT } }
        assertEquals(64, count(Material.DIRT, hollow))
    }

    @Test
    fun `what a listener puts there instead of the dirt stays, and no dirt is paid for it`() {
        val hollow = hollow(1)
        val first = hollow.first()
        val listener = object : Listener {
            @EventHandler
            fun on(event: BlockPlaceEvent) {
                if (event.blockPlaced == first) first.type = Material.GOLD_BLOCK
            }
        }
        server.pluginManager.registerEvents(listener, plugin)
        order(work())
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        until("the rest is full") { hollow.drop(1).all { it.type == Material.DIRT } }
        assertEquals(Material.GOLD_BLOCK, first.type)
        assertEquals(64 - (hollow.size - 1), count(Material.DIRT))
    }

    @Test
    fun `what gives way under the floor and does not grow in the open is in the menu`() {
        hollow(1).first().type = Material.GLOW_LICHEN
        assertEquals("Will be taken down, and may be yours: 1 glow lichen.", work().warning)
    }

    @Test
    fun `what a listener puts there while the block is taken stays, and nothing is paid for it`() {
        val planks = at(1, 0, 1).set(Material.OAK_PLANKS)
        var swapped = 0
        onBreak { if (it.block == planks && swapped++ == 0) planks.set(Material.AIR).placed(Material.OAK_PLANKS) }
        order(work())
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(1, swapped)
        assertEquals(Material.OAK_PLANKS, planks.type)
        assertEquals(0, count(Material.OAK_PLANKS))
    }

    @Test
    fun `a plant that a player puts there while the dirt is put down is still his, and is not filled over later`() {
        val first = hollow(1).first()
        var happened = 0
        server.pluginManager.registerEvents(object : Listener {
            @EventHandler
            fun on(event: BlockPlaceEvent) {
                if (event.blockPlaced == first && happened++ == 0) first.placed(Material.SHORT_GRASS)
            }
        }, plugin)
        order(work())
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        until("dirt was put down") { happened > 0 }
        assertTrue(first in PlacedGround)
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(Material.SHORT_GRASS, first.type)
        assertTrue("somebody has put it there since" in state, state)
    }

    @Test
    fun `earth that a player has put there while nobody watched is not taken`() {
        hill()
        order(work())
        builds.close()
        server.scheduler.cancelTasks(plugin)
        // Only the mark is there.
        val dirt = at(2, 0, 2).set(Material.AIR).also { PlacedGround.on(it.placing(Material.DIRT)) }
        assertTrue(dirt.at() in Groundwork.readFrom(world, building.id)!!.clear)
        startBuilds()
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(Material.DIRT, dirt.type)
        assertTrue(dirt in PlacedGround)
    }

    @ParameterizedTest
    @ValueSource(strings = ["SHORT_GRASS", "GLOW_LICHEN"])
    fun `dirt does not go over what a player has put into the hollow since`(plant: Material) {
        val hollow = hollow(1).first()
        val shown = work()
        hollow.placed(plant)
        var refusal: String? = null
        player.inventory.setItemInMainHand(BuildingItem.of(design))
        builds.start(player, colony, design, site, shown, { refusal = it }) { throw AssertionError("it was not confirmed") }
        assertEquals("Something stands here now that may be yours. Look again at what will be taken down.", refusal)
        BlockBreakEvent(hollow.set(Material.AIR), player).callEvent()
        order(shown)
        hollow.placed(plant)
        chest.addItem(ItemStack.of(Material.DIRT, 64))
        repeat(12000) { server.scheduler.performOneTick() }
        assertEquals(plant, hollow.type)
        assertTrue("somebody has put it there since" in state, state)
    }

    @Test
    fun `what a player has planted in the water under the floor is in the menu, and what grew there is not`() {
        val (grown, planted) = hollow(1)
        grown.type = Material.SEAGRASS
        planted.placed(Material.SEAGRASS)
        assertEquals("Will be taken down, and may be yours: 1 seagrass.", work().warning)
    }

    @Test
    fun `nothing outside the list is touched`() {
        hill()
        hollow(2)
        val shown = work()
        val around = (-6..16).flatMap { x -> (-6..16).flatMap { z -> (26..36).map { world.getBlockAt(x, it, z) } } }
            .filter { block -> block.at() !in shown.clear && block.at() !in shown.fill && design.parts.keys.none { site.at(it) == block.at() } }
        val before = around.map { it.type }
        chest.addItem(ItemStack.of(Material.DIRT, 64), ItemStack.of(Material.DIRT, 64))
        order(shown)
        until("the ground is ready") { record.isEmpty() }
        assertEquals(before, around.map { it.type })
        assertNotNull(building)
    }

    @Test
    fun `it learns by each block of the ground that goes and by each hole that it fills, once`() {
        val hill = hill()
        val hollow = hollow(1)
        order()
        until("something is gone") { learnt.size == 3 }
        val gone = design.cells.map { at(it.x, it.y, it.z) }.first { it.y == site.at(Cell(0, 1, 1)).y && it.type.isAir && it.z != site.at(Cell(0, 0, 0)).z }
        until("the hollow is filled") { hollow.all { it.type == Material.DIRT } }
        assertTrue(gone.type.isAir)
        assertEquals(List(hill + hollow.size) { Act.GROUND_MOVED }, learnt.filter { it == Act.GROUND_MOVED })
    }

    @Test
    fun `it takes only a tool that its level allows, and says why not the better one`() {
        hill()
        limit = ToolLimit(3, "Edith", Skill.ADAPTABILITY)
        chest.addItem(ItemStack.of(Material.DIAMOND_SHOVEL))
        order()
        until("it digs") { learnt.isNotEmpty() }
        assertNull(hands.tool)
        val told = messages().single { "no shovel" in it }
        assertTrue("There is a diamond shovel, but Edith needs Adaptability 20 for it and has 3. Put one of stone into" in told, told)
        chest.addItem(ItemStack.of(Material.STONE_SHOVEL))
        until("it has the other one") { hands.tool?.type == Material.STONE_SHOVEL }
        assertEquals(1, count(Material.DIAMOND_SHOVEL))
    }

    /** So many blocks at the foot of the hill are of stone: when he comes to them he has the shovel in his hand. */
    private fun stones(count: Int): List<Block> = floor.take(count).map { at(it.x, 0, it.z).set(Material.STONE, Material.COBBLESTONE) }

    /** A pickaxe that has a name and can be used once more. */
    private fun old() = ItemStack.of(Material.DIAMOND_PICKAXE).apply {
        editMeta { (it as Damageable).damage = type.maxDurability - 1 }
        editMeta { it.customName(net.kyori.adventure.text.Component.text("Old Friend")) }
    }

    /** For each block that has gone: what it was, and what was seen in the hand of the builder just then. */
    private fun seen(): List<Pair<Material, Material?>> = mutableListOf<Pair<Material, Material?>>().also { all -> onBreak { all += it.block.type to shown } }

    @Test
    fun `for stone it shows no shovel, and works with an empty hand when there is no pickaxe`() {
        hill()
        stones(3)
        chest.addItem(ItemStack.of(Material.DIAMOND_SHOVEL), old())
        val seen = seen()
        order(work())
        until("the ground is ready") { record.isEmpty() }
        assertEquals(setOf(Material.STONE to null, Material.DIRT to Material.DIAMOND_SHOVEL), seen.toSet())
        assertNull(shown)
        assertEquals(setOf(Material.DIAMOND_SHOVEL, Material.DIAMOND_PICKAXE), chest.contents.filterNotNull().map { it.type }.filter { it.maxDurability > 0 }.toSet())
    }

    @Test
    fun `with both tools it shows for each block the one that fits`() {
        hill()
        stones(3)
        chest.addItem(ItemStack.of(Material.IRON_SHOVEL), ItemStack.of(Material.IRON_PICKAXE))
        val seen = seen()
        order(work())
        until("the ground is ready") { record.isEmpty() }
        assertEquals(setOf(Material.STONE to Material.IRON_PICKAXE, Material.DIRT to Material.IRON_SHOVEL), seen.toSet())
        assertEquals(emptyList<LackingTool>(), builds.lackingTools(colony))
    }

    @Test
    fun `a tool that is lacking is asked for before the first block goes, and a nearly broken one is named`() {
        hill()
        val stones = stones(2)
        limit = ToolLimit(8, "Edith", Skill.ADAPTABILITY)
        chest.addItem(ItemStack.of(Material.IRON_SHOVEL), old())
        order(work())
        until("it asks") { builds.lackingTools(colony).isNotEmpty() }
        assertTrue(stones.all { it.type == Material.STONE } && learnt.isEmpty())
        val said = "\"Old Friend\" is nearly broken, so nobody uses it up"
        val lacking = builds.lackingTools(colony).single()
        assertEquals(listOf(main.id, Tool.PICKAXE, 8, " $said."), listOf(lacking.hut.id, lacking.kind, lacking.level, lacking.why))
        val people = graycolonycraft.npc.Population(plugin, service, { emptyList() }) { _, _, place -> StuckBody(place) }
        val shared = graycolonycraft.feature.Shared(plugin, service, builds, Stores(service), people, { emptyList() }) { _, _ -> }
        val request = BuilderFeature.start(shared).requests(colony).single()
        assertEquals(listOf("wooden_pickaxe", 1, main.id, Tool.PICKAXE, 8), listOf(request.item, request.count, request.to?.id, request.kind, request.level))
        assertEquals("the Builder's Hut, to clear the ground. Any pickaxe up to iron will do. $said", request.who)
        until("it digs by hand") { stones.any { it.type.isAir } }
        assertTrue(messages().single { "no pickaxe" in it }.contains(said))
        chest.addItem(ItemStack.of(Material.STONE_PICKAXE))
        until("it lacks nothing") { builds.lackingTools(colony).isEmpty() }
        until("the ground is ready") { record.isEmpty() }
        assertEquals(1, count(Material.DIAMOND_PICKAXE))
    }

    @Test
    fun `as soon as the builder has the tool in his hand nobody is to make another one`() {
        hill()
        order()
        until("it asks") { builds.lackingTools(colony).map { it.kind } == listOf(Tool.SHOVEL) }
        chest.addItem(ItemStack.of(Material.IRON_SHOVEL))
        until("he takes it") { hands.tool != null }
        assertEquals(emptyList<LackingTool>(), builds.lackingTools(colony))
    }

    @Test
    fun `it digs by the one speed and not by the one for placing`() {
        hill()
        order()
        fun ticksForFive(): Int {
            val before = learnt.size
            var ticks = 0
            until("five are gone", each = { ticks++ }) { learnt.size == before + 5 }
            return ticks
        }
        until("it digs") { learnt.size == 1 }
        val usual = ticksForFive()
        speeds = 4.0 to 1.0
        assertEquals(usual.toDouble(), ticksForFive().toDouble(), 5.0)
        speeds = 1.0 to 4.0
        ticksForFive()
        val fast = ticksForFive()
        assertTrue(fast < usual * 0.7, "$fast of $usual")
    }
}
