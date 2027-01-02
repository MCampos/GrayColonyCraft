package graycolonycraft.feature

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Job
import graycolonycraft.building.Look
import graycolonycraft.building.Looks
import graycolonycraft.building.Part
import graycolonycraft.building.Piece
import graycolonycraft.building.Several
import graycolonycraft.building.Stock
import graycolonycraft.building.Store
import graycolonycraft.building.Stores
import graycolonycraft.building.Tool
import graycolonycraft.building.Workplace
import graycolonycraft.building.counted
import graycolonycraft.building.plain
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.npc.Population
import graycolonycraft.warehouse.Warehouses
import java.time.Instant
import java.util.UUID
import kotlin.random.Random
import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.block.Container
import org.bukkit.enchantments.Enchantment
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import org.bukkit.plugin.Plugin
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.block.BlockMock
import org.mockbukkit.mockbukkit.world.WorldMock

/** Two huts of makers that are in no plan, each with three barrels. */
private object Potters : Feature {
    val types = listOf("pots", "jars")
    override val designs = types.map { Blueprint(it, listOf(listOf("BCC")), mapOf('B' to Piece(Part("barrel")), 'C' to Piece(Part("barrel"))), title = it.replaceFirstChar(Char::uppercase), core = 'B') }
    override val workplaces = types.map { Workplace(it, Job("${it}er", "${it}er", "${it}er ", Material.BUCKET)) }
}

/** The list of what is wanted reads each container once, and says the same as if it asked for each item by itself. */
internal class ListOnceTest {
    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var service: ColonyService
    private lateinit var shared: Shared
    private lateinit var home: Colony
    private val storage = MemoryStorage()
    private var asked: List<Request> = emptyList()
    private val kept = HashMap<Pair<UUID, Material>, Int>()
    private val short = HashMap<UUID, Map<Material, Int>>()
    private var reads = 0
    private var boxes: Set<BlockPosition> = emptySet()

    /** The stores as others see them, but asked item by item. */
    private var isOneByOne = false
    private val asking = object : Running {
        override fun requests(colony: Colony) = asked
        override fun keeps(building: Building, item: Material) = kept[building.id to item] ?: 0
        override fun runsShortOf(building: Building, there: (Material) -> Int) = short[building.id].orEmpty().mapValues { (type, count) -> count - there(type) }.filterValues { it > 0 }
    }

    @BeforeEach
    fun start() {
        Features.use(Features.standard + Potters)
        server = MockBukkit.mock()
        val plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        server.scheduler.cancelTasks(plugin)
        world = object : WorldMock(Material.GRASS_BLOCK, 69) {
            override fun save() = Unit
            override fun getBlockAt(x: Int, y: Int, z: Int): BlockMock {
                if (boxes.isNotEmpty() && at(x, z, y) in boxes) reads++
                return super.getBlockAt(x, y, z)
            }
        }
        server.addWorld(world)
        for (x in -5..5) for (z in -5..5) world.loadChunk(x, z)
        val player = server.addPlayer()
        home = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", at(0, 8), 1, Instant.EPOCH)
        storage.stored += home
        listOf(hut, house, pots, jars)
        connect(plugin)
    }

    /** What is made of another store with `by` counts for itself, see [graycolonycraft.building.CountsAtOnce]. */
    private fun oneByOne(store: Store): Store = object : Store by store {
        override val from get() = store.from.map(::oneByOne)
    }

    @AfterEach
    fun stop() {
        try {
            if (::service.isInitialized) service.close()
        } finally {
            MockBukkit.unmock()
            Features.use(Features.standard)
        }
    }

    private fun at(x: Int, z: Int, y: Int = 70) = BlockPosition(world.key.toString(), x, y, z)

    private fun building(type: String, x: Int, z: Int, state: BuildingState = BuildingState.FINISHED) =
        Building(UUID.randomUUID(), home.id, type, 1, at(x, z), Look.SOUTH, state, Instant.EPOCH.plusMillis(storage.buildings.size.toLong())).also { new ->
            storage.buildings += new
            if (state == BuildingState.FINISHED) for ((cell, part) in new.blueprint!!.parts) if (part.block == "barrel" || part.block == "chest") world.getBlockAt(new.site.at(cell).x, new.site.at(cell).y, new.site.at(cell).z).type = Material.matchMaterial(part.block)!!
        }

    private val hut by lazy { building(Blueprints.BUILDERS_HUT.name, 0, 30) }
    private val house by lazy { building("warehouse", -30, -30) }
    private val pots by lazy { building("pots", 20, 0) }
    private val jars by lazy { building("jars", 30, 0) }
    private val all get() = listOf(hut, house, pots, jars)

    private fun placesOf(building: Building) = shared.stores.containersOf(world, building).map { it.chest }
    private fun inside(place: BlockPosition): Inventory = (world.getBlockAt(place.x, place.y, place.z).getState(false) as Container).inventory

    /** With a name, an enchantment or some wear: such things never count. */
    private fun special(type: Material, count: Int, how: Int) = ItemStack.of(type, count).apply {
        editMeta { if (how == 0) it.displayName(Component.text("mine")) else if (how == 1) it.addEnchant(Enchantment.UNBREAKING, 1, true) else (it as? Damageable)?.damage = 1 }
    }

    /** Fills the containers, and says what is kept, lacking, asked for, just come and on its way. */
    private fun mix(random: Random, kinds: List<Material>) {
        all.flatMap(::placesOf).forEach { inside(it).clear() }
        kept.clear()
        short.clear()
        for (building in all) for (place in placesOf(building)) repeat(random.nextInt(7)) {
            val type = kinds.random(random)
            val count = random.nextInt(1, minOf(type.maxStackSize, 20) + 1)
            inside(place).addItem(if (random.nextInt(4) == 0) special(type, count, random.nextInt(3)) else ItemStack.of(type, count))
        }
        for (building in listOf(pots, jars)) {
            // More than lies there, just as much, and less.
            for (type in kinds) if (random.nextBoolean()) {
                val there = placesOf(building).sumOf { place -> inside(place).contents.filterNotNull().filter { it.isSimilar(ItemStack.of(type)) }.sumOf { it.amount } }
                kept[building.id to type] = maxOf(0, there + listOf(-5, -1, 0, 1, 5).random(random))
            }
            short[building.id] = kinds.filter { random.nextInt(4) == 0 }.associateWith { random.nextInt(1, 30) }
        }
        val isCarried = random.nextBoolean()
        shared.goods.isCarried = { isCarried }
        val fresh = kinds.filter { random.nextInt(4) == 0 }.associateWith { random.nextInt(10) }
        shared.goods.stays = { _, type -> fresh[type] ?: 0 }
        val ways = List(random.nextInt(3)) { Goods.Load(all.random(random), mapOf(kinds.random(random) to random.nextInt(1, 9)), if (random.nextBoolean()) ItemStack.of(Material.IRON_AXE) else null) }
        shared.goods.onTheWay = { ways }
        asked = List(random.nextInt(12)) {
            val to = all.random(random).takeIf { random.nextInt(8) > 0 }
            if (random.nextInt(4) == 0) Request("wooden_axe", 1, "somebody", to, listOf(Tool.AXE, Tool.PICKAXE).random(random))
            else Request(kinds.random(random).key.key, random.nextInt(1, 40), "somebody", to, usesUp = random.nextInt(4) == 0)
        }
    }

    private fun orders() {
        building("residence", 30, 20, BuildingState.UNDER_CONSTRUCTION)
        building("farm", 0, -30, BuildingState.UNDER_CONSTRUCTION)
        building("residence", -40, 20, BuildingState.UNDER_CONSTRUCTION)
        building(Blueprints.BUILDERS_HUT.name, -60, 0, BuildingState.UNDER_CONSTRUCTION)
        again()
    }

    /** The colony as it is stored by now. */
    private fun again() {
        service.close()
        connect(shared.plugin)
    }

    private fun connect(plugin: Plugin) {
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        val stores = Stores(service)
        val people = Population(plugin, service, { emptyList() }) { _, _, _ -> null }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }, stores) { _, _, _ -> InstantBuilder }, stores, people, { listOf(asking) }) { _, _ -> }
        val warehouses = Warehouses(server, service, stores, shared.goods::othersFor, shared.goods::bringsItself)
        stores.instead = { building, own -> warehouses.storeFor(building, own).let { if (isOneByOne) oneByOne(it) else it } }
    }

    private fun kindsOf(): List<Material> = shared.wanted.missing(home).requests.map { Material.matchMaterial(it.item)!! }.distinct().take(12) +
        listOf(Material.BREAD, Material.STRING, Material.OAK_FENCE, Material.IRON_AXE, Material.STONE_PICKAXE, Material.DIRT)

    private fun answers(): List<String> {
        val missing = shared.wanted.missing(home)
        return missing.requests.map { "${it.count} ${it.what} ${it.who}" } + missing.unknown + "--" + shared.wanted.toMake(home).map { "${it.count} ${it.what} ${it.who} ${it.to?.type}" }
    }

    @Test
    fun `it says the same as if each item were asked for by itself`() {
        orders()
        val kinds = kindsOf()
        val seen = HashSet<List<String>>()
        for (seed in 0 until 150) {
            mix(Random(seed), kinds)
            isOneByOne = false
            val now = answers()
            isOneByOne = true
            assertEquals(answers(), now, "seed $seed")
            seen += now
        }
        assertTrue(seen.size > 140)
    }

    /** What is free, reckoned item by item out of what each container shows. No building goes up here. */
    private fun freeByHand(building: Building, type: Material): Int {
        val item = type.key.key
        val common = listOf(hut, house).filter { it.id != building.id }
        val lies = (listOf(building) + common).flatMap { shared.stores.containersOf(world, it) }.sumOf { it.count(item) } + shared.goods.othersFor(world, building).sumOf { it.count(item) }
        val lacked = if (!shared.goods.isCarried(home)) 0 else listOf(pots, jars).filter { it.id != building.id }.sumOf { other ->
            maxOf(0, (short[other.id]?.get(type) ?: return@sumOf 0) - shared.stores.containersOf(world, other).sumOf { it.count(item) })
        }
        val before = asked.filter { it.to != null && it.kind == null && it.item == item }.takeWhile { it.to!!.id != building.id }.sumOf { it.count }
        return maxOf(0, lies - lacked - before)
    }

    @Test
    fun `what is free and what is asked for is the same when all of it is counted in one go`() {
        val kinds = listOf(Material.OAK_LOG, Material.BREAD, Material.IRON_AXE, Material.STRING, Material.COAL)
        var some = 0
        var less = 0
        for (seed in 0 until 300) {
            mix(Random(seed), kinds)
            for (building in all) for (type in kinds) {
                val expected = freeByHand(building, type)
                assertEquals(expected, shared.goods.free(world, building, type), "seed $seed, $type for ${building.type}")
                if (expected > 0) some++
            }
            val expected = asked.filter { it.to != null && it.kind == null }.mapNotNull { request ->
                val type = Material.matchMaterial(request.item)!!
                val elsewhere = freeByHand(request.to!!, type) - shared.stores.containersOf(world, request.to).sumOf { it.count(request.item) }
                val count = if (request.usesUp) minOf(request.count, maxOf(0, elsewhere)) else request.count
                if (count < request.count) less++
                if (count > 0) Triple(request.to.id, request.item, count) else null
            }
            assertEquals(expected, shared.goods.asked(world, home).map { Triple(it.to!!.id, it.item, it.count) }, "seed $seed")
        }
        assertTrue(some > 500 && less > 50, "$some and $less")
    }

    @Test
    fun `however many ask for what they use up, each container is read once, and the next time anew`() {
        shared.goods.isCarried = { true }
        short[jars.id] = mapOf(Material.STRING to 10)
        inside(placesOf(house).first()).addItem(ItemStack.of(Material.COAL, 30))
        fun readsFor(count: Int): Int {
            asked = List(count) { Request("coal", 5, "somebody", if (it % 2 == 0) pots else jars, usesUp = true) }
            boxes = all.flatMap(::placesOf).toSet()
            reads = 0
            shared.goods.asked(world, home)
            return reads.also { boxes = emptySet() }
        }
        val once = readsFor(1)
        assertTrue(once > 0)
        assertEquals(once, readsFor(12))
        asked = listOf(Request("coal", 40, "somebody", pots, usesUp = true))
        assertEquals(listOf(30), shared.goods.asked(world, home).map { it.count })
        inside(placesOf(house).first()).addItem(ItemStack.of(Material.COAL, 4))
        assertEquals(listOf(34), shared.goods.asked(world, home).map { it.count })
    }

    @Test
    fun `whether several containers can be used is the same whichever is asked first`() {
        val (first, second) = shared.stores.containersOf(world, pots)
        fun type(store: Store, type: Material) = store.chest.let { world.getBlockAt(it.x, it.y, it.z).type = type }
        val far = Stock(world, pots, at(3000, 3000), "the far chest")
        val gone = "${first.chest.x}, ${first.chest.y}, ${first.chest.z} is gone"
        var asked = 0
        fun several(first: Store, vararg all: Store) = Several("all", first, { asked++; all.toList() })
        /** As it is defined: nothing is in the way as long as one of [all] can be used, else it is what the [first] one says. */
        fun check(first: Store, vararg all: Store): String? =
            several(first, *all).whyNot.also { assertEquals(if (all.any { one -> one.whyNot == null }) null else first.whyNot, it) }

        assertEquals(null, check(first, first, second))
        assertEquals(null, check(first, second))
        assertEquals(null, check(first))
        asked = 0
        assertEquals(null, several(first, first, second).whyNot)
        assertEquals(0, asked)
        type(first, Material.STONE)
        assertEquals(null, check(first, first, second))
        assertTrue(gone in check(first, first)!!)
        type(second, Material.AIR)
        assertTrue(gone in check(first, first, second)!!)
        type(second, Material.BARREL)
        assertEquals(null, check(far, far, second))
        assertTrue("is not loaded" in check(far, far, first)!!)
        assertTrue("is not loaded" in check(far)!!)
        assertFalse(world.isChunkLoaded(3000 shr 4, 3000 shr 4))
    }

    @Test
    fun `an item is a new one each time, and an unknown name is refused each time`() {
        plain("oak_log").amount = 9
        assertEquals(ItemStack.of(Material.OAK_LOG), plain("oak_log"))
        repeat(2) { assertEquals("there is no item oak_lock", assertThrows(IllegalArgumentException::class.java) { plain("oak_lock") }.message) }
    }

    @Test
    fun `what a hut keeps is never in the count, however much it is and in whichever container it lies`() {
        val ways = HashSet<Int>()
        var shown = 0
        for (seed in 0 until 300) {
            val kinds = listOf(Material.OAK_LOG, Material.BREAD, Material.IRON_AXE, Material.STRING)
            mix(Random(seed), kinds)
            for (building in listOf(pots, jars)) {
                val looks = Looks()
                val whole = shared.stores.containersOf(world, building)
                val spares = whole.map { Spare(it, whole) { type -> kept[building.id to type] ?: 0 } }
                for (type in kinds) {
                    val item = type.key.key
                    val there = whole.sumOf { it.count(item) }
                    val keeps = kept[building.id to type] ?: 0
                    // By hand: what is over goes out of the first containers.
                    var before = 0
                    val expected = whole.map { chest -> if (type.maxDurability > 0) 0 else (there - keeps - before).coerceIn(0, chest.count(item)).also { before += chest.count(item) } }
                    assertEquals(expected, spares.map { it.counted(looks).count(item) }, "seed $seed, $item")
                    assertEquals(spares.map { it.special(item) }, spares.map { it.counted(looks).special(item) })
                    assertEquals(if (type.maxDurability > 0) 0 else maxOf(0, there - keeps), expected.sum())
                    if (there > 0 && type.maxDurability <= 0) ways += keeps.compareTo(there)
                    shown += expected.sum()
                }
            }
        }
        assertEquals(setOf(-1, 0, 1), ways)
        assertTrue(shown > 1000)
    }

    @Test
    fun `a store that is made of another one and holds something back is not counted as that one`() {
        val whole = shared.stores.containersOf(world, pots).first()
        inside(whole.chest).addItem(ItemStack.of(Material.BREAD, 9))
        val mine = object : Store by whole {
            override fun count(item: String) = whole.count(item) - 4
        }
        assertEquals(5, mine.counted(Looks()).count("bread"))
        assertEquals(5, Several("all", mine, { listOf(mine) }).counted(Looks()).count("bread"))
        assertEquals(9, whole.counted(Looks()).count("bread"))
    }

    @Test
    fun `who asks for the list, promises or asks what is still wanted leaves the time since which the hut of the builder is full as it was`() {
        building("residence", 30, 20, BuildingState.UNDER_CONSTRUCTION)
        again()
        shared.goods.isCarried = { true }
        val request = Request("oak_fence", 4, "somebody", jars)
        asked = listOf(request)
        val ways = listOf<() -> Unit>(
            { shared.wanted.toMake(home) },
            { shared.wanted.missing(home) },
            { shared.wanted.promise(pots, request)!!.let { promise -> assertEquals(4, shared.wanted.stillWanted(promise)); shared.wanted.end(promise) } },
        )
        fun fill() = placesOf(hut).forEach { place -> inside(place).run { (0 until size).forEach { setItem(it, ItemStack.of(Material.STONE, 64)) } } }
        fun minutes(count: Int) = server.scheduler.performTicks(count * 60L * 20)
        for (ask in ways) {
            // It is full, but only others ask: when the builder looks for the first time, his two minutes begin.
            fill()
            ask()
            minutes(3)
            ask()
            assertFalse(shared.goods.bringsItself(world, hut))
            // They run now. That there is room for a moment while only others ask does not end them.
            minutes(3)
            inside(placesOf(hut).first()).clear()
            ask()
            fill()
            assertTrue(shared.goods.bringsItself(world, hut))
            // He sees room himself, so the next round begins anew.
            inside(placesOf(hut).first()).clear()
            assertFalse(shared.goods.bringsItself(world, hut))
        }
    }

    @Test
    fun `what a hut runs short of is held back from the others, not from itself`() {
        shared.goods.isCarried = { true }
        inside(placesOf(house).first()).addItem(ItemStack.of(Material.STRING, 10))
        short[jars.id] = mapOf(Material.STRING to 10)
        asked = listOf(Request("string", 10, "somebody", jars))
        assertEquals(emptyList<Int>(), shared.wanted.toMake(home).map { it.count })
        asked = listOf(Request("string", 10, "somebody", pots))
        assertEquals(listOf(10), shared.wanted.toMake(home).map { it.count })
    }

    @Test
    fun `one look reads what lies in a container once, through whichever store it is asked for`() {
        fun <T> counting(what: () -> T): Int {
            reads = 0
            boxes = placesOf(pots).toSet()
            what()
            return reads.also { boxes = emptySet() }
        }
        val whole = shared.stores.containersOf(world, pots)
        inside(whole.last().chest).addItem(ItemStack.of(Material.BREAD, 9), ItemStack.of(Material.STRING, 3))
        val items = listOf("bread", "string", "dirt")
        val once = whole.sumOf { chest -> counting { chest.counted(Looks()).count("bread") } }
        assertTrue(once > 0)
        val spares = whole.map { Spare(it, whole) { 0 } }
        assertEquals(once, counting {
            val looks = Looks()
            for (store in whole + spares + spares) for (item in items) {
                store.counted(looks).count(item)
                store.counted(looks).special(item)
            }
        })
        // Another look reads anew: what has come since is in it.
        inside(whole.last().chest).addItem(ItemStack.of(Material.BREAD, 1))
        assertEquals(10, Several("all", spares.first(), { spares }).counted(Looks()).count("bread"))
    }

    @Test
    fun `a look inside a look leaves no trace either, and the next real one does, also after an error`() {
        shared.goods.isCarried = { true }
        fun fill() = placesOf(hut).forEach { place -> inside(place).run { (0 until size).forEach { setItem(it, ItemStack.of(Material.STONE, 64)) } } }
        fun minutes(count: Int) = server.scheduler.performTicks(count * 60L * 20)
        fill()
        shared.goods.onlyAsked {
            shared.goods.onlyAsked { }
            shared.goods.bringsItself(world, hut)
        }
        minutes(3)
        assertFalse(shared.goods.bringsItself(world, hut))
        assertThrows(IllegalStateException::class.java) { shared.goods.onlyAsked { error("as when a chunk cannot be read") } }
        minutes(3)
        assertTrue(shared.goods.bringsItself(world, hut))
        inside(placesOf(hut).first()).clear()
        assertFalse(shared.goods.bringsItself(world, hut))
        fill()
        assertFalse(shared.goods.bringsItself(world, hut))
    }

    @Test
    fun `however many orders and requests there are, no container is read more often`() {
        fun readsFor(kinds: List<Material>, times: Int): Int {
            asked = kinds.flatMap { type -> List(times) { listOf(pots, jars) }.flatten().map { Request(type.key.key, 2, "somebody", it) } } +
                List(times) { listOf(pots, jars) }.flatten().map { Request("wooden_axe", 1, "somebody", it, Tool.AXE) }
            boxes = all.flatMap(::placesOf).toSet()
            shared.wanted.toMake(home)
            reads = 0
            assertTrue(shared.wanted.toMake(home).isNotEmpty())
            return reads.also { boxes = emptySet() }
        }
        shared.goods.isCarried = { true }
        building("residence", 30, 20, BuildingState.UNDER_CONSTRUCTION)
        again()
        shared.goods.isCarried = { true }
        val kinds = kindsOf()
        val few = readsFor(kinds.take(1), 1)
        assertTrue(few > 0)
        assertEquals(few, readsFor(kinds, 4))
        building("farm", 0, -30, BuildingState.UNDER_CONSTRUCTION)
        building("residence", -40, 20, BuildingState.UNDER_CONSTRUCTION)
        again()
        shared.goods.isCarried = { true }
        assertEquals(few, readsFor(kinds, 4))
    }

    @Test
    fun `an empty list of what is kept in store costs no look, and 27 kinds cost the same as one`() {
        fun readsFor(list: Map<String, Int>): Int {
            storage.minimumStock[home.id] = list
            again()
            boxes = all.flatMap(::placesOf).toSet()
            shared.wanted.toMake(home)
            reads = 0
            shared.wanted.toMake(home)
            return reads.also { boxes = emptySet() }
        }
        val kinds = Material.entries.filter { !it.isLegacy && it.isItem && it.maxDurability <= 0 && !it.isAir }.take(27)
        asked = listOf(Request("coal", 5, "somebody", pots))
        val none = readsFor(emptyMap())
        val one = readsFor(mapOf(kinds.first().key.toString() to 64))
        val most = readsFor(kinds.associate { it.key.toString() to 64 })
        println("looks at blocks for a list of wants: $none without a minimum stock, $one with one kind, $most with ${kinds.size} kinds")
        assertEquals(27, shared.wanted.toMake(home).count { it.isForStore })
        assertEquals(one, most)
        assertTrue(one <= none + 5 * all.sumOf { placesOf(it).size }, "$none, $one")
    }
}
