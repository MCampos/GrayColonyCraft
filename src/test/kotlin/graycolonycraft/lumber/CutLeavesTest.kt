package graycolonycraft.lumber

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.building.Person
import graycolonycraft.building.Several
import graycolonycraft.building.Stores
import graycolonycraft.building.Tool
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.feature.Request
import graycolonycraft.skill.NoLuck
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.block.Block
import org.bukkit.block.Chest
import org.bukkit.block.data.type.Leaves
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID

/** Leaves that a colony lacks, cut with shears from the tree that is felled. The hut has its chest at -1, 70, 0. Whoever walks is there at once. */
internal class CutLeavesTest {
    private class FakeBody(start: Location) : Body {
        var at = start.clone()
        val held = mutableListOf<Material?>()
        override val location: Location get() = at.clone()
        override val walking = false
        override fun walkTo(place: Location, slowly: Boolean) = putAt(place)
        override fun putAt(place: Location) {
            at = place.clone()
        }
        override fun hold(tool: ItemStack?) {
            held += tool?.type
        }
        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit
        override fun remove() = Unit
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var lumberjacks: Lumberjacks
    private lateinit var home: Colony
    private lateinit var hut: Building
    private val storage = MemoryStorage()
    private val people = HashMap<UUID, Person>()
    private val bodies = mutableListOf<FakeBody>()
    private var onBreak: (BlockBreakEvent) -> Unit = {}
    private val cut = mutableListOf<Block>()
    private var saves = 0

    /** What the colony needs. What lies in the chest of the hut is off. */
    private var needs: Map<Material, Int> = emptyMap()

    /** What others have, for who fetches it himself. */
    private var others: Building? = null

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        server.scheduler.cancelTasks(plugin)
        world = object : WorldMock(Material.GRASS_BLOCK, GROUND) {
            override fun save() {
                saves++
            }
        }
        server.addWorld(world)
        for (x in -5..5) for (z in -5..5) world.loadChunk(x, z)
        val player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, -20.5)
        home = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", at(0, 0), 1, Instant.EPOCH)
        storage.stored += home
        hut = building(Blueprints.LUMBERJACKS_HUT.name, 0, 0)
        world.getBlockAt(-1, 70, 0).type = Material.CHEST
        server.pluginManager.registerEvents(
            object : Listener {
                @EventHandler
                fun on(event: BlockBreakEvent) {
                    onBreak(event)
                    if (Tag.LEAVES.isTagged(event.block.type) && !event.isCancelled) cut += event.block
                }
            },
            plugin,
        )
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger).also { it.skills.chance = NoLuck }
        begin()
    }

    @AfterEach
    fun stop() {
        try {
            service.close()
        } finally {
            MockBukkit.unmock()
        }
    }

    private fun at(x: Int, z: Int) = BlockPosition(world.key.toString(), x, 70, z)

    private fun building(type: String, x: Int, z: Int) =
        Building(UUID.randomUUID(), home.id, type, 1, at(x, z), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH).also { storage.buildings += it }

    private fun begin() {
        val stores = Stores(service)
        stores.instead = { _, own -> others?.let { Several(own.name, own, { own.from + stores.containersOf(world, it) }, { own.into }) } ?: own }
        people.clear()
        lumberjacks = Lumberjacks(plugin, service, stores, lacking = { needs.mapValues { (kind, count) -> count - chest.count(kind) }.filterValues { it > 0 } }) { at ->
            people.getOrPut(at.id) { Person { FakeBody(it).also(bodies::add) } }
        }
        lumberjacks.start()
    }

    /** As a stop and a start of the plugin, or, when it does not [stop], as after a crash right after a save. */
    private fun again(stops: Boolean) {
        if (stops) lumberjacks.close()
        server.scheduler.cancelTasks(plugin)
        people.values.forEach { it.vanish() }
        begin()
    }

    private val chest: Inventory get() = (world.getBlockAt(-1, 70, 0).state as Chest).blockInventory
    private fun Inventory.count(type: Material) = contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private fun ItemStack.used() = (itemMeta as Damageable).damage
    private fun Inventory.shears() = contents.filterNotNull().filter { it.type == Material.SHEARS }
    private val state get() = lumberjacks.stateOf(hut)!!
    private fun asked() = lumberjacks.requests(home)
    private fun hint(item: String) = lumberjacks.hintFor(home, Request(item, 1, "the Residence"))?.words

    private fun shears(used: Int = 0) = ItemStack.of(Material.SHEARS).apply { editMeta(Damageable::class.java) { it.damage = used } }

    private fun until(what: String, done: () -> Boolean) {
        repeat(3000) {
            if (done()) return
            server.scheduler.performTicks(2)
        }
        assertTrue(done(), "$what: $state")
    }

    /** With the distances that the game gives to leaves. */
    private fun grow(x: Int = 12, z: Int = 3, kind: TreeKind = TreeKind.OAK): List<Block> = world.growReal(x, z, 6, kind).also { measure(it) }

    private fun measure(logs: List<Block>) {
        var edge = logs
        for (away in 1..6) {
            edge = edge.flatMap { from -> listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1).map { (x, z) -> from.getRelative(x, 0, z) } + from.getRelative(0, 1, 0) + from.getRelative(0, -1, 0) }
                .distinct().filter { block -> (block.blockData as? Leaves)?.let { it.distance > away } == true }
                .onEach { block -> block.blockData = (block.type.createBlockData() as Leaves).apply { isPersistent = false; distance = away } }
        }
    }

    private fun leavesAt(x: Int = 12, z: Int = 3) =
        (-3..3).sumOf { dx -> (-3..3).sumOf { dz -> (1..9).count { Tag.LEAVES.isTagged(world.getBlockAt(x + dx, GROUND + it, z + dz).type) } } }

    @Test
    fun `it brings exactly the leaves that are lacking, those next to the trunk first, and the shears wear in the chest`() {
        chest.addItem(shears())
        needs = mapOf(Material.OAK_LEAVES to 5, Material.SPRUCE_LEAVES to 4)
        val logs = grow()
        val before = leavesAt()
        until("the leaves are home") { chest.count(Material.OAK_LEAVES) == 5 }
        until("the wood is home") { chest.count(Material.OAK_LOG) == logs.size }
        repeat(20) { server.scheduler.performTicks(20) }
        assertEquals(5, chest.count(Material.OAK_LEAVES))
        assertEquals(0, chest.count(Material.SPRUCE_LEAVES))
        assertEquals(before - 5, leavesAt())
        assertEquals(5, cut.distinct().size)
        assertTrue(cut.all { leaf -> logs.any { it.location.distance(leaf.location) == 1.0 } })
        assertEquals(listOf(5), chest.shears().map { it.used() })
        assertTrue(bodies.any { Material.SHEARS in it.held })
    }

    @Test
    fun `nothing is cut before the tree itself falls`() {
        chest.addItem(shears())
        needs = mapOf(Material.OAK_LEAVES to 3)
        val logs = grow()
        onBreak = { if (it.block in logs) it.isCancelled = true }
        until("it has given up") { "protected place" in state }
        assertEquals(emptyList<Block>(), cut)
        assertEquals(listOf(0), chest.shears().map { it.used() })
    }

    @Test
    fun `without shears it fells as ever, and asks for some only while leaves are lacking that grow there`() {
        needs = mapOf(Material.OAK_LEAVES to 3)
        val logs = grow()
        grow(-14, 20)
        until("it asks") { asked().isNotEmpty() }
        assertEquals(Triple(Tool.SHEARS, 1, hut.id), asked().single().run { Triple(kind, count, to!!.id) })
        assertEquals("The lumberjack cuts them with shears, but has none. Put shears into the Lumberjack's Hut.", hint("oak_leaves"))
        assertFalse(lumberjacks.keepsTool(hut, ItemStack.of(Material.IRON_SWORD)))
        assertTrue(lumberjacks.keepsTool(hut, shears()))
        until("the wood is home") { chest.count(Material.OAK_LOG) >= logs.size }
        assertEquals(emptyList<Block>(), cut)
        chest.addItem(shears())
        until("it asks no more") { asked().isEmpty() }
        chest.remove(Material.SHEARS)
        needs = emptyMap()
        repeat(15) { server.scheduler.performTicks(20) }
        assertEquals(emptyList<Request>(), asked())
        assertTrue(lumberjacks.keepsTool(hut, shears()), "they stay for the next time")
    }

    @Test
    fun `leaves that do not grow near are not promised, and nobody is asked for shears`() {
        needs = mapOf(Material.SPRUCE_LEAVES to 2)
        grow()
        repeat(15) { server.scheduler.performTicks(20) }
        assertEquals(emptyList<Request>(), asked())
        assertEquals("There is no spruce tree near the Lumberjack's Hut. Plant spruce saplings there, or cut the leaves yourself with shears.", hint("spruce_leaves"))
        assertEquals("No lumberjack cuts these leaves. Cut them yourself with shears.", hint("azalea_leaves"))
        assertNull(hint("oak_planks"))
        chest.addItem(shears())
        assertEquals("The lumberjack cuts them with shears from the next oak tree that is cut down.", hint("oak_leaves"))
    }

    @Test
    fun `shears that break give what they have cut, and the tree still falls`() {
        chest.addItem(shears(used = Material.SHEARS.maxDurability - 2))
        needs = mapOf(Material.OAK_LEAVES to 6)
        val logs = grow()
        val before = leavesAt()
        until("the wood is home") { chest.count(Material.OAK_LOG) == logs.size }
        until("the leaves are home") { chest.count(Material.OAK_LEAVES) == 2 }
        assertEquals(before - 2, leavesAt())
        assertEquals(0, chest.shears().size)
    }

    @Test
    fun `a leaf that somebody protects stays, and the shears do not wear`() {
        chest.addItem(shears())
        needs = mapOf(Material.OAK_LEAVES to 4)
        val logs = grow()
        val before = leavesAt()
        onBreak = { if (Tag.LEAVES.isTagged(it.block.type)) it.isCancelled = true }
        until("the wood is home") { chest.count(Material.OAK_LOG) == logs.size }
        assertEquals(before, leavesAt())
        assertEquals(listOf(0), chest.shears().map { it.used() })
    }

    @Test
    fun `when somebody takes the shears at the last moment the leaf stays`() {
        chest.addItem(shears())
        needs = mapOf(Material.OAK_LEAVES to 4)
        val logs = grow()
        val before = leavesAt()
        onBreak = { if (Tag.LEAVES.isTagged(it.block.type)) chest.remove(Material.SHEARS) }
        until("the wood is home") { chest.count(Material.OAK_LOG) == logs.size }
        assertEquals(before, leavesAt())
        assertEquals(0, chest.count(Material.OAK_LEAVES))
    }

    @Test
    fun `a stop in between loses and doubles nothing`() {
        chest.addItem(shears())
        needs = mapOf(Material.OAK_LEAVES to 6)
        val logs = grow()
        val before = leavesAt()
        until("it has cut two") { leavesAt() == before - 2 }
        again(stops = true)
        until("the wood is home") { chest.count(Material.OAK_LOG) == logs.size }
        until("the leaves are home") { chest.count(Material.OAK_LEAVES) == before - leavesAt() }
        assertEquals(listOf(before - leavesAt()), chest.shears().map { it.used() })
    }

    @Test
    fun `after a crash the shears are there once, and no leaf is there twice`() {
        chest.addItem(shears())
        needs = mapOf(Material.OAK_LEAVES to 6)
        val logs = grow()
        val before = leavesAt()
        until("it has cut two") { leavesAt() == before - 2 }
        again(stops = false)
        until("it has ended") { logs.none { it.type == Material.OAK_LOG } && "waits" in state }
        assertEquals(listOf(before - leavesAt()), chest.shears().map { it.used() })
        assertTrue(chest.count(Material.OAK_LEAVES) <= before - leavesAt())
    }

    @Test
    fun `without a courier it fetches the shears itself, in one go, and the world is saved`() {
        val other = building(Blueprints.BUILDERS_HUT.name, 0, 40)
        // A new one, because it reads the buildings at its start.
        lumberjacks.close()
        server.scheduler.cancelTasks(plugin)
        service.close()
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger).also { it.skills.chance = NoLuck }
        val stores = Stores(service)
        val place = stores.chestOf(other)!!
        world.getBlockAt(place.x, place.y, place.z).type = Material.CHEST
        val there = (world.getBlockAt(place.x, place.y, place.z).state as Chest).blockInventory
        there.addItem(shears(used = 7))
        others = other
        needs = mapOf(Material.OAK_LEAVES to 2)
        begin()
        grow()
        saves = 0
        until("the shears are in the hut") { chest.shears().size == 1 }
        assertEquals(0, there.shears().size)
        assertTrue(saves > 0)
        assertTrue(chest.shears().single().used() >= 7)
        // For the next tree.
        grow(-14, 20)
        until("the leaves are home") { chest.count(Material.OAK_LEAVES) == 2 }
        assertEquals(listOf(9), chest.shears().map { it.used() })
    }

    @Test
    fun `a second hut gets shears only for leaves that the first one cannot cut`() {
        val second = building(Blueprints.LUMBERJACKS_HUT.name, -45, 0)
        world.getBlockAt(-46, 70, 0).type = Material.CHEST
        lumberjacks.close()
        server.scheduler.cancelTasks(plugin)
        service.close()
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger).also { it.skills.chance = NoLuck }
        begin()
        chest.addItem(shears())
        grow()
        grow(-62, 3, TreeKind.SPRUCE)
        needs = mapOf(Material.OAK_LEAVES to 100)
        repeat(3) { server.scheduler.performTicks(20) }
        assertEquals(emptyList<Request>(), asked())
        needs = mapOf(Material.OAK_LEAVES to 100, Material.SPRUCE_LEAVES to 2)
        until("the second one asks") { asked().map { it.to!!.id } == listOf(second.id) }
    }

    @Test
    fun `leaves that are as near to another tree are not its own, nor those that somebody has put there`() {
        val one = world.growReal(12, 3, 6)
        val two = world.growReal(15, 3, 6)
        measure(one + two)
        val leaves = setOf(Material.OAK_LEAVES)
        val (first, second) = ownLeaves(one.toSet(), leaves) to ownLeaves(two.toSet(), leaves)
        assertTrue(first.isNotEmpty() && second.isNotEmpty())
        assertEquals(emptySet<Block>(), first.intersect(second.toSet()))
        fun near(leaf: Block, logs: List<Block>) = logs.minOf { kotlin.math.abs(it.x - leaf.x) + kotlin.math.abs(it.y - leaf.y) + kotlin.math.abs(it.z - leaf.z) }
        assertTrue(first.all { near(it, one) < near(it, two) })
        val mine = first.first()
        mine.blockData = (mine.type.createBlockData() as Leaves).apply { isPersistent = true; distance = 1 }
        assertFalse(mine in ownLeaves(one.toSet(), leaves))
        assertEquals(emptyList<Block>(), ownLeaves(one.toSet(), setOf(Material.BIRCH_LEAVES)))
    }
}
