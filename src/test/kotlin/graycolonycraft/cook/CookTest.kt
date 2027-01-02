package graycolonycraft.cook

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.Cell
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Rooms
import graycolonycraft.building.Stores
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.feature.NOBODY
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.food.FOODS
import graycolonycraft.food.FoodFeature
import graycolonycraft.fuel.Fuel
import graycolonycraft.food.bitesFor
import graycolonycraft.food.pantriesOf
import graycolonycraft.npc.Population
import graycolonycraft.skill.Act
import graycolonycraft.skill.Learnt
import graycolonycraft.warehouse.WarehouseFeature
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.block.Container
import org.bukkit.block.Furnace
import org.bukkit.event.Event
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryAction
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.InventoryMoveItemEvent
import org.bukkit.event.player.PlayerRecipeBookClickEvent
import org.bukkit.inventory.FurnaceInventory
import org.bukkit.inventory.FurnaceRecipe
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.block.BlockMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.Coordinate
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID

/**
 * A colony of four with a Builder's Hut and a Cookhouse of level 1, of which only the furnaces, the barrel and the table stand. The bodies are
 * fakes that are at once where they are sent. No fire burns in this world: [burn] does what the game would do.
 */
internal class CookTest {
    private inner class FakeBody(start: Location) : Body {
        var at: Location = start.clone()
        override val location: Location get() = if (isHeldUp) Location(world, 40.5, 70.0, -40.5) else at.clone()
        override val walking get() = false
        override fun walkTo(place: Location, slowly: Boolean) {
            if (!isHeldUp) at = place.clone()
        }
        override fun putAt(place: Location) = walkTo(place)
        override fun workAt(block: Location) = Unit
        override fun hold(item: ItemStack?) {
            if (item != null && item.type in FOODS) eatenAt += at
        }
        override fun rename(name: String) = Unit
        override fun remove() = Unit
    }

    /** Its blocks give their state without a copy when they are asked for that, as the server does. Those of the mock always give a copy. */
    internal class LiveWorld : WorldMock(Material.GRASS_BLOCK, 4) {
        private val live = HashMap<Coordinate, BlockMock>()

        /** The mock has none, and a test that asks for it is left out without a word. */
        override fun save(flush: Boolean) = Unit

        override fun getBlockAt(coordinate: Coordinate): BlockMock = live.getOrPut(coordinate) {
            val made = super.getBlockAt(coordinate)
            object : BlockMock(made.type, made.location) {
                override fun getState(useSnapshot: Boolean) = if (useSnapshot) super.getState(true) else super.getState()
            }
        }
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var stores: Stores
    private lateinit var shared: Shared
    private lateinit var cookhouse: Running
    private lateinit var colony: Colony
    private lateinit var hut: Building
    private lateinit var kitchen: Building
    private val storage = MemoryStorage()
    private var needs = emptyList<Request>()
    private val eatenAt = mutableListOf<Location>()

    /** Everybody is far from everything, and gets no nearer. */
    private var isHeldUp = false

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        world = LiveWorld()
        server.addWorld(world)
        for (x in -4..4) for (z in -4..4) world.loadChunk(x, z)
        for (x in -50..50) for (z in -50..50) world.getBlockAt(x, 69, z).type = Material.STONE
        player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 0.5)
        colony = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", BlockPosition(world.key.toString(), 0, 70, 0), 1, Instant.EPOCH)
        hut = building(Blueprints.BUILDERS_HUT.name, 20)
        kitchen = building(COOKHOUSE, -20)
        storage.stored += colony
        storage.buildings += listOf(hut, kitchen)
        val people = (1..4).map { Colonist(UUID.randomUUID(), colony.id, "Name$it", Instant.ofEpochMilli(it.toLong())) }
        storage.colonists += people
        storage.lives[people.first().id] = Life("cook", kitchen.id)
        begin()
        world.getBlockAt(place(stores.chestOf(hut)!!)).type = Material.CHEST
    }

    private fun place(at: BlockPosition) = Location(world, at.x.toDouble(), at.y.toDouble(), at.z.toDouble())

    private fun building(type: String, x: Int, level: Int = 1, state: BuildingState = BuildingState.FINISHED) =
        Building(UUID.randomUUID(), colony.id, type, level, BlockPosition(world.key.toString(), x, 70, 10), Look.SOUTH, state, Instant.EPOCH)

    /** Another Cookhouse, with a cook of its own unless [who] is null. */
    private fun secondKitchen(x: Int, who: Int? = 1): Building = building(COOKHOUSE, x).also { new ->
        for ((cell, part) in new.design!!.parts.filterValues { it.block in setOf("furnace", "smoker", "barrel", "crafting_table") }) {
            world.getBlockAt(place(new.site.at(cell))).type = Material.matchMaterial(part.block)!!
        }
        reload {
            storage.buildings += new
            who?.let { storage.lives[storage.colonists[it].id] = Life("cook", new.id) }
        }
    }

    private fun begin() {
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        stores = Stores(service)
        var running = emptyList<Running>()
        val people = Population(plugin, service, { running.flatMap { it.activities } }) { _, _, place -> FakeBody(place) }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }, stores) { _, _, _ -> InstantBuilder }, stores, people, { running }, { _, _ -> })
        val parts = kitchen.design!!.parts.filterValues { it.block in setOf("furnace", "smoker", "barrel", "crafting_table") }
        for ((cell, part) in parts) {
            val block = world.getBlockAt(place(kitchen.site.at(cell)))
            val type = Material.matchMaterial(part.block)!!
            if (block.type != type) block.type = type
        }
        cookhouse = CookFeature.start(shared)
        running = listOf(FoodFeature.start(shared)!!, cookhouse, WarehouseFeature.start(shared), object : Running {
            override fun requests(colony: Colony) = needs
        })
        stores.instead = { building, own -> running.fold(own) { store, one -> one.storeFor(building, store) } }
        people.start()
    }

    @AfterEach
    fun stop() {
        try {
            cookhouse.close()
            service.close()
        } finally {
            MockBukkit.unmock()
        }
    }

    private fun containers(building: Building) = stores.containersOf(world, building).map { inventory(it.chest) }
    private fun inventory(at: BlockPosition): Inventory = (world.getBlockAt(place(at)).getState(false) as Container).inventory
    private val chest get() = inventory(stores.chestOf(hut)!!)
    private val barrel get() = containers(kitchen).first()
    private val ovenPlaces get() = kitchen.design!!.parts.filterValues { it.block == "furnace" || it.block == "smoker" }.keys.map(kitchen.site::at)
    private val ovens: List<FurnaceInventory> get() = ovenPlaces.map { inventory(it) as FurnaceInventory }
    private fun Inventory.count(type: Material) = contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private fun Inventory.put(type: Material, count: Int) = repeat(count) { assertTrue(addItem(ItemStack.of(type)).isEmpty()) }
    private fun ticks(count: Long) = server.scheduler.performTicks(count)
    private val state get() = cookhouse.stateOf(kitchen)
    private val people get() = service.colonistsOf(colony)
    private fun messages() =
        generateSequence { player.nextComponentMessage() }.map { PlainTextComponentSerializer.plainText().serialize(it) }.filter { "cook" in it }.toList()

    /** One fuel for eight pieces, as coal. */
    private fun burn() = ovens.forEach { oven ->
        val raw = oven.smelting?.takeUnless { it.isEmpty } ?: return@forEach
        val fuel = oven.fuel?.takeUnless { it.isEmpty } ?: return@forEach
        val done = minOf(raw.amount, 8 * fuel.amount)
        val before = oven.result?.takeUnless { it.isEmpty }?.amount ?: 0
        oven.result = ItemStack.of(Dish.ofRaw.getValue(raw.type).product, before + done)
        oven.smelting = if (raw.amount > done) raw.asQuantity(raw.amount - done) else null
        oven.fuel = null
    }

    /** Everywhere but in its hands. */
    private fun all(type: Material) = (listOf(chest) + containers(kitchen) + ovens).sumOf { it.count(type) }

    @Test
    fun `raw food out of the store goes through the oven into the barrel, and none is lost or doubled`() {
        chest.put(Material.BEEF, 10)
        chest.put(Material.COAL, 5)
        repeat(300) {
            ticks(2)
            assertTrue(all(Material.BEEF) <= 10 && all(Material.COAL) <= 5)
        }
        assertEquals(10 to 5, all(Material.BEEF) to all(Material.COAL))
        val oven = ovens.single { it.smelting?.isEmpty == false }
        // Eight are enough for four people for three days.
        assertEquals(8 to 1, oven.smelting!!.amount to oven.fuel!!.amount)
        assertEquals(2 to 4, chest.count(Material.BEEF) to chest.count(Material.COAL))
        // It cooks nothing by itself: the fire takes its time.
        assertEquals(0, all(Material.COOKED_BEEF))
        burn()
        ticks(300)
        assertEquals(8, barrel.count(Material.COOKED_BEEF))
        assertEquals(0, ovens.sumOf { it.count(Material.COOKED_BEEF) })
        assertEquals(8 to 2, all(Material.COOKED_BEEF) to all(Material.BEEF))
    }

    @Test
    fun `it makes bread, cookies, pies and soups by the recipes of the game`() {
        val dishes = listOf(
            mapOf(Material.WHEAT to 7) to (Material.BREAD to 2),
            mapOf(Material.WHEAT to 2, Material.COCOA_BEANS to 1) to (Material.COOKIE to 8),
            mapOf(Material.PUMPKIN to 1, Material.SUGAR to 1, Material.BROWN_EGG to 1) to (Material.PUMPKIN_PIE to 1),
            mapOf(Material.BOWL to 1, Material.RED_MUSHROOM to 1, Material.BROWN_MUSHROOM to 1) to (Material.MUSHROOM_STEW to 1),
            mapOf(Material.BOWL to 3, Material.BEETROOT to 13) to (Material.BEETROOT_SOUP to 2),
            mapOf(Material.BOWL to 1, Material.COOKED_RABBIT to 1, Material.CARROT to 1, Material.BAKED_POTATO to 1, Material.RED_MUSHROOM to 1) to (Material.RABBIT_STEW to 1),
        )
        for ((takes, made) in dishes) {
            chest.clear()
            barrel.clear()
            takes.forEach { (type, count) -> chest.put(type, count) }
            ticks(400)
            assertEquals(made.second, barrel.count(made.first), "$made: $state")
            val left = takes.keys.associateWith { all(it) }.filterValues { it > 0 }
            val expected = when (made.first) {
                Material.BREAD -> mapOf(Material.WHEAT to 1)
                Material.BEETROOT_SOUP -> mapOf(Material.BOWL to 1, Material.BEETROOT to 1)
                else -> emptyMap()
            }
            assertEquals(expected, left, "$made")
        }
    }

    @Test
    fun `it makes first what there is least of`() {
        chest.put(Material.BREAD, 10)
        chest.put(Material.WHEAT, 30)
        chest.put(Material.COD, 8)
        chest.put(Material.COAL, 16)
        var looks = 0
        while (ovens.sumOf { it.count(Material.COD) } == 0 && looks++ < 200) ticks(2)
        assertEquals(8 to 10, ovens.sumOf { it.count(Material.COD) } to all(Material.BREAD))
        ticks(300)
        // Then what is left.
        assertTrue(barrel.count(Material.BREAD) > 0, state)
    }

    @Test
    fun `it stops when there are meals for three days for all, and goes on when they are eaten`() {
        chest.put(Material.WHEAT, 640)
        ticks(2000)
        val made = barrel.count(Material.BREAD)
        // Four people, a bread a day for each.
        assertEquals(12, made)
        assertEquals("the cook waits: there are enough meals for 3 days", state)
        assertEquals(emptyList<String>(), messages())
        barrel.removeItem(ItemStack.of(Material.BREAD, 3))
        ticks(600)
        assertEquals(12, barrel.count(Material.BREAD))
    }

    @Test
    fun `two cooks together make meals for three days and no more`() {
        val second = secondKitchen(0)
        chest.put(Material.WHEAT, 640)
        ticks(3000)
        fun made() = listOf(kitchen, second).map { one -> containers(one).sumOf { it.count(Material.BREAD) } }
        // Four people, a bread a day for each, as with one cook.
        assertEquals(12, made().sum(), "${made()}")
        for (one in listOf(kitchen, second)) assertEquals("the cook waits: there are enough meals for 3 days", cookhouse.stateOf(one))
        containers(second).forEach { it.clear() }
        containers(kitchen).forEach { it.clear() }
        ticks(3000)
        assertEquals(12, made().sum(), "${made()}")
    }

    @Test
    fun `what one cook has in its ovens counts for the other`() {
        val second = secondKitchen(0)
        // Enough raw meat for a week, and no fire that burns by itself.
        chest.put(Material.BEEF, 60)
        chest.put(Material.COAL, 16)
        ticks(2000)
        val inOvens = listOf(kitchen, second).sumOf { one ->
            one.design!!.parts.filterValues { it.block == "furnace" || it.block == "smoker" }.keys.sumOf { inventory(one.site.at(it)).count(Material.BEEF) }
        }
        assertEquals(8, inOvens)
        assertEquals(52, chest.count(Material.BEEF))
    }

    @Test
    fun `who is hungry goes to the nearest Cookhouse that has food, and stays there`() {
        val second = secondKitchen(30, who = null)
        ticks(100)
        fun eatFrom(here: Location?, stays: UUID? = null) = shared.bitesFor(world, colony, service.lifeOf(people.last()).copy(food = 9.0), here, stays).map { it.store.building.id }
        containers(kitchen).first().put(Material.BREAD, 8)
        val near = Location(world, 30.5, 70.0, 5.5)
        assertEquals(listOf(kitchen.id), eatFrom(near))
        containers(second).first().put(Material.BREAD, 8)
        assertEquals(listOf(second.id, kitchen.id), eatFrom(near))
        assertEquals(listOf(kitchen.id, second.id), eatFrom(Location(world, -20.5, 70.0, 5.5)))
        // On its way it does not turn round.
        assertEquals(listOf(kitchen.id, second.id), eatFrom(near, stays = kitchen.id))
        chest.put(Material.BREAD, 8)
        people.forEach { who -> service.change(who) { it.copy(food = 9.0) } }
        ticks(100)
        assertEquals(8 to 12, chest.count(Material.BREAD) to (containers(kitchen) + containers(second)).sumOf { it.count(Material.BREAD) })
        containers(kitchen).forEach { it.clear() }
        containers(second).forEach { it.clear() }
        assertEquals(listOf(hut.id), eatFrom(near))
    }

    @Test
    fun `seed is for the farm while that has none, and what the owner keeps is not used`() {
        needs = listOf(Request("wheat_seeds", 5, "the Farm, to sow"))
        val stew = listOf(Material.BOWL, Material.COOKED_RABBIT, Material.CARROT, Material.BAKED_POTATO, Material.RED_MUSHROOM)
        stew.forEach { chest.put(it, 1) }
        chest.put(Material.POTATO, 16)
        chest.put(Material.COAL, 8)
        // So there is more meat than vegetables, and these are what it would make first.
        chest.put(Material.COOKED_BEEF, 2)
        fun makesMeatInstead() {
            chest.put(Material.BEEF, 8)
            ticks(400)
            assertEquals(8, ovens.sumOf { it.count(Material.BEEF) }, state)
            ovens.forEach { it.clear() }
        }
        makesMeatInstead()
        assertEquals(16 to 1, chest.count(Material.POTATO) to chest.count(Material.CARROT))
        needs = emptyList()
        ticks(2)
        stew.forEach { chest.remove(it) }
        // What is forbidden is not an ingredient either.
        storage.keepFood(colony.id, "potato", true)
        reload()
        makesMeatInstead()
        assertEquals(16, chest.count(Material.POTATO))
        storage.keepFood(colony.id, "potato", false)
        storage.keepFood(colony.id, "baked_potato", true)
        reload()
        makesMeatInstead()
        assertEquals(16, chest.count(Material.POTATO))
        storage.keepFood(colony.id, "baked_potato", false)
        reload()
        ticks(400)
        assertEquals(4, chest.count(Material.POTATO))
    }

    /** [change] comes when the thread of the storage has written the last of what was before. */
    private fun reload(change: () -> Unit = {}) {
        cookhouse.close()
        service.close()
        server.scheduler.cancelTasks(plugin)
        change()
        begin()
    }

    @Test
    fun `without a cook nobody asks for coal`() {
        chest.put(Material.BEEF, 8)
        ticks(400)
        assertEquals("coal", cookhouse.requests(colony).single().item)
        while (service.workerOf(kitchen) != null) {
            val cook = service.workerOf(kitchen)!!
            service.lose(cook) {}
            answered { cook !in people }
        }
        ticks(100)
        assertEquals("the cook waits: $NOBODY", state)
        assertEquals(emptyList<Request>(), cookhouse.requests(colony))
    }

    @Test
    fun `it burns coal first, then wood beyond what stays for others and for the builder`() {
        chest.put(Material.BEEF, 8)
        chest.put(Material.OAK_PLANKS, 64)
        ticks(400)
        assertEquals("the cook waits: there is nothing to burn", state)
        assertEquals("Cook: nothing to burn" to "Put coal into the Cookhouse", cookhouse.workOf(service.workerOf(kitchen)!!)!!.needs!!.let { it.brief to it.todo })
        assertEquals(8 to 64, chest.count(Material.BEEF) to chest.count(Material.OAK_PLANKS))
        assertEquals(1, messages().size)
        assertEquals(kitchen, cookhouse.requests(colony).single().to)
        chest.put(Material.OAK_PLANKS, 6)
        ticks(400)
        assertEquals(6, ovens.sumOf { it.count(Material.OAK_PLANKS) })
        assertEquals(emptyList<Request>(), cookhouse.requests(colony))
        burn()
        ticks(300)
        barrel.clear()
        chest.put(Material.OAK_PLANKS, 30)
        chest.put(Material.CHARCOAL, 1)
        chest.put(Material.COD, 8)
        ticks(400)
        assertEquals(1, ovens.sumOf { it.count(Material.CHARCOAL) })
        assertEquals(94, chest.count(Material.OAK_PLANKS))
    }

    private fun sets(fuel: Material, isOn: Boolean) = service.setIn(kitchen, "burns ${fuel.key}", if (isOn) 1 else 0) {}

    private fun only(vararg fuels: Material) = Fuel.all.forEach { sets(it.type, it.type in fuels) }

    @Test
    fun `it burns what the owner has chosen, and nothing else`() {
        chest.put(Material.BEEF, 8)
        chest.put(Material.COAL, 8)
        chest.put(Material.OAK_PLANKS, 128)
        only(Material.STICK)
        ticks(400)
        assertEquals("the cook waits: there is nothing to burn", state)
        assertEquals(emptyList<Request>(), cookhouse.requests(colony))
        assertEquals(0, cookhouse.keeps(kitchen, Material.COAL))
        chest.put(Material.STICK, 5)
        ticks(400)
        // Two sticks cook one piece: no more goes in than there is a fire for.
        assertEquals(2 to 4, ovens.sumOf { it.count(Material.BEEF) } to ovens.sumOf { it.count(Material.STICK) })
        assertEquals(8 to 128, chest.count(Material.COAL) to chest.count(Material.OAK_PLANKS))
    }

    @Test
    fun `when nothing may burn the cook says so and asks for nothing, and for charcoal when coal may not burn`() {
        chest.put(Material.BEEF, 8)
        chest.put(Material.COAL, 8)
        only()
        ticks(400)
        assertEquals("the cook waits: nothing may burn in the Cookhouse", state)
        assertEquals(emptyList<Request>(), cookhouse.requests(colony))
        sets(Material.CHARCOAL, true)
        ticks(400)
        assertEquals("charcoal" to "the Cookhouse, to burn charcoal", cookhouse.requests(colony).single().let { it.item to it.who })
        sets(Material.COAL, true)
        ticks(400)
        assertEquals(8, ovens.sumOf { it.count(Material.BEEF) })
    }

    @Test
    fun `the bucket of the lava that the cook burns comes back`() {
        chest.put(Material.BEEF, 8)
        chest.put(Material.LAVA_BUCKET, 1)
        only(Material.LAVA_BUCKET)
        ticks(400)
        val oven = ovens.single { it.count(Material.LAVA_BUCKET) == 1 }
        oven.fuel = ItemStack.of(Material.BUCKET)
        oven.smelting = null
        oven.result = ItemStack.of(Material.COOKED_BEEF, 8)
        ticks(400)
        assertEquals(listOf(1, 8, 0), listOf(Material.BUCKET, Material.COOKED_BEEF).map { barrel.count(it) } + ovens.sumOf { it.count(Material.BUCKET) })
    }

    @Test
    fun `wood that a building still needs is not burnt`() {
        val needed = building("mine", 40, state = BuildingState.UNDER_CONSTRUCTION)
        val steps = needed.blueprint!!.steps.groupingBy { it.item }.eachCount()
        storage.buildings += needed
        for (wood in listOf("oak_log", "oak_planks")) {
            val stays = 64 + steps.getValue(wood)
            chest.clear()
            ovens.forEach { it.clear() }
            reload()
            chest.put(Material.BEEF, 8)
            val type = Material.matchMaterial(wood)!!
            chest.put(type, stays)
            ticks(400)
            assertEquals(stays, chest.count(type), wood)
            chest.put(type, 3)
            ticks(400)
            assertEquals(stays, chest.count(type), wood)
        }
    }

    @Test
    fun `an oven with somebody else's things is left alone, and so is one that is gone`() {
        val design = kitchen.design!!
        val places = design.parts.filterValues { it.block == "furnace" || it.block == "smoker" }.keys.map { place(kitchen.site.at(it)) }
        val own = ItemStack.of(Material.IRON_ORE, 3)
        ovens.first().smelting = own
        places.drop(1).forEach { world.getBlockAt(it).type = Material.AIR }
        chest.put(Material.BEEF, 8)
        chest.put(Material.COAL, 8)
        ticks(600)
        assertEquals("the cook waits: somebody else is using the ovens", state)
        assertEquals(8 to 8, chest.count(Material.BEEF) to chest.count(Material.COAL))
        assertEquals(own, (inventory(kitchen.site.at(design.parts.entries.first { it.value.block == "furnace" || it.value.block == "smoker" }.key)) as FurnaceInventory).smelting)
    }

    /** As the cook marks the first oven when it puts something in. */
    private fun holds(item: String) = (world.getBlockAt(place(ovenPlaces.first())).getState(false) as Furnace).persistentDataContainer
        .set(NamespacedKey("graycolonycraft", "cook"), PersistentDataType.STRING, item)

    @Test
    fun `what a player cooks for himself stays his, also his raw meat, his food and his coal`() {
        chest.put(Material.BEEF, 8)
        chest.put(Material.COAL, 4)
        for (put in listOf<(FurnaceInventory) -> Unit>(
            { it.smelting = ItemStack.of(Material.BEEF, 5) },
            { it.result = ItemStack.of(Material.COOKED_BEEF, 5) },
            { it.fuel = ItemStack.of(Material.COAL, 5) },
        )) {
            ovens.forEach { it.clear() }
            ovens.forEach(put)
            val before = ovens.map { it.contents.toList() }
            ticks(600)
            assertEquals(before, ovens.map { it.contents.toList() })
            assertEquals(Triple(8, 4, 0), Triple(chest.count(Material.BEEF), chest.count(Material.COAL), barrel.count(Material.COOKED_BEEF)))
            assertEquals("the cook waits: somebody else is using the ovens", state)
        }
        ovens.forEach { it.clear() }
        ticks(600)
        assertEquals(8, ovens.sumOf { it.count(Material.BEEF) })
        // Its own is its own after a stop too, and what comes in when somebody has emptied it is not.
        reload()
        burn()
        ticks(300)
        assertEquals(8, barrel.count(Material.COOKED_BEEF))
        ovens.forEach { it.smelting = ItemStack.of(Material.BEEF, 5) }
        ticks(600)
        assertEquals(5 * ovens.size, ovens.sumOf { it.count(Material.BEEF) })
        assertTrue(ovens.all { it.fuel?.isEmpty != false })
    }

    @Test
    fun `an oven that a player empties and fills again between two looks of the cook is his, however he does it`() {
        val oven = ovens.first()
        val view = player.openInventory(oven)!!
        fun click(slot: Int, click: ClickType, action: InventoryAction, key: Int = -1) =
            InventoryClickEvent(view, view.getSlotType(slot), slot, click, action, key)
        val beef = ItemStack.of(Material.BEEF, 5)
        val recipe = FurnaceRecipe(NamespacedKey.minecraft("cooked_beef"), ItemStack.of(Material.COOKED_BEEF), Material.BEEF, 0f, 200)
        val ways = mapOf<String, () -> Event>(
            "by hand" to {
                view.setCursor(beef)
                click(0, ClickType.LEFT, InventoryAction.PLACE_ALL)
            },
            "with a key" to {
                player.inventory.setItem(2, beef)
                click(0, ClickType.NUMBER_KEY, InventoryAction.HOTBAR_SWAP, 2)
            },
            "from the other hand" to {
                player.inventory.setItemInOffHand(beef)
                click(0, ClickType.SWAP_OFFHAND, InventoryAction.HOTBAR_SWAP)
            },
            "with shift" to {
                view.bottomInventory.setItem(9, beef)
                click(3, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY).also { it.currentItem = beef }
            },
            "by dragging" to { InventoryDragEvent(view, null, beef, false, mapOf(0 to beef)) },
            "with the book" to { PlayerRecipeBookClickEvent(player, recipe, true) },
            "out of a hopper" to { InventoryMoveItemEvent(chest, beef, oven, true) },
        )
        for ((way, put) in ways) {
            view.setCursor(null)
            player.inventory.clear()
            holds("beef")
            server.pluginManager.callEvent(put())
            oven.smelting = null
            oven.result = ItemStack.of(Material.COOKED_BEEF, 5)
            ticks(400)
            assertEquals(5, oven.result?.amount, way)
            oven.clear()
            ticks(4)
        }
        // Fuel in an oven without food is his too.
        view.setCursor(ItemStack.of(Material.COAL))
        holds("")
        server.pluginManager.callEvent(click(1, ClickType.LEFT, InventoryAction.PLACE_ALL))
        oven.fuel = ItemStack.of(Material.COAL)
        chest.put(Material.BEEF, 8)
        ovens.drop(1).forEach { it.smelting = ItemStack.of(Material.IRON_ORE) }
        ticks(400)
        assertEquals(8 to 1, chest.count(Material.BEEF) to oven.count(Material.COAL))
        chest.clear()
        oven.clear()
        // Who only takes something, or gives the food of the cook fire, leaves the rest to him.
        for (event in listOf(click(1, ClickType.LEFT, InventoryAction.PLACE_ALL), click(2, ClickType.LEFT, InventoryAction.NOTHING))) {
            holds("beef")
            oven.smelting = ItemStack.of(Material.BEEF, 5)
            server.pluginManager.callEvent(event)
            oven.smelting = null
            oven.result = ItemStack.of(Material.COOKED_BEEF, 5)
            ticks(400)
            assertEquals(0, oven.count(Material.COOKED_BEEF))
        }
        assertEquals(10, barrel.count(Material.COOKED_BEEF))
    }

    @Test
    fun `when a player fills the ovens while the cook brings something, both keep what is theirs`() {
        chest.put(Material.BEEF, 8)
        chest.put(Material.COAL, 1)
        untilItHas(Material.BEEF, 8)
        ovens.forEach { it.smelting = ItemStack.of(Material.BEEF, 5) }
        ticks(600)
        assertTrue(ovens.all { it.smelting?.amount == 5 && it.fuel?.isEmpty != false })
        assertEquals(8 to 1, all(Material.BEEF) - 5 * ovens.size to all(Material.COAL))
    }

    @Test
    fun `when the cook is dismissed in the middle its food stays in the oven, and the next one takes it out`() {
        chest.put(Material.BEEF, 8)
        chest.put(Material.COAL, 1)
        ticks(400)
        assertEquals(8, ovens.sumOf { it.count(Material.BEEF) })
        val (first, second) = people
        assertEquals(first.id, service.workerOf(kitchen)?.id)
        // Nobody can work there for a while.
        people.forEach { who -> service.change(who) { it.copy(job = null, workplace = null, childSince = Instant.now()) } }
        burn()
        ticks(400)
        assertEquals(0 to 8, barrel.count(Material.COOKED_BEEF) to ovens.sumOf { it.count(Material.COOKED_BEEF) })
        service.change(second) { it.copy(job = "cook", workplace = kitchen.id, childSince = null) }
        ticks(400)
        assertEquals(second.id, service.workerOf(kitchen)?.id)
        assertEquals(8 to 0, barrel.count(Material.COOKED_BEEF) to ovens.sumOf { it.count(Material.COOKED_BEEF) })
    }

    @Test
    fun `when the Cookhouse goes its food stays in the oven, and the cook of a new one there takes it only when nobody has touched it`() {
        for (isTouched in listOf(false, true)) {
            barrel.clear()
            chest.clear()
            chest.put(Material.BEEF, 8)
            chest.put(Material.COAL, 1)
            ticks(400)
            assertEquals(8, ovens.sumOf { it.count(Material.BEEF) })
            storage.buildings -= kitchen
            reload()
            ticks(100)
            burn()
            if (isTouched) {
                val oven = ovens.first { it.count(Material.COOKED_BEEF) > 0 }
                server.pluginManager.callEvent(InventoryMoveItemEvent(chest, ItemStack.of(Material.BEEF), oven, true))
            }
            storage.buildings += kitchen
            reload()
            ticks(400)
            assertEquals(if (isTouched) 0 else 8, barrel.count(Material.COOKED_BEEF))
            assertEquals(8, all(Material.COOKED_BEEF))
        }
    }

    @Test
    fun `what is forbidden while the cook fetches the fuel for it is not cooked`() {
        for (food in listOf("beef", "cooked_beef")) {
            barrel.clear()
            chest.clear()
            ovens.first().smelting = ItemStack.of(Material.BEEF, 8)
            holds("beef")
            reload { storage.keepFood(colony.id, "beef", false) }
            chest.put(Material.COAL, 4)
            untilItHas(Material.COAL, 4)
            forbid(food)
            ticks(600)
            assertEquals(Triple(8, 0, 4), Triple(barrel.count(Material.BEEF), ovens.sumOf { it.count(Material.BEEF) + it.count(Material.COAL) }, all(Material.COAL)), food)
        }
    }

    @Test
    fun `potatoes in a cold oven are left for a farm that waits for seed, also when it asks while the cook fetches the fuel`() {
        for (isBefore in listOf(true, false)) {
            needs = emptyList()
            barrel.clear()
            chest.clear()
            ovens.first().smelting = ItemStack.of(Material.POTATO, 8)
            holds("potato")
            reload()
            val seed = listOf(Request("wheat_seeds", 5, "the Farm, to sow"))
            if (isBefore) needs = seed
            chest.put(Material.COAL, 4)
            if (!isBefore) untilItHas(Material.COAL, 4)
            needs = seed
            ticks(600)
            assertEquals(Triple(8, 0, 4), Triple(barrel.count(Material.POTATO), ovens.sumOf { it.count(Material.POTATO) + it.count(Material.COAL) }, all(Material.COAL)), "$isBefore")
        }
    }

    /** Goes on until the thread of the storage has answered. That takes as long as it takes, so nobody gets on meanwhile. */
    private fun answered(isThere: () -> Boolean) {
        val before = isHeldUp
        isHeldUp = true
        var waits = 0
        while (!isThere() && waits++ < 5000) {
            Thread.sleep(2)
            server.scheduler.performOneTick()
        }
        assertTrue(isThere())
        isHeldUp = before
    }

    private fun forbid(item: String) {
        service.keepFood(colony, item, true) {}
        answered { item in service.keptFoodOf(colony) }
    }

    private fun beginMine() {
        val mine = building("mine", 40, state = BuildingState.UNDER_CONSTRUCTION)
        service.add(mine) {}
        answered { service.buildingsOf(colony).any { it.id == mine.id } }
    }

    /** All that can change while the cook is on its way: before it takes the food, before it takes the fuel, before it puts them in or makes something. */
    @ParameterizedTest
    @ValueSource(strings = ["raw forbidden", "meal forbidden", "seed", "wood", "enough", "no room"])
    fun `what the plan asks the cook asks again before each thing it does`(change: String) {
        val wood = Material.OAK_PLANKS
        // What it is on its way for, and what it has in its hands then.
        val ways = listOf("cold oven, nothing" to 0, "cold oven, fuel" to 1, "oven, nothing" to 0, "oven, one thing" to 1, "oven, both" to 2, "table, nothing" to 0, "table, all" to 3)
        for ((way, inHands) in ways) {
            val isCold = way.startsWith("cold")
            val isTable = way.startsWith("table")
            // What lies in an oven is cooked also when there is enough, and at the table nothing burns.
            if (isCold && change in setOf("enough", "no room") || isTable && change == "wood") continue
            needs = emptyList()
            reload {
                storage.buildings.retainAll { it.id == hut.id || it.id == kitchen.id }
                for (item in listOf("potato", "baked_potato", "carrot", "rabbit_stew")) storage.keepFood(colony.id, item, false)
                chest.clear()
                barrel.clear()
                ovens.forEach { it.clear() }
                holds("")
            }
            val things = when {
                isTable -> mapOf(Material.BOWL to 1, Material.COOKED_RABBIT to 1, Material.CARROT to 1, Material.BAKED_POTATO to 1, Material.RED_MUSHROOM to 1)
                isCold -> mapOf(wood to 70)
                else -> mapOf(Material.POTATO to 8, wood to 70)
            }
            if (isCold) {
                ovens.first().smelting = ItemStack.of(Material.POTATO, 8)
                holds("potato")
            }
            things.forEach { (type, count) -> chest.put(type, count) }
            fun gone() = things.count { (type, count) -> all(type) < count }
            val wanted = if (inHands == 3) things.size else inHands
            val doing = if (isTable) "makes rabbit stew" else if (isCold) "lights a fire" else "cooks baked potato"
            var looks = 0
            while ((gone() < wanted || doing !in state.orEmpty()) && looks++ < 400) ticks(1)
            isHeldUp = true
            assertEquals(wanted, gone(), "$way: $state")
            when (change) {
                "raw forbidden" -> forbid(if (isTable) "carrot" else "potato")
                "meal forbidden" -> forbid(if (isTable) "rabbit_stew" else "baked_potato")
                "seed" -> needs = listOf(Request("wheat_seeds", 5, "the Farm, to sow"))
                "wood" -> beginMine()
                "enough" -> barrel.put(Material.BREAD, 40)
                "no room" -> while (barrel.firstEmpty() >= 0) barrel.setItem(barrel.firstEmpty(), ItemStack.of(Material.STONE, 64))
            }
            assertEquals(wanted, gone(), "$way: $state")
            // It goes on, but nobody else does anything meanwhile.
            isHeldUp = false
            // With a full barrel its things go into the store.
            repeat(300) {
                ticks(2)
                assertEquals(0, ovens.sumOf { it.count(wood) }, "$way: $state")
                if (wanted == 0) assertEquals(0, things.keys.count { it != Material.POTATO && all(it) < things.getValue(it) }, "$way: $state")
            }
            assertEquals(0, all(Material.RABBIT_STEW), way)
            if (change != "no room") assertEquals(things, things.mapValues { all(it.key) }, "$way: $state")
            if (!isTable) assertEquals(if (isCold && change == "wood") 8 else 0, ovens.sumOf { it.count(Material.POTATO) }, "$way: $state")
        }
    }

    @Test
    fun `raw food that is allowed again while the cook comes for it stays in the oven`() {
        ovens.first().smelting = ItemStack.of(Material.POTATO, 8)
        holds("potato")
        needs = listOf(Request("wheat_seeds", 5, "the Farm, to sow"))
        reload()
        isHeldUp = true
        var looks = 0
        while ("takes the food out" !in state.orEmpty() && looks++ < 100) ticks(1)
        needs = emptyList()
        ticks(2)
        isHeldUp = false
        ticks(300)
        assertEquals(8 to 0, ovens.first().count(Material.POTATO) to barrel.count(Material.POTATO), state)
    }

    /** Goes on until the cook has [type] in its hands. */
    private fun untilItHas(type: Material, before: Int) {
        var looks = 0
        while (all(type) == before && looks++ < 300) ticks(2)
        assertTrue(all(type) < before, state)
    }

    @Test
    fun `what is forbidden, or needed for seed or for a building, while it is on its way goes back`() {
        chest.put(Material.POTATO, 8)
        chest.put(Material.COAL, 1)
        untilItHas(Material.POTATO, 8)
        needs = listOf(Request("wheat_seeds", 5, "the Farm, to sow"))
        ticks(600)
        assertEquals(8 to 0, all(Material.POTATO) to ovens.sumOf { it.count(Material.POTATO) })
        needs = emptyList()
        untilItHas(Material.POTATO, 8)
        forbid("baked_potato")
        assertEquals(setOf("baked_potato"), service.keptFoodOf(colony))
        ticks(600)
        assertEquals(8 to 0, all(Material.POTATO) to ovens.sumOf { it.count(Material.POTATO) })
        chest.clear()
        barrel.clear()
        chest.put(Material.BEEF, 8)
        chest.put(Material.OAK_PLANKS, 70)
        untilItHas(Material.OAK_PLANKS, 70)
        beginMine()
        ticks(600)
        assertEquals(70 to 0, all(Material.OAK_PLANKS) to ovens.sumOf { it.count(Material.OAK_PLANKS) })
    }

    @Test
    fun `raw food that is forbidden meanwhile comes out of a cold oven, and is not cooked`() {
        ovens.first().smelting = ItemStack.of(Material.BEEF, 8)
        holds("beef")
        storage.keepFood(colony.id, "cooked_beef", true)
        reload()
        chest.put(Material.COAL, 4)
        ticks(600)
        assertEquals(Triple(8, 0, 4), Triple(barrel.count(Material.BEEF), ovens.sumOf { it.count(Material.BEEF) }, chest.count(Material.COAL)))
    }

    @Test
    fun `a fire that went out is lit again`() {
        val oven = ovens.first()
        oven.smelting = ItemStack.of(Material.BEEF, 8)
        holds("beef")
        ticks(200)
        assertNull(oven.fuel?.takeUnless { it.isEmpty })
        chest.put(Material.COAL, 4)
        ticks(300)
        assertEquals(1, oven.fuel?.amount)
        assertEquals(8, oven.smelting?.amount)
    }

    @Test
    fun `what it had in its hands comes home after a stop`() {
        chest.put(Material.BEEF, 8)
        chest.put(Material.COAL, 8)
        var steps = 0
        while (chest.count(Material.BEEF) == 8 && steps++ < 400) ticks(1)
        assertEquals(0, chest.count(Material.BEEF))
        reload()
        ticks(400)
        assertEquals(8, all(Material.BEEF))
        assertEquals(8, all(Material.COAL))
        assertEquals(8, ovens.sumOf { it.count(Material.BEEF) })
    }

    @Test
    fun `colonists eat at the Cookhouse first, each at a place of its own, and the bowl comes back`() {
        val pantries = shared.pantriesOf(world, colony).map { it.chest }
        assertEquals(stores.containersOf(world, kitchen).map { it.chest } + stores.chestOf(hut)!!, pantries)
        // Until all are seen.
        ticks(100)
        chest.put(Material.BREAD, 8)
        barrel.put(Material.BREAD, 8)
        people.forEach { who -> service.change(who) { it.copy(food = 9.0) } }
        ticks(100)
        assertEquals(8 to 4, chest.count(Material.BREAD) to barrel.count(Material.BREAD))
        assertEquals(4, eatenAt.map { it.blockX to it.blockZ }.toSet().size, "$eatenAt")
        chest.clear()
        barrel.clear()
        barrel.put(Material.BEETROOT_SOUP, 1)
        service.change(people.last()) { it.copy(food = 3.0) }
        ticks(100)
        assertEquals(1 to 0, barrel.count(Material.BOWL) to barrel.count(Material.BEETROOT_SOUP))
        assertEquals(15.0, service.lifeOf(people.last()).food)
    }

    @ParameterizedTest
    @ValueSource(strings = ["standard", "medieval", "nordic"])
    fun `a crowd eats in the house and around it, leaves the way to the door free, and nobody eats in a wall`(style: String) {
        storage.buildings -= kitchen
        kitchen = kitchen.copy(style = style)
        storage.buildings += kitchen
        val design = kitchen.blueprint!!
        assertEquals(style, design.style)
        design.parts.forEach { (cell, part) -> world.getBlockAt(place(kitchen.site.at(cell))).type = Material.matchMaterial(part.block)!! }
        val more = (5..24).map { Colonist(UUID.randomUUID(), colony.id, "Name$it", Instant.ofEpochMilli(it.toLong())) }
        storage.colonists += more
        reload()
        ticks(100)
        barrel.put(Material.BREAD, 24)
        people.forEach { who -> service.change(who) { it.copy(food = 9.0) } }
        ticks(400)
        assertEquals(24, eatenAt.size)
        val house = design.cells.map { kitchen.site.at(it) }.map { it.x to it.z }.toSet()
        // As many as have a place by the barrel sit inside.
        val inside = Rooms.of(design).placesAt(design.parts.entries.first { it.value.block == "barrel" }.key).map { kitchen.site.at(it) }.map { it.x to it.z }.toSet()
        assertEquals(inside, eatenAt.map { it.blockX to it.blockZ }.filter { it in house }.toSet())
        val door = design.parts.entries.first { it.value.block.endsWith("_door") }.key
        val way = (-1..1).flatMap { x -> (1..door.z + 2).map { kitchen.site.at(door + Cell(x, 0, -it)) } }.map { it.x to it.z }.toSet()
        assertEquals(emptyList<Location>(), eatenAt.filter { (it.blockX to it.blockZ) in way })
    }

    @Test
    fun `every dish is food, and the courier takes nothing of it away`() {
        assertEquals(emptyList<Dish>(), Dish.entries.filter { it.product !in FOODS })
        assertEquals(Int.MAX_VALUE, cookhouse.keeps(kitchen, Material.COOKED_BEEF))
        assertEquals(Int.MAX_VALUE, cookhouse.keeps(kitchen, Material.COAL))
        assertEquals(0, cookhouse.keeps(kitchen, Material.STONE))
        assertEquals(0, cookhouse.keeps(hut, Material.COOKED_BEEF))
        assertFalse(cookhouse.requests(colony).any())
    }

    @Test
    fun `it learns by each piece that is done and by each dish, and not by raw food`() {
        val learnt = Learnt(service, people.first())
        chest.put(Material.BEEF, 3)
        chest.put(Material.COAL, 1)
        ticks(400)
        assertEquals(3, ovens.sumOf { it.count(Material.BEEF) })
        learnt.assertIs(0.0)
        burn()
        ticks(300)
        assertEquals(3, barrel.count(Material.COOKED_BEEF))
        learnt.assertIs(3 * Act.MEAL_COOKED.points)
        chest.put(Material.WHEAT, 6)
        ticks(400)
        assertEquals(2, barrel.count(Material.BREAD))
        learnt.assertIs(5 * Act.MEAL_COOKED.points)
    }

    @Test
    fun `of a large batch out of the oven only eight pieces count`() {
        val learnt = Learnt(service, people.first())
        chest.put(Material.BEEF, 8)
        chest.put(Material.COAL, 1)
        ticks(400)
        assertEquals(8, ovens.sumOf { it.count(Material.BEEF) })
        // So many he puts in at once for more people.
        val oven = ovens.first { it.count(Material.BEEF) > 0 }
        oven.smelting = ItemStack.of(Material.BEEF, 16)
        oven.fuel = ItemStack.of(Material.COAL, 2)
        burn()
        ticks(300)
        assertEquals(16, barrel.count(Material.COOKED_BEEF))
        learnt.assertIs(8 * Act.MEAL_COOKED.points)
    }

    @Test
    fun `when all have enough to eat the cook makes what is kept in store, and the Cookhouse gives just that away`() {
        val house = building("warehouse", 0)
        reload {
            storage.buildings += house
            storage.minimumStock[colony.id] = linkedMapOf("minecraft:bread" to 10, "minecraft:wheat" to 20)
        }
        stores.placesIn(house, house.design!!).forEach { world.getBlockAt(place(it)).type = Material.BARREL }
        fun keeps() = cookhouse.keeps(kitchen, Material.BREAD)
        chest.put(Material.WHEAT, 36)
        ticks(2000)
        // Twelve breads are for the four people.
        assertEquals(12, barrel.count(Material.BREAD))
        assertTrue(keeps() >= 12)
        chest.put(Material.WHEAT, 200)
        ticks(4000)
        assertEquals(22 to 12, barrel.count(Material.BREAD) to keeps())
        assertEquals(200 - 30, all(Material.WHEAT))
        assertEquals(emptyList<String>(), shared.wanted.toMake(colony).filter { it.isForStore }.map { it.item })
        // As a courier does.
        barrel.removeItem(ItemStack.of(Material.BREAD, 10))
        containers(house).first().addItem(ItemStack.of(Material.BREAD, 10))
        ticks(2000)
        assertEquals(12, barrel.count(Material.BREAD))
        // Only 20 wheat are left: they stay, unless somebody is to eat.
        chest.clear()
        containers(house).first().clear()
        containers(house).first().addItem(ItemStack.of(Material.WHEAT, 22))
        ticks(2000)
        assertEquals(12 to 22, barrel.count(Material.BREAD) to containers(house).first().count(Material.WHEAT))
        barrel.removeItem(ItemStack.of(Material.BREAD, 3))
        ticks(2000)
        assertEquals(12, barrel.count(Material.BREAD))
    }
}
