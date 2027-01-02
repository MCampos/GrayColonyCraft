package graycolonycraft.mine

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Body
import graycolonycraft.building.BodyRegistry
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Stores
import graycolonycraft.building.blockAt
import graycolonycraft.building.holdsLiquid
import graycolonycraft.building.PlacedGround
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.life.Shelter
import graycolonycraft.npc.Population
import graycolonycraft.skill.Act
import graycolonycraft.skill.Learnt
import graycolonycraft.skill.NoLuck
import kotlin.math.roundToInt
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.Container
import org.bukkit.block.data.BlockData
import org.bukkit.block.data.type.Leaves
import org.bukkit.entity.Zombie
import org.bukkit.event.Cancellable
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockFormEvent
import org.bukkit.event.block.BlockPistonExtendEvent
import org.bukkit.event.block.BlockPistonRetractEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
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
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID

/**
 * The mine is at 0, 70, 0 and reaches to x = -8 and z = 8, its shaft from x = -5 to -3 and z = 3 to 5. All below is stone. At each block that
 * is broken [checkBreak] looks at everything around it. Bodies are fakes.
 */
internal class MinerTest {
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
            at?.let { longest = maxOf(longest, it.distance(place)) }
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
            at?.let {
                // Over the last rung it sinks.
                val top = shaft.onLadder(0.0)
                if (it.blockX == top.blockX && it.blockZ == top.blockZ && it.y > top.y) it.y = maxOf(top.y, it.y - 0.05)
            }
            val to = target ?: return
            val here = at ?: return
            val way = to.toVector().subtract(here.toVector())
            if (way.length() < 0.01) target = null else here.add(way.multiply(minOf(0.25, way.length()) / way.length()))
        }
    }

    /** How far a body was put at once. */
    private var longest = 0.0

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
    private val broken = mutableListOf<Block>()
    private val placed = mutableListOf<Pair<Block, Material>>()
    private val wrong = mutableListOf<String>()
    private var others = emptyList<Running>()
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
        }
        server.addWorld(world)
        for (x in -3..2) for (z in -2..2) world.loadChunk(x, z)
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

    /** Nothing around a block that goes may be open but the shaft itself, and that holds no water and no lava. */
    private fun checkBreak(block: Block) {
        // Leaves and kelp are taken away for the cobblestone that comes there.
        if (block.type in setOf(Material.OAK_LEAVES, Material.KELP, Material.KELP_PLANT)) {
            if (block.x !in -6..-2 || block.z !in 2..6) wrong += "${block.type} at ${block.x}, ${block.y}, ${block.z} is not in the way"
            return
        }
        broken += block
        for (side in listOf(Triple(1, 0, 0), Triple(-1, 0, 0), Triple(0, 0, 1), Triple(0, 0, -1), Triple(0, -1, 0), Triple(0, 1, 0))) {
            val next = block.getRelative(side.first, side.second, side.third)
            val dug = isInShaft(next) && next.y >= block.y
            if (next.holdsLiquid() || !dug && !next.type.isOccluding) wrong += "${next.type} beside ${block.x}, ${block.y}, ${block.z}"
        }
        if (!isInShaft(block)) wrong += "${block.x}, ${block.y}, ${block.z} is not in the shaft"
    }

    private fun isInShaft(block: Block) = block.x in -5..-3 && block.z in 3..5

    private fun begin(level: Int = 1, state: BuildingState = BuildingState.FINISHED) {
        val corner = BlockPosition(world.key.toString(), 0, 70, 0)
        val home = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", corner.copy(x = 10, z = -10), 1, Instant.EPOCH)
        mine = Building(UUID.randomUUID(), home.id, MineFeature.TYPE, level, corner, Look.SOUTH, state, Instant.EPOCH)
        storage.stored += home
        storage.buildings += mine
        for ((cell, part) in MineFeature.designs[level - 1].parts) {
            // The mock does not know the states of every block of the design.
            world.blockAt(mine.site.at(cell)).type = Material.matchMaterial(part.block)!!
        }
        shaft = Shaft(world, mine.site)
        for (x in -6..-2) for (z in 2..6) for (y in 0..69) world.getBlockAt(x, y, z).setDrops(listOf(ItemStack.of(Material.COBBLESTONE)))
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger).also { it.skills.chance = NoLuck }
        startWork()
    }

    private fun startWork() {
        server.scheduler.runTaskTimer(plugin, Runnable { bodies.forEach { it.tick() } }, 1, 1)
        people = Population(plugin, service, { others.flatMap { it.activities } }) { who, _, place -> FakeBody(who.id, place).also { bodies += it } }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }) { _, _, _ -> InstantBuilder }, Stores(service), people, { others + running }) { _, _ -> }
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
        assertTrue(done(), "$what: $state, opened ${shaft.opened}")
    }

    /** Without what it says about its tool. That has its own tests, see [graycolonycraft.feature.ContainersTest]. */
    private fun messages(): List<String> =
        generateSequence { player.nextComponentMessage() }.map { PlainTextComponentSerializer.plainText().serialize(it) }
            .filterNot { "by hand, which is slow" in it }.toList()

    private fun fill(xs: IntRange, ys: IntRange, zs: IntRange, type: Material) {
        for (x in xs) for (y in ys) for (z in zs) world.getBlockAt(x, y, z).type = type
    }

    private fun volume(xs: IntRange = -20..12, ys: IntRange = 30..75, zs: IntRange = -8..20) =
        xs.flatMap { x -> ys.flatMap { y -> zs.map { z -> world.getBlockAt(x, y, z) } } }.associateWith { it.type }

    private fun assertWholeShaft(depth: Int) {
        for (d in 1..depth) {
            assertEquals(Material.LADDER, shaft.ladder(d).type, "ladder at $d")
            for (block in shaft.rest(d)) {
                val expected = if (d % 4 == 0) block.type.isOccluding else block.isEmpty || block.type == Material.WALL_TORCH
                assertTrue(expected, "${block.type} at $d")
            }
            assertTrue(shaft.walls(d).all { it.type.isOccluding }, "walls at $d")
        }
        for (room in 1..depth step 4) assertTrue((room..room + 2).any { shaft.torch(it).type == Material.WALL_TORCH }, "light at $room")
    }

    private fun isDone(depth: Int) = shaft.opened == depth && state.contains("The shaft ends there")

    @Test
    fun `it digs the whole shaft with ladder, floors and light, and nothing outside of it goes`() {
        begin()
        val before = volume()
        until("the shaft is dug out") { isDone(23) }
        assertWholeShaft(23)
        val changed = volume().filter { (block, type) -> type != before[block] }.keys
        assertTrue(changed.all(::isInShaft))
        // 18 whole layers, and 5 with the ladder only.
        assertEquals(18 * 9 + 5, broken.size)
        assertEquals("the miner digs at the bottom, at height 47. The shaft ends there: that is as deep as a mine of level 1 goes. The tunnel needs 4 oak fences, 3 oak slabs and 1 torch for the next support", state)
        assertEquals(emptyList<String>(), messages())
    }

    @Test
    fun `a miner who dies in the shaft leaves what it carried, and the next one begins with nothing`() {
        begin()
        until("it has dug something") { broken.size >= 10 }
        val left = running.lost(service.workerOf(mine)!!)!!
        assertTrue(left.contents.values.sum() > 0)
        assertEquals(0, restart())
        until("the shaft is dug out") { isDone(23) }
        assertWholeShaft(23)
    }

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

    private fun assertNothingLost(given: Int = 0) {
        val hands = restart()
        val stored = barrel.contents.filterNotNull().sumOf { it.amount }
        assertEquals(given + broken.size - placed.count { it.second == Material.COBBLESTONE }, hands + stored)
    }

    @Test
    fun `each block gives one stone, no more and no less`() {
        begin()
        until("it has some") { shaft.opened == 9 }
        assertNothingLost()
        until("it has brought some") { inBarrel(Material.COBBLESTONE) >= 128 }
        assertTrue(shaft.opened < 23)
        assertNothingLost()
    }

    @ParameterizedTest
    @EnumSource(Material::class, names = ["WATER", "LAVA", "CAVE_AIR"])
    fun `it makes itself tight against water, lava and caves, and goes on through them`(what: Material) {
        // Beside the shaft, then under all of it, then in the middle of it.
        fill(-9..-6, 65..66, 0..9, what)
        fill(-15..5, 55..59, -3..12, what)
        fill(-4..-4, 51..51, 4..4, what)
        begin()
        // Enough that it never has to look for more in the rock.
        barrel.addItem(ItemStack.of(Material.COBBLESTONE, 64), ItemStack.of(Material.COBBLESTONE, 64))
        until("it is through") { shaft.opened == 17 }
        assertNothingLost(given = 128)
        until("the shaft is dug out", 3000) { isDone(23) }
        assertWholeShaft(23)
        assertTrue(placed.filter { it.second == Material.COBBLESTONE }.all { (block, _) -> block.x in -6..-2 && block.z in 2..6 })
        assertEquals(null, shaft.flood())
        assertEquals(what, world.getBlockAt(-8, 65, 4).type)
        assertEquals(what, world.getBlockAt(-10, 57, 4).type)
    }

    @ParameterizedTest
    @EnumSource(Material::class, names = ["SAND", "GRAVEL"])
    fun `sand that would fall into a cave is held from below first`(what: Material) {
        fill(-9..1, 60..61, 0..9, what)
        fill(-9..1, 58..59, 0..9, Material.CAVE_AIR)
        begin()
        until("the shaft is dug out", 3000) { isDone(23) }
        assertWholeShaft(23)
        // Right under the sand, and further down only the walls of the shaft: never the bottom of the cave.
        assertTrue(placed.filter { it.second == Material.COBBLESTONE }.all { (block, _) -> block.x in -6..-2 && block.z in 2..6 })
        assertTrue(placed.first { it.second == Material.COBBLESTONE }.first.y == 59)
        assertTrue((1..23).flatMap(shaft::walls).none { it.type.hasGravity() && !it.getRelative(0, -1, 0).type.isOccluding })
    }

    @ParameterizedTest
    @EnumSource(Material::class, names = ["CHEST", "TORCH", "OAK_PLANKS", "CRAFTING_TABLE", "RAIL"])
    fun `the cellar of a player under the mine stays as it is`(thing: Material) {
        fill(-8..0, 55..58, 0..8, Material.AIR)
        world.getBlockAt(0, 55, 0).type = thing
        begin()
        val before = volume(ys = 45..59)
        until("it stops above it") { state.contains("The shaft ends there: there is a hole") }
        seconds(120)
        assertEquals(before, volume(ys = 45..59))
        assertTrue(shaft.opened < 11)
        assertTrue(state.contains(thing.key.key.replace('_', ' ')), state)
        assertTrue(people.workerOf(mine)!!.atWork)
    }

    @Test
    fun `a chest right under the shaft in an empty room counts too`() {
        fill(-8..0, 55..58, 0..8, Material.AIR)
        world.getBlockAt(-4, 55, 4).type = Material.CHEST
        begin()
        val before = volume(ys = 45..59)
        until("it stops above it") { state.contains("chest at -4, 55, 4 near it") }
        assertEquals(before, volume(ys = 45..59))
    }

    /** Whether [thing] in the ground near the shaft says that somebody was there. */
    private fun isSign(thing: Material, set: (Block) -> Unit = {}): Boolean {
        if (!::shaft.isInitialized) begin()
        val block = world.getBlockAt(0, 65, 0)
        block.type = thing
        set(block)
        return shaft.signOfPlayers(world.getBlockAt(-6, 66, 4)) == block
    }

    @ParameterizedTest
    @EnumSource(
        Material::class,
        names = [
            "LEAF_LITTER", "VINE", "PALE_HANGING_MOSS", "PALE_MOSS_CARPET", "SNOW", "BROWN_MUSHROOM", "RED_MUSHROOM", "SHELF_MUSHROOM",
            "ALLIUM", "AZURE_BLUET", "BLUE_ORCHID", "CLOSED_EYEBLOSSOM", "OPEN_EYEBLOSSOM", "CORNFLOWER", "DANDELION", "LILY_OF_THE_VALLEY",
            "ORANGE_TULIP", "PINK_TULIP", "RED_TULIP", "WHITE_TULIP", "OXEYE_DAISY", "POPPY",
            "SUNFLOWER", "LILAC", "ROSE_BUSH", "PEONY", "PINK_PETALS", "WILDFLOWERS", "CACTUS_FLOWER",
            "BUSH", "FIREFLY_BUSH", "SWEET_BERRY_BUSH", "DEAD_BUSH", "RED_SHRUB", "FERN", "LARGE_FERN", "SHORT_GRASS", "TALL_GRASS",
            "SHORT_DRY_GRASS", "TALL_DRY_GRASS", "PUMPKIN", "LILY_PAD", "SEA_PICKLE",
            "BROWN_MUSHROOM_BLOCK", "RED_MUSHROOM_BLOCK", "MUSHROOM_STEM", "MANGROVE_ROOTS", "MANGROVE_PROPAGULE", "PALE_MOSS_BLOCK",
            "BEE_NEST", "ICE", "POWDER_SNOW", "TUBE_CORAL", "BRAIN_CORAL_BLOCK", "FIRE_CORAL_FAN", "HORN_CORAL_WALL_FAN",
        ],
    )
    fun `what grows by itself or comes with the land says nothing of a player`(thing: Material) {
        assertFalse(isSign(thing))
    }

    @ParameterizedTest
    @EnumSource(
        Material::class,
        names = [
            "CHEST", "BARREL", "FURNACE", "HOPPER", "SHULKER_BOX", "FLOWER_POT", "POTTED_POPPY", "OAK_SAPLING", "TORCHFLOWER", "GOLDEN_DANDELION",
            "CACTUS", "SUGAR_CANE", "BAMBOO", "COCOA", "WHEAT", "FARMLAND", "DIRT_PATH", "HAY_BLOCK", "MELON", "CARVED_PUMPKIN", "BEEHIVE", "SNOW_BLOCK", "PACKED_ICE", "OAK_PLANKS", "OAK_WOOD",
            "STRIPPED_OAK_LOG", "OAK_LOG", "COBBLESTONE", "TORCH", "LADDER", "GLASS", "WHITE_WOOL",
        ],
    )
    fun `what somebody crafts, plants or builds with is his`(thing: Material) {
        assertTrue(isSign(thing))
    }

    @ParameterizedTest
    @EnumSource(Material::class, names = ["BUDDING_AMETHYST", "SMALL_AMETHYST_BUD", "AMETHYST_CLUSTER", "SMOOTH_BASALT", "CALCITE", "SULFUR", "SULFUR_SPIKE", "POTENT_SULFUR", "CINNABAR"])
    fun `a geode and a sulfur cave are no signs of a player`(thing: Material) {
        assertFalse(isSign(thing))
    }

    @Test
    fun `amethyst is no sign beside calcite, as in a geode, and one alone is`() {
        assertTrue(isSign(Material.AMETHYST_BLOCK))
        assertFalse(isSign(Material.AMETHYST_BLOCK) { it.getRelative(0, -2, 0).type = Material.CALCITE })
    }

    @ParameterizedTest
    @EnumSource(Material::class, names = ["OAK_DOOR", "TORCH"])
    fun `a room of amethyst and calcite with a door or a torch is somebody's, also where that is out of reach`(thing: Material) {
        begin()
        val hole = world.getBlockAt(-6, 60, 4)
        // The hole is at -6, and 10 blocks around it are looked at: the walls of the room are in that, what is in the room is not.
        for (x in 3..9) for (y in 58..62) for (z in 1..7) world.getBlockAt(x, y, z).type = when {
            x in 4..8 && y in 59..61 && z in 2..6 -> Material.AIR
            (x + y + z) % 2 == 0 -> Material.CALCITE
            else -> Material.AMETHYST_BLOCK
        }
        assertEquals(null, shaft.signOfPlayers(hole))
        world.getBlockAt(8, 59, 4).type = thing
        assertEquals(thing, shaft.signOfPlayers(hole)?.type)
    }

    @ParameterizedTest
    @EnumSource(Material::class, names = ["AMETHYST_BLOCK", "AMETHYST_CLUSTER", "SULFUR", "CINNABAR"])
    fun `amethyst and sulfur that somebody has put down is a sign, and calcite that he has laid says nothing for it`(thing: Material) {
        assertFalse(isSign(thing) { it.getRelative(0, -2, 0).type = Material.CALCITE })
        assertTrue(isSign(Material.AIR) { puts(it, thing) })
        if (thing != Material.AMETHYST_BLOCK) return
        Planted.remove(world.getBlockAt(0, 65, 0))
        assertFalse(isSign(thing))
        puts(world.getBlockAt(0, 63, 0), Material.CALCITE)
        assertTrue(world.getBlockAt(0, 63, 0) in PlacedGround)
        assertTrue(isSign(thing))
    }

    @ParameterizedTest
    @EnumSource(Material::class, names = ["OAK_LEAVES", "AZALEA_LEAVES", "CHERRY_LEAVES", "RED_POPLAR_LEAVES"])
    fun `leaves are a player's when he has put them there`(leaves: Material) {
        assertFalse(isSign(leaves) { block -> block.blockData = (block.blockData as Leaves).apply { isPersistent = false } })
        assertTrue(isSign(leaves) { block -> block.blockData = (block.blockData as Leaves).apply { isPersistent = true } })
    }

    private fun puts(block: Block, type: Material) {
        val before = block.state
        block.type = type
        val event = BlockPlaceEvent(block, before, block.getRelative(0, -1, 0), ItemStack.of(if (type.isItem) type else Material.SWEET_BERRIES), player, true, EquipmentSlot.HAND)
        server.pluginManager.callEvent(event)
    }

    @ParameterizedTest
    @EnumSource(Material::class, names = ["LEAF_LITTER", "POPPY", "SWEET_BERRY_BUSH", "PUMPKIN", "SUNFLOWER", "BEE_NEST", "ICE"])
    fun `what grows by itself is somebody's when he has put it there, until he breaks it`(thing: Material) {
        assertTrue(isSign(Material.AIR) { puts(it, thing) })
        val block = world.getBlockAt(0, 65, 0)
        server.scheduler.performOneTick()
        server.pluginManager.callEvent(BlockBreakEvent(block, player))
        wrong.clear()
        assertFalse(isSign(thing))
    }

    @Test
    fun `the end of what stood there before says nothing of what somebody has just put there`() {
        assertTrue(isSign(Material.AIR) {
            puts(it, Material.PUMPKIN)
            server.pluginManager.callEvent(BlockBreakEvent(it, player))
            // This break is the test's own, and not the miner's.
            wrong.clear()
        })
    }

    @ParameterizedTest
    @EnumSource(Material::class, names = ["OAK_LEAVES", "KELP_PLANT", "SHORT_GRASS", "FERN"])
    fun `under sand beside the shaft no plant goes`(weed: Material) {
        fill(-6..-6, 58..60, 4..4, Material.SAND)
        val block = world.getBlockAt(-6, 57, 4).also { grown(it, weed) }
        begin()
        until("it stops there") { state.contains("The shaft ends there: ${weed.key.key.replace('_', ' ')} at -6, 57, 4 is under sand") }
        seconds(120)
        assertEquals(weed, block.type)
        assertTrue(placed.none { it.second == Material.COBBLESTONE })
    }

    /** The game takes the other half away with the one that goes. Only the place of the lower half is known. */
    @ParameterizedTest
    @EnumSource(Material::class, names = ["LARGE_FERN", "TALL_GRASS", "TALL_SEAGRASS"])
    fun `the upper half of what somebody has planted does not go either`(plant: Material) {
        begin()
        val lower = world.getBlockAt(-6, 59, 4)
        val upper = world.getBlockAt(-6, 60, 4)
        puts(lower, plant)
        upper.type = plant
        until("it stops there") { state.contains("The shaft ends there") }
        seconds(300)
        assertEquals(listOf(plant, plant), listOf(lower.type, upper.type))
        assertTrue(placed.none { it.second == Material.COBBLESTONE })
        assertTrue(state.contains("${plant.key.key.replace('_', ' ')} at -6, 59, 4 near it may belong to somebody"), state)
    }

    @Test
    fun `kelp that somebody has planted stays his, however often the miner looks and whatever is refused`() {
        begin()
        val block = world.getBlockAt(-6, 60, 4)
        puts(block, Material.KELP)
        refuses = { event, it -> event is BlockPlaceEvent && it == block }
        until("it stops there") { state.contains("The shaft ends there") }
        seconds(300)
        refuses = { _, _ -> false }
        seconds(300)
        assertEquals(Material.KELP, block.type)
        assertTrue(block in Planted)
        assertTrue(state.contains("kelp at -6, 60, 4 is right beside the shaft"), state)
    }

    @ParameterizedTest
    @EnumSource(Material::class, names = ["LEAF_LITTER", "OAK_LOG"])
    fun `litter and logs that a piston has moved are still somebody's`(thing: Material) {
        begin()
        val from = world.getBlockAt(0, 65, 0)
        puts(from, thing)
        // As from a version that did not know of Planted.
        Planted.remove(from)
        server.pluginManager.callEvent(BlockPistonExtendEvent(world.getBlockAt(0, 65, 3), listOf(from), BlockFace.NORTH))
        from.type = Material.STONE
        val to = world.getBlockAt(0, 65, -1).apply { type = thing }
        grown(world.getBlockAt(1, 65, -1), Material.OAK_LEAVES)
        assertEquals(to, shaft.signOfPlayers(world.getBlockAt(-6, 66, 4)))
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `what somebody has put there is still his when a piston has moved it`(extends: Boolean) {
        begin()
        val from = world.getBlockAt(0, 65, 0)
        val piston = world.getBlockAt(0, 65, 3)
        puts(from, Material.PALE_MOSS_BLOCK)
        val blocks = listOf(from)
        val event = if (extends) BlockPistonExtendEvent(piston, blocks, BlockFace.NORTH) else BlockPistonRetractEvent(piston, blocks, BlockFace.NORTH)
        server.pluginManager.callEvent(event)
        from.type = Material.STONE
        val hole = world.getBlockAt(-6, 66, 4)
        assertEquals(null, shaft.signOfPlayers(hole))
        val to = world.getBlockAt(0, 65, -1)
        to.type = Material.PALE_MOSS_BLOCK
        assertEquals(to, shaft.signOfPlayers(hole))
    }

    @Test
    fun `a trunk counts as grown while it has its leaves and nobody has put a log to it`() {
        val leaf = world.getBlockAt(1, 71, 1)
        fun tree(grown: Boolean) {
            fill(0..0, 65..70, 0..0, Material.OAK_LOG)
            leaf.type = Material.OAK_LEAVES
            leaf.blockData = (leaf.blockData as Leaves).apply { isPersistent = !grown }
        }
        begin()
        val hole = world.getBlockAt(-6, 66, 4)
        tree(grown = true)
        assertEquals(null, shaft.signOfPlayers(hole))
        tree(grown = false)
        assertEquals(Material.OAK_LOG, shaft.signOfPlayers(hole)?.type)
        tree(grown = true)
        // At the other end, far from the leaves and from where it begins to look.
        fill(1..6, 65..65, 0..0, Material.OAK_LOG)
        assertEquals(null, shaft.signOfPlayers(hole))
        puts(world.getBlockAt(7, 65, 0), Material.OAK_LOG)
        assertEquals(Material.OAK_LOG, shaft.signOfPlayers(hole)?.type)
    }

    @Test
    fun `logs that reach into land that is not loaded are no tree`() {
        begin()
        // Up to x = 47 it is loaded, and what touches the last log counts too.
        fill(0..46, 65..65, 0..0, Material.OAK_LOG)
        world.getBlockAt(1, 66, 1).run {
            type = Material.OAK_LEAVES
            blockData = (blockData as Leaves).apply { isPersistent = false }
        }
        val hole = world.getBlockAt(-6, 66, 4)
        assertEquals(null, shaft.signOfPlayers(hole))
        world.getBlockAt(47, 65, 0).type = Material.OAK_LOG
        assertFalse(world.isChunkLoaded(3, 0))
        assertEquals(Material.OAK_LOG, shaft.signOfPlayers(hole)?.type)
        assertFalse(world.isChunkLoaded(3, 0))
    }

    @Test
    fun `on the slope of a wood it digs, and what grows there stays`() {
        // Beside the shaft the ground is lower, with a tree, a bush and litter.
        fill(-20..-6, 66..69, -8..20, Material.AIR)
        world.getBlockAt(-10, 66, 4).type = Material.LEAF_LITTER
        world.getBlockAt(-9, 66, 8).type = Material.BUSH
        world.getBlockAt(-6, 66, 4).type = Material.LEAF_LITTER
        fill(-12..-12, 66..68, 2..2, Material.OAK_LOG)
        world.getBlockAt(-12, 69, 2).run {
            type = Material.OAK_LEAVES
            blockData = (blockData as Leaves).apply { isPersistent = false }
        }
        begin()
        barrel.addItem(ItemStack.of(Material.COBBLESTONE, 64))
        val before = volume()
        until("the shaft is dug out", 3000) { isDone(23) }
        assertWholeShaft(23)
        val changed = volume().filter { (block, type) -> type != before[block] }.keys.filterNot(::isInShaft)
        // Only the open wall, four layers of three.
        assertEquals((66..69).flatMap { y -> (3..5).map { z -> world.getBlockAt(-6, y, z) } }.toSet(), changed.toSet())
        assertTrue(broken.all(::isInShaft))
    }

    private fun grown(block: Block, type: Material) {
        block.type = type
        (block.blockData as? Leaves)?.let { block.blockData = it.apply { isPersistent = false } }
    }

    @ParameterizedTest
    @EnumSource(
        Material::class,
        names = [
            "OAK_LEAVES", "LEAF_LITTER", "SHORT_GRASS", "TALL_GRASS", "FERN", "LARGE_FERN", "SHORT_DRY_GRASS", "TALL_DRY_GRASS", "DEAD_BUSH", "KELP",
            "KELP_PLANT", "SEAGRASS", "TALL_SEAGRASS",
        ],
    )
    fun `weeds and grown leaves in the place of a wall or the shaft give way, and nothing beside it`(weed: Material) {
        for (z in 1..7) grown(world.getBlockAt(-6, 67, z), weed)
        grown(world.getBlockAt(-7, 67, 4), weed)
        grown(world.getBlockAt(-4, 66, 4), weed)
        begin()
        barrel.addItem(ItemStack.of(Material.COBBLESTONE, 64))
        until("the shaft is dug out", 3000) { isDone(23) }
        assertWholeShaft(23)
        for (z in 1..7) assertEquals(if (z in 3..5) Material.COBBLESTONE else weed, world.getBlockAt(-6, 67, z).type, "at $z")
        assertEquals(weed, world.getBlockAt(-7, 67, 4).type)
    }

    @ParameterizedTest
    @EnumSource(
        Material::class,
        names = ["POPPY", "SUNFLOWER", "BUSH", "RED_SHRUB", "SWEET_BERRY_BUSH", "BROWN_MUSHROOM", "ICE", "CACTUS", "SUGAR_CANE", "COBWEB"],
    )
    fun `what an owner may have planted or built stays, also in the place of a wall`(thing: Material) {
        val block = world.getBlockAt(-6, 60, 4).apply { type = thing }
        begin()
        until("it stops there") { state.contains("The shaft ends there") }
        seconds(120)
        assertEquals(thing, block.type)
        assertTrue(state.contains("${thing.key.key.replace('_', ' ')} at -6, 60, 4"), state)
        assertTrue(placed.none { it.second == Material.COBBLESTONE })
    }

    @ParameterizedTest
    @ValueSource(strings = ["planted", "persistent", "beside a chest", "protected"])
    fun `leaves and weeds that are somebody's, near something of his, or protected, stay`(why: String) {
        begin()
        val block = world.getBlockAt(-6, 60, 4)
        when (why) {
            "planted" -> puts(block, Material.FERN)
            "persistent" -> {
                grown(block, Material.OAK_LEAVES)
                block.blockData = (block.blockData as Leaves).apply { isPersistent = true }
            }
            else -> grown(block, Material.OAK_LEAVES)
        }
        if (why == "beside a chest") world.getBlockAt(-12, 60, 4).type = Material.CHEST
        if (why == "protected") refuses = { event, it -> event is BlockBreakEvent && it == block }
        placed.clear()
        val before = block.blockData
        until("it stops there") { state.contains("The shaft ends there") }
        seconds(120)
        assertEquals(before, block.blockData)
        assertTrue(placed.none { it.second == Material.COBBLESTONE }, "$placed")
        assertTrue(world.getBlockAt(-12, 60, 4).type == if (why == "beside a chest") Material.CHEST else Material.STONE)
    }

    @Test
    fun `where the shaft ends early the owner reads once for each thing what to take away, and then it goes on`() {
        val planks = world.getBlockAt(-5, 61, 5).apply { type = Material.OAK_PLANKS }
        val flower = world.getBlockAt(-6, 56, 4).apply { type = Material.POPPY }
        begin()
        fun reads(height: Int, what: String) = listOf(
            "The shaft of the mine ends at height $height: $what and may belong to somebody. " +
                "Remove what is in the way and the miner will dig on after a while, or build the mine somewhere else.",
        )
        until("it stops at the planks") { state.contains("The shaft ends there") }
        // It looks again more than once meanwhile.
        seconds(900)
        assertEquals(reads(61, "oak planks at -5, 61, 5 is in the way"), messages())
        planks.type = Material.STONE
        until("it stops at the flower") { state.contains("poppy") }
        seconds(900)
        assertEquals(reads(57, "poppy at -6, 56, 4 is right beside the shaft"), messages())
        flower.type = Material.STONE
        until("the shaft is dug out") { isDone(23) }
        assertWholeShaft(23)
        seconds(300)
        assertEquals(emptyList<String>(), messages())
    }

    @Test
    fun `of what the owner cannot change he reads nothing in the chat`() {
        refuses = { event, block -> event is BlockBreakEvent && block.y == 60 }
        begin()
        until("it stops there") { state.contains("does not let the miner") }
        seconds(300)
        assertEquals(emptyList<String>(), messages())
    }

    @Test
    fun `where it cannot begin the owner reads once why and where, and it never says that it is at the bottom`() {
        fill(-20..-6, 66..69, -8..20, Material.AIR)
        world.getBlockAt(-10, 66, 4).type = Material.CHEST
        begin()
        val states = mutableSetOf<String>()
        repeat(1000) {
            server.scheduler.performTicks(2)
            states += state
        }
        val why = "the shaft cannot go any deeper: there is a hole at -6, 69, 3, and chest at -10, 66, 4 near it may belong to somebody"
        assertEquals(listOf("The miner waits: $why. Remove it, or build the mine somewhere else. Work goes on by itself as soon as possible."), messages())
        assertTrue("the miner waits: $why" in states, "$states")
        // It tried more than once.
        assertTrue("the miner digs the shaft, at height 70" in states, "$states")
        assertTrue(states.none { "ends there" in it }, "$states")
        assertEquals(emptyList<Block>(), broken)
    }

    @Test
    fun `cobblestone that a player puts in the place of the miner's is his`() {
        fill(-5..-3, 60..60, 3..5, Material.CAVE_AIR)
        begin()
        val block = world.getBlockAt(-5, 60, 5)
        until("it has closed the hole") { placed.any { it.first == block } }
        assertTrue(block in OwnStones)
        block.type = Material.AIR
        assertTrue(block in OwnStones)
        // As in the game, where the block is there before the event. The mock would put it there afterwards.
        block.type = Material.COBBLESTONE
        player.simulateBlockPlace(Material.COBBLESTONE, block.location)
        assertFalse(block in OwnStones)
        restart()
        until("it stops there") { state.contains("cobblestone at -5, 60, 5 is in the way") }
        seconds(60)
        assertEquals(Material.COBBLESTONE, block.type)
    }

    @Test
    fun `cobblestone that water and lava make in the place of the miner's is not the miner's`() {
        fill(-5..-3, 60..60, 3..5, Material.CAVE_AIR)
        begin()
        val block = world.getBlockAt(-5, 60, 5)
        until("it has closed the hole") { placed.any { it.first == block } }
        // As after an explosion, of which the marks do not hear.
        block.type = Material.AIR
        fun forms(what: Material) = block.state.apply { type = what }.also { server.pluginManager.callEvent(BlockFormEvent(block, it)) }
        forms(Material.STONE)
        assertTrue(block in OwnStones)
        forms(Material.COBBLESTONE).update(true)
        assertFalse(block in OwnStones)
        until("it stops there") { state.contains("cobblestone at -5, 60, 5 is in the way") }
        seconds(60)
        assertEquals(Material.COBBLESTONE, block.type)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `cobblestone that a piston has moved to the place of the miner's is not the miner's`(extends: Boolean) {
        fill(-5..-3, 60..60, 3..5, Material.CAVE_AIR)
        begin()
        val block = world.getBlockAt(-5, 60, 5)
        until("it has closed the hole") { placed.any { it.first == block } }
        val beside = block.getRelative(BlockFace.WEST).also { it.type = Material.COBBLESTONE }
        val piston = world.getBlockAt(-8, 60, 5)
        server.pluginManager.callEvent(
            if (extends) BlockPistonExtendEvent(piston, listOf(beside), BlockFace.EAST) else BlockPistonRetractEvent(piston, listOf(block), BlockFace.WEST),
        )
        assertFalse(block in OwnStones)
        // Both sides of the moved block lose their mark. When it goes back, that is the next stone of this layer too, and the shaft comes to it first.
        val first = if (extends) block else block.getRelative(BlockFace.EAST)
        until("it stops there") { state.contains("cobblestone at ${first.x}, 60, 5 is in the way") }
        seconds(60)
        assertEquals(Material.COBBLESTONE, first.type)
        assertEquals(Material.COBBLESTONE, block.type)
    }

    @ParameterizedTest
    @EnumSource(Material::class, names = ["LADDER", "WALL_TORCH"])
    fun `after an error while a free one is put there the next one is not free`(what: Material) {
        val seen = mutableListOf<Block>()
        refuses = { event, block ->
            if (event is BlockPlaceEvent && block.type == what && seen.isEmpty()) {
                seen += block
                error("planted")
            }
            false
        }
        begin()
        until("the error has come") { seen.isNotEmpty() }
        val paid = if (what == Material.LADDER) Material.LADDER else Material.TORCH
        seconds(120)
        assertTrue(seen.single().isEmpty)
        barrel.addItem(ItemStack.of(paid, 5))
        until("it is there") { seen.single().type == what }
        assertEquals(4, inBarrel(paid))
    }

    @ParameterizedTest
    @EnumSource(Material::class, names = ["OAK_PLANKS", "COBBLESTONE", "CHEST", "STONE_BRICKS", "GLASS"])
    fun `a block of a player in the shaft stays, and everything below it`(thing: Material) {
        val block = world.getBlockAt(-5, 61, 5).apply { type = thing }
        begin()
        val below = volume(ys = 45..60)
        until("it stops there") { state.contains("The shaft ends there") }
        seconds(120)
        assertEquals(thing, block.type)
        assertEquals(below, volume(ys = 45..60))
        assertTrue(state.contains("${thing.key.key.replace('_', ' ')} at -5, 61, 5"), state)
    }

    @Test
    fun `when the obstacle is gone the shaft goes on`() {
        val block = world.getBlockAt(-5, 61, 5).apply { type = Material.OAK_PLANKS }
        begin()
        until("it stops there") { state.contains("The shaft ends there") }
        block.type = Material.STONE
        until("the shaft is dug out") { isDone(23) }
        assertWholeShaft(23)
    }

    @Test
    fun `right under the mine it says so to the owner, once, and stands above`() {
        world.getBlockAt(-4, 69, 3).type = Material.STONE_BRICKS
        begin()
        seconds(300)
        // It looks again now and then.
        until("it says so") { state == "the miner waits: the shaft cannot go any deeper: stone bricks at -4, 69, 3 is in the way and may belong to somebody" }
        assertEquals(1, messages().size)
        assertEquals(emptyList<Block>(), broken)
        assertTrue(barrel.isEmpty)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `what is refused stays, and it says so`(breaking: Boolean) {
        if (!breaking) fill(-6..-6, 60..60, 4..4, Material.WATER)
        refuses = { event, block -> if (breaking) event is BlockBreakEvent && block.y == 60 else event is BlockPlaceEvent && block.y == 60 }
        begin()
        val before = volume(ys = 45..60)
        until("it stops there") { state.contains("a protected area does not") }
        seconds(60)
        assertEquals(before, volume(ys = 45..60))
        restart()
        assertEquals(before, volume(ys = 45..60))
    }

    @Test
    fun `whenever it waits it is above the ground, and it goes down again afterwards`() {
        begin()
        until("it is deep down") { shaft.opened >= 10 && body!!.y < 62 }
        people.workerOf(mine)!!.calledAway = "sleeps"
        var waited = false
        repeat(20) {
            server.scheduler.performTicks(2)
            if (!waited && state.startsWith("the miner waits: the miner sleeps")) {
                waited = true
                assertTrue(body!!.y > 70.5)
                assertFalse(people.workerOf(mine)!!.atWork)
            }
        }
        assertTrue(waited)
        until("the shaft is dug out") { isDone(23) }
        until("it is down") { body!!.y == 47.0 }
        player.disconnect()
        server.scheduler.performTicks(300)
        assertEquals("the miner waits: you are not on the server", state.substringBefore(". Carrying"))
        assertTrue(body!!.y > 69)
    }

    @Test
    fun `water that comes in later stops it, and it is not at the bottom`() {
        begin()
        until("it is deep down") { shaft.opened >= 10 && body!!.y < 62 }
        world.getBlockAt(-5, 68, 5).type = Material.WATER
        until("it waits") { state.contains("water at -5, 68, 5 in the shaft") }
        assertTrue(body!!.y > 70.5)
        val count = broken.size
        seconds(60)
        assertEquals(count, broken.size)
        assertEquals(1, messages().size)
        world.getBlockAt(-5, 68, 5).type = Material.AIR
        until("the shaft is dug out") { isDone(23) }
    }

    @Test
    fun `the first ladders cost nothing, another one in the same place is paid`() {
        begin()
        until("the shaft is dug out") { isDone(23) }
        shaft.ladder(7).type = Material.AIR
        until("it asks for one") { state.contains("a ladder is missing at -4, 63, 3") }
        seconds(30)
        assertTrue(shaft.ladder(7).isEmpty)
        barrel.addItem(ItemStack.of(Material.LADDER, 3))
        until("it is there again") { shaft.ladder(7).type == Material.LADDER }
        until("the others are not used") { state.contains("at the bottom") }
        assertEquals(2, inBarrel(Material.LADDER))
        shaft.torch(6).type = Material.AIR
        seconds(120)
        assertTrue(shaft.torch(6).isEmpty)
        assertTrue(state.contains("at the bottom") || state.contains("brings"), state)
        barrel.addItem(ItemStack.of(Material.TORCH, 3))
        until("it is light again") { shaft.torch(6).type == Material.WALL_TORCH }
        assertEquals(2, inBarrel(Material.TORCH))
    }

    @Test
    fun `after a restart it goes on where it was, and knows its own cobblestone`() {
        fill(-15..5, 55..59, -3..12, Material.CAVE_AIR)
        begin()
        until("it is in the cave") { shaft.opened >= 12 }
        restart()
        until("the shaft is dug out", 3000) { isDone(23) }
        assertWholeShaft(23)
    }

    @Test
    fun `it goes in and out through the gate, step by step, and shuts it`() {
        begin()
        fun gate() = shaft.gate.blockData as org.bukkit.block.data.type.Gate
        until("it digs on the ladder") { body?.let(shaft::holds) == true }
        server.scheduler.performTicks(20)
        assertFalse(gate().isOpen)
        until("it is deep down") { shaft.ladders >= 6 }
        longest = 0.0
        var wasOpen = false
        until("it brings what it has dug") {
            if (gate().isOpen) wasOpen = true
            body!!.let { !shaft.holds(it) && !shaft.isOnDoorstep(it) }
        }
        assertTrue(wasOpen)
        assertTrue(longest < 0.8, "$longest")
        server.scheduler.performTicks(20)
        assertFalse(gate().isOpen)
    }

    @Test
    fun `nobody is built in`() {
        fill(-9..1, 60..60, 0..9, Material.CAVE_AIR)
        val zombie = world.spawn(Location(world, -4.5, 60.0, 4.5), Zombie::class.java)
        begin()
        until("it waits for it") { state.contains("out of the way") }
        seconds(20)
        assertFalse(world.getBlockAt(-5, 60, 4).type.isOccluding)
        zombie.remove()
        until("the shaft is dug out", 3000) { isDone(23) }
    }

    @Test
    fun `how deep it goes depends on the level, and it stays above the bottom of the world`() {
        begin()
        // This world ends at 0, so level 3 would get too deep already.
        assertEquals(listOf(23, 47, 63), (1..3).map(shaft::limit))
        val deepest = shaft.limit(4)
        assertTrue(70 - deepest - 1 > world.minHeight + 4, "$deepest")
        assertEquals(3, deepest % 4)
    }

    @Test
    fun `while it is upgraded it works as at the level below`() {
        begin(level = 2, state = BuildingState.UNDER_CONSTRUCTION)
        assertEquals(1, mine.workingLevel)
        until("the shaft is dug out") { isDone(23) }
    }

    /** What its tool is like in the data of the world, after a stop. */
    private fun toolAfterStop(): ItemStack {
        running.close()
        val data = world.persistentDataContainer
        val key = data.keys.single { it.key.startsWith("tool_") }
        return ItemStack.deserializeBytes(data.get(key, PersistentDataType.BYTE_ARRAY)!!)
    }

    @Test
    fun `it climbs out for a better pickaxe, and what it finds at the bottom wears it`() {
        begin()
        until("the shaft is dug out") { isDone(23) }
        until("it is down") { body!!.y == 47.0 }
        val before = volume()
        val count = broken.size
        barrel.addItem(ItemStack.of(Material.IRON_PICKAXE))
        var last = body!!.y
        until("it has taken it") {
            val now = body!!.y
            if (now < 69) assertTrue(now - last < 1.0, "from $last to $now")
            last = now
            inBarrel(Material.IRON_PICKAXE) == 0
        }
        until("it is down again") { body!!.y == 47.0 }
        seconds(60)
        assertEquals(count, broken.size)
        assertEquals(before, volume())
        val tool = toolAfterStop()
        assertEquals(Material.IRON_PICKAXE, tool.type)
        assertTrue((tool.itemMeta as Damageable).damage > 0)
    }

    @Test
    fun `each block of the shaft wears the pickaxe once`() {
        begin()
        barrel.addItem(ItemStack.of(Material.IRON_PICKAXE))
        until("it has taken it") { inBarrel(Material.IRON_PICKAXE) == 0 }
        val count = broken.size
        until("it has dug") { shaft.opened == 7 }
        assertEquals(broken.size - count, (toolAfterStop().itemMeta as Damageable).damage)
    }

    /** Every other layer was looked at as the one below, before the one above it went. [checkBreak] looks at each block that goes. */
    @ParameterizedTest
    @EnumSource(Material::class, names = ["WATER", "LAVA"])
    fun `what flows in the very first layer is closed before anything goes`(what: Material) {
        fill(-5..-3, 69..69, 4..4, what)
        begin()
        barrel.addItem(ItemStack.of(Material.COBBLESTONE, 64))
        until("it is through the first layer") { shaft.opened == 2 }
        assertTrue(placed.count { (block, type) -> type == Material.COBBLESTONE && block.y == 69 } >= 3, "$placed")
        until("the shaft is dug out", 3000) { isDone(23) }
        assertWholeShaft(23)
    }

    @Test
    fun `water that comes beside a block while it is being broken is closed first`() {
        begin()
        barrel.addItem(ItemStack.of(Material.COBBLESTONE, 64), ItemStack.of(Material.COBBLESTONE, 64))
        people.workerOf(mine)!!.speed = 1.0
        until("it is a little way down") { shaft.opened == 2 }
        // At every look something else, so that some of it comes in the middle of the work. [checkBreak] looks at each block that goes.
        repeat(300) { i ->
            if (i % 10 == 0) shaft.walls(shaft.opened + 1).let { it[i / 10 % it.size].type = Material.WATER }
            server.scheduler.performTicks(2)
        }
        people.workerOf(mine)!!.speed = 16.0
        until("the shaft is dug out", 3000) { isDone(23) }
        assertWholeShaft(23)
    }

    @Test
    fun `at its end it changes nothing, and finds one thing at a time`() {
        begin()
        until("the shaft is dug out") { isDone(23) }
        until("it brings something home") { state.contains("brings") }
        until("it is down again") { state.contains("at the bottom") }
        val before = volume()
        val count = barrel.contents.filterNotNull().sumOf { it.amount }
        // More than 100 / 4 ticks for each find.
        people.workerOf(mine)!!.speed = 4.0
        seconds(150)
        val more = barrel.contents.filterNotNull().sumOf { it.amount } - count
        assertTrue(more <= 128, "$more")
        assertEquals(before, volume())
    }

    @Test
    fun `in the rain it stands on the rim with its hands full, digs nothing, and finishes the shaft afterwards`() {
        begin()
        others = listOf(Shelter(shared))
        until("it is deep down") { shaft.opened >= 10 && body!!.y < 62 }
        world.setStorm(true)
        until("it is out", 20) { state.startsWith("the miner waits: the miner is not working, because it is raining or snowing") }
        val count = broken.size
        val stored = barrel.contents.filterNotNull().sumOf { it.amount }
        seconds(60)
        assertTrue(body!!.y > 69)
        assertEquals(count, broken.size)
        assertEquals(stored, barrel.contents.filterNotNull().sumOf { it.amount })
        world.setStorm(false)
        until("the shaft is dug out") { isDone(23) }
        assertWholeShaft(23)
        assertNothingLost()
    }

    @Test
    fun `it learns by each block of the rock, and not by its own cobblestone or what is refused`() {
        fill(-5..-3, 66..66, 3..5, Material.CAVE_AIR)
        var refused = 0
        refuses = { event, block -> (event is BlockBreakEvent && block.y == 60 && refused++ == 0) }
        var own = 0
        begin()
        server.pluginManager.registerEvents(object : Listener {
            @EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
            fun on(event: BlockBreakEvent) {
                if (event.block in OwnStones) own++
            }
        }, plugin)
        val learnt = Learnt(service, service.workerOf(mine)!!)
        until("it is through") { shaft.opened >= 7 }
        assertTrue(own > 0)
        learnt.assertIs((broken.size - own) * Act.BLOCK_MINED.points)
    }

    @Test
    fun `at its end it learns by what it finds`() {
        begin()
        until("the shaft is dug out") { isDone(23) }
        val learnt = Learnt(service, service.workerOf(mine)!!)
        val before = broken.size
        people.workerOf(mine)!!.speed = 4.0
        seconds(60)
        assertEquals(before, broken.size)
        val finds = learnt.points / Act.ROCK_SEARCHED.points
        assertTrue(finds > 3, "$finds")
        assertEquals(finds.roundToInt().toDouble(), finds, 1e-6)
    }
}
