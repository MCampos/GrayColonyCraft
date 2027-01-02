package graycolonycraft.building

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.untilStored
import graycolonycraft.feature.Features
import graycolonycraft.feature.Pump
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Chest
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Item
import org.bukkit.event.world.WorldUnloadEvent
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
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID

/**
 * A builder that carries. The Builder's Hut with the chest is to the west of the player, the hut goes up in the south. After each tick
 * nothing may be there twice, and nothing may be gone: [check] counts the chest, the hands and the blocks.
 */
internal class LoadsTest {
    private inner class Carrier(override val hands: Hands?) : Builder {
        override val ticksOnTheWay = 0
        override val remark = ""

        private fun answer(answer: (Boolean) -> Unit) {
            server.scheduler.runTaskLater(plugin, Runnable { if (!released) answer(arrives) }, 5)
        }

        private var released = false

        override fun goTo(place: BlockPosition, answer: (Boolean) -> Unit) = answer(answer)

        override fun goToChest(chest: BlockPosition, building: Building, answer: (Boolean) -> Unit) {
            trips += chest
            answer(answer)
        }

        override fun release() {
            released = true
        }
    }

    /** The mock cannot save. */
    private inner class SavingWorld : WorldMock(Material.GRASS_BLOCK, 4) {
        override fun save() {
            saves += persistentDataContainer.keys.map { it.key }.toSet()
            onSave()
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
    private val saves = mutableListOf<Set<String>>()
    private val brought = mutableListOf<Pair<Material, Int>>()
    private var onSave: () -> Unit = {}
    private val trips = mutableListOf<BlockPosition>()
    private var arrives = true
    private var nobody = false
    private val design = Blueprints.LUMBERJACKS_HUT
    private val steps = design.steps.filter { it !== design.core }
    private val cost by lazy { steps.groupingBy { plain(it.item).type }.eachCount() }

    /** What was put into the chest. */
    private val given = HashMap<Material, Int>()

    private fun position(x: Int, z: Int) = BlockPosition(world.key.toString(), x, 5, z)
    private fun building(type: Blueprint, x: Int, z: Int, state: BuildingState) =
        Building(UUID.randomUUID(), colony.id, type.name, 1, position(x, z), Look.SOUTH, state, Instant.EPOCH)

    private val main by lazy { building(Blueprints.BUILDERS_HUT, -10, 0, BuildingState.FINISHED) }
    private val site by lazy { building(design, 4, 4, BuildingState.UNDER_CONSTRUCTION) }
    private val chestBlock get() = Stores(service).chestOf(main)!!.let(world::blockAt)
    private val chest get() = (chestBlock.state as Chest).blockInventory
    private val store: Store get() = Stock(world, main, Stores(service).chestOf(main)!!, "the chest")

    /** One more, at -20, 5, 0, when a test wants it: the builder uses it after the first one. */
    private val second: Store by lazy {
        world.getBlockAt(-20, 5, 0).type = Material.CHEST
        Stock(world, if (isElsewhere) main.copy(id = UUID.randomUUID(), type = "warehouse") else main, position(-20, 0), "the second chest")
    }
    private var hasSecond = false

    /** The second one is of another building, and a courier brings what is there. */
    private var isBrought = false
    private var isElsewhere = false

    /** A courier makes room in the chest when it is full. */
    private var isEmptied = false

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        world = SavingWorld()
        server.addWorld(world)
        for (x in -3..3) for (z in -3..3) world.loadChunk(x, z)
        player = server.addPlayer()
        player.location = Location(world, 0.5, 5.0, -10.5)
        colony = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", position(0, 0), 1, Instant.EPOCH)
        storage = MemoryStorage(colony)
    }

    @AfterEach
    fun stop() {
        service.close()
        MockBukkit.unmock()
    }

    private fun begin(vararg buildings: Building = arrayOf(main, site)) {
        storage.buildings += buildings
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        chestBlock.type = Material.CHEST
        // The player has put it down.
        if (site in buildings) world.blockAt(site.site.at(design.core!!.cell)).type = Material.CHEST
        startBuilds()
    }

    /** The builder brings nothing back until it is stored that the building is gone. */
    private fun cancel() {
        assertNull(builds.cancel(colony))
        service.untilStored(storage)
    }

    private fun startBuilds() {
        val stores = Stores(service)
        stores.brought = { _, type, count -> brought += type to count }
        if (hasSecond) stores.instead = { _, own -> Several("the chests", own, { own.from + second }) }
        if (isEmptied) stores.instead = { _, own -> Several(own.name, own, { own.from }, empties = { true }) }
        stores.carrier = object : graycolonycraft.building.Carrier {
            override fun brings(building: Building, item: String, count: Int) = isBrought.also { assertEquals(main.id, building.id) }
        }
        builds = Builds(plugin, service, { 6000 }, stores) { world, site, _ -> if (nobody) NobodyBuilds else Carrier(builds.handsAt(world, site)) }
        builds.resume()
    }

    private fun give(type: Material, count: Int) {
        assertEquals(0, store.put(type, count))
        given.merge(type, count, Int::plus)
    }

    private fun giveAll() = cost.forEach { (type, count) -> give(type, count) }

    private val hands get() = builds.handsAt(world, site.site)!!

    private fun standing() = steps.filter { world.stands(site.site, it) }.groupingBy { plain(it.item).type }.eachCount()

    private fun check(inHands: Map<Material, Int> = hands.contents) {
        val now = HashMap<Material, Int>()
        listOfNotNull(store.contents(), second.takeIf { hasSecond }?.contents(), inHands, standing()).forEach { it.forEach { (type, count) -> now.merge(type, count, Int::plus) } }
        assertEquals(given.toMap(), now)
    }

    private fun tick(count: Int) = repeat(count) {
        server.scheduler.performOneTick()
        check()
    }

    private fun until(what: String, most: Int = 8000, done: () -> Boolean) {
        repeat(most) { if (done()) return else tick(1) }
        assertTrue(done(), what)
    }

    private fun messages() =
        generateSequence { player.nextComponentMessage() }.map { PlainTextComponentSerializer.plainText().serialize(it) }.toList()

    @Test
    fun `it takes everything along in one trip, and what the building does not need stays in the chest`() {
        begin()
        giveAll()
        give(Material.COBBLESTONE, 7)
        give(Material.GOLD_INGOT, 3)
        until("it carries") { !hands.isEmpty }
        assertEquals(cost, hands.contents)
        assertEquals(0, standing().size)
        until("all stands") { standing() == cost }
        tick(100)
        assertEquals(1, trips.size)
        assertTrue(hands.isEmpty)
        assertEquals(mapOf(Material.COBBLESTONE to 7, Material.GOLD_INGOT to 3), store.contents())
    }

    @Test
    fun `what comes later is fetched when it is needed, and until then the owner reads what is missing`() {
        begin()
        val first = plain(steps.first().item).type
        give(first, 1)
        until("one stands") { standing() == mapOf(first to 1) }
        tick(200)
        assertEquals(1, messages().count { "has no" in it })
        assertEquals(1, trips.size)
        cost.forEach { (type, count) -> give(type, count) }
        until("all stands") { standing() == cost }
        assertEquals(2, trips.size)
        until("the rest is back") { hands.isEmpty }
    }

    @Test
    fun `out of two chests it fetches from each what lies there, and only what lies there`() {
        hasSecond = true
        begin()
        val types = cost.keys.toList()
        assertTrue(types.size > 1)
        for ((i, type) in types.withIndex()) {
            assertEquals(0, (if (i % 2 == 0) second else store).put(type, cost.getValue(type)))
            given[type] = cost.getValue(type)
        }
        until("all stands") { standing() == cost }
        tick(100)
        assertEquals(setOf(store.chest, second.chest), trips.toSet())
        assertEquals(2, trips.size)
        assertTrue(hands.isEmpty && store.contents().isEmpty() && second.contents().isEmpty())
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `when somebody takes the material or the whole chest away on the way, it goes to where it is now`(gone: Boolean) {
        hasSecond = true
        begin()
        cost.forEach { (type, count) -> second.put(type, count).also { given[type] = count } }
        until("it is on its way") { trips.size == 1 }
        cost.forEach { (type, count) -> assertTrue(second.take(type.key.key, count) && store.put(type, count) == 0) }
        if (gone) world.getBlockAt(-20, 5, 0).type = Material.AIR
        until("all stands") { standing() == cost }
        assertEquals(listOf(second.chest, store.chest), trips)
        assertEquals(emptyList<String>(), messages().filter { "waits" in it })
    }

    @Test
    fun `what a courier brings it waits for without a word, takes what is in its own hut, and goes itself when he does not come`() {
        hasSecond = true
        isElsewhere = true
        isBrought = true
        begin()
        cost.forEach { (type, count) -> second.put(type, count).also { given[type] = count } }
        tick(600)
        assertEquals(0, trips.size)
        assertTrue("the courier brings" in builds.state(site), builds.state(site))
        // The owner need not do anything.
        assertEquals(null, builds.callFor(builds.progress(colony).single()))
        // In his hands.
        val onTheWay = second.contents()
        onTheWay.forEach { (type, count) -> assertTrue(second.take(type.key.key, count)); given -= type }
        tick(200)
        assertTrue("the courier brings" in builds.state(site), builds.state(site))
        onTheWay.forEach { (type, count) -> second.put(type, count).also { given[type] = count } }
        assertEquals(emptyList<String>(), messages().filter { "waits" in it || "has no" in it })
        val first = plain(steps.first().item).type
        assertTrue(second.take(first.key.key, 1) && store.put(first, 1) == 0)
        until("one stands") { standing() == mapOf(first to 1) }
        assertEquals(setOf(store.chest), trips.toSet())
        isBrought = false
        until("all stands") { standing() == cost }
        assertTrue(second.chest in trips)
    }

    @Test
    fun `what is left goes into the next chest when the first one is full`() {
        hasSecond = true
        begin()
        giveAll()
        until("ten stand") { standing().values.sum() == 10 }
        val left = hands.contents.toMap()
        for (slot in 0 until chest.size) if (chest.getItem(slot) == null) chest.setItem(slot, ItemStack.of(Material.DIRT, 64))
        given[Material.DIRT] = 64 * chest.size
        cancel()
        until("it is back") { hands.isEmpty }
        assertEquals(left, second.contents())
        assertEquals(second.chest, trips.last())
    }

    @Test
    fun `with its hands full of what is for later it makes room for what comes first`() {
        begin()
        val hands = Hands().apply { add(Material.COBBLESTONE, 36 * 64) }
        val wanted = listOf("oak_planks") + List(36 * 64) { "cobblestone" }
        // Nothing here to take. It leaves one stack here, and gets the planks elsewhere.
        assertEquals(store.chest, hands.placeFor(store, "oak_planks", wanted, first = false)?.chest)
        hands.exchange(store, wanted)
        assertEquals(35 * 64 to 64, hands.count(Material.COBBLESTONE) to store.count("cobblestone"))
        assertNull(hands.placeFor(store, "oak_planks", wanted, first = false))
        store.put(Material.OAK_PLANKS, 5)
        assertEquals(store.chest, hands.placeFor(store, "oak_planks", wanted, first = false)?.chest)
        hands.exchange(store, wanted)
        assertEquals(1 to 4, hands.count(Material.OAK_PLANKS) to store.count("oak_planks"))
        assertEquals(36 * 64, hands.count(Material.COBBLESTONE) + store.count("cobblestone"))
    }

    @Test
    fun `it sets off for nothing that is not there`() {
        begin()
        tick(300)
        assertEquals(0, trips.size)
        assertEquals(1, messages().size)
    }

    @Test
    fun `the list says what is in the hands`() {
        begin()
        giveAll()
        until("it carries") { !hands.isEmpty }
        val needs = builds.needs(world, site)!!
        assertTrue(needs.all { it.missing == 0 && it.inChest == 0 && it.carried == it.needed })
    }

    @Test
    fun `when it does not get to the chest nothing changes hands, and it tries again`() {
        begin()
        giveAll()
        arrives = false
        tick(300)
        assertTrue(hands.isEmpty)
        assertEquals(listOf("The Lumberjack's Hut waits: the builder cannot get to the chest of the Builder's Hut."), messages().map { it.substringBefore(" Work goes") })
        arrives = true
        until("all stands") { standing() == cost }
    }

    @Test
    fun `after a cancel it brings the rest back, once`() {
        begin()
        giveAll()
        until("ten stand") { standing().values.sum() == 10 }
        cancel()
        assertFalse(hands.isEmpty)
        until("it is back", 100) { hands.isEmpty }
        assertEquals(2, trips.size)
        tick(200)
        assertEquals(2, trips.size)
        assertEquals(cost.values.sum() - 10, store.contents().values.sum())
    }

    @Test
    fun `when it does not get back to the chest it keeps the rest, the owner reads it once, and it tries again`() {
        begin()
        giveAll()
        until("ten stand") { standing().values.sum() == 10 }
        val left = hands.contents.toMap()
        arrives = false
        cancel()
        tick(300)
        assertEquals(left, hands.contents)
        assertEquals(1, messages().count { "there is no way to the chest" in it })
        arrives = true
        until("it is back", 100) { hands.isEmpty }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `a full chest takes what fits, the owner reads it once unless a courier makes room, and the rest goes in then`(isEmptied: Boolean) {
        this.isEmptied = isEmptied
        begin()
        giveAll()
        until("ten stand") { standing().values.sum() == 10 }
        val left = hands.contents.values.sum()
        for (slot in 1 until chest.size) chest.setItem(slot, ItemStack.of(Material.DIRT, 64))
        given[Material.DIRT] = 64 * (chest.size - 1)
        cancel()
        tick(300)
        assertTrue(hands.contents.values.sum() in 1 until left)
        assertTrue("is full" in builds.state(main), builds.state(main))
        assertEquals(if (isEmptied) 0 else 1, messages().count { "is full" in it })
        for (slot in 1 until chest.size) chest.setItem(slot, null)
        given -= Material.DIRT
        until("it is back", 100) { hands.isEmpty }
    }

    @Test
    fun `without the chest it keeps everything until there is one again`() {
        begin()
        giveAll()
        until("all is in its hands") { hands.contents == cost }
        chestBlock.type = Material.AIR
        cancel()
        tick(300)
        assertEquals(cost, hands.contents)
        assertEquals(1, messages().count { "is gone" in it })
        chestBlock.type = Material.CHEST
        until("it is back", 100) { hands.isEmpty }
    }

    @Test
    fun `when the builder is dead its hands are empty, and the next one fetches what is missing`() {
        begin()
        giveAll()
        until("ten stand") { standing().values.sum() == 10 }
        val who = service.colonistsOf(colony).single { service.lifeOf(it).job == Job.BUILDER.id }
        assertNull(builds.lost(service.colonistsOf(colony).first { it.id != who.id }))
        val carried = hands.contents.toMap()
        val left = builds.lost(who)!!
        assertEquals(carried, left.contents)
        assertTrue(hands.isEmpty)
        carried.forEach { (type, count) -> given.merge(type, -count) { a, b -> (a + b).takeIf { it > 0 } } }
        tick(200)
        assertEquals(10, standing().values.sum())
        carried.forEach { (type, count) -> give(type, count) }
        until("all stands") { standing() == cost }
        assertEquals(2, trips.size)
    }

    @Test
    fun `while nobody can build nothing goes up, and it goes on with the next one`() {
        nobody = true
        begin()
        giveAll()
        tick(400)
        assertEquals(0, standing().size)
        assertTrue("waits: the builder is missing, because nobody in the colony is free for this work" in builds.state(site), builds.state(site))
        nobody = false
        until("all stands") { standing() == cost }
    }

    @Test
    fun `a stop keeps the hands, and the next start has them, once`() {
        begin()
        giveAll()
        until("ten stand") { standing().values.sum() == 10 }
        val before = hands.contents.toMap()
        val old = hands
        builds.close()
        server.scheduler.cancelTasks(plugin)
        // Nothing can be paid out of the old ones any more.
        assertTrue(old.isEmpty)
        assertTrue(world.persistentDataContainer.keys.any { it.key == "hands_${colony.id}" })
        assertEquals(0, saves.size)

        startBuilds()
        assertEquals(before, hands.contents)
        check()
        // Before anything else can happen the world is saved without it.
        assertEquals(1, saves.size)
        assertTrue(saves.single().none { it.startsWith("hands_") })
        until("all stands") { standing() == cost }
        assertEquals(1, saves.size)
        until("nothing is left") { hands.isEmpty }
    }

    @Test
    fun `also while the world is unloaded and is there again`() {
        begin()
        giveAll()
        until("ten stand") { standing().values.sum() == 10 }
        val before = hands.contents.toMap()
        val old = hands
        server.pluginManager.callEvent(WorldUnloadEvent(world))
        assertTrue(old.isEmpty)
        val text = world.persistentDataContainer.get(world.persistentDataContainer.keys.single { it.key == "hands_${colony.id}" }, PersistentDataType.STRING)!!
        assertEquals(before.values.sum(), text.split(' ').sumOf { it.substringAfter('=').toInt() })
        assertEquals(before, hands.contents)
        assertTrue(old === hands)
        until("all stands") { standing() == cost }
    }

    @Test
    fun `hands that cannot be read are lost, the owner's building goes on`() {
        begin()
        giveAll()
        builds.close()
        server.scheduler.cancelTasks(plugin)
        val key = org.bukkit.NamespacedKey("graycolonycraft", "hands_${colony.id}")
        world.persistentDataContainer.set(key, PersistentDataType.STRING, "NOTHING=x")
        startBuilds()
        until("all stands") { standing() == cost }
        assertFalse(world.persistentDataContainer.has(key))
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `when the first Builder's Hut is given up the rest goes back into its chest`(there: Boolean) {
        val first = main.copy(state = BuildingState.UNDER_CONSTRUCTION)
        begin(first)
        val all = Blueprints.BUILDERS_HUT.steps.filter { it !== Blueprints.BUILDERS_HUT.core }.groupingBy { plain(it.item).type }.eachCount()
        all.forEach { (type, count) -> store.put(type, count) }
        repeat(400) { server.scheduler.performOneTick() }
        val left = hands.contents.values.sum()
        assertTrue(left > 0)
        cancel()
        if (!there) chestBlock.type = Material.AIR
        server.scheduler.performOneTick()
        // [cancelTasks] below would throw the answer away: then the building would go on.
        assertTrue(service.buildingsOf(colony).isEmpty())
        repeat(100) { server.scheduler.performOneTick() }
        assertEquals(if (there) 0 else left, hands.contents.values.sum())
        if (there) assertEquals(left, store.contents().values.sum()) else assertEquals(1, messages().count { "no Builder's Hut" in it })
        if (there) return
        // The database does not know that building any more, but the next start still knows where its chest was.
        builds.close()
        server.scheduler.cancelTasks(plugin)
        startBuilds()
        repeat(100) { server.scheduler.performOneTick() }
        assertEquals(left, hands.contents.values.sum())
        chestBlock.type = Material.CHEST
        repeat(100) { server.scheduler.performOneTick() }
        assertTrue(hands.isEmpty)
        assertEquals(left, store.contents().values.sum())
        assertTrue(world.persistentDataContainer.isEmpty)
    }

    /** The wood of the old level: one block is taken down first, another one is replaced after the visit to the chest. */
    @ParameterizedTest
    @ValueSource(strings = ["hands", "store", "ground"])
    fun `what an upgrade takes down goes into the hands, when they are full into the chest, and else to the ground`(where: String) {
        begin(main)
        val corner = Site(position(4, 4), Look.SOUTH)
        Pump.level1.steps.forEach { assertNull(world.place(corner, it, player)) }
        val hands = Hands()
        if (where != "hands") hands.add(Material.DIRT, 36 * 64)
        store.put(Material.COBBLESTONE, 2)
        if (where == "ground") for (slot in 1 until chest.size) chest.setItem(slot, ItemStack.of(Material.GRAVEL, 64))
        fun lying() = world.entities.filterIsInstance<Item>().filter { it.itemStack.type == Material.OAK_PLANKS }.sumOf { it.itemStack.amount }
        fun wood() = listOf(hands.count(Material.OAK_PLANKS), store.count("oak_planks"), lying())
        var done = false
        val job = BuildJob(
            plugin, Runs(UUID.randomUUID(), { player }), Pump.level2, corner, { Supply.From(store) }, { _, _, _ -> Carrier(hands) }, {}, { done = true }, Pump.level1,
        )
        job.start()
        var ticks = 0
        while (wood().sum() == 0 && ticks++ < 300) server.scheduler.performOneTick()
        assertEquals(listOf("hands", "store", "ground").map { if (it == where) 1 else 0 }, wood())
        if (where != "hands") hands.take(Material.DIRT, 36 * 64)
        while (!done && ticks++ < 1000) server.scheduler.performOneTick()
        assertTrue(done)
        assertEquals(2, wood().sum())
        assertEquals(0, hands.count(Material.COBBLESTONE) + store.count("cobblestone"))
    }

    /** In each tick the chest, the hands, the ground and the blocks have together what they had at the beginning. */
    @ParameterizedTest
    @ValueSource(strings = ["to the end", "a stop", "a cancel"])
    fun `an upgrade doubles and loses nothing, also with a stop or a cancel in the middle`(what: String) {
        Features.use(Features.standard + Pump)
        try {
            val pump = building(Pump.level2, 4, 4, BuildingState.UNDER_CONSTRUCTION).copy(level = 2)
            begin(main, pump)
            Pump.level1.steps.forEach { assertNull(world.place(pump.site, it, player)) }
            store.put(Material.COBBLESTONE, 2)
            val kinds = listOf(Material.OAK_PLANKS, Material.SPRUCE_PLANKS, Material.COBBLESTONE)
            fun load() = builds.handsAt(world, pump.site)!!
            fun everything() = kinds.map { type ->
                val lying = world.entities.filterIsInstance<Item>().filter { it.itemStack.type == type }.sumOf { it.itemStack.amount }
                val blocks = (0..2).sumOf { x -> (0..1).count { y -> world.blockAt(pump.site.at(Cell(x, y, 0))).type == type } }
                load().count(type) + store.count(type.key.key) + lying + blocks
            }
            val before = everything()
            assertEquals(listOf(2, 1, 2), before)
            fun tick(count: Int) = repeat(count) {
                server.scheduler.performOneTick()
                assertEquals(before, everything())
            }
            fun stone() = world.blockAt(pump.site.at(Cell(1, 0, 0))).type == Material.COBBLESTONE
            // What was taken down first was brought along to the chest. What was replaced and the last stone are still in the hands.
            repeat(400) { if (!stone()) tick(1) }
            assertTrue(stone())
            assertEquals(1 to 1, load().run { count(Material.OAK_PLANKS) to count(Material.COBBLESTONE) })
            assertEquals(1, store.count("oak_planks"))
            if (what == "a stop") {
                builds.close()
                server.scheduler.cancelTasks(plugin)
                startBuilds()
                assertEquals(before, everything())
            }
            if (what == "a cancel") builds.cancel(colony)
            tick(400)
            assertTrue(load().isEmpty)
            assertEquals(if (what == "a cancel") 1 else 0, store.count("cobblestone"))
            assertEquals(2, store.count("oak_planks"))
            // It was the colony's before.
            assertEquals(emptyList<Any>(), brought)
        } finally {
            Features.use(Features.standard)
        }
    }

    /** What is on the disk until the world is saved without the load, and what is there afterwards: in both it is there once. */
    @Test
    fun `a crash between the reading and the saving, and one right after it, double nothing`() {
        begin()
        giveAll()
        until("ten stand") { standing().values.sum() == 10 }
        val carried = hands.contents.values.sum()
        builds.close()
        server.scheduler.cancelTasks(plugin)
        val key = world.persistentDataContainer.keys.single { it.key.startsWith("hands_") }
        val onDisk = world.persistentDataContainer.get(key, PersistentDataType.STRING)!!
        val inChest = store.contents()
        val blocks = standing()
        val atSave = mutableListOf<Triple<Map<Material, Int>, Map<Material, Int>, Boolean>>()
        onSave = { atSave += Triple(store.contents(), standing(), world.persistentDataContainer.has(key)) }
        startBuilds()
        until("one more stands") { standing().values.sum() == 11 }
        // Up to the saving nothing had left the hands, so the old data fit the old chest and the old blocks.
        assertEquals(listOf(Triple(inChest, blocks, false)), atSave)
        // The process is killed before that saving: the next one reads the same load.
        world.persistentDataContainer.set(key, PersistentDataType.STRING, onDisk)
        assertEquals(carried, Hands.takeFrom(world, colony.id)!!.contents.values.sum())
        // It is killed after it: there is nothing to read.
        assertNull(Hands.takeFrom(world, colony.id))
    }

    // ---- At the chest

    @Test
    fun `at the chest it leaves what is not wanted and takes at most what a player can carry`() {
        begin(main)
        val hands = Hands().apply {
            add(Material.DIRT, 70)
            add(Material.GLASS, 5)
        }
        store.put(Material.COBBLESTONE, 27 * 64 - 3 * 64)
        hands.exchange(store, List(3) { "glass" } + List(4000) { "cobblestone" })
        assertEquals(3, hands.count(Material.GLASS))
        assertEquals(24 * 64, hands.count(Material.COBBLESTONE))
        assertEquals(mapOf(Material.DIRT to 70, Material.GLASS to 2), store.contents())
        // Thirty-six slots, no more.
        hands.exchange(store, emptyList())
        val doors = List(20) { "iron_axe" } + List(20) { "stone_axe" }
        chest.clear()
        repeat(20) { chest.setItem(it, ItemStack.of(Material.IRON_AXE)) }
        val other = Hands()
        other.add(Material.STONE_AXE, 20)
        other.exchange(store, doors)
        assertEquals(36, other.contents.values.sum())
    }

    @Test
    fun `of a water bucket it brings the bucket back, so there are never two`() {
        begin(main)
        chest.setItem(0, ItemStack.of(Material.WATER_BUCKET))
        val hands = Hands()
        hands.exchange(store, listOf("water_bucket"))
        assertEquals(mapOf(Material.WATER_BUCKET to 1), hands.contents)
        assertEquals(emptyMap<Material, Int>(), store.contents())
        assertTrue(hands.take("water_bucket", 1))
        assertEquals(mapOf(Material.BUCKET to 1), hands.contents)
        hands.exchange(store, emptyList())
        assertEquals(mapOf(Material.BUCKET to 1), store.contents())
    }

    @Test
    fun `the water goes with its bucket or not at all`() {
        begin(main)
        val marked = ItemStack.of(Material.BUCKET).apply { editMeta { it.customName(text("Mine")) } }
        listOf(ItemStack.of(Material.WATER_BUCKET), ItemStack.of(Material.BUCKET), marked).forEachIndexed(chest::setItem)
        val hands = Hands()
        assertFalse(hands.takeOutOf(store, "water_bucket", 2))
        assertTrue(hands.isEmpty)
        assertEquals(mapOf(Material.WATER_BUCKET to 1, Material.BUCKET to 1), store.contents())
        assertTrue(hands.takeOutOf(store, "water_bucket", 1))
        assertEquals(mapOf(Material.WATER_BUCKET to 1), hands.contents)
        assertNull(chest.getItem(0))
        assertEquals(mapOf(Material.BUCKET to 1), store.contents())
        assertEquals(marked, chest.getItem(2))
        assertFalse(hands.takeOutOf(store, "water_bucket", 1))
        // Who only pays with the water leaves the bucket.
        chest.setItem(0, ItemStack.of(Material.WATER_BUCKET))
        assertTrue(store.take("water_bucket", 1))
        assertEquals(mapOf(Material.BUCKET to 2), store.contents())
    }

    @Test
    fun `the best usable tool is taken, enchanted or named too, and comes back as it is`() {
        begin(main)
        assertNull(store.bestTool(Tool.AXE))
        val named = ItemStack.of(Material.DIAMOND_AXE).apply { editMeta { it.customName(text("Mine")) } }
        val quick = ItemStack.of(Material.IRON_AXE).apply { editMeta { it.addEnchant(Enchantment.EFFICIENCY, 2, true) } }
        listOf(ItemStack.of(Material.DIAMOND_PICKAXE), ItemStack.of(Material.STONE_AXE), named, quick).forEachIndexed(chest::setItem)
        assertEquals(quick, store.bestTool(Tool.AXE))
        assertEquals(quick, store.takeTool(Tool.AXE))
        assertEquals(named, store.takeTool(Tool.AXE))
        assertNull(chest.getItem(2))
        assertTrue(store.putTool(named))
        assertEquals(named, chest.getItem(2))
        for (slot in 0 until chest.size) if (chest.getItem(slot) == null) chest.setItem(slot, ItemStack.of(Material.DIRT, 64))
        assertFalse(store.putTool(quick))
    }
}
