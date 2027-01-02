package graycolonycraft.craft

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.Carrier
import graycolonycraft.building.Hands
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Job
import graycolonycraft.building.Look
import graycolonycraft.building.Stores
import graycolonycraft.building.Tool
import graycolonycraft.building.designs.BLACKSMITHS_HUT_LEVELS
import graycolonycraft.building.designs.SMELTERY_LEVELS
import graycolonycraft.building.designs.STONEMASONS_HUT_LEVELS
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.cook.CookTest
import graycolonycraft.feature.Call
import graycolonycraft.feature.Features
import graycolonycraft.feature.Labourer
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Purpose
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Workshop
import graycolonycraft.food.item
import graycolonycraft.mine.MineFeature
import graycolonycraft.npc.Population
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.Clickable
import graycolonycraft.skill.Act
import graycolonycraft.skill.Learnt
import graycolonycraft.smith.BLACKSMITHS_HUT
import graycolonycraft.warehouse.WAREHOUSE
import graycolonycraft.warehouse.Warehouses
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Container
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import java.time.Instant
import java.util.UUID

/** A colony with a Builder's Hut, a Warehouse and a Sawmill of which only the chests and the table stand. The bodies are at once where they are sent. */
internal class CrafterTest {
    private inner class FakeBody(start: Location) : Body {
        private var at = start.clone()
        override val location: Location get() = at.clone()
        override val walking get() = false
        override fun walkTo(place: Location, slowly: Boolean) {
            at = place.clone()
        }
        override fun putAt(place: Location) = walkTo(place)
        override fun workAt(block: Location) {
            workedAt += block.block.type
            if (block.block.type == Material.CHEST || block.block.type == Material.BARREL) atChests++
        }
        override fun hold(item: ItemStack?) = Unit
        override fun rename(name: String) = Unit
        override fun remove() = Unit
    }

    private lateinit var server: ServerMock
    private lateinit var world: CookTest.LiveWorld
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var stores: Stores
    private lateinit var shared: Shared
    private lateinit var sawmill: Running
    private lateinit var colony: Colony
    private lateinit var hut: Building
    private lateinit var house: Building
    private lateinit var mill: Building
    private val storage = MemoryStorage()
    private val workedAt = mutableSetOf<Material>()
    private var opened: Clickable? = null

    /** Trades that are there beside the Sawmill. */
    private var others: List<TradeFeature> = emptyList()

    /** In which tick the list was worked out anew: that is expensive. */
    private val reckoned = mutableListOf<Int>()

    /** In which tick it was worked out how much of one material is free: that is expensive too. */
    private val counted = mutableListOf<Int>()

    /** How often somebody has put something into a chest or taken it out. */
    private var atChests = 0

    /** What a Mine runs short of. */
    private var short: Map<Material, Int> = emptyMap()

    /** What somebody at the Builder's Hut asks for, less what lies there. */
    private var asked: List<Pair<Material, Int>> = emptyList()

    /** Which tools somebody there has none of. */
    private var tools: List<Tool> = emptyList()

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        server.scheduler.cancelTasks(plugin)
        world = CookTest.LiveWorld()
        server.addWorld(world)
        for (x in -4..4) for (z in -4..4) world.loadChunk(x, z)
        for (x in -50..50) for (z in -50..50) world.getBlockAt(x, 69, z).type = Material.STONE
        player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 0.5)
        colony = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", BlockPosition(world.key.toString(), 0, 70, 0), 1, Instant.EPOCH)
        storage.stored += colony
        hut = building(Blueprints.BUILDERS_HUT.name, 20)
        house = building(WAREHOUSE, -40)
        mill = building(SAWMILL.type, -10)
        val people = (1..4).map { Colonist(UUID.randomUUID(), colony.id, "Name$it", Instant.ofEpochMilli(it.toLong())) }
        storage.colonists += people
        storage.lives[people.first().id] = Life("sawyer", mill.id)
    }

    private fun building(type: String, x: Int, z: Int = 10, state: BuildingState = BuildingState.FINISHED) =
        Building(UUID.randomUUID(), colony.id, type, 1, BlockPosition(world.key.toString(), x, 70, z), Look.SOUTH, state, Instant.EPOCH.plusMillis(storage.buildings.size.toLong())).also { new ->
            storage.buildings += new
            if (state == BuildingState.FINISHED) for ((cell, part) in new.blueprint!!.parts.filterValues { it.block in setOf("chest", "barrel", "crafting_table") }) {
                world.getBlockAt(place(new.site.at(cell))).type = Material.matchMaterial(part.block)!!
            }
        }

    private fun begin(vararg taught: String) {
        storage.taught[mill.id] = taught.map { "minecraft:$it" }.toCollection(LinkedHashSet())
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        stores = Stores(service)
        var running = emptyList<Running>()
        val people = Population(plugin, service, { running.flatMap { it.activities } }) { _, _, place -> FakeBody(place) }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }, stores) { _, _, _ -> InstantBuilder }, stores, people, { running }, { _, menu -> opened = menu as Clickable })
        sawmill = SawmillFeature.start(shared)
        running = listOf(sawmill) + others.map { it.start(shared) } + listOf(object : Running {
            override fun runsShortOf(building: Building, there: (Material) -> Int) = if (building.type == "mine") short else emptyMap()

            override fun requests(colony: Colony) = asked.also {
                val from = Throwable().stackTrace.firstOrNull { it.className.endsWith("feature.Wanted") || it.className.endsWith("feature.Goods") }
                if (from?.className?.endsWith("Wanted") == true) reckoned += server.currentTick
                // Goods asks for the requests only when it works out what is spoken for.
                else if (from != null) counted += server.currentTick
            }.mapNotNull { (type, count) -> (count - inventoryOf(hut).count(type)).takeIf { it > 0 }?.let { Request(type.item, it, "somebody", hut) } } +
                tools.filter { kind -> inventoryOf(hut).contents.none { it != null && kind.all.isTagged(it.type) } }.map { Request(it.name.lowercase(), 1, "somebody", hut, it) }
        })
        stores.instead = Warehouses(server, service, stores, shared.goods::othersFor, shared.goods::bringsItself)::storeFor
        people.start()
    }

    private val otherDesigns = listOf(STONEMASONS_HUT_LEVELS, SMELTERY_LEVELS, BLACKSMITHS_HUT_LEVELS)
    private val otherJobs = listOf(Job.STONEMASON, Job.SMELTER, Job.BLACKSMITH)

    /** Another trade, with recipes of the Sawmill. */
    private fun other(i: Int, makes: (Recipe) -> Boolean): TradeFeature {
        val table = otherDesigns[i].first().parts.values.map { it.block }.first { it in setOf("stonecutter", "furnace", "smithing_table", "anvil", "grindstone") }
        return object : TradeFeature(Trade(otherDesigns[i].first().name, otherJobs[i], table, SAWMILL.recipes.filter(makes)), otherDesigns[i], Material.DIAMOND) {}
    }

    /** The hut of that one, with its worker and what he has been taught. */
    private fun hutOf(i: Int, vararg taught: String): Building = building(others[i].trade.type, 40, -40 + 20 * i).also { hut ->
        hut.blueprint!!.parts.entries.first { it.value.block == others[i].trade.table }.let { world.getBlockAt(place(hut.site.at(it.key))).type = Material.matchMaterial(it.value.block)!! }
        storage.lives[storage.colonists[i + 1].id] = Life(otherJobs[i].id, hut.id)
        storage.taught[hut.id] = taught.map { "minecraft:$it" }.toSet()
    }

    @AfterEach
    fun stop() {
        try {
            if (::shared.isInitialized) shared.running.forEach { it.close() }
            if (::service.isInitialized) service.close()
        } finally {
            Features.use(Features.standard)
            MockBukkit.unmock()
        }
    }

    private fun place(at: BlockPosition) = Location(world, at.x.toDouble(), at.y.toDouble(), at.z.toDouble())
    private fun chestsOf(building: Building): List<Inventory> = stores.containersOf(world, building).map { (world.getBlockAt(place(it.chest)).getState(false) as Container).inventory }
    private fun inventoryOf(building: Building) = chestsOf(building).first()
    private fun Inventory.count(type: Material) = contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private fun Inventory.put(type: Material, count: Int) = assertTrue(addItem(*List(count) { ItemStack.of(type) }.toTypedArray()).isEmpty())

    /** In all chests, not in the hands. */
    private fun all(type: Material) = listOf(hut, house, mill).flatMap(::chestsOf).sumOf { it.count(type) }
    private fun ticks(count: Int) = server.scheduler.performTicks(count.toLong())
    private fun until(what: String, most: Int = 6000, isSo: () -> Boolean) {
        repeat(most / 2) { if (isSo()) return else ticks(2) }
        assertTrue(isSo(), "$what: $state, ${listOf(hut, house, mill).flatMap(::chestsOf).flatMap { it.contents.filterNotNull() }}")
    }

    /** Something gets to the storage in a thread of its own, however many ticks go by: so it waits by the clock, and meanwhile no tick goes by. */
    private fun untilStored(what: String, isSo: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (!isSo() && System.nanoTime() < end) Thread.sleep(1)
        assertTrue(isSo(), what)
    }

    /** Between two tasks it waits for a moment too, so it has to wait for longer than any look takes. */
    private fun rests(ticks: Int = 200) {
        var still = 0
        until("it has nothing to do", most = 12000) {
            still = if ("waits" in state) still + 2 else 0
            still >= ticks
        }
    }

    /** As a stop does: the tasks of the plugin end too. */
    private fun ends() {
        shared.running.forEach { it.close() }
        server.scheduler.cancelTasks(plugin)
    }
    private val state get() = sawmill.stateOf(mill)!!
    private fun plain(text: Component) = PlainTextComponentSerializer.plainText().serialize(text)
    private fun messages() = generateSequence { player.nextComponentMessage() }.map(::plain).filter { "awmill" in it }.toList()
    private fun teach(vararg names: String) = names.forEach { service.teach(mill, "minecraft:$it") {} }
    private fun lore(entry: MenuEntry) = entry.picture.itemMeta.lore().orEmpty().joinToString(" ", transform = ::plain)
    private fun hint(type: Material) = shared.running.firstNotNullOfOrNull { it.hintFor(colony, Request(type.item, 1, "somebody", hut)) }

    // ---- From what is wanted to the chest

    @Test
    fun `stairs that somebody asks for are made out of logs, by way of planks, and nothing is lost or doubled`() {
        begin("oak_planks", "oak_stairs")
        inventoryOf(house).put(Material.OAK_LOG, 40)
        asked = listOf(Material.OAK_STAIRS to 43)
        rests()
        // 11 times 6 planks, out of 17 logs. What is over stays.
        assertEquals(listOf(44, 2, 23), listOf(Material.OAK_STAIRS, Material.OAK_PLANKS, Material.OAK_LOG).map(::all))
        assertEquals(44, chestsOf(mill).sumOf { it.count(Material.OAK_STAIRS) })
        assertTrue(Material.CRAFTING_TABLE in workedAt, "$workedAt")
        assertEquals("the sawyer waits: nobody needs anything that can be made here", state)
        assertEquals(emptyList<String>(), messages())
    }

    @Test
    fun `who has no rod and no bow gets one of each, and arrows are made in fours`() {
        begin("fishing_rod", "bow", "arrow")
        with(inventoryOf(house)) { put(Material.STICK, 20); put(Material.STRING, 9); put(Material.FLINT, 3); put(Material.FEATHER, 3) }
        tools = listOf(Tool.FISHING_ROD, Tool.BOW)
        asked = listOf(Material.ARROW to 5)
        until("all are made") { listOf(Material.FISHING_ROD, Material.BOW).all { all(it) == 1 } && all(Material.ARROW) == 8 }
        rests()
        assertEquals(listOf(1, 1, 8), listOf(Material.FISHING_ROD, Material.BOW, Material.ARROW).map(::all))
        assertEquals(listOf(20 - 3 - 3 - 2, 4, 1, 1), listOf(Material.STICK, Material.STRING, Material.FLINT, Material.FEATHER).map(::all))
        // They leave the hut, as one with a name would not.
        assertTrue(sawmill.givesTool(mill, ItemStack.of(Material.BOW)) && sawmill.givesTool(mill, ItemStack.of(Material.FISHING_ROD)))
        val named = ItemStack.of(Material.BOW).apply { editMeta { it.displayName(Component.text("Old friend")) } }
        assertTrue(!sawmill.givesTool(mill, named) && !sawmill.givesTool(house, ItemStack.of(Material.BOW)))
    }

    @Test
    fun `it asks for the string that a rod lacks, and says where that comes from`() {
        begin("fishing_rod")
        inventoryOf(house).put(Material.STICK, 9)
        tools = listOf(Tool.FISHING_ROD)
        until("it asks") { sawmill.requests(colony).any { it.item == "string" } }
        val request = sawmill.requests(colony).single { it.item == "string" }
        assertEquals(2, request.count)
        assertEquals("String comes from spiders. Bring some.", sawmill.hintFor(colony, request)!!.words)
    }

    @Test
    fun `without a request nothing is made`() {
        begin("oak_planks", "oak_stairs")
        inventoryOf(house).put(Material.OAK_LOG, 40)
        rests()
        assertEquals(40, all(Material.OAK_LOG))
    }

    @Test
    fun `it says when what is asked for lies in the Warehouse already`() {
        begin("oak_planks", "stick", "oak_fence")
        inventoryOf(house).put(Material.OAK_LOG, 40)
        inventoryOf(house).put(Material.OAK_FENCE, 20)
        asked = listOf(Material.OAK_FENCE to 12)
        rests()
        assertEquals(20, all(Material.OAK_FENCE))
        assertEquals("the sawyer waits: there is nothing to make: the Warehouse has enough oak fences", state)
    }

    @Test
    fun `two materials, one of them made of the other`() {
        begin("oak_planks", "stick", "oak_fence")
        inventoryOf(house).put(Material.OAK_LOG, 20)
        asked = listOf(Material.OAK_FENCE to 12)
        rests()
        // 4 times 4 planks and 2 sticks: 8 sticks are 4 planks more.
        assertEquals(12, all(Material.OAK_FENCE))
        val planks = all(Material.OAK_PLANKS) + 4 * all(Material.OAK_LOG) + all(Material.STICK) / 2
        assertEquals(4 * 20 - 16 - 4, planks)
    }

    @Test
    fun `where the recipe leaves it open it takes what is there, and of one kind only`() {
        begin("chest", "oak_planks", "spruce_planks", "barrel", "spruce_slab")
        inventoryOf(house).put(Material.OAK_PLANKS, 7)
        inventoryOf(house).put(Material.SPRUCE_PLANKS, 9)
        asked = listOf(Material.CHEST to 1)
        rests()
        assertEquals(listOf(1, 7, 1), listOf(all(Material.CHEST), all(Material.OAK_PLANKS), all(Material.SPRUCE_PLANKS)))
        // Nothing is ready for the barrel: it asks for what it can make out of what is there.
        inventoryOf(house).clear()
        inventoryOf(mill).clear()
        inventoryOf(house).put(Material.SPRUCE_LOG, 5)
        asked = listOf(Material.BARREL to 1)
        rests()
        assertEquals(1, all(Material.BARREL), state)
        assertEquals(0, all(Material.OAK_PLANKS))
    }

    @Test
    fun `the more urgent comes first, and what it still waits for is not taken away by the others`() {
        begin("chest", "oak_stairs")
        inventoryOf(house).put(Material.OAK_PLANKS, 7)
        asked = listOf(Material.CHEST to 1, Material.OAK_STAIRS to 4)
        rests()
        assertEquals(7 to 0, all(Material.OAK_PLANKS) to all(Material.OAK_STAIRS))
        assertEquals("the sawyer waits: these recipes have not been taught yet: oak planks", state)
        inventoryOf(house).put(Material.OAK_PLANKS, 6)
        rests()
        assertEquals(listOf(1, 0, 5), listOf(Material.CHEST, Material.OAK_STAIRS, Material.OAK_PLANKS).map(::all))
        inventoryOf(house).put(Material.OAK_PLANKS, 1)
        rests()
        assertEquals(4 to 0, all(Material.OAK_STAIRS) to all(Material.OAK_PLANKS))
    }

    @Test
    fun `what somebody else asks for in vain too is not fetched and put back for ever`() {
        begin("oak_planks", "oak_stairs")
        inventoryOf(house).put(Material.OAK_PLANKS, 6)
        // Nobody has a log for these. By asking nobody holds something for long.
        asked = listOf(Material.OAK_PLANKS to 24, Material.OAK_STAIRS to 4)
        until("the stairs are made", most = 8000) { all(Material.OAK_STAIRS) == 4 }
        ticks(6000)
        assertEquals(4 to 0, all(Material.OAK_STAIRS) to all(Material.OAK_PLANKS))
        assertTrue(atChests <= 6, "$atChests")
    }

    @Test
    fun `two who want the same do not take it from each other for ever, also when a third one asks for it`() {
        others = listOf(other(0) { it.product == Material.OAK_SLAB })
        Features.use(Features.standard.filter { it !is TradeFeature || it === SawmillFeature } + others)
        val second = hutOf(0, "oak_slab")
        begin("oak_planks", "oak_stairs")
        inventoryOf(house).put(Material.OAK_PLANKS, 6)
        asked = listOf(Material.OAK_PLANKS to 24, Material.OAK_STAIRS to 4, Material.OAK_SLAB to 12)
        fun made() = all(Material.OAK_STAIRS) + (all(Material.OAK_SLAB) + chestsOf(second).sumOf { it.count(Material.OAK_SLAB) }) / 3
        until("one of them has made it", most = 12000) { made() == 4 }
        ticks(6000)
        assertEquals(4, made())
        assertTrue(atChests <= 12, "$atChests")
    }

    @Test
    fun `what another hut runs short of while a courier brings it is given back too, but not when enough of it lies ready`() {
        building("mine", 40)
        begin("oak_planks")
        shared.goods.isCarried = { true }
        inventoryOf(house).put(Material.OAK_LOG, 4)
        asked = listOf(Material.OAK_PLANKS to 16)
        until("it has them") { all(Material.OAK_LOG) == 0 }
        short = mapOf(Material.OAK_LOG to 4)
        until("they are back", most = 100) { all(Material.OAK_LOG) == 4 }
        rests()
        assertEquals(4 to 0, all(Material.OAK_LOG) to all(Material.OAK_PLANKS))
        short = emptyMap()
        inventoryOf(house).put(Material.OAK_LOG, 4)
        until("it has four again") { all(Material.OAK_LOG) == 4 }
        short = mapOf(Material.OAK_LOG to 3)
        // It would fetch them again at once, so look all the time.
        repeat(60) {
            ticks(1)
            assertEquals(4, all(Material.OAK_LOG))
        }
        short = mapOf(Material.OAK_LOG to 5)
        until("it gives them back again", most = 100) { all(Material.OAK_LOG) == 8 }
        short = mapOf(Material.OAK_LOG to 2)
        rests()
        assertEquals(4 to 16, all(Material.OAK_LOG) to all(Material.OAK_PLANKS))
    }

    @Test
    fun `who was short of it before it began does not make it give back what is free for all that`() {
        building("mine", 40)
        begin("oak_planks")
        shared.goods.isCarried = { true }
        // Not in the Warehouse: so two of them are lacking there all the time, and six are free.
        inventoryOf(hut).put(Material.OAK_LOG, 8)
        short = mapOf(Material.OAK_LOG to 2)
        asked = listOf(Material.OAK_PLANKS to 16)
        until("they are made", most = 3000) { all(Material.OAK_PLANKS) == 16 }
        assertEquals(4, all(Material.OAK_LOG))
    }

    @Test
    fun `what lacks two things holds back nothing from the others`() {
        begin("bookshelf", "oak_stairs")
        inventoryOf(house).put(Material.OAK_PLANKS, 5)
        asked = listOf(Material.BOOKSHELF to 1, Material.OAK_STAIRS to 4)
        rests()
        inventoryOf(house).put(Material.OAK_PLANKS, 1)
        // Now only the books are missing: nobody has any, and the stairs are made.
        rests()
        assertEquals(4, all(Material.OAK_STAIRS))
    }

    @Test
    fun `no more than a load at a time, so that something more urgent does not wait long`() {
        begin("oak_planks", "spruce_slab")
        inventoryOf(house).put(Material.OAK_LOG, 64)
        inventoryOf(house).put(Material.SPRUCE_PLANKS, 3)
        asked = listOf(Material.OAK_PLANKS to 256)
        until("it works") { "makes" in state }
        asked = listOf(Material.SPRUCE_SLAB to 1, Material.OAK_PLANKS to 256)
        until("the slabs are there") { all(Material.SPRUCE_SLAB) == 6 }
        assertEquals(64, all(Material.OAK_PLANKS))
    }

    // ---- Whose the material is

    /** An order that needs logs, and how many. */
    private fun orderWithLogs(): Pair<Building, Int> {
        val order = building(Blueprints.TOWN_HALL.name, 0, -30, BuildingState.UNDER_CONSTRUCTION)
        return order to order.blueprint!!.steps.count { it.item == "oak_log" }.also { assertTrue(it >= 4, "$it") }
    }

    @Test
    fun `the last logs are the builder's`() {
        val (_, logs) = orderWithLogs()
        begin("oak_planks")
        inventoryOf(house).put(Material.OAK_LOG, logs)
        asked = listOf(Material.OAK_PLANKS to 8)
        rests()
        assertEquals(logs, all(Material.OAK_LOG))
        inventoryOf(house).put(Material.OAK_LOG, 2)
        rests()
        assertEquals(logs to 8, all(Material.OAK_LOG) to all(Material.OAK_PLANKS))
    }

    @Test
    fun `when an order needs the last four logs that it has in its hands, it gives them back`() {
        begin("oak_planks")
        inventoryOf(house).put(Material.OAK_LOG, 4)
        asked = listOf(Material.OAK_PLANKS to 16)
        until("it has them") { all(Material.OAK_LOG) == 0 }
        val (order, _) = orderWithLogs()
        var isStored = false
        service.add(order) { isStored = true }
        untilStored("the order is there") { order in storage.buildings.toList() }
        until("the answer is there") { isStored }
        until("they are back") { all(Material.OAK_LOG) == 4 }
        rests()
        assertEquals(4 to 0, all(Material.OAK_LOG) to all(Material.OAK_PLANKS))
    }

    @Test
    fun `what has a name or lies elsewhere for its worker is not used`() {
        begin("oak_planks")
        inventoryOf(house).addItem(ItemStack.of(Material.OAK_LOG, 5).apply { editMeta { it.itemName(Component.text("Mine")) } })
        asked = listOf(Material.OAK_PLANKS to 4)
        rests()
        assertEquals(5 to 0, all(Material.OAK_LOG) to all(Material.OAK_PLANKS))
        assertEquals("the sawyer waits: the work needs oak logs, and nobody can spare any", state)
    }

    @Test
    fun `while it fetches for a task the rest of that stays in its hut, and nothing else does`() {
        begin("oak_planks")
        inventoryOf(mill).put(Material.OAK_LOG, 20)
        assertEquals(0, sawmill.keeps(mill, Material.OAK_LOG))
        asked = listOf(Material.OAK_PLANKS to 16)
        var most = 0
        until("it works") { most = maxOf(most, sawmill.keeps(mill, Material.OAK_LOG)); "makes" in state }
        assertEquals(4, most)
        assertEquals(0, sawmill.keeps(mill, Material.OAK_LOG))
        assertEquals(0, sawmill.keeps(hut, Material.OAK_LOG))
        rests()
        // Or nobody would get them.
        assertEquals(0, sawmill.keeps(mill, Material.OAK_PLANKS))
    }

    // ---- The Stonemason

    /** The Stonemason's Hut, beside the Sawmill. */
    private fun masonry(vararg taught: String): Building {
        others = listOf(StonemasonFeature)
        return hutOf(0, *taught)
    }

    @Test
    fun `the stonemason makes stairs, slabs, bricks and furnaces beside the sawyer, for four who ask at the same time`() {
        val masonry = masonry("cobblestone_stairs", "cobblestone_slab", "stone_bricks", "furnace")
        val mine = building("mine", 40, 30)
        begin("oak_planks", "oak_stairs")
        inventoryOf(house).put(Material.COBBLESTONE, 64)
        inventoryOf(house).put(Material.STONE, 10)
        inventoryOf(house).put(Material.OAK_LOG, 20)
        asked = listOf(Material.OAK_STAIRS to 8, Material.COBBLESTONE_STAIRS to 5, Material.STONE_BRICKS to 10, Material.COBBLESTONE_SLAB to 7, Material.FURNACE to 2)
        fun done() = asked.all { (type, count) -> (listOf(hut, house, mill, masonry).flatMap(::chestsOf).sumOf { it.count(type) }) >= count }
        until("all is made", most = 40000) { done() }
        fun here(type: Material) = listOf(hut, house, mill, masonry, mine).flatMap(::chestsOf).sumOf { it.count(type) }
        until("they have put all away") { "waits" in state }
        assertEquals(listOf(8, 5, 10, 8, 2), listOf(Material.OAK_STAIRS, Material.COBBLESTONE_STAIRS, Material.STONE_BRICKS, Material.COBBLESTONE_SLAB, Material.FURNACE).map(::here))
        // 5 for the stairs, 4 for the slabs, 16 for the furnaces.
        assertEquals(listOf(64 - 25, 0), listOf(Material.COBBLESTONE, Material.STONE).map(::here))
    }

    @Test
    fun `the cobblestone that the Mine runs short of is not cut, and the stonemason gives back what he holds of it`() {
        val masonry = masonry("cobblestone_stairs")
        building("mine", 40, 30)
        begin()
        shared.goods.isCarried = { true }
        fun here(type: Material) = listOf(hut, house, mill, masonry).flatMap(::chestsOf).sumOf { it.count(type) }
        inventoryOf(house).put(Material.COBBLESTONE, 8)
        asked = listOf(Material.COBBLESTONE_STAIRS to 8)
        until("he has them") { here(Material.COBBLESTONE) == 0 }
        // As much as a real Mine with nothing at hand asks for.
        short = MineFeature.start(shared).let { real -> real.runsShortOf(building("mine", 40, 30)) { 0 }.also { real.close() } }.filterKeys { it == Material.COBBLESTONE }
        assertEquals(mapOf(Material.COBBLESTONE to 32), short)
        until("they are back", most = 100) { here(Material.COBBLESTONE) == 8 }
        rests()
        assertEquals(8 to 0, here(Material.COBBLESTONE) to here(Material.COBBLESTONE_STAIRS))
        // Enough for both.
        inventoryOf(house).put(Material.COBBLESTONE, 32)
        until("the stairs are made") { here(Material.COBBLESTONE_STAIRS) == 8 }
        assertEquals(32, here(Material.COBBLESTONE))
    }

    @Test
    fun `that nobody can make stone is said as long as there is no Smeltery`() {
        masonry("stone_bricks")
        others = listOf(StonemasonFeature, other(1) { false })
        Features.use(Features.standard.filter { it !is TradeFeature || it === SawmillFeature } + others)
        begin()
        asked = listOf(Material.STONE_BRICKS to 4)
        until("he asks for stone") { shared.wanted.missing(colony).requests.any { it.item == "stone" } }
        val hint = hint(Material.STONE)!!
        assertEquals("Nobody in the colony can make stone yet: it is made in an oven, and there is no Smeltery. Bring some.", hint.words)
        assertEquals(null, hint.click)
        assertEquals(null, hint(Material.COBBLESTONE))
        val smeltery = hutOf(1)
        assertEquals("smeltery", smeltery.type)
        shared.running.forEach { it.close() }
        service.close()
        begin()
        assertTrue(smeltery in service.buildingsOf(colony))
        assertEquals(null, hint(Material.STONE))
    }

    @Test
    fun `walls stand last on the page of the stonemason, as nobody can ask for them`() {
        val names = STONEMASONS_HUT.recipes.map { it.product.key.key }
        val first = names.indexOfFirst { it.endsWith("_wall") }
        assertTrue(first > 0 && names.drop(first).all { it.endsWith("_wall") }, "$names")
        assertEquals(emptyList<String>(), Features.designs.values.flatten().flatMap { it.steps }.map { it.item }.filter { it.endsWith("_wall") })
    }

    /**
     * Another kind of worker, as docs/CRAFTERS.md says it: it fetches [first] logs, goes on when it [mayGoOn] with so many planks made, fetches the
     * rest, and lays a log into its oven at each look. Two find room there, and the planks come out when a third one needs the room.
     */
    private class Other(place: Workshop, private val shared: Shared, private val desk: Desk, private val first: Int, private val mayGoOn: (Int) -> Boolean) : Labourer(place) {
        override val doing = "works in its own way"
        private var oven = 0
        override fun work(world: World, owner: Player) {
            val task = desk.task
            when {
                task == null -> if (desk.hasNext) desk.begin() else desk.look(world)
                task.isOver -> if (oven > 0) comesOut() else desk.putAway { deliver(world, store(world)) }
                hands.count(Material.OAK_LOG) < first && oven == 0 -> take(world, first)
                !mayGoOn(hands.count(Material.OAK_PLANKS) + 4 * oven) -> shared.wanted.goesOn(task.promise)
                hands.count(Material.OAK_LOG) < task.times -> take(world, task.times - hands.count(Material.OAK_LOG))
                (desk.timesLeft(task, inTheMaking = 4 * oven) ?: return) == 0 -> task.isOver = true
                else -> {
                    if (oven == 2) comesOut()
                    assertTrue(hands.take(Material.OAK_LOG, 1))
                    oven++
                    task.times--
                }
            }
        }

        private fun comesOut() {
            hands.addKnown(Material.OAK_PLANKS, 4)
            oven--
        }

        private fun take(world: World, count: Int) {
            if (!desk.isItsTurn()) return
            hands.takeOutOf(shared.goods.toUseUp(world, at.building)!!.from.first { it.count("oak_log") > 0 }, "oak_log", count)
        }
    }

    /** Its hut, with 6 logs in it. */
    private fun hutOfOther(first: Int, mayGoOn: (Int) -> Boolean): Building {
        val planks = SAWMILL.recipes.filter { it.product == Material.OAK_PLANKS }
        others = listOf(object : TradeFeature(Trade(STONEMASONS_HUT_LEVELS.first().name, Job.STONEMASON, "stonecutter", planks), STONEMASONS_HUT_LEVELS, Material.DIAMOND) {
            override fun newWorker(place: Workshop, shared: Shared, desk: Desk): Labourer = Other(place, shared, desk, first, mayGoOn)
        })
        Features.use(Features.standard.filter { it !is TradeFeature || it === SawmillFeature } + others)
        val second = hutOf(0, "oak_planks")
        begin()
        inventoryOf(second).put(Material.OAK_LOG, 6)
        return second
    }

    @Test
    fun `a worker of another kind has only what it still has to fetch kept for it`() {
        var mayGoOn = false
        val second = hutOfOther(first = 3) { mayGoOn }
        asked = listOf(Material.OAK_PLANKS to 16)
        fun kept() = shared.running.maxOf { it.keeps(second, Material.OAK_LOG) }
        until("it has a task") { kept() == 4 }
        until("it has three of them") { inventoryOf(second).count(Material.OAK_LOG) == 3 }
        assertEquals(1, kept())
        mayGoOn = true
        until("all is in the chest") { inventoryOf(second).count(Material.OAK_PLANKS) == 16 }
        assertEquals(2, inventoryOf(second).count(Material.OAK_LOG))
        assertEquals(0, kept())
    }

    @Test
    fun `a worker of another kind makes no more when what it holds and what is in its oven is enough`() {
        var made = 0
        val second = hutOfOther(first = 4) {
            made = it
            made < 12 || asked.single().second == 12
        }
        asked = listOf(Material.OAK_PLANKS to 16)
        // Four of them are in its hands then, and eight in the oven.
        until("it has made twelve") { made == 12 }
        asked = listOf(Material.OAK_PLANKS to 12)
        until("it has put all away") { inventoryOf(second).count(Material.OAK_LOG) == 3 }
        assertEquals(12, inventoryOf(second).count(Material.OAK_PLANKS))
    }

    @Test
    fun `it waits for a courier who brings the material, and goes itself when none does`() {
        begin("oak_planks")
        inventoryOf(house).put(Material.OAK_LOG, 4)
        var brings = true
        val waitedFor = mutableSetOf<Pair<String, Int>>()
        stores.carrier = object : Carrier {
            override fun brings(building: Building, item: String, count: Int) = brings.also { waitedFor += item to count }
        }
        asked = listOf(Material.OAK_PLANKS to 16)
        ticks(400)
        assertEquals(4, inventoryOf(house).count(Material.OAK_LOG))
        assertEquals(setOf("oak_log" to 4), waitedFor)
        until("it says so") { state == "the sawyer waits: the courier is bringing oak logs" }
        // Two of them are in nobody's chest now.
        inventoryOf(house).removeItem(ItemStack.of(Material.OAK_LOG, 2))
        ticks(200)
        inventoryOf(mill).put(Material.OAK_LOG, 2)
        brings = false
        rests()
        assertEquals(16 to 0, all(Material.OAK_PLANKS) to all(Material.OAK_LOG))
    }

    @Test
    fun `what lies in its chest is its word no longer, also when only a part of it had room`() {
        begin("oak_planks")
        inventoryOf(mill).put(Material.OAK_LOG, 4)
        inventoryOf(mill).put(Material.OAK_PLANKS, 56)
        fun fill() = listOf(hut, house, mill).flatMap(::chestsOf).forEach { chest -> for (i in 0 until chest.size) if (chest.getItem(i) == null) chest.setItem(i, ItemStack.of(Material.DIRT, 64)) }
        fill()
        asked = listOf(Material.OAK_PLANKS to 72)
        until("it has the logs") { all(Material.OAK_LOG) == 0 }
        fill()
        until("it is full") { "full" in state }
        assertEquals(64, all(Material.OAK_PLANKS))
        // 64 lie there and 8 are in its hands.
        asked = listOf(Material.OAK_PLANKS to 80)
        assertEquals(8, shared.wanted.toMake(colony).filter { it.item == "oak_planks" }.sumOf { it.count })
    }

    @Test
    fun `what it takes for the first is not there for the second, and is asked for at once`() {
        begin("oak_stairs", "oak_slab")
        inventoryOf(house).put(Material.OAK_PLANKS, 6)
        asked = listOf(Material.OAK_STAIRS to 4, Material.OAK_SLAB to 6)
        until("it begins") { "fetches" in state }
        assertEquals(listOf("oak_planks" to 3), sawmill.requests(colony).map { it.item to it.count })
    }

    @Test
    fun `it asks for material as for something that is used up`() {
        begin("oak_planks")
        asked = listOf(Material.OAK_PLANKS to 16)
        until("it asks") { sawmill.requests(colony).isNotEmpty() }
        assertEquals(listOf("oak_log" to true), sawmill.requests(colony).map { it.item to it.usesUp })
    }

    // ---- Two huts of one trade

    /** Another Sawmill with a worker, who was taught this. */
    private fun secondMill(vararg taught: String): Building = building(SAWMILL.type, 40, -40).also { new ->
        storage.lives[storage.colonists[1].id] = Life("sawyer", new.id)
        storage.taught[new.id] = taught.map { "minecraft:$it" }.toSet()
    }

    private fun made(type: Material, second: Building) = all(type) + chestsOf(second).sumOf { it.count(type) }

    @Test
    fun `two Sawmills that know the same do not make the same thing twice`() {
        val second = secondMill("oak_planks", "oak_stairs")
        begin("oak_planks", "oak_stairs")
        inventoryOf(house).put(Material.OAK_LOG, 60)
        asked = listOf(Material.OAK_STAIRS to 43)
        until("they are made", most = 12000) { made(Material.OAK_STAIRS, second) >= 43 }
        ticks(3000)
        // As one alone: 11 times 6 planks out of 17 logs.
        assertEquals(listOf(44, 2, 43), listOf(Material.OAK_STAIRS, Material.OAK_PLANKS, Material.OAK_LOG).map { made(it, second) })
        assertEquals(listOf("the sawyer waits: nobody needs anything that can be made here"), listOf(mill, second).map { sawmill.stateOf(it)!! }.distinct())
        assertEquals(emptyList<String>(), messages())
    }

    @Test
    fun `what two Sawmills could make and lack the material for, only one of them asks for`() {
        val second = secondMill("oak_stairs")
        begin("oak_stairs")
        asked = listOf(Material.OAK_STAIRS to 4)
        until("one asks") { sawmill.requests(colony).isNotEmpty() }
        ticks(600)
        val request = sawmill.requests(colony).single()
        assertEquals("oak_planks" to 6, request.item to request.count)
        for (one in listOf(mill, second)) assertTrue("oak planks" in sawmill.stateOf(one)!!, sawmill.stateOf(one))
        // When the worker of that one is gone the other one asks, and it is still asked for once.
        val first = listOf(mill, second).single { it.id == request.to!!.id }
        val other = listOf(mill, second).single { it.id != first.id }
        // It is not brought again when it lies there already.
        shared.goods.stays = { hut, type -> if (hut.id == first.id && type == Material.OAK_PLANKS) 4 else 0 }
        inventoryOf(first).put(Material.OAK_PLANKS, 4)
        // Until nobody is left who could take the place.
        while (service.workerOf(first) != null) {
            val who = service.workerOf(first)!!
            service.lose(who) {}
            // It is stored in a thread of its own, and the next tick hears of it.
            repeat(5000) {
                if (service.workerOf(first)?.id == who.id) {
                    Thread.sleep(1)
                    ticks(1)
                }
            }
            assertTrue(service.workerOf(first)?.id != who.id)
        }
        until("the other one asks") { sawmill.requests(colony).singleOrNull()?.to?.id == other.id }
        assertEquals(2, sawmill.requests(colony).single().count)
        inventoryOf(other).put(Material.OAK_PLANKS, 2)
        until("they are made") { made(Material.OAK_STAIRS, second) == 4 }
        ticks(1000)
        assertEquals(4 to 0, made(Material.OAK_STAIRS, second) to made(Material.OAK_PLANKS, second))
    }

    @Test
    fun `who rests gives its place to another one only when that works on without it, and does not take it back at once`() {
        val second = secondMill("oak_stairs")
        begin("oak_stairs")
        ends()
        val demand = Demand.of(shared)
        fun looks(hut: Building): Boolean {
            demand.looks(hut)
            return demand.asksFor(colony, SAWMILL, hut, "oak_stairs")
        }
        assertEquals(true to false, looks(mill) to looks(second))
        // A night in which both rest.
        ticks(8000)
        assertEquals(false to true, looks(second) to looks(mill))
        assertFalse(looks(second))
        repeat(20) {
            ticks(20)
            assertFalse(looks(second), "$it")
        }
        // It was only gone for a moment.
        assertTrue(looks(mill))
        var waited = 0
        while (!looks(second) && waited < 2000) ticks(40).also { waited += 40 }
        assertTrue(waited in 600..900, "$waited")
        repeat(50) {
            ticks(40)
            assertEquals(false to true, looks(mill) to looks(second))
        }
        demand.keepOnly(second, emptySet())
        assertTrue(looks(mill))
    }

    @Test
    fun `each Sawmill makes what it was taught, and what one of them knows need not be taught to the other`() {
        val second = secondMill("oak_stairs")
        begin("oak_planks")
        inventoryOf(house).put(Material.OAK_LOG, 8)
        asked = listOf(Material.OAK_STAIRS to 4)
        until("they are made", most = 12000) { made(Material.OAK_STAIRS, second) == 4 }
        assertEquals(6, made(Material.OAK_LOG, second))
        assertEquals(null, hint(Material.OAK_STAIRS))
        assertEquals(emptyList<String>(), messages())
        // Nobody knows this: the owner hears of one hut only.
        asked = listOf(Material.OAK_DOOR to 3)
        ticks(1000)
        assertEquals(listOf("Sawmill #1: teach it"), sawmill.calls(colony).map { it.brief })
        assertEquals(1, messages().size)
        assertEquals("Nobody has taught the Sawmill #1 to make oak doors. Click to teach it.", hint(Material.OAK_DOOR)!!.words)
        assertEquals(listOf("Sawmill #1: recipes", "Sawmill #2: recipes"), listOf(mill, second).map { plain(sawmill.menuOf(it).single().picture.itemMeta.itemName()) })
        assertEquals(listOf("Sawmill: recipes"), sawmill.menu(colony).map { plain(it.picture.itemMeta.itemName()) })
        sawmill.menu(colony).single().click!!(player)
        opened!!.at(1)!!(player)
        assertEquals("Sawmill #2: recipes", (opened as ClickMenu).title)
        service.teach(second, "minecraft:oak_door") {}
        ticks(100)
        assertEquals(emptyList<Call>(), sawmill.calls(colony))
    }

    // ---- What it costs

    @Test
    fun `four crafters with forty requests work out the list once in a tick at most, and a few times a second`() {
        val woods = listOf("spruce", "birch", "jungle")
        others = woods.indices.map { i -> other(i) { it.product.key.key.startsWith(woods[i]) } }
        Features.use(Features.standard.filter { it !is TradeFeature || it === SawmillFeature } + others)
        val shapes = listOf("planks", "stairs", "slab", "door", "trapdoor")
        val huts = woods.indices.map { i -> hutOf(i, *shapes.map { "${woods[i]}_$it" }.toTypedArray()) }
        begin("oak_planks", "oak_stairs", "oak_slab", "oak_door", "oak_trapdoor")
        val all = woods + "oak"
        all.forEach { inventoryOf(house).put(Material.matchMaterial("${it}_log")!!, 128) }
        asked = all.flatMap { wood -> shapes.map { Material.matchMaterial("${wood}_$it")!! to 24 } }
        // Twenty more that nobody makes.
        asked = asked + Material.entries.filter { !it.isLegacy && (it.key.key.endsWith("_wool") || it.key.key.endsWith("_dye")) }.take(20).map { it to 3 }
        assertEquals(40, asked.size)
        val from = server.currentTick
        var ticks = 0
        fun made() = asked.take(20).count { (type, count) -> (listOf(hut, house, mill) + huts).flatMap(::chestsOf).sumOf { it.count(type) } >= count }
        while (made() < 20 && ticks < 24000) ticks(1).also { ticks++ }
        assertEquals(20, made(), shared.running.flatMap { one -> (huts + mill).mapNotNull(one::stateOf) }.toString())
        assertEquals(emptyMap<Int, Int>(), (reckoned + counted).groupingBy { it }.eachCount().filterValues { it > 1 })
        val inASecond = reckoned.groupingBy { (it - from) / 20 }.eachCount()
        println("COST ${reckoned.size} lists and ${counted.size} counts in $ticks ticks, ${inASecond.values.max()} in the worst second")
        assertTrue(inASecond.values.max() <= 6, "$inASecond")
        assertTrue(reckoned.size <= ticks / 20 * 3, "${reckoned.size} in $ticks")
    }

    @Test
    fun `everybody gets a turn in time, also when the same one always asks first and the list is due`() {
        begin("oak_planks")
        ends()
        val demand = Demand.of(shared)
        val gotIt = List(4) { mutableListOf<Int>() }
        repeat(400) { round ->
            ticks(2)
            reckoned.clear()
            // Each wants another turn at once, and the list is older than anybody wants it.
            for (who in gotIt) {
                demand.of(colony, age = 1)
                if (demand.turn(colony, System.identityHashCode(who))) who += round
            }
            assertTrue(reckoned.size <= 1)
        }
        // Four and the list: nobody waits longer than five rounds.
        for (who in gotIt) assertTrue(who.size >= 70 && who.zipWithNext { a, b -> b - a }.max() <= 5, "$gotIt")
    }

    @Test
    fun `what is wanted may be less by the time it gives its word, then it fetches material for that only`() {
        begin("oak_planks")
        ends()
        inventoryOf(house).put(Material.OAK_LOG, 16)
        asked = listOf(Material.OAK_PLANKS to 64)
        val desk = Desk(shared, SAWMILL, colony, Hands()) { mill }
        until("it has looked") { desk.look(world) }
        assertTrue(desk.hasNext)
        asked = listOf(Material.OAK_PLANKS to 7)
        until("it has begun") { desk.begin().let { !desk.hasNext } }
        assertEquals(2 to 7, desk.task!!.times to desk.task!!.promise.count)
    }

    @Test
    fun `who has gone away while he waited holds up nobody`() {
        begin()
        ends()
        val demand = Demand.of(shared)
        assertTrue(demand.turn(colony, "first"))
        assertFalse(demand.turn(colony, "gone"))
        assertFalse(demand.turn(colony, "second"))
        until("the second has its turn", most = 8) { demand.turn(colony, "second") }
    }

    @Test
    fun `the word of a crafter who waits for its turn for minutes does not end`() {
        begin("oak_planks")
        inventoryOf(house).put(Material.OAK_LOG, 16)
        asked = listOf(Material.OAK_PLANKS to 64)
        until("it works") { "makes" in state }
        val demand = Demand.of(shared)
        // Two minutes are 2400 ticks.
        repeat(2700) {
            for (one in 0 until 2700) demand.turn(colony, one)
            ticks(1)
            if (it % 50 == 0) assertEquals(64, shared.wanted.missing(colony).made.sumOf { (request, _) -> request.count }, "after $it: $state")
        }
        rests()
        assertEquals(64 to 0, all(Material.OAK_PLANKS) to all(Material.OAK_LOG))
    }

    // ---- What changes meanwhile

    @Test
    fun `an order that is given up while it is made ends the work, and all that is left goes home`() {
        begin("oak_planks")
        inventoryOf(house).put(Material.OAK_LOG, 16)
        asked = listOf(Material.OAK_PLANKS to 64)
        until("it works") { "makes" in state }
        ticks(250)
        asked = emptyList()
        rests()
        val (logs, planks) = all(Material.OAK_LOG) to all(Material.OAK_PLANKS)
        assertEquals(64, 4 * logs + planks)
        assertTrue(planks in 4..20, "$planks")
        assertEquals(emptyList<Any>(), shared.wanted.missing(colony).made)
    }

    @Test
    fun `when a player brings some meanwhile it makes only the rest`() {
        begin("oak_planks")
        inventoryOf(house).put(Material.OAK_LOG, 16)
        asked = listOf(Material.OAK_PLANKS to 64)
        until("it works") { "makes" in state }
        inventoryOf(hut).put(Material.OAK_PLANKS, 40)
        rests()
        assertEquals(64 to 10, all(Material.OAK_PLANKS) to all(Material.OAK_LOG))
    }

    @Test
    fun `a recipe that is forgotten while the courier brings the material is given up, and nobody waits for that any more`() {
        begin("oak_planks")
        inventoryOf(house).put(Material.OAK_LOG, 4)
        stores.carrier = object : Carrier {
            override fun brings(building: Building, item: String, count: Int) = true
        }
        asked = listOf(Material.OAK_PLANKS to 16)
        until("it waits") { "courier is bringing oak logs" in state }
        service.unlearn(mill, "minecraft:oak_planks") {}
        until("it says what is wrong") { state.startsWith("the sawyer waits: no recipes have been taught") || "have not been taught" in state }
        assertEquals(emptyList<Any>(), shared.wanted.missing(colony).made)
        assertEquals(emptyList<Any>(), sawmill.requests(colony))
        assertEquals(4, all(Material.OAK_LOG))
    }

    @Test
    fun `a recipe that is forgotten while it works at it is given up, and all goes home`() {
        begin("oak_planks")
        inventoryOf(house).put(Material.OAK_LOG, 16)
        asked = listOf(Material.OAK_PLANKS to 64)
        until("it has them") { all(Material.OAK_LOG) == 0 }
        service.unlearn(mill, "minecraft:oak_planks") {}
        ticks(200)
        assertEquals(16 to 0, all(Material.OAK_LOG) to all(Material.OAK_PLANKS))
    }

    @Test
    fun `a full hut stops it, nothing is lost, and it goes on when there is room`() {
        begin("oak_planks")
        chestsOf(mill).forEach { chest -> repeat(27) { chest.setItem(it, ItemStack.of(Material.DIRT, 64)) } }
        chestsOf(house).forEach { chest -> repeat(27) { chest.setItem(it, ItemStack.of(Material.DIRT, 64)) } }
        inventoryOf(hut).put(Material.OAK_LOG, 4)
        asked = listOf(Material.OAK_PLANKS to 16)
        until("it says so") { "is full" in state }
        assertTrue("Carrying 16 items" in state, state)
        assertEquals(1, messages().size)
        // The two minutes of its word are over: it is not made a second time.
        ticks(3000)
        inventoryOf(hut).put(Material.OAK_LOG, 4)
        inventoryOf(mill).setItem(0, null)
        rests()
        assertEquals(16 to 4, all(Material.OAK_PLANKS) to all(Material.OAK_LOG))
    }

    @Test
    fun `a stop in the middle loses nothing, and it begins anew`() {
        begin("oak_planks")
        inventoryOf(house).put(Material.OAK_LOG, 16)
        asked = listOf(Material.OAK_PLANKS to 64)
        until("it works") { "makes" in state }
        ticks(250)
        ends()
        service.close()
        assertEquals(0, all(Material.OAK_PLANKS))
        begin("oak_planks")
        rests()
        assertEquals(64 to 0, all(Material.OAK_PLANKS) to all(Material.OAK_LOG))
    }

    @Test
    fun `when its worker dies the next one has nothing in its hands, and makes it out of what is there`() {
        begin("oak_planks")
        inventoryOf(house).put(Material.OAK_LOG, 32)
        asked = listOf(Material.OAK_PLANKS to 64)
        until("it works") { "makes" in state }
        ticks(100)
        val left = sawmill.lost(service.workerOf(mill)!!)!!
        assertEquals(64, 4 * left.count(Material.OAK_LOG) + left.count(Material.OAK_PLANKS))
        rests()
        assertEquals(64 to 0, all(Material.OAK_PLANKS) to all(Material.OAK_LOG))
    }

    @Test
    fun `without its table it says so, and goes on when one is there again`() {
        begin("oak_planks")
        val table = place(mill.site.at(mill.blueprint!!.parts.entries.first { it.value.block == "crafting_table" }.key))
        world.getBlockAt(table).type = Material.AIR
        inventoryOf(house).put(Material.OAK_LOG, 1)
        asked = listOf(Material.OAK_PLANKS to 4)
        until("it says so") { "crafting table of the Sawmill is gone" in state }
        assertEquals(1, messages().size)
        world.getBlockAt(table).type = Material.CRAFTING_TABLE
        rests(700)
        assertEquals(4, all(Material.OAK_PLANKS))
    }

    // ---- What it has been taught

    /** The Sawmill at level 3, where a stonecutter stands too. */
    private fun withStonecutter(): Location {
        storage.buildings -= mill
        mill = mill.copy(level = 3)
        storage.buildings += mill
        mill.blueprint!!.parts.filterValues { it.block in setOf("chest", "barrel", "crafting_table", "stonecutter") }.forEach { (cell, part) ->
            world.getBlockAt(place(mill.site.at(cell))).type = Material.matchMaterial(part.block)!!
        }
        return place(mill.site.at(mill.blueprint!!.parts.entries.first { it.value.block == "stonecutter" }.key))
    }

    @Test
    fun `what is only cut is made at the stonecutter, and the rest at the crafting table`() {
        withStonecutter()
        begin("oak_planks", "oak_stairs", "crafting_table")
        inventoryOf(house).put(Material.OAK_LOG, 40)
        asked = listOf(Material.OAK_STAIRS to 4)
        rests()
        assertTrue(all(Material.OAK_STAIRS) >= 4)
        assertTrue(Material.STONECUTTER in workedAt && Material.CRAFTING_TABLE !in workedAt, "$workedAt")
        workedAt.clear()
        asked = listOf(Material.CRAFTING_TABLE to 1)
        until("a table is made") { Material.CRAFTING_TABLE in workedAt }
    }

    @Test
    fun `without the stonecutter everything is made at the crafting table`() {
        withStonecutter().block.type = Material.AIR
        begin("oak_planks", "oak_stairs")
        inventoryOf(house).put(Material.OAK_LOG, 40)
        asked = listOf(Material.OAK_STAIRS to 4)
        rests()
        assertTrue(all(Material.OAK_STAIRS) >= 4)
        assertTrue(Material.CRAFTING_TABLE in workedAt && Material.STONECUTTER !in workedAt, "$workedAt")
        assertEquals(emptyList<String>(), messages())
    }

    @Test
    fun `the smith grinds blades, beats the other tools and armor on the anvil, and does the rest at his table`() {
        assertEquals("grindstone", BLACKSMITHS_HUT.stationsFor(Material.IRON_SWORD).first())
        assertEquals("anvil", BLACKSMITHS_HUT.stationsFor(Material.IRON_PICKAXE).first())
        assertEquals("anvil", BLACKSMITHS_HUT.stationsFor(Material.IRON_CHESTPLATE).first())
        assertEquals(emptyList<String>(), BLACKSMITHS_HUT.stationsFor(Material.LANTERN))
    }

    @Test
    fun `what nobody has taught is not made, the owner reads it once in one sentence, and a click teaches it`() {
        begin()
        inventoryOf(house).put(Material.OAK_LOG, 20)
        asked = listOf(Material.OAK_STAIRS to 4, Material.OAK_SLAB to 1, Material.OAK_DOOR to 1, Material.OAK_SIGN to 1, Material.LADDER to 1)
        ticks(6000)
        assertEquals(20, all(Material.OAK_LOG))
        val told = messages().single()
        assertTrue("does not know any recipes yet. The colony needs: oak stairs, oak slabs, oak doors and 2 more." in told, told)
        assertEquals("the sawyer waits: these recipes have not been taught yet: oak stairs, oak slabs, oak doors and 2 more", state)
        val call = sawmill.calls(colony).single()
        assertTrue(call.stops && "oak stairs" in call.words, call.words)
        val hint = hint(Material.OAK_STAIRS)!!
        assertEquals("Nobody has taught the Sawmill to make oak stairs. Click to teach it.", hint.words)
        hint.click!!(player)
        assertEquals(setOf("minecraft:oak_stairs"), service.taughtIn(mill))
        ticks(200)
        // Now it is taught, and what it is made of is not.
        val behind = hint(Material.OAK_STAIRS)!!
        assertEquals("It is made from oak planks. Nobody has taught the Sawmill to make oak planks. Click to teach it.", behind.words)
        assertEquals(behind.words.substringAfter(". "), hint(Material.OAK_PLANKS)!!.words)
        behind.click!!(player)
        assertNull(hint(Material.OAK_STAIRS))
        until("they are made") { all(Material.OAK_STAIRS) == 4 }
        ticks(6000)
        assertEquals(emptyList<String>(), messages())
        // When all has been taught and something new is wanted, he reads it again.
        teach("oak_slab", "oak_door", "oak_sign", "ladder", "stick")
        rests()
        asked = listOf(Material.OAK_FENCE to 1)
        ticks(3000)
        assertEquals(listOf("Nobody has taught the Sawmill what the colony needs: oak fences. You can teach recipes at the sign beside the door or at the Town Hall, under \"Sawmill: recipes\" or under \"Requests\"."), messages())
    }

    @Test
    fun `a new sawmill says once that it knows nothing, also when nobody wants anything`() {
        begin()
        ticks(3000)
        assertEquals(1, messages().size)
        assertEquals("the sawyer waits: no recipes have been taught yet", state)
        assertFalse(sawmill.calls(colony).single().stops)
        assertNull(hint(Material.GLASS))
    }

    @Test
    fun `there is room for ten at level 1, and then one has to be forgotten`() {
        val ten = SAWMILL.recipes.filter { it.product.key.key.endsWith("_planks") }.take(10).map { it.product.key.key }
        begin(*ten.toTypedArray())
        val hint = hint(Material.OAK_DOOR)!!
        assertTrue("no room" in hint.words, hint.words)
        hint.click!!(player)
        fun entry(name: String) = (0 until 54).first { plain(opened!!.inventory.getItem(it)!!.itemMeta.itemName()) == name }
        fun click(name: String) {
            opened!!.at(entry(name))!!(player)
            opened = opened!!.again()
        }
        val before = entry("Oak planks")
        // 51 of 52 on this page are other ones, so look for a slab that is there.
        click("Ladder")
        assertEquals(10, service.taughtIn(mill).size)
        assertTrue("no room for more" in messages().single())
        click("Oak planks")
        click("Ladder")
        assertEquals(ten.drop(1).map { "minecraft:$it" }.toSet() + "minecraft:ladder", service.taughtIn(mill))
        // Nothing has moved.
        assertEquals(before, entry("Oak planks"))
        untilStored("it is stored") { "minecraft:ladder" in storage.taught[mill.id].orEmpty() }
    }

    @Test
    fun `its page shows every recipe with what it takes, over several pages`() {
        begin("oak_planks")
        asked = listOf(Material.OAK_FENCE to 1)
        val entry = sawmill.menu(colony).single()
        assertTrue("Taught: 1 of 10 Needed, but not taught: oak fence" in lore(entry), lore(entry))
        entry.click!!(player)
        assertEquals(player.uniqueId, opened!!.colony.owner)
        val seen = mutableListOf<String>()
        fun texts() = (1 until opened!!.inventory.size).mapNotNull { opened!!.inventory.getItem(it) }.filter { !it.isEmpty }.map { item -> plain(item.itemMeta.itemName()) + ": " + item.itemMeta.lore()!!.joinToString(" ", transform = ::plain) }
        repeat(4) {
            seen += texts().filter { !it.startsWith("Page") }
            val arrow = (0 until opened!!.inventory.size).last { opened!!.inventory.getItem(it)?.type == Material.ARROW }
            val isLast = texts().any { text -> text.startsWith("Page") && text.substringBefore(':').split(' ').let { it[1] == it[3] } }
            assertEquals(if (isLast) "Click to go back to page 1" else "Click for the next one", texts().single { it.startsWith("Page") }.substringAfter(": "))
            opened!!.at(arrow)!!(player)
            opened = opened!!.again()
        }
        assertEquals(SAWMILL.recipes.size, seen.size)
        assertEquals(seen.size, seen.toSet().size)
        assertEquals("Oak fence: Makes 3 from 4 oak planks and 2 sticks Needed now Not taught. Click to teach it", seen[0])
        assertEquals("Oak planks: Makes 4 from 1 oak log, stripped oak log, oak wood or stripped oak wood Taught. Click to forget it", seen[1])
        assertTrue("Chest: Makes 1 from 8 planks of one kind Not taught. Click to teach it" in seen)
        assertNotNull(opened)
    }

    @Test
    fun `it learns by each step at its table, however many pieces come out of it, and not without a request`() {
        begin("chest", "stick")
        val learnt = Learnt(service, service.workerOf(mill)!!)
        inventoryOf(house).put(Material.OAK_PLANKS, 10)
        rests()
        learnt.assertIs(0.0)
        asked = listOf(Material.CHEST to 1)
        rests()
        assertEquals(1, all(Material.CHEST))
        learnt.assertIs(Act.PIECE_MADE.points)
        asked = listOf(Material.STICK to 4)
        rests()
        assertEquals(4, all(Material.STICK))
        learnt.assertIs(2 * Act.PIECE_MADE.points)
    }

    // ---- What is kept in store

    private fun keep(vararg list: Pair<Material, Int>) {
        storage.minimumStock[colony.id] = list.associate { (type, number) -> "minecraft:${type.item}" to number }
    }

    private fun keepNow(type: Material, number: Int) {
        service.keepInStore(colony, "minecraft:${type.item}", number) {}
    }

    /** All wood in sticks: nothing is lost or doubled. */
    private fun sticks() = 8 * all(Material.OAK_LOG) + 2 * all(Material.OAK_PLANKS) + all(Material.STICK)

    @Test
    fun `what is kept in store is made, and nothing else goes below its own number for it, all down to the logs`() {
        keep(Material.STICK to 16, Material.OAK_PLANKS to 20, Material.OAK_LOG to 8)
        begin("oak_planks", "stick")
        with(inventoryOf(house)) { put(Material.OAK_PLANKS, 24); put(Material.OAK_LOG, 10) }
        rests()
        assertEquals(listOf(16, 20, 9), listOf(Material.STICK, Material.OAK_PLANKS, Material.OAK_LOG).map(::all))
        // It stays like that.
        val before = atChests
        ticks(3000)
        assertEquals(before, atChests)
        // A few sticks less, and there are logs for some of them only.
        inventoryOf(house).removeItem(ItemStack.of(Material.STICK, 16))
        inventoryOf(mill).removeItem(ItemStack.of(Material.STICK, 16))
        rests()
        assertEquals(listOf(8, 20, 8), listOf(Material.STICK, Material.OAK_PLANKS, Material.OAK_LOG).map(::all))
        assertEquals(listOf("stick" to 8), shared.wanted.toMake(colony).filter { it.to?.id == house.id }.map { it.item to it.count })
    }

    @Test
    fun `what the store lacks calls nobody, and stands on the list behind all else`() {
        keep(Material.STICK to 16, Material.LADDER to 3)
        begin("ladder")
        asked = listOf(Material.OAK_FENCE to 2)
        ticks(600)
        assertEquals(listOf("oak_fence", "stick", "stick", "ladder"), shared.wanted.toMake(colony).map { it.item })
        assertEquals(listOf(false, true, true, true), shared.wanted.toMake(colony).map { it.isForStore })
        assertTrue(messages().none { "stick" in it })
        assertTrue(sawmill.callsOf(mill).none { "stick" in it.words })
        assertEquals(emptyList<String>(), shared.wanted.lackingIn(colony, house, 0).map { it.request.item })
        // Who looks at the list reads what he can do all the same.
        assertNotNull(shared.wanted.toMake(colony).first { it.item == "stick" }.let { sawmill.hintFor(colony, it) })
    }

    @Test
    fun `who needs something comes first, and may take what is kept in store`() {
        keep(Material.OAK_PLANKS to 64, Material.STICK to 64, Material.OAK_SLAB to 12)
        begin("oak_planks", "stick", "oak_stairs", "oak_slab")
        inventoryOf(house).put(Material.OAK_PLANKS, 13)
        ticks(400)
        assertEquals(13 to 0, all(Material.OAK_PLANKS) to all(Material.STICK))
        asked = listOf(Material.OAK_STAIRS to 8)
        rests()
        assertEquals(listOf(8, 1, 0, 0), listOf(Material.OAK_STAIRS, Material.OAK_PLANKS, Material.STICK, Material.OAK_SLAB).map(::all))
        // With more wood both are done, the stairs before the rest.
        asked = listOf(Material.OAK_STAIRS to 24)
        inventoryOf(house).put(Material.OAK_LOG, 64)
        until("the stairs are made") { all(Material.OAK_STAIRS) >= 24 }
        assertEquals(0 to 0, all(Material.STICK) to all(Material.OAK_SLAB))
        rests()
        assertEquals(listOf(24, 64, 12), listOf(Material.OAK_STAIRS, Material.STICK, Material.OAK_SLAB).map(::all))
        assertTrue(all(Material.OAK_PLANKS) in 64..67, "${all(Material.OAK_PLANKS)}")
    }

    @Test
    fun `an order of the builder comes before the store, and what he needs is not used up for it`() {
        keep(Material.STICK to 64)
        building("residence", 0, -30, BuildingState.UNDER_CONSTRUCTION)
        begin("stick", "oak_planks")
        val planks = shared.wanted.missing(colony).requests.filter { it.item == "oak_planks" && !it.isOfFeature }.sumOf { it.count }
        assertTrue(planks > 4)
        // The building is made of logs too, and these stay for it.
        val logs = shared.wanted.missing(colony).requests.filter { it.item == "oak_log" }.sumOf { it.count }
        inventoryOf(house).put(Material.OAK_LOG, logs + planks / 4)
        ticks(4000)
        assertEquals(0, all(Material.STICK))
        assertEquals(planks / 4 * 4, all(Material.OAK_PLANKS))
        inventoryOf(house).put(Material.OAK_LOG, 20)
        rests()
        assertEquals(64, all(Material.STICK))
        assertTrue(all(Material.OAK_PLANKS) >= planks)
    }

    @Test
    fun `the list can change while something is being made, and nothing is lost`() {
        keep(Material.STICK to 64)
        begin("stick")
        inventoryOf(house).put(Material.OAK_PLANKS, 40)
        until("it makes some") { all(Material.OAK_PLANKS) < 40 }
        ticks(200)
        keepNow(Material.STICK, 0)
        rests()
        val made = all(Material.STICK)
        assertTrue(made in 1..60, "$made")
        assertEquals(80, sticks())
        // Planks stay on the list now, so that no more sticks can be made.
        keepNow(Material.OAK_PLANKS, all(Material.OAK_PLANKS))
        keepNow(Material.STICK, 64)
        rests()
        assertEquals(made, all(Material.STICK))
        keepNow(Material.OAK_PLANKS, 0)
        rests()
        assertEquals(64, all(Material.STICK))
        assertEquals(80, sticks())
    }

    @Test
    fun `after a restart it goes on where it was`() {
        keep(Material.STICK to 32)
        begin("stick")
        inventoryOf(house).put(Material.OAK_PLANKS, 40)
        until("some are made") { all(Material.STICK) > 0 }
        rests()
        assertEquals(32, all(Material.STICK))
        ends()
        service.close()
        begin("stick")
        assertEquals(mapOf("minecraft:stick" to 32), service.minimumStockOf(colony))
        ticks(2000)
        assertEquals(32, all(Material.STICK))
        assertEquals(80, sticks())
    }

    @Test
    fun `a full Warehouse asks for nothing that finds no room, and one that is not loaded for nothing at all`() {
        keep(Material.STICK to 32, Material.OAK_PLANKS to 64)
        begin("stick")
        fun wanted() = shared.wanted.toMake(colony).filter { it.to?.id == house.id }.map { it.item to it.count }
        assertEquals(listOf("stick" to 32, "oak_planks" to 64), wanted())
        chestsOf(house).forEach { chest -> (0 until chest.size).forEach { chest.setItem(it, ItemStack.of(Material.STONE, 64)) } }
        assertEquals(emptyList<Pair<String, Int>>(), wanted())
        chestsOf(house).first().setItem(0, ItemStack.of(Material.OAK_PLANKS, 5))
        assertEquals(listOf("oak_planks" to 59), wanted())
        chestsOf(house).first().setItem(0, null)
        assertEquals(2, wanted().size)
        world.unloadChunk(house.corner.x shr 4, house.corner.z shr 4)
        assertEquals(emptyList<Pair<String, Int>>(), wanted())
    }

    @Test
    fun `two Warehouses count together, and an item that the game does not know is left out`() {
        val second = building(WAREHOUSE, -40, -20)
        storage.minimumStock[colony.id] = linkedMapOf("minecraft:no_such_thing" to 5, "minecraft:stick" to 30, "minecraft:iron_axe" to 2)
        begin("stick")
        inventoryOf(house).put(Material.STICK, 10)
        inventoryOf(second).put(Material.STICK, 12)
        fun wanted() = shared.wanted.toMake(colony).map { it.item to it.count }
        assertEquals(listOf("stick" to 8), wanted())
        // What lies ready in a hut comes there, but not what the builder needs first.
        inventoryOf(mill).put(Material.STICK, 3)
        assertEquals(listOf("stick" to 5), wanted())
        inventoryOf(hut).put(Material.STICK, 5)
        assertEquals(emptyList<Pair<String, Int>>(), wanted())
    }

    @Test
    fun `what is over is beyond the minimum stock and all that anybody waits for`() {
        keep(Material.OAK_PLANKS to 20)
        begin()
        inventoryOf(house).put(Material.OAK_PLANKS, 50)
        fun over() = shared.goods.over(world, mill, Material.OAK_PLANKS)
        fun given() = shared.goods.toUseUp(world, mill, Purpose.SURPLUS)!!.count("oak_planks")
        assertEquals(30 to 30, over() to given())
        inventoryOf(mill).put(Material.OAK_PLANKS, 4)
        assertEquals(34 to 34, over() to given())
        asked = listOf(Material.OAK_PLANKS to 11)
        // Who needs something for his work waits no longer than two minutes for who asked before him. This one always does.
        fun free() = shared.goods.free(world, mill, Material.OAK_PLANKS)
        assertEquals(43, free())
        repeat(30) {
            ticks(100)
            free()
        }
        assertEquals(54, free())
        assertEquals(23 to 23, over() to given())
    }

    @Test
    fun `nobody makes two things out of each other in a circle`() {
        others = listOf(object : TradeFeature(
            Trade(otherDesigns[2].first().name, otherJobs[2], "smithing_table", listOf(Recipe(Material.OAK_PLANKS, 1, listOf(Need(2, listOf(Material.STICK)))))), otherDesigns[2], Material.DIAMOND,
        ) {})
        val table = otherDesigns[2].first().parts.entries.first { it.value.block == "smithing_table" }
        val other = building(others[0].trade.type, 40, -40)
        world.getBlockAt(place(other.site.at(table.key))).type = Material.SMITHING_TABLE
        storage.lives[storage.colonists[1].id] = Life(otherJobs[2].id, other.id)
        storage.taught[other.id] = setOf("minecraft:oak_planks")
        keep(Material.OAK_PLANKS to 30, Material.STICK to 60)
        begin("stick")
        inventoryOf(house).put(Material.OAK_PLANKS, 40)
        rests()
        ticks(2000)
        val wood = { 2 * (all(Material.OAK_PLANKS) + chestsOf(other).sumOf { it.count(Material.OAK_PLANKS) }) + all(Material.STICK) + chestsOf(other).sumOf { it.count(Material.STICK) } }
        assertEquals(listOf(30, 20), listOf(Material.OAK_PLANKS, Material.STICK).map(::all))
        val before = atChests
        ticks(4000)
        assertEquals(before, atChests)
        assertEquals(80, wood())
    }

    @Test
    fun `while a Warehouse moves only the old place counts, and nothing is made twice`() {
        keep(Material.STICK to 16)
        val new = building(WAREHOUSE, -40, -20)
        storage.buildings[storage.buildings.indexOf(new)] = new.copy(replaces = house.id)
        begin("stick")
        inventoryOf(house).put(Material.STICK, 12)
        inventoryOf(house).put(Material.OAK_PLANKS, 20)
        inventoryOf(new).put(Material.STICK, 9)
        assertEquals(listOf("stick" to 4), shared.wanted.toMake(colony).map { it.item to it.count })
        rests()
        assertEquals(16, all(Material.STICK))
        // The new place has taken over, with all that lay at the old one.
        ends()
        service.close()
        storage.buildings.removeIf { it.id == house.id || it.id == new.id }
        storage.buildings += new
        inventoryOf(new).clear()
        inventoryOf(new).put(Material.STICK, 12)
        inventoryOf(new).put(Material.OAK_PLANKS, 20)
        begin("stick")
        inventoryOf(mill).clear()
        assertEquals(listOf("stick" to 4), shared.wanted.toMake(colony).map { it.item to it.count })
    }

    @Test
    fun `the stonemason too cuts first what somebody needs, and leaves the stone its number`() {
        val masonry = masonry("stone_bricks", "stone_stairs")
        keep(Material.STONE_BRICKS to 20, Material.STONE to 5)
        begin()
        fun here(type: Material) = all(type) + chestsOf(masonry).sumOf { it.count(type) }
        inventoryOf(house).put(Material.STONE, 15)
        asked = listOf(Material.STONE_STAIRS to 6)
        until("the first bricks are made", most = 20000) { here(Material.STONE_BRICKS) > 0 }
        assertEquals(6, here(Material.STONE_STAIRS))
        ticks(4000)
        assertEquals(listOf(6, 5), listOf(Material.STONE_STAIRS, Material.STONE).map(::here))
    }
}
