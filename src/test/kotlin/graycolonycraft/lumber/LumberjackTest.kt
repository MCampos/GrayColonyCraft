package graycolonycraft.lumber

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.BodyRegistry
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Hands
import graycolonycraft.building.Look
import graycolonycraft.building.Person
import graycolonycraft.building.Styles
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.Settings
import graycolonycraft.colony.untilStored
import graycolonycraft.feature.HeardBlock
import graycolonycraft.feature.LooseThings
import graycolonycraft.feature.NOBODY
import graycolonycraft.skill.NoLuck
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Axis
import org.bukkit.HeightMap
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.TreeType
import org.bukkit.block.Block
import org.bukkit.block.Chest
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Directional
import org.bukkit.block.data.Orientable
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Item
import org.bukkit.entity.ItemFrame
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockDropItemEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.block.LeavesDecayEvent
import org.bukkit.event.entity.ItemMergeEvent
import org.bukkit.event.entity.ItemSpawnEvent
import org.bukkit.event.world.StructureGrowEvent
import org.bukkit.event.world.WorldUnloadEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import org.bukkit.persistence.PersistentDataType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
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
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord

private const val START = "the lumberjack waits: "
private const val NO_TREE = "${START}there is no grown tree to cut down within 32 blocks of the hut"
private const val RUN_OUT = "The lumberjack waits: there is no grown tree to cut down within 32 blocks of the hut. Saplings need time to grow, " +
    "so more trees near the hut mean less waiting. Work goes on by itself as soon as possible."

/**
 * The hut of the first colony reaches from x = -6 to 0 and z = 0 to 5, with its chest at -1, 70, 0. The trees are put to the east of it. The
 * bodies are fakes, everything else is as the plugin has it.
 */
internal class LumberjackTest {
    private inner class FakeBody(private val colony: UUID, start: Location) : Body {
        var at: Location? = start.clone()
        var target: Location? = null

        init {
            registry.add(colony)
        }

        override val location get() = at?.clone()
        override val walking get() = target != null

        override fun walkTo(place: Location, slowly: Boolean) {
            if (broken) error("planted")
            if (walksAtAll) target = place.clone()
        }

        override fun putAt(place: Location) {
            target = null
            if (canBePut) at = place.clone().also { puts++ }
        }

        val worked = mutableListOf<Location>()
        var held: ItemStack? = null
        var ahead = 0

        override fun workAt(block: Location) {
            worked += block.clone()
        }

        /** The last look, and since when. */
        var looksAt: Pair<Location, Int>? = null

        override fun lookAt(block: Location) {
            looksAt = block.clone() to server.currentTick
        }

        override fun hold(tool: ItemStack?) {
            held = tool?.clone()
        }

        override fun lookAhead() {
            ahead++
        }

        override fun rename(name: String) {
            target = null
        }

        override fun remove() {
            registry.remove(colony)
            at = null
            target = null
        }

        fun tick() {
            val to = target ?: return
            val here = at ?: return
            val way = to.toVector().subtract(here.toVector())
            if (way.length() < 0.01) target = null else here.add(way.multiply(minOf(0.25, way.length()) / way.length()))
        }
    }

    /** The mock cannot save. */
    private inner class SavingWorld : WorldMock(Material.GRASS_BLOCK, GROUND) {
        override fun getBlockAt(x: Int, y: Int, z: Int): BlockMock = heard?.takeIf { it.x == x && it.y == y && it.z == z } ?: super.getBlockAt(x, y, z)

        override fun getHighestBlockYAt(x: Int, z: Int, heightMap: HeightMap): Int {
            looked++
            return super.getHighestBlockYAt(x, z, heightMap)
        }

        override fun save() {
            // The tree that it is at may be saved at any time: there is no wood in it.
            saves += persistentDataContainer.keys.map { it.key }.filterNot { it.startsWith("owed_trees") }.toSet()
            onSave()
        }
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var lumberjacks: Lumberjacks
    private val storage = MemoryStorage()
    private val home by lazy { colony(player, 0) }
    private val hut by lazy { hutOf(home, 0) }
    private val people = HashMap<UUID, Person>()
    private val atWork = HashSet<UUID>()
    private val registry = BodyRegistry()
    private val bodies = mutableListOf<FakeBody>()
    private val log = mutableListOf<LogRecord>()
    private val saves = mutableListOf<Set<String>>()
    private var onSave: () -> Unit = {}
    private var heard: HeardBlock? = null

    /** So many columns were looked at from the sky. */
    private var looked = 0
    private val broken_ = mutableListOf<Block>()
    private var onBreak: (BlockBreakEvent) -> Unit = {}

    /** The mock cannot let bees out. */
    private val freed = mutableListOf<Pair<Block, Material>>()
    private var beesAreOut = true

    private var walksAtAll = true
    private var canBePut = true
    private var puts = 0
    private var broken = false
    private var citizens = true
    private var somebody = true

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        plugin.logger.addHandler(object : Handler() {
            override fun publish(record: LogRecord) {
                log += record
            }
            override fun flush() = Unit
            override fun close() = Unit
        })
        // The plugin itself does not know these huts, and would drop what their lumberjacks keep in the data of the world.
        server.scheduler.cancelTasks(plugin)
        world = SavingWorld()
        server.addWorld(world)
        load()
        player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, -20.5)
        server.scheduler.runTaskTimer(plugin, Runnable { bodies.forEach { it.tick() } }, 1, 1)
        server.pluginManager.registerEvents(
            object : Listener {
                @EventHandler
                fun on(event: BlockBreakEvent) {
                    broken_ += event.block
                    onBreak(event)
                }
            },
            plugin,
        )
    }

    @AfterEach
    fun stop() {
        try {
            service.close()
        } finally {
            MockBukkit.unmock()
        }
        registry.assertNoError()
    }

    private fun load() {
        for (x in -5..5) for (z in -5..5) world.loadChunk(x, z)
    }

    private fun colony(owner: Player, x: Int) =
        Colony(UUID.randomUUID(), owner.uniqueId, "Colony $x", BlockPosition(world.key.toString(), x, 70, 0), 1, Instant.EPOCH)

    private fun hutOf(colony: Colony, x: Int, state: BuildingState = BuildingState.FINISHED) = Building(
        UUID.randomUUID(), colony.id, Blueprints.LUMBERJACKS_HUT.name, 1, BlockPosition(world.key.toString(), x, 70, 0), Look.SOUTH, state, Instant.EPOCH,
    )

    private fun begin(vararg huts: Pair<Colony, Building> = arrayOf(home to hut)) {
        huts.forEach { (colony, hut) ->
            storage.stored += colony
            storage.buildings += hut
            world.getBlockAt(hut.corner.x - 1, 70, 0).type = Material.CHEST
        }
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger).also { it.skills.chance = NoLuck }
        startLumberjacks()
    }

    private fun startLumberjacks() {
        lumberjacks = Lumberjacks(plugin, service, atWork = atWork, bees = { nest -> beesAreOut.also { freed += nest to nest.type } }) { at ->
            if (!somebody) null else people.getOrPut(at.id) { Person { place -> if (citizens) FakeBody(at.id, place).also { bodies += it } else null } }
        }
        lumberjacks.start()
    }

    /** As a stop and a start of the plugin, the world stays. Ends the timers of the old one. */
    private fun restart() {
        lumberjacks.close()
        crash()
    }

    /** The plugin is gone without a stop. The world stays as it is, so call it right after a save. */
    private fun crash() {
        server.scheduler.cancelTasks(plugin)
        people.values.forEach { it.vanish() }
        people.clear()
        server.scheduler.runTaskTimer(plugin, Runnable { bodies.forEach { it.tick() } }, 1, 1)
        startLumberjacks()
    }

    private val state get() = lumberjacks.stateOf(hut)!!
    private val chest get() = (world.getBlockAt(-1, 70, 0).state as Chest).blockInventory
    private fun wood(type: Material = Material.OAK_LOG, x: Int = -1) =
        (world.getBlockAt(x, 70, 0).state as Chest).blockInventory.contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }

    private fun seconds(count: Int) = server.scheduler.performTicks(count * 20L)

    /** Never longer than [most] seconds of the game. */
    private fun until(what: String, most: Int = 120, done: () -> Boolean) {
        repeat(most * 10) {
            if (done()) return
            server.scheduler.performTicks(2)
        }
        assertTrue(done(), "$what: $state")
    }

    /** Without what it says about its tool. That has its own tests, see [graycolonycraft.feature.ContainersTest]. */
    private fun messages(): List<String> =
        generateSequence { player.nextComponentMessage() }.map { PlainTextComponentSerializer.plainText().serialize(it) }
            .filterNot { "by hand, which is slow" in it }.toList()

    private fun List<Block>.standing(type: Material = Material.OAK_LOG) = filter { it.type == type }

    private fun fillChest(except: Int = 0) = (except until chest.size).forEach { chest.setItem(it, ItemStack.of(Material.DIRT, 64)) }

    @ParameterizedTest
    @EnumSource(TreeKind::class)
    fun `it fells a tree of each kind, plants it again and brings exactly its logs`(kind: TreeKind) {
        begin()
        val logs = world.growTree(12, 3, kind)
        // By hand: a thick tree takes two minutes.
        until("the wood is home", 200) { wood(kind.log) == logs.size }
        assertEquals(logs.toSet(), broken_.toSet())
        assertEquals(logs.size, broken_.size)
        val roots = logs.filter { it.y == GROUND + 1 }
        assertTrue(roots.all { it.type == kind.sapling })
        assertTrue((logs - roots.toSet()).all { it.isEmpty })
        assertEquals(1, chest.contents.count { it != null })
        assertTrue(ItemStack.of(kind.log).isSimilar(chest.getItem(0)!!))
        seconds(400)
        assertEquals(logs.size, wood(kind.log))
        assertEquals(listOf(RUN_OUT), messages())
        // Trees grow by themselves, so the work does not stand still for the owner.
        val needs = service.colonistsOf(home).firstNotNullOf(lumberjacks::workOf).needs!!
        assertEquals("Lumberjack: no grown trees" to "Plant trees near the Lumberjack's Hut", needs.brief to needs.todo)
        assertFalse(needs.stops)
        assertEquals(emptyList<LogRecord>(), log.filter { it.level.intValue() >= Level.WARNING.intValue() })
        assertEquals(0, puts)
    }

    @Test
    fun `the events are in the name of the owner, before the log goes, and let nothing drop`() {
        begin()
        world.growTree(12, 3)
        val seen = mutableListOf<Triple<Player, Boolean, Material>>()
        val planted = mutableListOf<Player>()
        onBreak = { seen += Triple(it.player, it.isDropItems, it.block.type) }
        server.pluginManager.registerEvents(
            object : Listener {
                @EventHandler
                fun on(event: BlockPlaceEvent) {
                    planted += event.player
                }
            },
            plugin,
        )
        until("the wood is home") { wood() == 5 }
        assertEquals(List(5) { Triple(player, false, Material.OAK_LOG) }, seen)
        assertEquals(listOf<Player>(player), planted)
    }

    @Test
    fun `it takes one tree after the other, the nearest first, and says what it does`() {
        begin()
        val far = world.growTree(25, 3)
        val near = world.growTree(10, 3, TreeKind.BIRCH)
        until("the birch is begun") { near.standing(Material.BIRCH_LOG).size < 5 }
        assertEquals("the lumberjack cuts down a tree (birch)", state)
        assertEquals(5, far.standing().size)
        until("it carries the birch") { state == "the lumberjack brings 5 logs" }
        until("the oak is home") { wood() == 5 }
        assertEquals(5, wood(Material.BIRCH_LOG))
        until("nothing is left") { state == NO_TREE }
    }

    private fun axe(type: Material = Material.IRON_AXE, damage: Int = 0, enchantment: Enchantment? = null) = ItemStack.of(type).apply {
        editMeta(Damageable::class.java) { meta ->
            if (damage > 0) meta.damage = damage
            if (enchantment != null) meta.addEnchant(enchantment, 1, true)
        }
    }

    private val ItemStack.damage get() = (itemMeta as Damageable).damage
    private val axes get() = chest.contents.filterNotNull().filter { "axe" in it.type.key.key }

    @Test
    fun `by hand a log takes twice as long as a player needs, and it looks at the log all the time`() {
        begin()
        val logs = world.growTree(12, 3)
        until("the first is down") { logs.standing().size == 4 }
        val from = server.currentTick
        until("the second is down") { logs.standing().size == 3 }
        assertTrue(server.currentTick - from in 118..124, "${server.currentTick - from}")
        // The mock gives out its own location, not a copy.
        assertTrue(bodies.single().worked.contains(logs[1].location.clone().add(0.5, 0.5, 0.5)))
        assertNull(bodies.single().held)
        until("nothing is left") { state == NO_TREE }
        assertTrue(bodies.single().ahead > 0)
    }

    @Test
    fun `it looks at the place of the sapling for some ticks before it plants`() {
        begin()
        val logs = world.growTree(12, 3)
        until("it is planted") { logs[0].type == Material.OAK_SAPLING }
        val (place, since) = bodies.single().looksAt!!
        assertEquals(logs[0].location.clone().add(0.5, 0.5, 0.5), place)
        assertTrue(server.currentTick - since in 4..6, "${server.currentTick - since}")
    }

    @Test
    fun `it takes the best axe out of its chest, is seen with it, is as fast as a player, and it wears`() {
        begin()
        chest.setItem(3, axe(Material.STONE_AXE))
        chest.setItem(4, axe())
        chest.setItem(5, axe(Material.DIAMOND_PICKAXE))
        val logs = world.growTree(12, 3)
        until("the first is down") { logs.standing().size == 4 }
        val from = server.currentTick
        until("the second is down") { logs.standing().size == 3 }
        assertTrue(server.currentTick - from in 8..14, "${server.currentTick - from}")
        assertEquals(Material.IRON_AXE, bodies.single().held?.type)
        assertEquals(listOf(Material.STONE_AXE, Material.DIAMOND_PICKAXE), axes.map { it.type })
        until("the wood is home") { wood() == 5 }
        // A better one comes: it changes them, and the old one has the wear of five logs.
        chest.setItem(6, axe(Material.DIAMOND_AXE))
        until("they are changed") { axes.any { it.type == Material.IRON_AXE } }
        assertEquals(5, axes.single { it.type == Material.IRON_AXE }.damage)
        assertEquals(3, axes.size)
    }

    @Test
    fun `a plain axe breaks in the end, and it goes on by hand`() {
        begin()
        chest.setItem(3, axe(damage = Material.IRON_AXE.maxDurability - 2))
        val logs = world.growTree(12, 3)
        until("the wood is home") { wood() == 5 }
        assertEquals(0, axes.size)
        assertEquals(0, logs.standing().size)
        assertEquals(emptyList<String>(), messages())
    }

    @Test
    fun `an enchanted axe is put back before it would break, and the owner reads it once`() {
        begin()
        chest.setItem(3, axe(damage = Material.IRON_AXE.maxDurability - 3, enchantment = Enchantment.SILK_TOUCH))
        world.growTree(12, 3)
        world.growTree(20, 3)
        until("the wood is home", 300) { wood() == 10 }
        val last = axes.single()
        assertEquals(Material.IRON_AXE.maxDurability - 1, last.damage)
        assertTrue(last.containsEnchantment(Enchantment.SILK_TOUCH))
        seconds(60)
        assertEquals(
            listOf(
                "The lumberjack has put the iron axe back into the Lumberjack's Hut: it is almost broken and too good to lose. Please repair it.",
            ),
            messages() - RUN_OUT,
        )
        assertEquals(1, axes.size)
    }

    @Test
    fun `while the chest is full it keeps the axe that is almost broken, and does not use it`() {
        begin()
        val last = axe(damage = Material.IRON_AXE.maxDurability - 2, enchantment = Enchantment.SILK_TOUCH)
        chest.setItem(0, last)
        val logs = world.growTree(12, 3)
        until("one is down") { logs.standing().size == 4 }
        fillChest()
        until("all are down") { logs.standing().isEmpty() }
        seconds(30)
        assertEquals(0, axes.size)
        chest.clear()
        until("it is back") { axes.isNotEmpty() }
        assertEquals(Material.IRON_AXE.maxDurability - 1, axes.single().damage)
    }

    @Test
    fun `its axe is there once after a stop and a start`() {
        begin()
        chest.setItem(3, axe(enchantment = Enchantment.SILK_TOUCH))
        val logs = world.growTree(12, 3)
        until("two are down") { logs.standing().size == 3 }
        restart()
        until("the wood is home") { wood() == 5 }
        assertEquals(0, axes.size)
        // When it was taken, and at the start, without the wood.
        assertEquals(2, saves.size)
        assertTrue(saves.all { it == setOf("tool_${hut.id}", "place_${hut.id}") })
        chest.setItem(4, axe(Material.NETHERITE_AXE))
        until("they are changed") { axes.any { it.type == Material.IRON_AXE } }
        assertEquals(5, axes.single().damage)
        assertTrue(axes.single().containsEnchantment(Enchantment.SILK_TOUCH))
    }

    @Test
    fun `its axe is there once after a crash, also after a second one before anything has moved`() {
        begin()
        chest.setItem(3, axe(enchantment = Enchantment.SILK_TOUCH))
        until("it has it") { axes.isEmpty() }
        server.scheduler.performTicks(2)
        assertEquals(1, saves.size)
        // Nothing has changed since that save but the bodies.
        crash()
        server.scheduler.performTicks(4)
        crash()
        seconds(5)
        assertEquals(0, axes.size)
        chest.setItem(4, axe(Material.NETHERITE_AXE))
        until("they are changed") { axes.any { it.type == Material.IRON_AXE } }
        assertTrue(axes.single().containsEnchantment(Enchantment.SILK_TOUCH))
        crash()
        seconds(5)
        assertEquals(Material.IRON_AXE, axes.single().type)
    }

    @Test
    fun `when its hut goes the next one of the colony has its axe and its wood, once, also with a stop between them`() {
        begin()
        chest.setItem(3, axe(enchantment = Enchantment.SILK_TOUCH))
        val logs = world.growTree(12, 3)
        until("two are down") { logs.standing().size == 3 }
        var answers = 0
        fun answered(count: Int) {
            val deadline = System.nanoTime() + 20_000_000_000
            while (answers < count) {
                check(System.nanoTime() < deadline) { "no answer" }
                server.scheduler.performTicks(1)
                Thread.sleep(2)
            }
        }
        service.remove(hut) { answers++ }
        service.untilStored(storage)
        answered(1)
        seconds(5)
        restart()
        seconds(5)
        assertEquals(0 to 0, wood() to axes.size)
        val next = hutOf(home, 0)
        service.add(next) { answers++ }
        answered(2)
        until("the wood is home") { wood() == 5 }
        chest.setItem(4, axe(Material.NETHERITE_AXE))
        until("they are changed") { axes.any { it.type == Material.IRON_AXE } }
        assertEquals(5, axes.single().damage)
        assertTrue(axes.single().containsEnchantment(Enchantment.SILK_TOUCH))
        // The other axe.
        assertEquals(setOf("tool_${next.id}", "place_${next.id}"), world.persistentDataContainer.keys.map { it.key }.toSet())
    }

    // ---- Loose things

    private fun lay(type: Material, count: Int = 1, x: Double = 8.5, z: Double = 3.5, change: (ItemStack) -> Unit = {}): Item =
        world.dropItem(Location(world, x, 70.0, z), ItemStack.of(type, count).also(change))

    /** As when a leaf decays there. */
    private fun fall(type: Material, count: Int = 1, x: Double = 8.5, z: Double = 3.5, change: (ItemStack) -> Unit = {}): Item {
        val leaf = world.getBlockAt(Location(world, x, 70.0, z))
        leaf.type = Material.OAK_LEAVES
        server.pluginManager.callEvent(LeavesDecayEvent(leaf))
        val item = lay(type, count, x, z, change)
        if (!LooseThings.isLoose(item) && item.itemStack.isSimilar(ItemStack.of(type))) server.pluginManager.callEvent(ItemSpawnEvent(item))
        leaf.type = Material.AIR
        server.scheduler.performOneTick()
        return item
    }

    @Test
    fun `what falls out of the leaves goes into the hands and to the chest, each item once`() {
        begin()
        val fallen = listOf(fall(Material.OAK_SAPLING, 2), fall(Material.APPLE, x = 9.5), fall(Material.STICK, 3, x = 20.5))
        until("all is home") { chest.contents.filterNotNull().sumOf { it.amount } == 6 }
        assertTrue(fallen.none { it.isValid })
        seconds(30)
        assertEquals(mapOf(Material.OAK_SAPLING to 2, Material.APPLE to 1, Material.STICK to 3), chest.contents.filterNotNull().associate { it.type to it.amount })
    }

    @Test
    fun `what is somebody's, special, of no use to it or outside the claim stays`() {
        begin()
        val stay = listOf(
            lay(Material.APPLE),
            fall(Material.APPLE) { stack -> stack.editMeta { it.customName(text("Mine")) } },
            fall(Material.DIAMOND),
            fall(Material.APPLE, x = 200.5),
        )
        seconds(100)
        assertTrue(stay.all { it.isValid })
        assertTrue(chest.isEmpty)
    }

    @Test
    fun `what a player's block has dropped counts when he has left it for a minute, a chest's contents never`() {
        begin()
        val block = world.getBlockAt(8, 70, 3)
        val item = lay(Material.OAK_LOG)
        server.pluginManager.callEvent(BlockDropItemEvent(block, block.state, player, mutableListOf(item)))
        val box = world.getBlockAt(9, 70, 3).also { it.type = Material.CHEST }
        val content = lay(Material.OAK_LOG, x = 9.5)
        server.pluginManager.callEvent(BlockDropItemEvent(box, box.state, player, mutableListOf(content)))
        item.ticksLived = 1100
        assertFalse(LooseThings.isLoose(item))
        item.ticksLived = 1200
        assertTrue(LooseThings.isLoose(item))
        content.ticksLived = 5000
        assertFalse(LooseThings.isLoose(content))
        until("it is home") { wood() == 1 }
        assertTrue(content.isValid)
    }

    @Test
    fun `what belongs to nobody does not join what is somebody's`() {
        begin()
        val loose = fall(Material.APPLE)
        val his = lay(Material.APPLE)
        assertTrue(ItemMergeEvent(loose, his).also(server.pluginManager::callEvent).isCancelled)
        assertTrue(ItemMergeEvent(his, loose).also(server.pluginManager::callEvent).isCancelled)
        assertFalse(ItemMergeEvent(his, lay(Material.APPLE)).also(server.pluginManager::callEvent).isCancelled)
    }

    @Test
    fun `what somebody else lets fall there before or after the leaf, in the same tick, is his`() {
        begin()
        val leaf = world.getBlockAt(8, 70, 3)
        fun drop() = lay(Material.APPLE).also { server.pluginManager.callEvent(ItemSpawnEvent(it)) }
        leaf.type = Material.OAK_LEAVES
        val before = drop()
        server.pluginManager.callEvent(LeavesDecayEvent(leaf))
        val fallen = drop()
        leaf.type = Material.AIR
        val after = drop()
        assertEquals(listOf(false, true, false), listOf(before, fallen, after).map(LooseThings::isLoose))
    }

    @Test
    fun `it picks up nothing that its chest has no room for`() {
        begin()
        fillChest()
        val apple = fall(Material.APPLE)
        seconds(60)
        assertTrue(apple.isValid)
        chest.setItem(5, null)
        until("it is home") { wood(Material.APPLE) == 1 }
    }

    @Test
    fun `it takes a tree at 32 blocks from the middle of its hut, and none beyond, also not at a corner`() {
        begin()
        // The middle is at -3, 3.
        val corner = world.growTree(-3 + 23, 3 + 23)
        val beyond = world.growTree(-3 - 33, 3)
        val edge = world.growTree(-3 + 32, 3, TreeKind.BIRCH)
        until("the birch is home") { wood(Material.BIRCH_LOG) == 5 }
        until("nothing is left") { state == NO_TREE }
        assertEquals(0, edge.standing(Material.BIRCH_LOG).size)
        assertEquals(5, corner.standing().size)
        assertEquals(5, beyond.standing().size)
        assertEquals(0, wood())
    }

    @Test
    fun `without a tree it is free for twenty seconds, and then looks again`() {
        begin()
        until("it has looked everywhere") { state == NO_TREE }
        world.growTree(12, 3)
        seconds(18)
        assertEquals(0, broken_.size)
        assertTrue(people.isEmpty() || people.values.single().isFree())
        until("it looks again", 30) { broken_.isNotEmpty() }
    }

    @Test
    fun `the owner reads once that there is no tree, and again only after another one was felled`() {
        begin()
        until("it has looked everywhere") { state == NO_TREE }
        // Another reason in between does not make it new.
        fillChest()
        until("it has no room") { state == "${START}the chest of the hut has no empty slot" }
        chest.clear()
        seconds(200)
        assertEquals(1, messages().count { it == RUN_OUT })
        world.growTree(12, 3)
        until("the wood is home") { wood() == 5 }
        assertEquals(emptyList<String>(), messages())
        seconds(200)
        assertEquals(listOf(RUN_OUT), messages())
    }

    @Test
    fun `it fells the grove of the owner tree by tree and plants each again`() {
        begin()
        val trees = GROVE.map { (x, z) -> world.growReal(x + 9, z + 9, 4 + (x + z * 2) % 3) }
        until("all the wood is home", 1500) { wood() == trees.sumOf { it.size } }
        assertEquals(trees.map { it[0] }.toSet(), saplings().toSet())
        assertEquals(emptyList<Block>(), trees.flatten().standing())
        until("it has looked everywhere") { state == NO_TREE }
    }

    @Test
    fun `it fells a real grove whose neighbours were felled before, over a stop in the middle of a tree`() {
        begin()
        val roots = world.growRecorded(8, 8)
        val logs = (8..22).flatMap { x -> (GROUND + 1..GROUND + 17).flatMap { y -> (8..22).map { z -> world.getBlockAt(x, y, z) } } }.standing()
        until("some of it is home", 900) { wood() >= 40 && state.startsWith("the lumberjack cuts down") && broken_.size > 45 }
        restart()
        until("all the wood is home", 2400) { wood() == logs.size }
        assertEquals(emptyList<Block>(), logs.standing())
        assertEquals(emptyList<Block>(), roots.filter { it.type != Material.OAK_SAPLING })
    }

    /** Beside a building it plants elsewhere, and the rest of the grove has nothing in the place of the first ones. */
    @Test
    fun `a grove that cannot stay where it is is felled to the last tree, also over a stop`() {
        begin()
        wall(world.getBlockAt(12, GROUND + 1, 7))
        val trees = (0..2).flatMap { x -> (0..2).map { z -> world.growReal(x + 11, z + 11, 5) } }
        until("half of it is home", 600) { wood() >= 20 }
        restart()
        until("the wood is home", 900) { wood() == 45 }
        assertEquals(emptyList<Block>(), trees.flatten().standing())
    }

    @Test
    fun `an oak and a birch side by side are felled one after the other to the last log`() {
        begin()
        val trees = listOf(world.growReal(12, 3, 5), world.growReal(13, 3, 5, TreeKind.BIRCH))
        until("the wood is home", 300) { wood() == 5 && wood(Material.BIRCH_LOG) == 5 }
        assertEquals(trees.flatten().toSet(), broken_.toSet())
    }

    @Test
    fun `a tree that another plugin protects is named too`() {
        begin()
        world.growTree(12, 3)
        onBreak = { it.isCancelled = true }
        until("it has looked everywhere") { state == "${START}1 tree near the hut cannot be cut down, because it is in a protected place" }
    }

    @Test
    fun `it says how many trees it leaves alone and why, in the chat once`() {
        begin()
        val nest = world.growTree(12, 3)
        world.getBlockAt(13, GROUND + 2, 3).type = Material.BEE_NEST
        val one = "1 tree near the hut cannot be cut down, because it has a bee nest"
        until("it has looked everywhere") { state == START + one }
        assertEquals(listOf(one), messages().map { it.removePrefix("The lumberjack waits: ").substringBefore(".") })
        for (z in listOf(-10, 15)) {
            world.growTree(12, z)
            world.getBlockAt(13, GROUND + 2, z).type = Material.TORCH
        }
        // A wall is no tree.
        for (x in -20..-15) for (y in 1..4) world.getBlockAt(x, GROUND + y, 3).type = Material.OAK_LOG
        val three = "3 trees near the hut cannot be cut down: 2 have something attached that somebody may have built, 1 has a bee nest"
        until("it has looked again") { state == START + three }
        // Longer than a refused tree is left alone.
        repeat(80) {
            seconds(10)
            if (START in state) assertEquals(START + three, state)
        }
        // Most of them are others than those he has read of.
        assertEquals(listOf(three), messages().map { it.removePrefix("The lumberjack waits: ").substringBefore(".") })
        nest.forEach { it.type = Material.AIR }
        until("the nest is not counted any more") { state == "${START}2 trees near the hut cannot be cut down: 2 have something attached that somebody may have built" }
    }

    @Test
    fun `of the same trees he reads once, however many are felled meanwhile, and again after a day`() {
        begin()
        for (z in listOf(3, -10, 15)) {
            world.growTree(12, z)
            world.getBlockAt(13, GROUND + 2, z).type = Material.BEE_NEST
        }
        val three = "3 trees near the hut cannot be cut down: 3 have a bee nest"
        until("it has looked everywhere") { state == START + three }
        assertEquals(1, messages().size)
        repeat(3) {
            val logs = world.growTree(20, 3, TreeKind.BIRCH)
            until("the birch is home", 400) { wood(Material.BIRCH_LOG) == (it + 1) * logs.size }
            logs.forEach { log -> log.type = Material.AIR }
            until("it has looked again", 400) { state == START + three }
            seconds(70)
        }
        // One more is not most of them.
        world.growTree(20, 15)
        world.getBlockAt(21, GROUND + 2, 15).type = Material.BEE_NEST
        until("the fourth is found", 400) { "4 have a bee nest" in state }
        seconds(60)
        assertEquals(emptyList<String>(), messages())
        seconds(1300)
        assertEquals(1, messages().size)
        assertEquals("Plant trees near the Lumberjack's Hut", service.colonistsOf(home).firstNotNullOf(lumberjacks::workOf).needs!!.todo)
    }

    private fun cutNests(on: Boolean = true) {
        service.setIn(hut, Settings.CUT_BEE_NESTS, if (on) 1 else 0) {}
    }

    private fun nested(type: Material = Material.BEE_NEST): Pair<List<Block>, Block> =
        world.growTree(12, 3) to world.getBlockAt(13, GROUND + 2, 3).also { it.type = type }.also { face(it, BlockFace.SOUTH) }

    private fun face(nest: Block, to: BlockFace) {
        // A new one: the mock gives out its own, not a copy.
        nest.blockData = (nest.type.createBlockData() as Directional).apply { facing = to }
    }

    @Test
    fun `a tree with a bee nest is felled when the owner wants it, the nest first, and the nest is lost`() {
        begin()
        val (logs, nest) = nested()
        until("it has looked everywhere") { "has a bee nest" in state }
        // It does not wait until the tree is looked at again by itself.
        cutNests()
        until("the wood is home") { wood() == logs.size }
        assertEquals(nest, broken_.first())
        assertEquals(logs.size + 1, broken_.size)
        assertTrue(nest.isEmpty)
        // The nest still stood when the bees came out.
        assertEquals(listOf(nest to Material.BEE_NEST), freed)
        assertEquals(0, wood(Material.BEE_NEST))
    }

    @Test
    fun `with Silk Touch the nest goes into the chest, once`() {
        begin()
        cutNests()
        chest.setItem(3, axe(enchantment = Enchantment.SILK_TOUCH))
        val (logs, _) = nested()
        until("all is home") { wood() == logs.size && wood(Material.BEE_NEST) == 1 }
        seconds(60)
        assertEquals(1, wood(Material.BEE_NEST))
        assertEquals(1, freed.size)
    }

    @Test
    fun `when the bees cannot get out the nest and the tree stay`() {
        begin()
        beesAreOut = false
        cutNests()
        val (logs, nest) = nested()
        until("it has given up") { state == "${START}1 tree near the hut cannot be cut down, because it has a bee nest that is blocked" }
        assertEquals(logs.size, logs.standing().size)
        assertEquals(Material.BEE_NEST, nest.type)
    }

    @Test
    fun `switched off again such a tree stays`() {
        begin()
        cutNests()
        cutNests(false)
        nested()
        until("it has looked everywhere") { state == "${START}1 tree near the hut cannot be cut down, because it has a bee nest" }
        assertEquals(0, broken_.size)
    }

    @Test
    fun `a beehive and a nest that somebody has put there keep the tree standing all the same`() {
        for (type in listOf(Material.BEEHIVE, Material.BEE_NEST)) {
            if (type == Material.BEEHIVE) begin().also { cutNests() }
            val (logs, nest) = nested(type)
            if (type == Material.BEE_NEST) server.pluginManager.registerEvents(PlacedLogs, plugin)
            if (type == Material.BEE_NEST) {
                BlockPlaceEvent(nest, nest.state, logs[1], ItemStack.of(type), player, true, EquipmentSlot.HAND).also(server.pluginManager::callEvent)
            }
            until("it has looked everywhere", 900) { "something attached that somebody may have built" in state }
            seconds(30)
            assertEquals(0, broken_.size)
            assertEquals(type, nest.type)
        }
    }

    @Test
    fun `a nest that faces another way than those that grow is somebody's`() {
        begin()
        cutNests()
        val (_, nest) = nested()
        face(nest, BlockFace.WEST)
        until("it has looked everywhere") { "something attached that somebody may have built" in state }
        assertEquals(0, broken_.size)
        assertEquals(0, freed.size)
    }

    @Test
    fun `a nest that somebody puts into its place at the last moment stays with its bees, and so does the tree`() {
        begin()
        cutNests()
        val (logs, nest) = nested()
        onBreak = { if (it.block == nest) face(nest, BlockFace.EAST) }
        until("it has given up") { "in a protected place" in state || "something attached" in state }
        assertEquals(Material.BEE_NEST, nest.type)
        assertEquals(0, freed.size)
        assertEquals(logs.size, logs.standing().size)
    }

    @Test
    fun `a nest that is protected keeps the whole tree standing`() {
        begin()
        cutNests()
        val (logs, nest) = nested()
        onBreak = { if (it.block == nest) it.isCancelled = true }
        until("it has given up") { state == "${START}1 tree near the hut cannot be cut down, because it is in a protected place" }
        assertEquals(logs.size, logs.standing().size)
        assertEquals(Material.BEE_NEST, nest.type)
    }

    @Test
    fun `a tree with no way to it stays, with its reason, and nobody is put there`() {
        begin()
        val logs = world.growTree(20, 3)
        for (x in 10..30) for (z in -7..13) if (x in listOf(10, 30) || z in listOf(-7, 13)) world.getBlockAt(x, GROUND, z).type = Material.WATER
        until("it has given up") { state == "${START}1 tree near the hut cannot be cut down, because it cannot be reached" }
        assertEquals(logs.size, logs.standing().size)
        assertEquals(0, puts)
        // Over a bridge it can.
        world.getBlockAt(10, GROUND, 3).type = Material.OAK_PLANKS
        until("the wood is home", 1200) { wood() == logs.size }
        assertEquals(0, puts)
    }

    @Test
    fun `beside a tree it does not stand in a gap with no way out`() {
        begin()
        val logs = world.growTree(20, 3)
        // All places right beside the trunk but those in the east are gaps of their own.
        for (x in 17..19) for (z in 0..6) world.getBlockAt(x, GROUND + 1, z).type = if (x == 19 && z == 3) Material.AIR else Material.STONE
        for (z in listOf(2, 4)) world.getBlockAt(20, GROUND + 1, z).type = Material.STONE
        world.getBlockAt(21, GROUND + 1, 3).type = Material.AIR
        val stood = mutableSetOf<Pair<Int, Int>>()
        until("the wood is home", 300) {
            if (logs.standing().size in 1 until logs.size) bodies.last().at?.let { stood += it.blockX to it.blockZ }
            wood() == logs.size
        }
        assertFalse(19 to 3 in stood, "$stood")
        assertEquals(0, puts)
    }

    @Test
    fun `what lies in a closed hollow stays there, and nobody is put into it`() {
        begin()
        val lost = fall(Material.OAK_SAPLING, x = 20.5)
        for (y in listOf(GROUND - 1, GROUND)) world.getBlockAt(20, y, 3).type = Material.AIR
        world.getBlockAt(20, GROUND + 1, 3).type = Material.GRASS_BLOCK
        lost.teleport(Location(world, 20.5, GROUND - 1.0, 3.5))
        val other = fall(Material.OAK_SAPLING, x = 26.5)
        until("the other one is picked up") { !other.isValid }
        seconds(60)
        assertTrue(lost.isValid)
        assertEquals(0, puts)
    }

    @Test
    fun `nothing happens before the hut is finished`() {
        begin(home to hutOf(home, 0, BuildingState.UNDER_CONSTRUCTION))
        world.growTree(12, 3)
        seconds(30)
        assertEquals(0, broken_.size)
        service.finish(service.buildingsOf(home).single())
        until("the wood is home") { wood() == 5 }
    }

    @Test
    fun `when the owner leaves it waits with the wood in its hands, and goes on when he is back`() {
        begin()
        val logs = world.growTree(12, 3)
        until("two are down") { logs.standing().size == 3 }
        player.disconnect()
        seconds(60)
        assertEquals(3, logs.standing().size)
        assertEquals("${START}you are not on the server. Carrying 2 logs", state)
        player.reconnect()
        until("the wood is home") { wood() == 5 }
        assertEquals(5, broken_.size)
    }

    @Test
    fun `a full chest takes what fits, the owner reads it once, and the rest goes in when there is room`() {
        begin()
        val logs = world.growTree(12, 3)
        until("four are down") { logs.standing().size == 1 }
        fillChest()
        chest.setItem(0, ItemStack.of(Material.OAK_LOG, 62))
        until("it is home") { wood() == 64 }
        seconds(200)
        assertEquals("${START}the chest of the hut is full. Carrying 3 logs", state)
        assertEquals(listOf("The lumberjack waits: the chest of the hut is full. Work goes on by itself as soon as possible."), messages())
        assertTrue(people.values.single().isFree())
        chest.setItem(5, null)
        until("the rest is in") { wood() == 67 }
        seconds(10)
        assertEquals(67, wood())
    }

    @Test
    fun `without an empty slot it begins no tree`() {
        begin()
        fillChest()
        val logs = world.growTree(12, 3)
        seconds(60)
        assertEquals(5, logs.standing().size)
        assertEquals("${START}the chest of the hut has no empty slot", state)
        chest.setItem(5, null)
        until("the wood is home") { wood() == 5 }
    }

    @Test
    fun `when its chest is gone it keeps the wood until there is one again`() {
        begin()
        val logs = world.growTree(12, 3)
        until("all are down") { logs.standing().isEmpty() }
        world.getBlockAt(-1, 70, 0).type = Material.AIR
        seconds(60)
        assertEquals("${START}the chest at -1, 70, 0 is gone. Put a new chest there. Carrying 5 logs", state)
        assertEquals(1, messages().size)
        world.getBlockAt(-1, 70, 0).type = Material.CHEST
        until("the wood is home") { wood() == 5 }
    }

    @Test
    fun `a tree whose first log is refused stays whole and is left alone, and another one is taken`() {
        begin()
        val holy = world.growTree(10, 3)
        val other = world.growTree(20, 3)
        onBreak = { if (it.block in holy) it.isCancelled = true }
        until("the other one is home") { wood() == 5 }
        seconds(240)
        assertEquals(5, holy.standing().size)
        assertEquals(1, broken_.count { it in holy })
        assertEquals(0, other.standing().size)
        onBreak = {}
        until("it is tried again", 600) { wood() == 10 }
    }

    @Test
    fun `a single log that is refused later stays, and what a listener takes is not in the hands`() {
        begin()
        val logs = world.growTree(12, 3)
        onBreak = {
            if (it.block == logs[2]) it.isCancelled = true
            if (it.block == logs[3]) it.block.type = Material.AIR
        }
        until("the wood is home") { wood() == 3 }
        seconds(60)
        assertEquals(3, wood())
        assertEquals(listOf(logs[2]), logs.standing())
    }

    @Test
    fun `somebody else fells the same tree, and what he puts there is his`() {
        begin()
        val logs = world.growTree(12, 3, height = 7)
        until("one is down") { logs.standing().size == 6 }
        logs[4].type = Material.AIR
        logs[5].type = Material.AIR
        logs[5].type = Material.OAK_LOG
        val event = BlockPlaceEvent(logs[5], logs[5].state, logs[6], ItemStack.of(Material.OAK_LOG), player, true, EquipmentSlot.HAND)
        server.pluginManager.callEvent(event)
        world.getBlockAt(13, 72, 3).type = Material.LADDER
        until("it is done") { wood() > 0 }
        seconds(30)
        // The ladder touches the logs 1 to 3. Of the others one was taken and one is his.
        assertEquals(logs.subList(1, 4) + logs[5], logs.standing())
        assertEquals(2, wood())
    }

    @Test
    fun `a picture that is hung at the tree while it is felled keeps its log`() {
        begin()
        val logs = world.growTree(12, 3, height = 7)
        until("one is down") { logs.standing().size == 6 }
        world.spawn(Location(world, 13.05, 74.5, 3.5), ItemFrame::class.java)
        until("it is done") { wood() > 0 }
        assertTrue(logs[4].type == Material.OAK_LOG)
        assertEquals(7 - logs.standing().size, wood())
    }

    @Test
    fun `what somebody builds at the leaves while it is felled keeps all the rest of the tree`() {
        begin()
        val logs = world.growTree(12, 3, height = 7)
        until("one is down") { logs.standing().size == 6 }
        // At a leaf that only the third log holds. No log touches it, and those above would not find it.
        logs[2].getRelative(1, 0, 0).putLeaf(Material.OAK_LEAVES)
        logs[2].getRelative(2, 0, 0).type = Material.OAK_PLANKS
        until("it is done") { wood() > 0 }
        seconds(30)
        assertEquals(logs.drop(1), logs.standing())
        assertEquals(1, wood())
    }

    @Test
    fun `what a listener does to a log or at the tree during the event is seen`() {
        val changes = listOf<(List<Block>) -> Unit>(
            // Something at a leaf keeps the rest.
            { logs -> logs[5].getRelative(3, 0, 0).type = Material.LANTERN },
            // Another log of the same kind is not the one that was asked for.
            { logs -> logs[2].blockData = (Material.OAK_LOG.createBlockData() as Orientable).also { it.axis = Axis.X } },
        )
        begin()
        val left = changes.mapIndexed { i, change ->
            val before = wood()
            val logs = world.growTree(10 + 8 * i, 3, height = 7)
            onBreak = { if (it.block == logs[2]) change(logs) }
            until("the wood is home", 300) { wood() > before }
            seconds(30)
            val standing = logs.standing()
            assertEquals(7 - standing.size, wood() - before)
            standing.map(logs::indexOf)
        }
        assertEquals(listOf(listOf(2, 3, 4, 5, 6), listOf(2)), left)
    }

    @Test
    fun `a tree that is changed on the way there stays`() {
        begin()
        val logs = world.growTree(25, 3)
        until("it is on its way") { state.startsWith("the lumberjack cuts down") }
        world.getBlockAt(26, 72, 3).type = Material.WALL_TORCH
        seconds(60)
        assertEquals(5, logs.standing().size)
        assertEquals(0, broken_.size)
    }

    @Test
    fun `after a stop and a start it goes on with the wood in its hands and the rest of the tree`() {
        begin()
        val logs = world.growTree(12, 3)
        until("two are down") { logs.standing().size == 3 }
        restart()
        // The tree is in one place of the data only.
        assertTrue(world.persistentDataContainer.keys.none { it.key.startsWith("owed_trees") })
        assertEquals("${START}the world is not loaded", state)
        until("the wood is home") { wood() == 5 }
        assertEquals(Material.OAK_SAPLING, logs[0].type)
        assertEquals(5, broken_.size)
        // What was read is gone, and the world was saved without it.
        assertEquals(listOf(emptySet<String>()), saves)
        assertTrue(world.persistentDataContainer.isEmpty)
        restart()
        seconds(30)
        assertEquals(5, wood())
        assertEquals(1, saves.size)
    }

    @Test
    fun `the world is saved without what was read before any of it gets into the chest`() {
        begin()
        val logs = world.growTree(12, 3)
        until("two are down") { logs.standing().size == 3 }
        // Room for three of the five: it stands at the chest with the other two.
        fillChest(except = 1)
        chest.setItem(0, ItemStack.of(Material.OAK_LOG, 61))
        until("the chest is full") { state.contains("is full") }
        assertTrue(state.contains("Carrying 2 logs"))
        chest.clear()
        lumberjacks.close()
        // Its body stays at the chest, so that the first look brings the wood in.
        server.scheduler.cancelTasks(plugin)
        val atSave = mutableListOf<Int>()
        onSave = { atSave += wood() }
        startLumberjacks()
        server.scheduler.performTicks(LOOK_TICKS.toLong())
        assertEquals(2, wood())
        assertEquals(listOf(0), atSave)
        assertEquals(listOf(emptySet<String>()), saves)
    }

    @Test
    fun `after a stop between the last log and the sapling it still plants`() {
        begin()
        val logs = world.growTree(12, 3)
        until("all are down") { logs.standing().isEmpty() }
        assertTrue(logs[0].isEmpty)
        restart()
        until("the wood is home") { wood() == 5 }
        assertEquals(Material.OAK_SAPLING, logs[0].type)
    }

    @Test
    fun `who is dead has nothing in its hands any more, and the next one fells the rest of the tree`() {
        begin()
        chest.setItem(5, ItemStack.of(Material.STONE_AXE))
        val logs = world.growTree(12, 3)
        until("some are down") { broken_.size == 3 }
        assertNull(lumberjacks.lost(service.colonistsOf(home).first { it.id != service.workerOf(hut)!!.id }))
        val left = lumberjacks.lost(service.workerOf(hut)!!)!!
        assertEquals(mapOf(Material.OAK_LOG to 3), left.contents)
        assertEquals(Material.STONE_AXE, left.tool?.type)
        assertEquals(4, buildList { left.layDown { add(it) } }.sumOf { it.amount })
        assertTrue(left.isEmpty && left.tool == null)
        until("the rest is home") { wood() == 2 }
        seconds(20)
        assertEquals(2, wood())
        assertEquals(Material.OAK_SAPLING, logs[0].type)
        assertTrue(chest.contents.none { it?.type == Material.STONE_AXE })
    }

    /** A second hut of the same colony, with its chest. */
    private fun another(): Building = hutOf(home, 24).also {
        storage.buildings += it
        world.getBlockAt(23, 70, 0).type = Material.CHEST
    }

    @Test
    fun `two of one colony never work at one tree, and each brings its wood to its own hut`() {
        val second = another()
        begin()
        fun states() = listOf(state, lumberjacks.stateOf(second)!!)
        // Its crown reaches neither hut, so it is planted where it was.
        val logs = world.growTree(9, 3)
        until("one has begun") {
            // Nobody sets out for the tree of the other one either.
            assertTrue(states().count { "cuts down" in it } < 2, "${states()}")
            broken_.isNotEmpty()
        }
        // Whoever asks for one of them hears of that one.
        assertEquals(states(), listOf(hut, second).map { lumberjacks.workOf(service.workerOf(it)!!)!!.state })
        // The other one has not said that there are no trees.
        assertTrue(states().any { it == "the lumberjack looks for a tree" }, "${states()}")
        world.growTree(9, 16)
        until("both fell") { states().all { "cuts down" in it } }
        until("both are home") { wood() == 5 && wood(x = 23) == 5 }
        assertEquals(10, broken_.toSet().size)
        assertEquals(10, broken_.size)
        assertEquals(Material.OAK_SAPLING, logs[0].type)
    }

    @Test
    fun `after a stop each of two has its own wood again`() {
        val second = another()
        begin()
        world.growTree(12, 3)
        world.growTree(12, 14)
        until("both have wood") { listOf(state, lumberjacks.stateOf(second)!!).all { "cuts down" in it } && broken_.size in 4..7 }
        restart()
        until("both are home") { wood() == 5 && wood(x = 23) == 5 }
        seconds(20)
        assertEquals(5 to 5, wood() to wood(x = 23))
    }

    @Test
    fun `when one of two huts goes what was in the hands lies where it stood, and the other one works on`() {
        val second = another()
        begin()
        chest.setItem(3, axe())
        until("it has it") { axes.isEmpty() }
        world.growTree(-12, 3)
        until("some are down") { broken_.size == 2 }
        var gone = false
        service.remove(hut) { gone = true }
        // Until it has let go nobody else drops the copy of its axe.
        assertTrue(atWork.containsAll(setOf(hut.id, second.id)))
        service.untilStored(storage)
        until("it is gone") { gone }
        seconds(1)
        assertEquals(setOf(second.id, Load.woodOf(second.id)), atWork)
        // It has gone on until it knew.
        val had = broken_.size
        val left = Hands.readFrom(world, hut.id)!!
        assertEquals(had to Material.IRON_AXE, left.count(Material.OAK_LOG) to left.tool?.type)
        assertTrue(world.persistentDataContainer.keys.any { it.key == "place_${hut.id}" })
        world.growTree(30, 3)
        until("the other one works") { wood(x = 23) == 5 }
        assertEquals(had, Hands.readFrom(world, hut.id)!!.count(Material.OAK_LOG))
    }

    @Test
    fun `an axe from before there could be several huts is there again, once`() {
        val old = UUID.nameUUIDFromBytes("lumberjack ${home.id}".toByteArray())
        Hands().apply { tool = axe() }.saveTo(world, old)
        begin()
        server.scheduler.performTicks(4)
        assertNull(Hands.readFrom(world, old))
        assertEquals(Material.IRON_AXE, Hands.readFrom(world, hut.id)!!.tool!!.type)
        // Before anything could go into a chest the world was saved so.
        assertEquals(setOf("tool_${hut.id}", "place_${hut.id}"), saves.first())
        chest.setItem(4, axe(Material.NETHERITE_AXE))
        until("they are changed") { axes.any { it.type == Material.IRON_AXE } }
        assertEquals(1, axes.size)
    }

    @Test
    fun `with only wood in its hands too, and a tree that is not begun is not kept`() {
        begin()
        val logs = world.growTree(12, 3)
        until("it is on its way") { state.startsWith("the lumberjack cuts down") }
        lumberjacks.close()
        assertTrue(world.persistentDataContainer.isEmpty)
        restart()
        until("it brings them") { state == "the lumberjack brings 5 logs" }
        restart()
        server.scheduler.performTicks(2)
        assertEquals("the lumberjack brings 5 logs", state)
        until("the wood is home") { wood() == 5 }
        assertEquals(0, logs.standing().size)
    }

    @Test
    fun `it brings what the logs drop, whatever that is`() {
        begin()
        val logs = world.growTree(12, 3)
        (logs[1] as BlockMock).setDrops(listOf(ItemStack.of(Material.OAK_LOG, 2)))
        (logs[2] as BlockMock).setDrops(listOf(ItemStack.of(Material.STICK)))
        (logs[3] as BlockMock).setDrops(emptyList())
        until("everything is home") { wood() == 4 && wood(Material.STICK) == 1 }
        seconds(30)
        assertEquals(0, logs.standing().size)
        assertEquals(4 to 1, wood() to wood(Material.STICK))
    }

    /** The work ends and is saved while the event of a log runs. Then that log is not taken any more, and the next start takes it. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `a listener that stops the plugin or unloads the world at a log loses and doubles nothing`(stop: Boolean) {
        begin()
        chest.setItem(3, axe())
        val logs = world.growTree(12, 3)
        onBreak = {
            if (it.block == logs[2]) {
                onBreak = {}
                if (stop) lumberjacks.close() else server.pluginManager.callEvent(WorldUnloadEvent(world))
            }
        }
        until("it has happened") { broken_.size == 3 }
        assertEquals(3, logs.standing().size)
        assertFalse(world.persistentDataContainer.isEmpty)
        if (stop) restart()
        until("the wood is home") { wood() == 5 }
        assertEquals(0, logs.standing().size)
        chest.setItem(4, axe(Material.NETHERITE_AXE))
        until("they are changed") { axes.any { it.type == Material.IRON_AXE } }
        assertEquals(5, axes.single().damage)
    }

    /** As before, but the log has just gone, and its neighbours hear of that. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `who stops the plugin or unloads the world when a log has just gone loses and doubles nothing`(stop: Boolean) {
        var happened = false
        begin()
        heard = HeardBlock(Location(world, 12.0, GROUND + 3.0, 3.0)) {
            if (stop) lumberjacks.close() else server.pluginManager.callEvent(WorldUnloadEvent(world))
            happened = true
        }
        val logs = world.growTree(12, 3)
        until("it has happened") { happened }
        assertEquals(2, logs.standing().size)
        if (stop) restart()
        until("the wood is home") { wood() == 5 }
        seconds(30)
        assertEquals(5, wood())
        assertEquals(5, broken_.size)
        assertEquals(0, logs.standing().size)
    }

    /** The key and the text are written out here as an early version of the plugin left them in the worlds. Never change them. */
    @Test
    fun `what an early version has stored is taken over, once`() {
        val logs = world.growTree(12, 3)
        logs.take(2).forEach { it.type = Material.AIR }
        val old = "OAK;2;12,70,3;12,72,3 12,73,3 12,74,3"
        world.persistentDataContainer.set(NamespacedKey("graycolonycraft", "lumberjack_${home.id}"), PersistentDataType.STRING, old)
        begin()
        until("the wood is home") { wood() == 5 }
        assertEquals(Material.OAK_SAPLING, logs[0].type)
        assertEquals(3, broken_.size)
        assertEquals(listOf(emptySet<String>()), saves)
        assertTrue(world.persistentDataContainer.isEmpty)
        restart()
        seconds(30)
        assertEquals(5, wood())
    }

    @Test
    fun `data that nobody can read is given up, and it works on`() {
        world.persistentDataContainer.set(NamespacedKey("graycolonycraft", "lumberjack_${home.id}"), PersistentDataType.STRING, "OAK;many")
        begin()
        world.growTree(12, 3)
        until("the wood is home") { wood() == 5 }
        assertEquals(1, log.count { it.level == Level.WARNING && "cannot be read" in it.message })
    }

    @Test
    fun `it loads nothing, and waits when the tree or the hut is not loaded`() {
        begin()
        val logs = world.growTree(25, 3)
        until("two are down") { logs.standing().size == 3 }
        world.unloadChunk(1, 0)
        seconds(20)
        assertFalse(world.isChunkLoaded(1, 0))
        assertEquals("${START}the tree at 25, 70, 3 is not loaded, because nobody is near. Carrying 2 logs", state)
        world.unloadChunk(-1, 0)
        seconds(20)
        assertFalse(world.isChunkLoaded(-1, 0))
        assertEquals("${START}the hut is not loaded, because nobody is near. Carrying 2 logs", state)
        load()
        until("the wood is home") { wood() == 5 }
        assertEquals(emptyList<String>(), messages())
    }

    @Test
    fun `it does not even search where it could not see the whole tree`() {
        world.unloadChunk(3, 0)
        begin()
        val logs = world.growTree(26, 3)
        world.unloadChunk(3, 0)
        until("it has looked everywhere") { state == NO_TREE }
        assertEquals(5, logs.standing().size)
        assertFalse(world.isChunkLoaded(3, 0))
    }

    @Test
    fun `who is gone comes again, who does not walk is put there, and the work goes on`() {
        begin()
        val logs = world.growTree(12, 3)
        until("two are down") { logs.standing().size == 3 }
        bodies.single().at = null
        until("the wood is home") { wood() == 5 }
        assertEquals(2, bodies.size)
        // Its name changes on the way: it stops, and sets off again.
        world.growTree(25, 3)
        until("it is on its way") { bodies[1].walking && state.startsWith("the lumberjack cuts down") }
        people.values.single().body!!.rename("Woodman")
        until("that one is home") { wood() == 10 }
        assertEquals(0, puts)
        walksAtAll = false
        world.growTree(20, 3)
        until("the next one is home") { wood() == 15 }
        assertEquals(2, puts)
    }

    @Test
    fun `when it cannot be seen or moved the owner reads it, and no log is broken`() {
        citizens = false
        begin()
        val logs = world.growTree(12, 3)
        seconds(100)
        val unseen = "nobody can be seen: the plugin Citizens is not running, or does not show the colonist"
        assertEquals(START + unseen, state)
        assertEquals(listOf("The lumberjack waits: $unseen. Work goes on by itself as soon as possible."), messages())
        citizens = true
        walksAtAll = false
        canBePut = false
        bodies.clear()
        // It appears at the tree, so it is moved away first.
        until("it is there", 60) { bodies.isNotEmpty() }
        bodies.single().at = Location(world, 30.5, 70.0, 30.5)
        until("it is given up", 60) { "can neither walk" in state }
        assertEquals(5, logs.standing().size)
        walksAtAll = true
        until("the wood is home") { wood() == 5 }
    }

    @Test
    fun `an error is told and logged once, and it is tried again`() {
        broken = true
        begin()
        world.growTree(25, 3)
        until("it is there", 60) { bodies.isNotEmpty() }
        bodies.single().at = Location(world, 0.5, 70.0, -5.5)
        until("it has failed") { "error" in state }
        seconds(100)
        assertEquals("${START}there was an error, please tell an administrator", state)
        assertEquals(1, log.count { it.level == Level.SEVERE })
        assertEquals(1, messages().size)
        broken = false
        until("the wood is home") { wood() == 5 }
    }

    @Test
    fun `with nobody to do it, it says so`() {
        somebody = false
        begin()
        // Also without a tree: it does not even look for one.
        seconds(10)
        assertEquals("$START$NOBODY", state)
        world.growTree(12, 3)
        seconds(60)
        assertEquals("$START$NOBODY", state)
        assertEquals(0, broken_.size)
    }

    @Test
    fun `when it is sent elsewhere its logs go into the chest, and the next one fells the rest of the tree`() {
        begin()
        val logs = world.growTree(12, 3)
        until("it has some logs") { "cuts down" in state && people.values.any { it.atWork } && logs.standing().size in 1..3 }
        val felled = 5 - logs.standing().size
        somebody = false
        lumberjacks.handsOver(service.workerOf(hut)!!)
        assertTrue(people.values.none { it.atWork })
        seconds(5)
        assertEquals("$START$NOBODY", state)
        assertEquals(felled, wood())
        assertEquals(5 - felled, logs.standing().size)
        somebody = true
        until("the wood is home") { wood() == 5 }
    }

    @Test
    fun `trees at a building, over the edge of the claim and with a log of somebody stay`() {
        val hall = Building(
            UUID.randomUUID(), home.id, Blueprints.TOWN_HALL.name, 1, BlockPosition(world.key.toString(), 15, 70, 10), Look.SOUTH,
            BuildingState.UNDER_CONSTRUCTION, Instant.EPOCH,
        )
        val unknown = hall.copy(id = UUID.randomUUID(), type = "windmill", corner = hall.corner.copy(x = -25, z = -20))
        storage.buildings += listOf(hall, unknown)
        begin()
        // The hall reaches from x = 7 to 15.
        val atHall = world.growTree(16, 12)
        val atUnknown = world.growTree(-10, -20)
        val his = world.growTree(3, -15)
        val event = BlockPlaceEvent(his[2], his[2].state, his[1], ItemStack.of(Material.OAK_LOG), player, true, EquipmentSlot.HAND)
        server.pluginManager.callEvent(event)
        until("it has looked everywhere") { state == "${START}3 trees near the hut cannot be cut down: 2 stand too close to a building, 1 has something attached that somebody may have built" }
        assertEquals(15, (atHall + atUnknown + his).standing().size)
        val free = world.growTree(18, 20)
        until("the free one is home", 300) { wood() == 5 }
        assertEquals(0, free.standing().size)
    }

    @Test
    fun `beside a farm of before the trees are felled that a large one would have in its place`() {
        // From x = 22 to 35. A large one would begin at 20.
        storage.buildings += Building(
            UUID.randomUUID(), home.id, "farm", 1, BlockPosition(world.key.toString(), 35, 70, -20), Look.SOUTH,
            BuildingState.FINISHED, Instant.EPOCH, Styles.SMALL,
        )
        begin()
        val near = world.growTree(21, -19)
        val free = world.growTree(20, -12)
        until("the free one is home", 300) { wood() == 5 }
        assertEquals(5 to 0, near.standing().size to free.standing().size)
    }

    @Test
    fun `a tree over the edge of the claim stays`() {
        // The claim ends at x = 95, the hut is near it.
        for (x in 3..8) for (z in -3..3) world.loadChunk(x, z)
        val near = hut.copy(corner = hut.corner.copy(x = 85))
        begin(home to near)
        val over = world.growTree(95, 3, TreeKind.DARK_OAK)
        val inside = world.growTree(92, -10)
        until("the one inside is home") { wood(x = 84) == 5 }
        seconds(30)
        assertEquals(20, over.standing(Material.DARK_OAK_LOG).size)
        assertEquals(0, inside.standing().size)
    }

    @Test
    fun `no sapling comes where a building goes up meanwhile`() {
        begin()
        val logs = world.growTree(12, 3)
        until("four are down") { logs.standing().size == 1 }
        val hall = Building(
            UUID.randomUUID(), home.id, Blueprints.TOWN_HALL.name, 1, BlockPosition(world.key.toString(), 15, 70, 2), Look.SOUTH,
            BuildingState.UNDER_CONSTRUCTION, Instant.EPOCH,
        )
        service.add(hall) {}
        until("it is planted", 200) { wood() > 0 && saplings().isNotEmpty() }
        assertTrue(logs[0].isEmpty)
        // The hall and the ground beside it reach from x = 6 to 16 and from z = 1 on. The crown stays clear of that too.
        val reach = TreeKind.OAK.crown
        assertTrue(saplings().all { it.x + reach < 6 || it.x - reach > 16 || it.z + reach < 1 }, "${saplings()}")
        assertEquals(1, saplings().size + wood(Material.OAK_SAPLING))
    }

    private fun saplings(type: Material = Material.OAK_SAPLING) =
        (-30..40).flatMap { x -> (-30..40).map { z -> world.getBlockAt(x, GROUND + 1, z) } }.filter { it.type == type }

    private fun apart(one: Block, other: Block) = maxOf(kotlin.math.abs(one.x - other.x), kotlin.math.abs(one.z - other.z))

    /** At the edge of the crown of an oak at 12, 3. */
    private val under get() = world.getBlockAt(12 + TreeKind.OAK.crown, GROUND + 1, 3 + TreeKind.OAK.crown)

    /** Two blocks of [type], one on the other: that is a wall. */
    private fun wall(foot: Block, type: Material = Material.OAK_PLANKS) = listOf(foot, foot.getRelative(0, 1, 0)).onEach { it.type = type }

    private fun put(block: Block, type: Material) {
        block.type = type
        server.pluginManager.callEvent(BlockPlaceEvent(block, block.state, block, ItemStack.of(Material.STICK), player, true, EquipmentSlot.HAND))
    }

    /** Walls so close to each other that no oak fits in between, but for where [isFree]. None of them touches a tree at 12, 3. */
    private fun walls(isFree: (Int, Int) -> Boolean = { _, _ -> false }): List<Block> =
        (-48..48 step 8).flatMap { x -> (-49..47 step 8).filterNot { z -> isFree(x, z) }.map { z -> world.getBlockAt(x, GROUND + 1, z) } }
            .filter { it.isEmpty && it.getRelative(0, 1, 0).isEmpty }.flatMap(::wall)

    private val owes get() = ". The lumberjack still has to plant 1 tree (1 oak), but finds no place for it" in state

    @ParameterizedTest
    @ValueSource(
        strings = ["DANDELION", "ROSE_BUSH", "TORCH", "OAK_FENCE", "OAK_FENCE_GATE", "LANTERN", "OAK_SIGN", "WHITE_CARPET", "WHEAT", "PINK_PETALS", "CHEST", "OAK_PLANKS"],
    )
    fun `flowers, fences, lights and single blocks under the crown do not keep the tree from its place, and stay`(what: String) {
        begin()
        val logs = world.growTree(12, 3)
        // Two of a fence on top of each other are no wall either.
        val his = listOf(under, world.getBlockAt(8, GROUND + 1, 3)) + if (what == "OAK_FENCE") listOf(under.getRelative(0, 1, 0)) else emptyList()
        his.forEach { put(it, Material.valueOf(what)) }
        until("the wood is home") { wood() == 5 }
        assertEquals(listOf(logs[0]), saplings())
        assertEquals(List(his.size) { Material.valueOf(what) }, his.map { it.type })
        assertEquals(0, wood(Material.OAK_SAPLING))
    }

    @ParameterizedTest
    @ValueSource(strings = ["wall", "log wall", "stone wall", "roof", "stone roof", "door"])
    fun `where the tree would reach into what somebody has built it goes to the nearest place where it does not`(what: String) {
        begin()
        val logs = world.growTree(12, 3)
        val his = when (what) {
            "wall" -> wall(under)
            "log wall" -> wall(under, Material.OAK_LOG).onEach { put(it, Material.OAK_LOG) }
            "stone wall" -> wall(under, Material.STONE)
            "roof" -> listOf(under.getRelative(0, 3, 0).also { it.type = Material.OAK_SLAB })
            "stone roof" -> (-1..1).flatMap { x -> (-1..1).map { z -> under.getRelative(x, 3, z) } }.onEach { it.type = Material.STONE }
            else -> wall(under, Material.OAK_DOOR)
        }
        val before = his.map { it.type }
        val other = world.growTree(20, -8)
        put(other[2], Material.OAK_LOG)
        until("the tree is planted") { wood() == 5 && saplings().isNotEmpty() }
        val sapling = saplings().single()
        assertTrue(apart(sapling, under) > TreeKind.OAK.crown, "$sapling")
        assertTrue(apart(sapling, other[0]) > TreeKind.OAK.crown, "$sapling")
        // One step to the west or to the north would be enough, but the leaves of the old one, which reach two blocks, do not decay here.
        assertEquals(3, apart(sapling, logs[0]), "$sapling")
        assertEquals(before, his.map { it.type })
        assertEquals(0, wood(Material.OAK_SAPLING))
    }

    @Test
    fun `where the ground hangs over nobody has built`() {
        begin()
        val logs = world.growTree(12, 3)
        for (x in -1..1) for (z in -1..1) under.getRelative(x, 2, z).type = Material.GRASS_BLOCK
        // The edge of a cliff.
        for (x in 2..8) world.getBlockAt(x, GROUND + 3, -2).type = Material.SANDSTONE
        until("the wood is home") { wood() == 5 }
        assertEquals(listOf(logs[0]), saplings())
    }

    @Test
    fun `a sapling takes the place of nothing that somebody has put down there`() {
        begin()
        val logs = world.growTree(12, 3)
        until("all are down") { logs.standing().isEmpty() }
        put(logs[0], Material.LEAF_LITTER)
        until("the tree is planted") { wood() == 5 && saplings().isNotEmpty() }
        assertEquals(Material.LEAF_LITTER, logs[0].type)
        assertEquals(1, saplings().size)
    }

    @Test
    fun `a place is sought in the whole circle, a little in each tick, and its chunks are not loaded for it`() {
        begin()
        world.growTree(12, 3)
        // Only around -24, -9 there is room, 38 blocks from where the tree stood.
        val his = walls { x, z -> x in -31..-17 && z in -16..-2 }
        until("it is felled") { wood() == 5 }
        for (x in 1..2) world.unloadChunk(x, -2)
        var most = 0
        var before = looked
        until("it is planted", 200) {
            most = maxOf(most, looked - before)
            before = looked
            saplings().isNotEmpty()
        }
        val sapling = saplings().single()
        assertTrue(his.filter { it.type == Material.OAK_PLANKS }.all { apart(it, sapling) > TreeKind.OAK.crown }, "$sapling")
        assertTrue(sapling.x < -16, "$sapling")
        // Two ticks: the search for a tree looks at 256 columns, the one for a place at 64 and one crown.
        assertTrue(most <= 2 * 64 + 15 * 15, "$most")
        assertFalse(world.isChunkLoaded(1, -2))
        assertEquals(0, wood(Material.OAK_SAPLING))
    }

    @Test
    fun `it does not set out for a place that is not loaded, and fells on`() {
        begin()
        world.growTree(12, 3)
        // The only place is -24, -9.
        walls { x, z -> x in -31..-17 && z in -16..-2 }
        until("it is felled") { wood() == 5 }
        // Nine blocks from there: beyond the crown, but it could not work there.
        for (z in -5..5) world.unloadChunk(-3, z)
        until("it says so", 200) { owes }
        world.growTree(12, 3)
        until("the next one is home", 300) { wood() == 10 }
        load()
        until("one is planted", 300) { saplings().size == 1 }
    }

    @ParameterizedTest
    @ValueSource(strings = ["stop", "crash", "upgrade"])
    fun `without a place it owes the tree, says so without a word in the chat, and plants it later`(between: String) {
        begin()
        val logs = world.growTree(12, 3)
        val his = walls()
        until("it says so", 200) { owes }
        seconds(400)
        assertTrue(owes, state)
        assertEquals(listOf(RUN_OUT), messages())
        // Nowhere but in its debt: no courier can carry it away.
        assertEquals(Triple(5, 0, 0), Triple(wood(), wood(Material.OAK_SAPLING), saplings().size))
        when (between) {
            "stop" -> restart()
            "crash" -> crash()
            else -> {
                var done = false
                service.replace(hut.copy(level = 2, state = BuildingState.UNDER_CONSTRUCTION)) { done = true }
                service.untilStored(storage)
                until("it is an upgrade") { done }
            }
        }
        // Not in the middle of a search: that one would go on from where it is.
        until("it still says so", 200) { owes && "looks for" !in state }
        his.forEach { it.type = Material.AIR }
        until("it is planted", 200) { saplings().isNotEmpty() }
        // The building is gone, so it stands where the tree was.
        assertEquals(listOf(logs[0]), saplings())
        seconds(300)
        assertFalse("has to plant" in state, state)
        assertEquals(listOf(logs[0]), saplings())
        assertEquals(0, wood(Material.OAK_SAPLING))
        assertTrue(world.persistentDataContainer.keys.none { it.key.startsWith("owed_trees") })
    }

    @Test
    fun `it fells on while it owes, and each root is one sapling, planted or owed`() {
        begin()
        world.growTree(12, 3)
        world.growTree(-20, 19)
        val his = walls()
        until("both are home", 300) { wood() == 10 }
        until("it says so", 200) { "The lumberjack still has to plant 2 trees (2 oak), but finds no place for them" in state }
        his.forEach { it.type = Material.AIR }
        until("both are planted", 400) { saplings().size == 2 }
        seconds(300)
        assertEquals(2 to 0, saplings().size to wood(Material.OAK_SAPLING))
    }

    @Test
    fun `the four of a thick tree are owed together, also over a stop`() {
        begin()
        val logs = world.growTree(12, 3, TreeKind.DARK_OAK)
        val his = walls()
        until("it says so", 300) { "The lumberjack still has to plant 1 tree (1 dark oak)" in state }
        assertEquals(0, saplings(Material.DARK_OAK_SAPLING).size)
        restart()
        seconds(30)
        his.forEach { it.type = Material.AIR }
        until("it is planted", 300) { saplings(Material.DARK_OAK_SAPLING).size == 4 }
        assertEquals(logs.filter { it.y == GROUND + 1 }.toSet(), saplings(Material.DARK_OAK_SAPLING).toSet())
        assertEquals(0, wood(Material.DARK_OAK_SAPLING))
    }

    @ParameterizedTest
    @EnumSource(TreeKind::class, names = ["DARK_OAK", "SPRUCE"])
    fun `with something on one of four roots dark oaks move together, and of spruces only that one`(kind: TreeKind) {
        begin()
        val logs = world.growTree(12, 3, kind, thick = true)
        val roots = logs.filter { it.y == GROUND + 1 }
        until("all are down", 200) { logs.standing(kind.log).isEmpty() }
        put(roots[0], Material.TORCH)
        until("four are planted", 200) { saplings(kind.sapling).size == 4 }
        seconds(60)
        val now = saplings(kind.sapling)
        assertEquals(Material.TORCH, roots[0].type)
        if (kind == TreeKind.SPRUCE) assertEquals(3, now.count { it in roots })
        else assertEquals(1 to 1, now.maxOf { it.x } - now.minOf { it.x } to now.maxOf { it.z } - now.minOf { it.z })
        assertEquals(4 to 0, now.size to wood(kind.sapling))
    }

    @ParameterizedTest
    @EnumSource(TreeKind::class, names = ["OAK", "DARK_OAK"])
    fun `a crash in the middle of a tree loses none of its saplings`(kind: TreeKind) {
        begin()
        val logs = world.growTree(12, 3, kind, thick = kind == TreeKind.DARK_OAK)
        val roots = logs.filter { it.y == GROUND + 1 }
        until("a root is gone") { roots.any { it.type.isAir } }
        assertTrue(logs.standing(kind.log).size > 1)
        crash()
        until("it is planted", 300) { saplings(kind.sapling).size == roots.size }
        seconds(60)
        assertEquals(roots.toSet(), saplings(kind.sapling).toSet())
        assertEquals(0 to 0, logs.standing(kind.log).size to wood(kind.sapling))
        assertTrue(world.persistentDataContainer.keys.none { it.key.startsWith("owed_trees") })
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 2])
    fun `after a crash it knows the saplings that stand already, though the debt is older`(gone: Int) {
        begin()
        val logs = world.growTree(12, 3, TreeKind.DARK_OAK, thick = true)
        val roots = logs.filter { it.y == GROUND + 1 }
        val key = NamespacedKey("graycolonycraft", "owed_trees_${hut.id}")
        until("a root is gone") { roots.any { it.type.isAir } }
        val older = world.persistentDataContainer.get(key, PersistentDataType.STRING)!!
        until("it is planted", 300) { saplings(Material.DARK_OAK_SAPLING).size == 4 }
        seconds(5)
        // Two chunks, and only one of them was saved after the planting.
        roots.take(gone).forEach { it.type = Material.AIR }
        world.persistentDataContainer.set(key, PersistentDataType.STRING, older)
        crash()
        seconds(300)
        assertEquals(roots.toSet(), saplings(Material.DARK_OAK_SAPLING).toSet())
        assertEquals(0, wood(Material.DARK_OAK_SAPLING))
        assertFalse(world.persistentDataContainer.has(key))
    }

    /** As after a stop: [hut] owes these oaks. */
    private fun owe(hut: Building, vararg feet: Pair<Int, Int>) = world.persistentDataContainer.set(
        NamespacedKey("graycolonycraft", "owed_trees_${hut.id}"), PersistentDataType.STRING, feet.joinToString(";") { (x, z) -> "OAK $x,${GROUND + 1},$z" },
    )

    @Test
    fun `two that owe a tree at the same place plant two`() {
        val second = another()
        listOf(hut, second).forEach { owe(it, 12 to 3) }
        begin()
        until("both are planted", 200) { saplings().size == 2 }
        seconds(200)
        val (one, other) = saplings()
        assertEquals(2, saplings().size)
        assertTrue(apart(one, other) > TreeKind.OAK.crown, "$one $other")
        assertTrue(listOf(hut, second).none { "has to plant" in lumberjacks.stateOf(it)!! })
    }

    @ParameterizedTest
    @ValueSource(ints = [20, 22])
    fun `where another one is on its way to plant is a tree already`(z: Int) {
        val second = another()
        // The second hut looks first. It is far from there; the first is near, and its own tree stood in the same place, or has a torch in its place.
        owe(second, 2 to 20)
        owe(hut, 2 to z)
        if (z == 22) put(world.getBlockAt(2, GROUND + 1, z), Material.TORCH)
        begin()
        until("both are planted", 200) { saplings().size == 2 }
        val (one, other) = saplings()
        assertTrue(world.getBlockAt(2, GROUND + 1, 20) in listOf(one, other), "${one.position()} ${other.position()}")
        assertTrue(apart(one, other) > TreeKind.OAK.crown, "${one.position()} ${other.position()}")
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `a sapling that somebody else has put there meanwhile is not its own`(stop: Boolean) {
        begin()
        val logs = world.growTree(12, 3)
        until("all are down") { logs.standing().isEmpty() }
        put(logs[0], Material.OAK_SAPLING)
        if (stop) restart()
        until("its own is planted", 200) { wood() == 5 && saplings().size == 2 }
        assertEquals(Material.OAK_SAPLING, logs[0].type)
        assertFalse(logs[0] in PlantedTrees)
    }

    @Test
    fun `a tree whose place is free again does not wait for an older one that has none`() {
        owe(hut, 12 to 3, -20 to 19)
        begin()
        val his = walls()
        until("it says so", 200) { "The lumberjack still has to plant 2 trees (2 oak)" in state }
        his.filter { it.x in -28..-12 && it.z in 11..27 }.forEach { it.type = Material.AIR }
        // So close to another tree only a tree goes that has stood there.
        world.getBlockAt(-17, GROUND + 1, 19).type = Material.BIRCH_SAPLING
        until("the later one is planted", 200) { saplings().isNotEmpty() }
        assertEquals(listOf(world.getBlockAt(-20, GROUND + 1, 19)), saplings())
        seconds(200)
        assertTrue(owes, state)
    }

    @Test
    fun `a stop on the way to the place of a tree that it owes loses no sapling and makes none`() {
        begin()
        world.growTree(12, 3)
        val his = walls()
        until("it says so", 200) { owes }
        his.forEach { it.type = Material.AIR }
        until("it goes to plant", 200) { state == "the lumberjack plants a tree (oak)" }
        restart()
        until("it is planted", 200) { saplings().isNotEmpty() }
        seconds(300)
        assertEquals(1 to 0, saplings().size to wood(Material.OAK_SAPLING))
    }

    @Test
    fun `what is built while it is on its way to another place keeps the tree away`() {
        begin()
        world.growTree(12, 3)
        wall(under)
        until("it goes to the other place", 200) { state == "the lumberjack plants a tree (oak)" && wood() == 5 }
        val his = walls()
        until("it says so", 200) { owes }
        assertEquals(0 to 0, saplings().size to wood(Material.OAK_SAPLING))
        assertTrue(his.all { it.type == Material.OAK_PLANKS })
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `when the hut goes the trees that it owes go to the next one, or lie as saplings where it stood`(hasOther: Boolean) {
        val second = if (hasOther) another() else null
        begin()
        // Nearer to the first hut, and out of the circle of the second one.
        world.growTree(-20, 19)
        val his = walls()
        until("it says so", 300) { owes }
        var gone = false
        service.remove(hut) { gone = true }
        service.untilStored(storage)
        until("it is gone") { gone }
        seconds(1)
        assertTrue(world.persistentDataContainer.keys.none { it.key == "owed_trees_${hut.id}" })
        if (second != null) {
            assertEquals(1, Hands.readFrom(world, hut.id)!!.count(Material.OAK_SAPLING))
            assertFalse("has to plant" in lumberjacks.stateOf(second)!!)
            return
        }
        his.forEach { it.type = Material.AIR }
        service.add(hut.copy(id = UUID.randomUUID())) {}
        until("the next one has planted it", 300) { saplings().size == 1 }
    }

    @Test
    fun `a world from before owes nothing, and what cannot be read is given up`() {
        begin()
        seconds(5)
        assertFalse("has to plant" in state, state)
        assertTrue(world.persistentDataContainer.keys.none { it.key.startsWith("owed_trees") })
        lumberjacks.close()
        world.persistentDataContainer.set(NamespacedKey("graycolonycraft", "owed_trees_${hut.id}"), PersistentDataType.STRING, "PLUM 1,2,3")
        crash()
        world.growTree(12, 3)
        until("the wood is home") { wood() == 5 }
        assertEquals(1, log.count { "still has to plant cannot be read" in it.message })
    }

    /** What is left of the tree that grows at [root], with a leaf in the place of each of [there]. */
    private fun grown(root: Block, there: List<Block>): StructureGrowEvent {
        val new = (listOf(root) + there).map { it.state.apply { type = Material.OAK_LEAVES } }
        return StructureGrowEvent(root.location, TreeType.TREE, false, null, new.toMutableList()).also(server.pluginManager::callEvent)
    }

    @Test
    fun `its tree grows around flowers and leaves of a player, and other trees are none of its business`() {
        begin()
        val logs = world.growTree(12, 3)
        until("it is planted") { wood() == 5 && saplings().isNotEmpty() }
        val near = logs[0].getRelative(1, 1, 0)
        val flower = logs[0].getRelative(1, 0, 0).also { it.type = Material.POPPY }
        val hedge = logs[0].getRelative(0, 0, 1).also { it.putLeaf(Material.OAK_LEAVES, persistent = true) }
        val wild = logs[0].getRelative(0, 0, -1).also { it.type = Material.SHORT_GRASS }
        val there = listOf(near, flower, hedge, wild)
        val event = grown(logs[0], there)
        assertFalse(event.isCancelled)
        assertEquals(listOf(logs[0], near, wild), event.blocks.map { it.block })
        // The next one there is a player's.
        put(logs[0], Material.OAK_SAPLING)
        assertEquals(5, grown(logs[0], there).blocks.size)
        val his = world.getBlockAt(20, GROUND + 1, 20)
        assertEquals(5, grown(his, there).blocks.size)
    }

    @Test
    fun `a sapling that is refused goes into the store`() {
        begin()
        world.growTree(12, 3)
        server.pluginManager.registerEvents(object : Listener {
            @EventHandler
            fun on(event: BlockPlaceEvent) {
                event.isCancelled = true
            }
        }, plugin)
        until("the sapling is home") { wood(Material.OAK_SAPLING) == 1 }
        assertEquals(5 to 0, wood() to saplings().size)
        seconds(60)
        assertEquals(1, wood(Material.OAK_SAPLING))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `a stop while it plants loses no sapling and makes none`(refused: Boolean) {
        begin()
        world.growTree(14, 3, TreeKind.DARK_OAK)
        var events = 0
        server.pluginManager.registerEvents(object : Listener {
            @EventHandler
            fun on(event: BlockPlaceEvent) {
                if (++events != 2) return
                event.isCancelled = refused
                restart()
            }
        }, plugin)
        until("the wood is home", 300) { wood(Material.DARK_OAK_LOG) == 20 }
        assertEquals(4 to 0, saplings(Material.DARK_OAK_SAPLING).size to wood(Material.DARK_OAK_SAPLING))
        assertEquals(if (refused) 5 else 4, events)
    }

    @Test
    fun `at the other place the tree keeps apart from other trees`() {
        begin()
        world.growTree(12, 3)
        wall(under)
        // The nearest place away from the wall is 11, 3.
        val young = world.getBlockAt(8, GROUND + 1, 3).also { it.type = Material.OAK_SAPLING }
        until("it is planted") { wood() == 5 && saplings().size == 2 }
        val sapling = saplings().single { it.x != 8 }
        assertTrue(apart(sapling, young) > TreeKind.OAK.crown && apart(sapling, under) > TreeKind.OAK.crown, "$sapling")
    }

    @Test
    fun `what grows wild on the ground of a wood, and what is out of reach, does not keep it away`() {
        begin()
        val logs = world.growTree(12, 3)
        under.type = Material.PINK_PETALS
        world.getBlockAt(13, GROUND + 1, 5).type = Material.SHORT_GRASS
        world.getBlockAt(12, GROUND - 2, 5).type = Material.CHEST
        under.getRelative(1, 0, 0).type = Material.OAK_PLANKS
        until("the wood is home") { wood() == 5 }
        assertEquals(listOf(logs[0]), saplings())
    }

    @Test
    fun `the saplings of a thick tree move together, also over a stop`() {
        begin()
        val logs = world.growTree(14, 3, TreeKind.DARK_OAK)
        wall(world.getBlockAt(19, GROUND + 1, 3))
        until("it is on its way to the other place", 200) { state == "the lumberjack plants a tree (dark oak)" && wood(Material.DARK_OAK_LOG) == 20 }
        seconds(1)
        restart()
        until("it is planted") { saplings(Material.DARK_OAK_SAPLING).isNotEmpty() }
        val now = saplings(Material.DARK_OAK_SAPLING)
        assertEquals(4, now.size)
        assertEquals(1 to 1, now.maxOf { it.x } - now.minOf { it.x } to now.maxOf { it.z } - now.minOf { it.z })
        assertTrue(now.minOf { it.x } > 19 + TreeKind.DARK_OAK.wideCrown || now.maxOf { it.x } < 19 - TreeKind.DARK_OAK.wideCrown ||
            now.minOf { it.z } > 3 + TreeKind.DARK_OAK.wideCrown || now.maxOf { it.z } < 3 - TreeKind.DARK_OAK.wideCrown, "$now")
        assertEquals(0, wood(Material.DARK_OAK_SAPLING))
    }

    @Test
    fun `several colonies work at the same time, each for itself`() {
        val other = server.addPlayer()
        other.location = Location(world, 400.5, 70.0, -20.5)
        for (x in 20..30) for (z in -5..5) world.loadChunk(x, z)
        val second = colony(other, 400)
        val secondHut = hutOf(second, 400)
        begin(home to hut, second to secondHut)
        world.growTree(12, 3)
        world.growTree(412, 3, TreeKind.BIRCH)
        until("both work") { broken_.any { it.x < 100 } && broken_.any { it.x > 100 } }
        assertTrue(broken_.size < 10)
        until("both are home") { wood() == 5 && wood(Material.BIRCH_LOG, 399) == 5 }
    }

    @Test
    fun `a colony does not wait until another one has looked everywhere`() {
        val other = server.addPlayer()
        other.location = Location(world, 400.5, 70.0, -20.5)
        for (x in 20..30) for (z in -5..5) world.loadChunk(x, z)
        val second = colony(other, 400)
        val secondHut = hutOf(second, 400)
        begin(home to hut, second to secondHut)
        world.growTree(412, 3)
        until("the second has a tree") { "cuts down a tree" in lumberjacks.stateOf(secondHut)!! }
        assertFalse(state == NO_TREE)
        until("the first has looked everywhere") { state == NO_TREE }
    }

    @Test
    fun `a log that somebody puts down is remembered until it is broken`() {
        begin()
        val block = world.getBlockAt(-17, 75, 33)
        fun put(cancelled: Boolean) {
            block.type = Material.OAK_LOG
            val event = BlockPlaceEvent(block, block.state, block, ItemStack.of(Material.OAK_LOG), player, true, EquipmentSlot.HAND)
            event.isCancelled = cancelled
            server.pluginManager.callEvent(event)
        }
        put(cancelled = true)
        assertFalse(block in PlacedLogs)
        put(cancelled = false)
        assertTrue(block in PlacedLogs)
        assertFalse(world.getBlockAt(-17, 76, 33) in PlacedLogs)
        assertFalse(world.getBlockAt(-1, 75, 33) in PlacedLogs)
        // Not in the tick of the placing, where no break would forget it.
        server.scheduler.performTicks(1)
        onBreak = { it.isCancelled = true }
        server.pluginManager.callEvent(BlockBreakEvent(block, player))
        assertTrue(block in PlacedLogs)
        onBreak = {}
        server.pluginManager.callEvent(BlockBreakEvent(block, player))
        assertFalse(block in PlacedLogs)
        assertTrue(block.chunk.persistentDataContainer.isEmpty)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `a world that is unloaded keeps the wood, also over a stop, and it goes on when the world is back`(stop: Boolean) {
        begin()
        val logs = world.growTree(12, 3)
        until("two are down") { logs.standing().size == 3 }
        // Another world goes first, and is none of its business.
        server.pluginManager.callEvent(WorldUnloadEvent(WorldMock()))
        assertEquals(listOf("owed_trees_${hut.id}"), world.persistentDataContainer.keys.map { it.key })
        // As the server does it, but with the player still in it.
        server.pluginManager.callEvent(WorldUnloadEvent(world))
        server.removeWorld(world)
        assertEquals("${START}the world is not loaded", state)
        seconds(3)
        if (stop) restart()
        seconds(3)
        server.addWorld(world)
        load()
        until("the wood is home") { wood() == 5 }
        assertEquals(5, broken_.size)
        assertEquals(Material.OAK_SAPLING, logs[0].type)
        assertTrue(world.persistentDataContainer.isEmpty)
    }

    @Test
    fun `another building is none of its business`() {
        begin()
        assertNull(lumberjacks.stateOf(hut.copy(type = "hut")))
    }

    /** The event of the old log is still running when the new one comes, and must not make the plugin forget it. */
    @ParameterizedTest
    @EnumSource(Axis::class, names = ["X", "Y"])
    fun `a log that a listener puts in the place of the first one is never felled, also later`(axis: Axis) {
        begin()
        val logs = world.growTree(12, 3)
        onBreak = {
            onBreak = {}
            it.block.blockData = (Material.OAK_LOG.createBlockData() as Orientable).also { data -> data.axis = axis }
            val event = BlockPlaceEvent(it.block, it.block.state, logs[1], ItemStack.of(Material.OAK_LOG), player, true, EquipmentSlot.HAND)
            server.pluginManager.callEvent(event)
        }
        until("it is asked for") { broken_.size == 1 }
        // A tree that stays is looked at again after 10 minutes.
        seconds(20 * 60)
        assertTrue(logs[0] in PlacedLogs)
        assertEquals(logs, logs.standing())
        assertEquals(1, broken_.size)
        assertEquals(0, wood())
    }
}
