package graycolonycraft.smith

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Job
import graycolonycraft.building.Look
import graycolonycraft.building.Stores
import graycolonycraft.building.Tool
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.cook.COOKHOUSE
import graycolonycraft.cook.CookTest
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.food.item
import graycolonycraft.npc.Population
import graycolonycraft.placing.Clickable
import graycolonycraft.warehouse.WAREHOUSE
import graycolonycraft.warehouse.Warehouses
import java.time.Instant
import java.util.UUID
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Container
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

/** The smith from what is wanted to what lies in a chest. */
internal class SmithTest {
    private class FakeBody(start: Location) : Body {
        private var at = start.clone()
        override val location: Location get() = at.clone()
        override val walking get() = false
        override fun walkTo(place: Location, slowly: Boolean) {
            at = place.clone()
        }
        override fun putAt(place: Location) = walkTo(place)
        override fun workAt(block: Location) = Unit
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
    private lateinit var smithy: Running
    private lateinit var colony: Colony
    private lateinit var hut: Building
    private lateinit var house: Building
    private lateinit var forge: Building
    private val storage = MemoryStorage()
    /** What somebody at the Builder's Hut asks for, less what lies there. */
    private var asked: List<Pair<Material, Int>> = emptyList()

    /** Which tools somebody there has none of. */
    private var tools: List<Tool> = emptyList()

    /** What they may use. */
    private var toolLevel = 99
    private var opened: Clickable? = null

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
    }

    private fun building(type: String, x: Int, level: Int = 1) =
        Building(UUID.randomUUID(), colony.id, type, level, BlockPosition(world.key.toString(), x, 70, 10), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH.plusMillis(storage.buildings.size.toLong())).also { new ->
            storage.buildings += new
            for ((cell, part) in new.blueprint!!.parts.filterValues { it.block in setOf("chest", "barrel", "smithing_table") }) block(new.site.at(cell)).type = Material.matchMaterial(part.block)!!
        }

    private fun begin(vararg taught: String, level: Int = 1, cooks: Building? = null, builds: Building? = null) {
        forge = building(BLACKSMITHS_HUT.type, -10, level)
        val people = (1..2).map { Colonist(UUID.randomUUID(), colony.id, "Name$it", Instant.ofEpochMilli(it.toLong())) }
        storage.colonists += people
        storage.lives[people.first().id] = Life(Job.BLACKSMITH.id, forge.id)
        cooks?.let { storage.lives[people.last().id] = Life("cook", it.id) }
        builds?.let { storage.lives[people.last().id] = Life(Job.BUILDER.id, it.id) }
        storage.taught[forge.id] = taught.map { "minecraft:$it" }.toCollection(LinkedHashSet())
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        stores = Stores(service)
        runs()
    }

    /** As a start of the server does. What is in the chests and ovens is there already. */
    private fun runs() {
        var running = emptyList<Running>()
        val people = Population(plugin, service, { running.flatMap { it.activities } }) { _, _, place -> FakeBody(place) }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }, stores) { _, _, _ -> InstantBuilder }, stores, people, { running }) { _, menu -> opened = menu as Clickable }
        smithy = SmithFeature.start(shared)
        running = listOf(smithy, object : Running {
            override fun requests(colony: Colony) = asked.mapNotNull { (type, count) ->
                (count - inventoryOf(hut).count(type)).takeIf { it > 0 }?.let { Request(type.item, it, "somebody", hut) }
            } + tools.filter { kind -> inventoryOf(hut).contents.none { it != null && kind.all.isTagged(it.type) } }
                .map { Request("wooden_${it.name.lowercase()}", 1, "somebody", hut, it, level = toolLevel) }
        })
        stores.instead = Warehouses(server, service, stores, shared.goods::othersFor, shared.goods::bringsItself)::storeFor
        people.start()
    }

    private fun ends() {
        shared.running.forEach { it.close() }
        server.scheduler.cancelTasks(plugin)
    }

    @AfterEach
    fun stop() {
        try {
            if (::shared.isInitialized) ends()
            if (::service.isInitialized) service.close()
        } finally {
            MockBukkit.unmock()
        }
    }

    private fun block(at: BlockPosition) = world.getBlockAt(at.x, at.y, at.z)
    private fun chestsOf(building: Building): List<Inventory> = building.design!!.parts.filterValues { it.block == "chest" || it.block == "barrel" }.keys
        .map { (block(building.site.at(it)).getState(false) as Container).inventory }
    private fun inventoryOf(building: Building) = chestsOf(building).first()
    private fun Inventory.count(type: Material) = contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private fun Inventory.put(type: Material, count: Int) = assertTrue(addItem(*List(count) { ItemStack.of(type) }.toTypedArray()).isEmpty())
    private fun all(type: Material) = listOf(hut, house, forge).flatMap(::chestsOf).sumOf { it.count(type) }
    private fun ticks(count: Int) = server.scheduler.performTicks(count.toLong())
    private fun until(what: String, most: Int = 6000, isSo: () -> Boolean) {
        repeat(most / 2) { if (isSo()) return else ticks(2) }
        assertTrue(isSo(), "$what: $state, ${listOf(hut, house, forge).flatMap(::chestsOf).flatMap { it.contents.filterNotNull() }}")
    }

    /** It has nothing to do, for longer than any look takes. */
    private fun rests() {
        var still = 0
        until("it has nothing to do", most = 12000) {
            still = if ("waits" in state) still + 2 else 0
            still >= 300
        }
    }

    private val state get() = smithy.stateOf(forge)!!
    private val tables = arrayOf("iron_pickaxe", "stone_pickaxe", "diamond_pickaxe")

    private fun pickaxes() = listOf(Material.IRON_PICKAXE, Material.STONE_PICKAXE, Material.DIAMOND_PICKAXE).map(::all)

    @Test
    fun `a builder gets one also when another builder has his, and when the only other one is nearly broken`() {
        val second = building(Blueprints.BUILDERS_HUT.name, 35)
        begin("iron_pickaxe", builds = second)
        inventoryOf(second).put(Material.DIAMOND_PICKAXE, 1)
        inventoryOf(house).addItem(ItemStack.of(Material.STONE_PICKAXE).apply {
            editMeta { it.customName(net.kyori.adventure.text.Component.text("Old Friend")) }
            editMeta { (it as org.bukkit.inventory.meta.Damageable).damage = type.maxDurability - 1 }
        })
        inventoryOf(house).put(Material.IRON_INGOT, 9)
        inventoryOf(house).put(Material.STICK, 9)
        tools = listOf(Tool.PICKAXE)
        until("it is made") { all(Material.IRON_PICKAXE) == 1 }
        rests()
        assertEquals(1, all(Material.IRON_PICKAXE))
    }

    @Test
    fun `who has no pickaxe gets one of iron, and only one`() {
        with(inventoryOf(house)) { put(Material.IRON_INGOT, 9); put(Material.STICK, 9); put(Material.COBBLESTONE, 9); put(Material.DIAMOND, 9) }
        tools = listOf(Tool.PICKAXE)
        begin(*tables, level = 5)
        until("it is made") { all(Material.IRON_PICKAXE) == 1 }
        rests()
        assertEquals(listOf(1, 0, 0), pickaxes())
        assertEquals(listOf(6, 7, 9, 9), listOf(Material.IRON_INGOT, Material.STICK, Material.COBBLESTONE, Material.DIAMOND).map(::all))
    }

    @Test
    fun `it is of stone when iron is short, and nobody waits for more`() {
        with(inventoryOf(house)) { put(Material.IRON_INGOT, 2); put(Material.STICK, 9); put(Material.COBBLESTONE, 9); put(Material.DIAMOND, 9) }
        tools = listOf(Tool.PICKAXE)
        begin(*tables, level = 5)
        until("it is made") { all(Material.STONE_PICKAXE) == 1 }
        rests()
        assertEquals(listOf(0, 1, 0), pickaxes())
    }

    @Test
    fun `it is of diamond only when nothing else is there, from level 4 on`() {
        with(inventoryOf(house)) { put(Material.STICK, 9); put(Material.DIAMOND, 9) }
        tools = listOf(Tool.PICKAXE)
        begin(*tables, level = 4)
        until("it is made") { all(Material.DIAMOND_PICKAXE) == 1 }
        rests()
        assertEquals(6, all(Material.DIAMOND))
    }

    @Test
    fun `it is of stone for who may not use iron, although iron is there`() {
        with(inventoryOf(house)) { put(Material.IRON_INGOT, 9); put(Material.STICK, 9); put(Material.COBBLESTONE, 9); put(Material.DIAMOND, 9) }
        tools = listOf(Tool.PICKAXE)
        toolLevel = 7
        begin(*tables, level = 5)
        until("it is made") { all(Material.STONE_PICKAXE) == 1 }
        rests()
        assertEquals(listOf(0, 1, 0), pickaxes())
        assertEquals(9, all(Material.IRON_INGOT))
    }

    @Test
    fun `of armour it makes just the piece that is lacking, of iron and once, and none of what lies ready`() {
        with(inventoryOf(house)) { put(Material.IRON_INGOT, 30); put(Material.IRON_BOOTS, 1) }
        tools = listOf(Tool.HELMET, Tool.BOOTS)
        toolLevel = 8
        begin("iron_helmet", "iron_chestplate", "iron_leggings", "iron_boots")
        until("it is made") { all(Material.IRON_HELMET) == 1 }
        rests()
        assertEquals(listOf(1, 0, 0, 1, 25), listOf(Material.IRON_HELMET, Material.IRON_CHESTPLATE, Material.IRON_LEGGINGS, Material.IRON_BOOTS, Material.IRON_INGOT).map(::all))
    }

    @Test
    fun `it makes no armour for who may not wear iron, and a tool comes first`() {
        with(inventoryOf(house)) { put(Material.IRON_INGOT, 5); put(Material.STICK, 2) }
        tools = listOf(Tool.HELMET, Tool.PICKAXE)
        toolLevel = 8
        begin("iron_helmet", "iron_pickaxe")
        until("the tool is made") { all(Material.IRON_PICKAXE) == 1 }
        rests()
        assertEquals(0, all(Material.IRON_HELMET))
        toolLevel = 7
        inventoryOf(house).put(Material.IRON_INGOT, 9)
        ticks(1500)
        assertEquals(0 to 11, all(Material.IRON_HELMET) to all(Material.IRON_INGOT))
    }

    @Test
    fun `below level 4 the diamonds stay, and it asks for iron`() {
        with(inventoryOf(house)) { put(Material.STICK, 9); put(Material.DIAMOND, 9) }
        tools = listOf(Tool.PICKAXE)
        begin(*tables, level = 3)
        ticks(1500)
        assertEquals(listOf(0, 0, 0), pickaxes())
        assertEquals(listOf("iron_ingot" to 3), smithy.requests(colony).map { it.item to it.count })
    }

    @Test
    fun `who has only learnt diamond asks for none and nobody is told to teach it`() {
        inventoryOf(house).put(Material.STICK, 9)
        tools = listOf(Tool.PICKAXE)
        begin("diamond_pickaxe", level = 5)
        ticks(1500)
        assertEquals(emptyList<String>(), smithy.requests(colony).map { it.item })
        assertNull(smithy.hintFor(colony, Request("diamond_pickaxe", 1, "the owner", hut)))
    }

    @Test
    fun `nobody is told to teach what uses up diamonds`() {
        begin()
        assertNull(smithy.hintFor(colony, Request("diamond_pickaxe", 1, "the owner", hut)))
        assertNotNull(smithy.hintFor(colony, Request("lantern", 1, "the owner", hut)))
    }

    @Test
    fun `of the last iron a tool is made before a cauldron that was asked for first`() {
        with(inventoryOf(house)) { put(Material.IRON_INGOT, 7); put(Material.STICK, 2) }
        asked = listOf(Material.CAULDRON to 1)
        tools = listOf(Tool.PICKAXE)
        begin("iron_pickaxe", "cauldron")
        until("it is made") { all(Material.IRON_PICKAXE) == 1 }
        rests()
        assertEquals(listOf(4, 0), listOf(all(Material.IRON_INGOT), all(Material.CAULDRON)))
    }

    /** The owner sends who works there to the [other] building, as the page at the Town Hall does. With [swaps] the one from there comes instead. */
    private fun sendsAway(other: Building, swaps: Boolean) {
        val who = service.workerOf(forge)!!
        val there = if (swaps) service.workerOf(other)!! else null
        assertEquals(null, service.send(who, other, there) { leaving -> shared.running.forEach { it.handsOver(leaving) } })
        assertEquals(there, service.workerOf(forge))
    }

    private fun comesBack(other: Building) = assertEquals(null, service.send(service.workerOf(other)!!, forge, null) { leaving -> shared.running.forEach { it.handsOver(leaving) } })

    /** Three buckets are wanted and one is made. Then somebody else comes, or nobody for a while. */
    private fun sent(swaps: Boolean) {
        val cookhouse = building(COOKHOUSE, 40)
        val mill = building("sawmill", 60)
        inventoryOf(house).put(Material.IRON_INGOT, 12)
        asked = listOf(Material.BUCKET to 3)
        begin("bucket", cooks = cookhouse.takeIf { swaps })
        until("it has the iron") { all(Material.IRON_INGOT) == 3 }
        ticks(120)
        assertEquals(3 to 0, all(Material.IRON_INGOT) to all(Material.BUCKET))
        sendsAway(if (swaps) cookhouse else mill, swaps)
        if (!swaps) {
            ticks(4000)
            assertTrue("nobody works here" in state, state)
            val made = all(Material.BUCKET)
            assertTrue(made in 1..2, "$made")
            assertEquals(12 - 3 * made, all(Material.IRON_INGOT))
            comesBack(mill)
        }
        rests()
        assertEquals(3 to 3, all(Material.IRON_INGOT) to all(Material.BUCKET))
    }

    @Test
    fun `when another one takes its place in the middle, nothing is lost or made twice`() = sent(swaps = true)

    @Test
    fun `when nobody works there any more, what it had in its hands lies in a chest, and the next one makes only the rest`() = sent(swaps = false)

    @Test
    fun `the iron for a tool is not lost, and one tool is made, when another one takes its place before it is done`() {
        val cookhouse = building(COOKHOUSE, 40)
        with(inventoryOf(house)) { put(Material.IRON_INGOT, 6); put(Material.STICK, 4) }
        tools = listOf(Tool.PICKAXE)
        begin("iron_pickaxe", cooks = cookhouse)
        until("it has the iron and the sticks") { all(Material.IRON_INGOT) == 3 && all(Material.STICK) == 2 }
        assertEquals(0, all(Material.IRON_PICKAXE))
        sendsAway(cookhouse, swaps = true)
        rests()
        assertEquals(listOf(3, 2, 1), listOf(Material.IRON_INGOT, Material.STICK, Material.IRON_PICKAXE).map(::all))
    }

    @Test
    fun `a sword that it has made leaves its hut, and one with a name does not`() {
        begin("iron_sword")
        val sword = ItemStack.of(Material.IRON_SWORD)
        val named = sword.clone().apply { editMeta { it.displayName(net.kyori.adventure.text.Component.text("Old friend")) } }
        assertEquals(listOf(true, false), listOf(sword, named).map { shared.goods.isForWarehouse(forge, it) })
        assertFalse(smithy.givesTool(house, sword))
        assertFalse(smithy.givesTool(forge, named))
    }

    @Test
    fun `who lacks a tool that nobody has taught reads so, and a click teaches the one of iron`() {
        begin()
        val hint = smithy.hintFor(colony, Request("wooden_pickaxe", 1, "the Mine", hut, Tool.PICKAXE))
        assertNotNull(hint)
        assertTrue("iron pickaxe" in hint!!.words, hint.words)
        hint.click!!(player)
        ticks(20)
        assertEquals(listOf("minecraft:iron_pickaxe"), service.taughtIn(forge).toList())
    }

    @Test
    fun `the page says that a recipe uses up diamonds, and below level 4 a click teaches nothing`() {
        begin(level = 3)
        smithy.menu(colony).single().click!!(player)
        val slot = (0 until 54).first { opened!!.inventory.getItem(it)?.type == Material.DIAMOND_PICKAXE }
        val words = opened!!.inventory.getItem(slot)!!.itemMeta.lore()!!.joinToString(" ") { PlainTextComponentSerializer.plainText().serialize(it) }
        assertTrue("Uses up diamonds from the Warehouse and the huts From level 4 on" in words, words)
        opened!!.at(slot)!!(player)
        ticks(20)
        assertEquals(emptySet<String>(), service.taughtIn(forge).toSet())
    }

    @Test
    fun `what is kept in store comes after what somebody needs, and leaves the iron its number`() {
        storage.minimumStock[colony.id] = linkedMapOf("minecraft:iron_block" to 2, "minecraft:bucket" to 3, "minecraft:iron_ingot" to 10)
        inventoryOf(house).put(Material.IRON_INGOT, 15)
        begin("iron_block", "bucket", "cauldron")
        rests()
        // For a block there is not enough over: what is there waits for it.
        assertEquals(listOf(15, 0, 0), listOf(Material.IRON_INGOT, Material.IRON_BLOCK, Material.BUCKET).map(::all))
        asked = listOf(Material.CAULDRON to 1)
        rests()
        assertEquals(1 to 8, all(Material.CAULDRON) to all(Material.IRON_INGOT))
        inventoryOf(house).put(Material.IRON_INGOT, 29)
        rests()
        assertEquals(listOf(10, 2, 3), listOf(Material.IRON_INGOT, Material.IRON_BLOCK, Material.BUCKET).map(::all))
    }
}
