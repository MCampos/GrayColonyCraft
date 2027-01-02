package graycolonycraft.smelt

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Stores
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.cook.COOKHOUSE
import graycolonycraft.cook.CookTest
import graycolonycraft.cook.OvenMarks
import graycolonycraft.craft.Demand
import graycolonycraft.craft.StonemasonFeature
import graycolonycraft.feature.Activity
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.food.item
import graycolonycraft.npc.Population
import graycolonycraft.skill.Act
import graycolonycraft.skill.Learnt
import graycolonycraft.warehouse.WAREHOUSE
import graycolonycraft.warehouse.Warehouses
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Container
import org.bukkit.block.Furnace
import org.bukkit.inventory.Inventory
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
import java.time.Instant
import java.util.UUID

/** The smelter from what is wanted to what lies in a chest. The ovens burn here as those of the game do: a coal for eight things, ten seconds for each, five in a blast furnace. */
internal class SmelterTest {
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

    /** The night, for everybody. */
    private inner class Sleep : Activity {
        override val what = "sleeps"
        override val priority = 100
        override fun wants(who: Colonist, colony: Colony, world: World) = isNight
        override fun look(who: Colonist, body: Body?, world: World) = true
    }

    private lateinit var server: ServerMock
    private lateinit var world: CookTest.LiveWorld
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var stores: Stores
    private lateinit var shared: Shared
    private lateinit var smeltery: Running
    private lateinit var colony: Colony
    private lateinit var hut: Building
    private lateinit var house: Building
    private lateinit var cookhouse: Building
    private lateinit var forge: Building
    private val storage = MemoryStorage()
    private var isNight = false

    /** Nobody is near the Smeltery: its fires stand still. */
    private var isAway = false

    /** What somebody at the Builder's Hut asks for, less what lies there. */
    private var asked: List<Pair<Material, Int>> = emptyList()
    private var cookAsks = false

    /** How far each oven is with the thing that it smelts, in ticks. */
    private val done = HashMap<BlockPosition, Int>()

    /** What the ovens have burnt. */
    private val burnt = HashMap<Material, Int>()

    /** The most that burnt at the same time. */
    private var together = 0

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
        cookhouse = building(COOKHOUSE, 40)
    }

    private fun building(type: String, x: Int, level: Int = 1) =
        Building(UUID.randomUUID(), colony.id, type, level, BlockPosition(world.key.toString(), x, 70, 10), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH.plusMillis(storage.buildings.size.toLong())).also { new ->
            storage.buildings += new
            for ((cell, part) in new.blueprint!!.parts.filterValues { it.block in setOf("chest", "barrel", "furnace", "blast_furnace") }) block(new.site.at(cell)).type = Material.matchMaterial(part.block)!!
        }

    private fun begin(vararg taught: String, level: Int = 1, cooks: Building? = null) {
        forge = building(SMELTERY.type, -10, level)
        val people = (1..2).map { Colonist(UUID.randomUUID(), colony.id, "Name$it", Instant.ofEpochMilli(it.toLong())) }
        storage.colonists += people
        storage.lives[people.first().id] = Life("smelter", forge.id)
        cooks?.let { storage.lives[people.last().id] = Life("cook", it.id) }
        storage.taught[forge.id] = taught.map { "minecraft:$it" }.toCollection(LinkedHashSet())
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        stores = Stores(service)
        runs()
    }

    /** As a start of the server does. What is in the chests and ovens is there already. */
    private fun runs() {
        var running = emptyList<Running>()
        val people = Population(plugin, service, { running.flatMap { it.activities } }) { _, _, place -> FakeBody(place) }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }, stores) { _, _, _ -> InstantBuilder }, stores, people, { running }) { _, _ -> }
        smeltery = SmeltFeature.start(shared)
        running = listOf(smeltery, object : Running {
            override val activities = listOf(Sleep())
            override fun requests(colony: Colony) = asked.mapNotNull { (type, count) ->
                (count - inventoryOf(hut).count(type)).takeIf { it > 0 }?.let { Request(type.item, it, "somebody", hut) }
            } + if (cookAsks) listOf(Request("coal", 8, "the Cookhouse, to cook with", cookhouse)) else emptyList()
        })
        stores.instead = Warehouses(server, service, stores, shared.goods::othersFor, shared.goods::bringsItself)::storeFor
        people.start()
        server.scheduler.runTaskTimer(plugin, Runnable { burns() }, 1, 1)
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
            OvenMarks.trades -= SMELTS
            MockBukkit.unmock()
        }
    }

    private val ovens get() = forge.design!!.parts.filterValues { it.block == "furnace" || it.block == "blast_furnace" }.keys.map(forge.site::at)
    private fun oven(at: BlockPosition) = block(at).getState(false) as Furnace

    /** What the game does with the ovens in a tick. */
    private fun burns() {
        if (isAway) return
        var burning = 0
        for (at in ovens.filter { "FURNACE" in block(it).type.name }) {
            val oven = oven(at)
            val isBlast = block(at).type == Material.BLAST_FURNACE
            val raw = oven.inventory.smelting?.takeUnless { it.isEmpty }
            val fuel = oven.inventory.fuel?.takeUnless { it.isEmpty }
            if (oven.burnTime <= 0 && raw != null && fuel != null) {
                val ticks = fuel.type.asItemType()!!.burnDuration
                burnt.merge(fuel.type, 1, Int::plus)
                oven.burnTime = (if (isBlast) ticks / 2 else ticks).toShort()
                oven.inventory.fuel = if (fuel.type == Material.LAVA_BUCKET) ItemStack.of(Material.BUCKET) else if (fuel.amount > 1) fuel.asQuantity(fuel.amount - 1) else null
            }
            if (oven.burnTime <= 0) continue
            oven.burnTime = (oven.burnTime - 1).toShort()
            if (raw == null) continue
            burning++
            val ticks = (done[at] ?: 0) + 1
            done[at] = if (ticks < if (isBlast) 100 else 200) ticks else 0
            if (done[at] != 0) continue
            oven.inventory.result = ItemStack.of(SMELTS.makes.getValue(raw.type), 1 + (oven.inventory.result?.takeUnless { it.isEmpty }?.amount ?: 0))
            oven.inventory.smelting = if (raw.amount > 1) raw.asQuantity(raw.amount - 1) else null
        }
        together = maxOf(together, burning)
    }

    private fun block(at: BlockPosition) = world.getBlockAt(at.x, at.y, at.z)
    private fun chestsOf(building: Building): List<Inventory> = building.design!!.parts.filterValues { it.block == "chest" || it.block == "barrel" }.keys
        .map { (block(building.site.at(it)).getState(false) as Container).inventory }
    private fun inventoryOf(building: Building) = chestsOf(building).first()
    private fun Inventory.count(type: Material) = contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private fun Inventory.put(type: Material, count: Int) = assertTrue(addItem(*List(count) { ItemStack.of(type) }.toTypedArray()).isEmpty())
    private fun all(type: Material) = listOf(hut, house, cookhouse, forge).flatMap(::chestsOf).sumOf { it.count(type) }
    private fun inOvens(type: Material) = ovens.filter { "FURNACE" in block(it).type.name }.sumOf { oven(it).inventory.count(type) }
    private fun ticks(count: Int) = server.scheduler.performTicks(count.toLong())
    private fun until(what: String, most: Int = 6000, isSo: () -> Boolean) {
        repeat(most / 2) { if (isSo()) return else ticks(2) }
        assertTrue(isSo(), "$what: $state, ${listOf(hut, house, cookhouse, forge).flatMap(::chestsOf).flatMap { it.contents.filterNotNull() }}, ${ovens.map { at -> oven(at).inventory.contents.filterNotNull() }}")
    }

    /** It has nothing to do, for longer than any look takes. */
    private fun rests() {
        var still = 0
        until("it has nothing to do", most = 12000) {
            still = if ("waits" in state && "burn" !in state) still + 2 else 0
            still >= 300
        }
    }

    private val state get() = smeltery.stateOf(forge)!!
    private fun messages() = generateSequence { player.nextComponentMessage() }.map { PlainTextComponentSerializer.plainText().serialize(it) }.filter { "melter" in it }.toList()

    /** Nothing is lost and nothing made twice: [made] of [product] out of as much [raw], and [coal] burnt. */
    private fun adds(raw: Material, had: Int, product: Material, made: Int, coalHad: Int, coal: Int) {
        assertEquals(listOf(had - made, made, coalHad - coal), listOf(all(raw), all(product), all(Material.COAL)))
        assertEquals(0, ovens.sumOf { at -> oven(at).inventory.contents.filterNotNull().filterNot { it.isEmpty }.sumOf { it.amount } }, "in the ovens")
    }

    @Test
    fun `iron that somebody asks for is smelted, and nothing more, and the coal is counted`() {
        inventoryOf(house).put(Material.RAW_IRON, 20)
        inventoryOf(house).put(Material.COAL, 5)
        asked = listOf(Material.IRON_INGOT to 10)
        begin("iron_ingot")
        until("the iron is there", 4000) { all(Material.IRON_INGOT) == 10 }
        rests()
        adds(Material.RAW_IRON, 20, Material.IRON_INGOT, 10, 5, 2)
    }

    @Test
    fun `without a request nothing is smelted and no coal is asked for`() {
        inventoryOf(house).put(Material.RAW_IRON, 20)
        begin("iron_ingot")
        ticks(1200)
        assertEquals(20, all(Material.RAW_IRON))
        assertEquals(emptyList<String>(), smeltery.requests(colony).map { it.item })
    }

    /** Longer than a word holds by itself, in one oven and with the slowest rate. */
    @Test
    fun `its word does not end while an oven burns, so nobody else makes the same`() {
        inventoryOf(house).put(Material.COBBLESTONE, 40)
        inventoryOf(house).put(Material.COAL, 5)
        asked = listOf(Material.STONE to 16)
        begin("stone")
        until("it burns", 1200) { inOvens(Material.COBBLESTONE) == 16 }
        until("it is done", 3400) {
            assertTrue(shared.wanted.toMake(colony).none { it.item == "stone" }, "somebody has promised it: $state")
            inOvens(Material.COBBLESTONE) == 0
        }
        rests()
        adds(Material.COBBLESTONE, 40, Material.STONE, 16, 5, 2)
    }

    @Test
    fun `a night in the middle ends the word, and what is in the oven is fetched in the morning and not made again`() {
        inventoryOf(house).put(Material.COBBLESTONE, 40)
        inventoryOf(house).put(Material.COAL, 5)
        asked = listOf(Material.STONE to 16)
        begin("stone")
        until("it burns", 1200) { inOvens(Material.COBBLESTONE) == 16 }
        isNight = true
        ticks(6000)
        assertTrue("sleeps" in state, state)
        assertEquals(16, inOvens(Material.STONE))
        isNight = false
        rests()
        adds(Material.COBBLESTONE, 40, Material.STONE, 16, 5, 2)
    }

    @Test
    fun `while nobody is near the fire stands still, and afterwards all of it is fetched`() {
        inventoryOf(house).put(Material.RAW_IRON, 20)
        inventoryOf(house).put(Material.COAL, 5)
        asked = listOf(Material.IRON_INGOT to 8)
        begin("iron_ingot")
        until("it burns", 1200) { inOvens(Material.IRON_INGOT) == 2 }
        val chunks = ovens.map { it.x shr 4 to (it.z shr 4) }.distinct()
        isAway = true
        chunks.forEach { (x, z) -> world.unloadChunk(x, z) }
        ticks(4000)
        assertTrue("waits" in state, state)
        chunks.forEach { (x, z) -> world.loadChunk(x, z) }
        isAway = false
        rests()
        adds(Material.RAW_IRON, 20, Material.IRON_INGOT, 8, 5, 1)
    }

    @Test
    fun `after a stop in the middle all that was in the ovens and in its hands is there, and only the rest is made`() {
        inventoryOf(house).put(Material.RAW_IRON, 20)
        inventoryOf(house).put(Material.COAL, 5)
        asked = listOf(Material.IRON_INGOT to 8)
        begin("iron_ingot")
        until("it burns", 1200) { inOvens(Material.IRON_INGOT) == 3 }
        ends()
        runs()
        rests()
        adds(Material.RAW_IRON, 20, Material.IRON_INGOT, 8, 5, 1)
    }

    @Test
    fun `an order that is given up while it burns leaves nothing in the oven`() {
        inventoryOf(house).put(Material.RAW_IRON, 20)
        inventoryOf(house).put(Material.COAL, 5)
        asked = listOf(Material.IRON_INGOT to 8)
        begin("iron_ingot")
        until("it burns", 1200) { inOvens(Material.IRON_INGOT) == 3 }
        asked = emptyList()
        rests()
        adds(Material.RAW_IRON, 20, Material.IRON_INGOT, 8, 5, 1)
    }

    @Test
    fun `while something from before a stop still burns it gives its word for nothing else`() {
        inventoryOf(house).put(Material.RAW_IRON, 8)
        inventoryOf(house).put(Material.COBBLESTONE, 40)
        inventoryOf(house).put(Material.COAL, 5)
        asked = listOf(Material.IRON_INGOT to 8)
        // With an oven that is free all the time.
        begin("iron_ingot", "stone", level = 3)
        assertTrue(ovens.size > 1)
        until("it burns", 1200) { inOvens(Material.IRON_INGOT) == 1 }
        ends()
        asked = listOf(Material.STONE to 8)
        runs()
        until("the iron is done", 2000) {
            assertEquals(40, all(Material.COBBLESTONE), state)
            inOvens(Material.RAW_IRON) == 0
        }
        until("then the stone is made", 4000) { all(Material.STONE) == 8 }
    }

    @Test
    fun `what one oven makes already is not made in the next one too, when less is wanted meanwhile`() {
        inventoryOf(house).put(Material.COBBLESTONE, 40)
        inventoryOf(house).put(Material.COAL, 5)
        asked = listOf(Material.STONE to 16)
        begin("stone", level = 3)
        until("the first one is full", 1200) { inOvens(Material.COBBLESTONE) == 8 }
        asked = listOf(Material.STONE to 8)
        rests()
        adds(Material.COBBLESTONE, 40, Material.STONE, 8, 5, 1)
    }

    @Test
    fun `its word does not end while it waits for its turn for minutes with everything in its hands`() {
        inventoryOf(house).put(Material.RAW_IRON, 8)
        inventoryOf(house).put(Material.COAL, 1)
        asked = listOf(Material.IRON_INGOT to 8)
        begin("iron_ingot")
        until("it goes to the oven", 1200) { "fills an oven" in state }
        val demand = Demand.of(shared)
        repeat(2700) {
            for (one in 0 until 2700) demand.turn(colony, one)
            ticks(1)
            if (it % 50 == 0) assertEquals(8, shared.wanted.missing(colony).made.sumOf { (request, _) -> request.count }, "after $it: $state")
        }
        until("the iron is there", 5000) { all(Material.IRON_INGOT) == 8 }
    }

    @Test
    fun `while it fetches the coal, the iron for it stays in its hut`() {
        begin("iron_ingot")
        inventoryOf(forge).put(Material.RAW_IRON, 8)
        inventoryOf(house).put(Material.COAL, 1)
        asked = listOf(Material.IRON_INGOT to 6)
        until("six are spoken for", 1200) { smeltery.keeps(forge, Material.RAW_IRON) == 6 }
        assertTrue(SMELTS in OvenMarks.trades)
    }

    @Test
    fun `a task is shared out over all ovens that can take it`() {
        inventoryOf(house).put(Material.RAW_IRON, 20)
        inventoryOf(house).put(Material.COAL, 5)
        asked = listOf(Material.IRON_INGOT to 16)
        begin("iron_ingot", level = 3)
        rests()
        assertEquals(2, together)
        adds(Material.RAW_IRON, 20, Material.IRON_INGOT, 16, 5, 2)
    }

    @Test
    fun `the last coal is left to the cook while he asks, and the owner is not told to bring some for the smelter`() {
        inventoryOf(house).put(Material.RAW_IRON, 8)
        inventoryOf(house).put(Material.COAL, 1)
        cookAsks = true
        asked = listOf(Material.IRON_INGOT to 8)
        begin("iron_ingot")
        ticks(1500)
        assertEquals(listOf(1, 0), listOf(all(Material.COAL), all(Material.IRON_INGOT)))
        assertEquals(0, smeltery.requests(colony).count { it.item == "coal" })
        cookAsks = false
        until("the iron is there", 5000) { all(Material.IRON_INGOT) == 8 }
    }

    @Test
    fun `for a minute after the cook has asked last the coal stays for him`() {
        inventoryOf(house).put(Material.RAW_IRON, 8)
        cookAsks = true
        begin("iron_ingot")
        ticks(100)
        inventoryOf(house).put(Material.COAL, 1)
        cookAsks = false
        asked = listOf(Material.IRON_INGOT to 8)
        ticks(1000)
        assertEquals(1, inventoryOf(house).count(Material.COAL), state)
        until("the iron is there", 5000) { all(Material.IRON_INGOT) == 8 }
    }

    @Test
    fun `coal that is in its hands already goes home when the cook begins to ask`() {
        inventoryOf(house).put(Material.RAW_IRON, 8)
        inventoryOf(house).put(Material.COAL, 1)
        asked = listOf(Material.IRON_INGOT to 8)
        begin("iron_ingot")
        until("it has the coal", 1200) { all(Material.COAL) == 0 }
        assertEquals(0, inOvens(Material.COAL) + inOvens(Material.RAW_IRON))
        cookAsks = true
        ticks(1500)
        assertEquals(listOf(1, 8, 0), listOf(all(Material.COAL), all(Material.RAW_IRON), all(Material.IRON_INGOT)), state)
        assertEquals(0, smeltery.keeps(forge, Material.COAL))
        cookAsks = false
        until("the iron is there", 5000) { all(Material.IRON_INGOT) == 8 }
    }

    @Test
    fun `nor does it light a cold oven again with coal in its hands when the cook begins to ask`() {
        takesCoalOut(5)
        until("it has fetched more", 3000) { all(Material.COAL) < 3 }
        cookAsks = true
        ticks(1500)
        assertEquals(listOf(3, 8, 8), listOf(all(Material.COAL), all(Material.RAW_IRON), all(Material.IRON_INGOT)), state)
        assertEquals(0, inOvens(Material.RAW_IRON))
    }

    /** One of [fuel] is left in this one of two empty ovens of the smelter, and there is no other in the colony. */
    private fun leavesInOven(fuel: Material, which: Int = 0) {
        inventoryOf(house).put(Material.RAW_IRON, 8)
        inventoryOf(house).put(Material.OAK_LOG, 8)
        begin("iron_ingot", "charcoal", level = 2)
        oven(ovens[which]).run {
            persistentDataContainer.set(SMELTS.mark, org.bukkit.persistence.PersistentDataType.STRING, "")
            inventory.fuel = ItemStack.of(fuel)
        }
    }

    @Test
    fun `the only coal of the colony is burnt when it lies in an oven of the smelter`() = burnsWhatLiesIn(0)

    @Test
    fun `also when it lies in the other oven`() = burnsWhatLiesIn(1)

    private fun burnsWhatLiesIn(which: Int) {
        leavesInOven(Material.COAL, which)
        asked = listOf(Material.IRON_INGOT to 8)
        until("the iron is there", 5000) { all(Material.IRON_INGOT) == 8 }
        assertEquals(0, inOvens(Material.COAL))
        assertEquals(0, messages().count { "nothing to burn" in it })
    }

    @Test
    fun `coal in an oven stays there when the cook begins to ask while the smelter is on its way to it`() {
        leavesInOven(Material.COAL)
        asked = listOf(Material.IRON_INGOT to 8)
        until("it has the raw iron", 1200) { all(Material.RAW_IRON) == 0 }
        assertEquals(0, inOvens(Material.RAW_IRON))
        cookAsks = true
        ticks(1500)
        assertEquals(listOf(8, 1), listOf(all(Material.RAW_IRON), inOvens(Material.COAL)), state)
    }

    @Test
    fun `but not while the cook asks, and charcoal in it not for charcoal`() {
        leavesInOven(Material.CHARCOAL)
        asked = listOf(Material.CHARCOAL to 8)
        ticks(1500)
        assertEquals(listOf(8, 0, 1), listOf(all(Material.OAK_LOG), all(Material.CHARCOAL), inOvens(Material.CHARCOAL)), state)
        cookAsks = true
        asked = listOf(Material.IRON_INGOT to 8)
        ticks(1500)
        assertEquals(listOf(8, 0, 1), listOf(all(Material.RAW_IRON), all(Material.IRON_INGOT), inOvens(Material.CHARCOAL)), state)
        cookAsks = false
        until("the iron is there", 5000) { all(Material.IRON_INGOT) == 8 }
    }

    @Test
    fun `charcoal that is there does not burn for more charcoal`() {
        inventoryOf(house).put(Material.OAK_LOG, 30)
        inventoryOf(house).put(Material.CHARCOAL, 3)
        asked = listOf(Material.CHARCOAL to 19)
        begin("charcoal")
        until("it says why", 1200) { "nothing to burn" in state }
        ticks(1500)
        assertEquals(listOf(30, 3), listOf(all(Material.OAK_LOG), all(Material.CHARCOAL)))
    }

    @Test
    fun `charcoal that it has just made does not burn for the rest of the order`() {
        inventoryOf(house).put(Material.OAK_LOG, 16)
        inventoryOf(house).put(Material.COAL, 1)
        asked = listOf(Material.CHARCOAL to 16)
        begin("charcoal")
        until("what the coal does is made", 5000) { all(Material.CHARCOAL) == 8 }
        ticks(3000)
        assertEquals(listOf(8, 8, 0), listOf(all(Material.OAK_LOG), all(Material.CHARCOAL), all(Material.COAL)), state)
    }

    @Test
    fun `without coal it asks for some, and says it once`() {
        inventoryOf(house).put(Material.RAW_IRON, 8)
        asked = listOf(Material.IRON_INGOT to 8)
        begin("iron_ingot")
        ticks(1500)
        assertEquals(listOf("coal" to 8), smeltery.requests(colony).map { it.item to it.count })
        assertEquals(1, messages().count { "nothing to burn" in it })
        assertEquals(8, inventoryOf(house).count(Material.RAW_IRON), "it fetches nothing that it cannot smelt")
        inventoryOf(house).put(Material.CHARCOAL, 1)
        until("the iron is there", 5000) { all(Material.IRON_INGOT) == 8 }
        rests()
        assertEquals(0, smeltery.requests(colony).size)
        assertEquals(0, all(Material.CHARCOAL))
    }

    @Test
    fun `charcoal is made with coal only, and what it holds is not burnt`() {
        inventoryOf(house).put(Material.OAK_LOG, 30)
        inventoryOf(house).put(Material.COAL, 3)
        asked = listOf(Material.CHARCOAL to 16)
        begin("charcoal")
        rests()
        adds(Material.OAK_LOG, 30, Material.CHARCOAL, 16, 3, 2)
    }

    /** Two coal go in for sixteen, and the second one is taken out again. */
    private fun takesCoalOut(coal: Int) {
        inventoryOf(house).put(Material.RAW_IRON, 16)
        inventoryOf(house).put(Material.COAL, coal)
        asked = listOf(Material.IRON_INGOT to 16)
        begin("iron_ingot")
        until("it burns", 1200) { inOvens(Material.IRON_INGOT) == 1 }
        assertEquals(1, inOvens(Material.COAL))
        oven(ovens.single()).inventory.fuel = null
    }

    @Test
    fun `when somebody takes the coal out of an oven it lights it again`() {
        takesCoalOut(5)
        until("all is made", 6000) { all(Material.IRON_INGOT) == 16 }
        rests()
        adds(Material.RAW_IRON, 16, Material.IRON_INGOT, 16, 5, 3)
    }

    @Test
    fun `without more coal it brings the rest home as it is, and does not say meanwhile that nobody wants it`() {
        takesCoalOut(2)
        until("the rest is at home", 6000) { all(Material.IRON_INGOT) + all(Material.RAW_IRON) == 16 }
        until("it says why", 400) { "nothing to burn" in state }
        repeat(1000) {
            ticks(2)
            assertFalse("nobody needs anything" in state, state)
        }
        adds(Material.RAW_IRON, 16, Material.IRON_INGOT, 8, 2, 2)
    }

    @Test
    fun `what somebody takes out of an oven is told once, and nothing new goes into that one`() {
        inventoryOf(house).put(Material.RAW_IRON, 20)
        inventoryOf(house).put(Material.COAL, 5)
        asked = listOf(Material.IRON_INGOT to 8)
        begin("iron_ingot")
        until("it burns", 1200) { inOvens(Material.IRON_INGOT) == 3 }
        messages()
        oven(ovens.single()).inventory.result = null
        ticks(60)
        assertEquals(1, messages().count { "has taken 3 iron ingot" in it })
        // And one more.
        until("the next is done", 400) { inOvens(Material.IRON_INGOT) == 1 }
        oven(ovens.single()).inventory.result = null
        ticks(4000)
        assertEquals(0, messages().count { "has taken" in it })
        assertEquals(listOf(12, 4), listOf(all(Material.RAW_IRON), all(Material.IRON_INGOT)))
        until("it goes on after ten minutes", 14000) { all(Material.IRON_INGOT) == 8 }
    }

    @Test
    fun `without its furnace it says so, and goes on when there is one again`() {
        inventoryOf(house).put(Material.RAW_IRON, 8)
        inventoryOf(house).put(Material.COAL, 5)
        asked = listOf(Material.IRON_INGOT to 8)
        begin("iron_ingot")
        block(ovens.single()).type = Material.AIR
        until("it says so", 600) { "are gone" in state }
        repeat(1000) {
            ticks(2)
            assertFalse("nobody needs anything" in state, state)
        }
        assertEquals(8, all(Material.RAW_IRON))
        block(ovens.single()).type = Material.FURNACE
        until("the iron is there", 5000) { all(Material.IRON_INGOT) == 8 }
    }

    @Test
    fun `glass panes come from the ovens by way of glass, and by hand`() {
        inventoryOf(house).put(Material.SAND, 10)
        inventoryOf(house).put(Material.COAL, 5)
        asked = listOf(Material.GLASS_PANE to 16)
        begin("glass", "glass_pane")
        until("the panes are there", 9000) { all(Material.GLASS_PANE) == 16 }
        rests()
        assertEquals(listOf(4, 0, 4), listOf(all(Material.SAND), all(Material.GLASS), all(Material.COAL)))
    }

    @Test
    fun `once the Smeltery stands, the stonemason does not say any more that nobody can make stone`() {
        fun again() {
            ends()
            service.close()
            service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
            runs()
        }
        fun hintOf(running: Running) = running.hintFor(colony, Request("stone", 4, "somebody", hut))
        begin("glass")
        storage.buildings -= forge
        again()
        assertEquals("Nobody in the colony can make stone yet: it is made in an oven, and there is no Smeltery. Bring some.", hintOf(StonemasonFeature.start(shared))?.words)
        assertEquals(null, hintOf(smeltery))
        storage.buildings += forge
        again()
        assertEquals(null, hintOf(StonemasonFeature.start(shared)))
        assertEquals("Nobody has taught the Smeltery to make stone. Click to teach it.", hintOf(smeltery)?.words)
    }

    /** The owner sends who works there to the [other] building, as the page at the Town Hall does. With [swaps] the one from there comes instead. */
    private fun sendsAway(other: Building, swaps: Boolean) {
        val who = service.workerOf(forge)!!
        val there = if (swaps) service.workerOf(other)!! else null
        assertEquals(null, service.send(who, other, there) { leaving -> shared.running.forEach { it.handsOver(leaving) } })
        assertEquals(there, service.workerOf(forge))
    }

    private fun comesBack(other: Building) = assertEquals(null, service.send(service.workerOf(other)!!, forge, null) { leaving -> shared.running.forEach { it.handsOver(leaving) } })

    /** Sixteen are wanted. Somebody else comes, or nobody, as soon as [isTime]. */
    private fun sent(swaps: Boolean, isTime: () -> Boolean) {
        val mill = building("sawmill", 60)
        inventoryOf(house).put(Material.RAW_IRON, 20)
        inventoryOf(house).put(Material.COAL, 5)
        asked = listOf(Material.IRON_INGOT to 16)
        begin("iron_ingot", cooks = cookhouse.takeIf { swaps })
        until("it is time", 1200, isTime)
        sendsAway(if (swaps) cookhouse else mill, swaps)
        if (!swaps) {
            ticks(4000)
            assertTrue("nobody works here" in state, state)
            // All of it lies in a chest or in an oven.
            fun there(type: Material) = all(type) + inOvens(type)
            assertEquals(20, there(Material.RAW_IRON) + there(Material.IRON_INGOT))
            assertEquals(5 - (inOvens(Material.IRON_INGOT) + 7) / 8, there(Material.COAL))
            comesBack(mill)
        }
        rests()
        adds(Material.RAW_IRON, 20, Material.IRON_INGOT, 16, 5, 2)
    }

    private val isInHands get() = all(Material.RAW_IRON) == 4 && inOvens(Material.RAW_IRON) == 0

    @Test
    fun `when another one takes its place while an oven burns, nothing is lost or made twice`() = sent(swaps = true) { inOvens(Material.IRON_INGOT) == 3 }

    @Test
    fun `nor when it has everything in its hands`() = sent(swaps = true) { isInHands }

    @Test
    fun `when nobody works there any more, what is in the oven waits in it and is fetched by the next one`() = sent(swaps = false) { inOvens(Material.IRON_INGOT) == 3 }

    @Test
    fun `when nobody works there any more, what was in its hands lies in a chest`() = sent(swaps = false) { isInHands }

    @Test
    fun `eight coal stay with it, and none while the cook asks`() {
        begin("iron_ingot")
        ticks(100)
        assertEquals(LastCoal.AT_HAND, smeltery.keeps(forge, Material.COAL))
        cookAsks = true
        ticks(100)
        assertEquals(0, smeltery.keeps(forge, Material.COAL))
        assertFalse(smeltery.keeps(cookhouse, Material.COAL) > 0)
    }

    @Test
    fun `it learns by each piece that it takes out, and not by what it puts in`() {
        inventoryOf(house).put(Material.RAW_IRON, 10)
        inventoryOf(house).put(Material.COAL, 5)
        asked = listOf(Material.IRON_INGOT to 10)
        begin("iron_ingot")
        val learnt = Learnt(service, service.workerOf(forge)!!)
        until("it burns", 1200) { inOvens(Material.RAW_IRON) > 0 }
        learnt.assertIs(0.0)
        until("the iron is there", 4000) { all(Material.IRON_INGOT) == 10 }
        learnt.assertIs(10 * Act.PIECE_SMELTED.points)
    }

    @Test
    fun `what is kept in store is smelted after what somebody needs, and the coal keeps its number`() {
        storage.minimumStock[colony.id] = linkedMapOf("minecraft:glass" to 8, "minecraft:coal" to 5)
        with(inventoryOf(house)) { put(Material.SAND, 20); put(Material.RAW_IRON, 8); put(Material.COAL, 5) }
        begin("glass", "iron_ingot")
        ticks(3000)
        assertEquals(0 to 5, all(Material.GLASS) to all(Material.COAL))
        // Nobody is asked for coal, and nobody is told.
        assertEquals(emptyList<String>(), smeltery.requests(colony).map { it.item })
        assertEquals(emptyList<String>(), messages())
        asked = listOf(Material.IRON_INGOT to 8)
        until("the iron is there", 4000) { all(Material.IRON_INGOT) == 8 }
        assertEquals(0 to 4, all(Material.GLASS) to all(Material.COAL))
        inventoryOf(house).put(Material.COAL, 2)
        until("the glass is there", 6000) { all(Material.GLASS) == 8 }
        rests()
        assertEquals(listOf(8, 12, 5), listOf(Material.GLASS, Material.SAND, Material.COAL).map(::all))
    }
}
