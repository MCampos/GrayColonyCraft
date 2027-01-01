package graycolonycraft.building

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.feature.Features
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Spare
import graycolonycraft.npc.Population
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Chest
import org.bukkit.event.world.ChunkUnloadEvent
import org.bukkit.event.world.WorldUnloadEvent
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.block.BlockMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import kotlin.random.Random

/** What unfinished buildings still need is counted once for all who ask, and an answer is dropped when it may not be true any more. */
internal class StillMissingTest {
    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var shared: Shared
    private lateinit var home: Colony
    private val storage = MemoryStorage()

    /** The first cell of the last step of each order, and how often it was looked at: once each time somebody goes over the steps. */
    private val last = HashMap<Triple<Int, Int, Int>, Int>()
    private val looks = HashMap<Int, Int>()

    private val designs = Features.designs.values.map { levels -> levels.filter { it.core != null && it.width <= 25 && it.depth <= 25 }.maxByOrNull { it.steps.size } }
        .filterNotNull().filter { it.name != Blueprints.BUILDERS_HUT.name }.sortedByDescending { it.steps.size }.take(10)
    private val hut = building(Blueprints.BUILDERS_HUT, 0, BuildingState.FINISHED)
    private val orders = designs.mapIndexed { i, design -> building(design, i + 1, BuildingState.UNDER_CONSTRUCTION) }

    private fun building(design: Blueprint, number: Int, state: BuildingState) = Building(
        UUID.randomUUID(), COLONY, design.name, design.level, BlockPosition("minecraft:world", -45 + 30 * (number % 5), 70, -75 + 30 * (number / 5)),
        Look.SOUTH, state, Instant.EPOCH.plusMillis(number.toLong()), design.style,
    )

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        server.scheduler.cancelTasks(plugin)
        world = object : WorldMock(Material.GRASS_BLOCK, 69) {
            override fun save() = Unit
            override fun getBlockAt(x: Int, y: Int, z: Int): BlockMock {
                last[Triple(x, y, z)]?.let { looks.merge(it, 1, Int::plus) }
                return super.getBlockAt(x, y, z)
            }
        }
        server.addWorld(world)
        for (x in -7..7) for (z in -7..7) world.loadChunk(x, z)
        val player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 5.5)
        home = Colony(COLONY, player.uniqueId, "Alpha", BlockPosition(world.key.toString(), 0, 70, 8), 1, Instant.EPOCH)
        storage.stored += home
    }

    @AfterEach
    fun stop() {
        try {
            if (::service.isInitialized) service.close()
        } finally {
            MockBukkit.unmock()
        }
    }

    private fun here(building: Building) = building.copy(corner = building.corner.copy(world = world.key.toString()))

    /** With [runs] the jobs of the builder go on, else they are only there. */
    private fun begin(orders: List<Building> = this.orders, runs: Boolean = false) {
        storage.buildings += (listOf(hut) + orders).map(::here)
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        val people = Population(plugin, service, { emptyList() }) { _, _, _ -> null }
        val stores = Stores(service)
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }, stores) { _, _, _ -> InstantBuilder }, stores, people, { emptyList() }) { _, _ -> }
        hut.blueprint!!.steps.forEach { put(hut, it) }
        shared.builds.resume()
        if (!runs) {
            server.scheduler.cancelTasks(plugin)
            send(orders[0].id)
            // Who has looked where to go knows them all.
            ticks(MissingCounts.KEEPS)
        }
        orders.forEachIndexed { i, one -> last[one.site.at(one.blueprint!!.steps.last().parts.keys.first()).run { Triple(x, y, z) }] = i }
        looks.clear()
    }

    private fun put(building: Building, step: Step) = step.parts.forEach { (cell, part) ->
        world.blockAt(building.site.at(cell)).type = Material.matchMaterial(part.block)!!
    }

    private fun now(i: Int) = service.buildingsOf(home).single { it.id == orders[i].id }
    private fun missing(i: Int) = shared.builds.missingItems(world, now(i)).size

    /** One step more stands at the order [i], and nobody has told. */
    private fun change(i: Int) = orders[i].run { blueprint!!.steps.first { it !== blueprint!!.core && !world.stands(site, it) }.let { put(this, it) } }

    @Suppress("UNCHECKED_CAST")
    private val jobs get() = Builds::class.java.getDeclaredField("jobs").apply { isAccessible = true }.get(shared.builds) as MutableMap<UUID, Any?>

    /** The builder goes to [order], as if it were the only one. */
    private fun send(order: UUID) {
        val all = jobs.toMap()
        jobs.keys.retainAll(setOf(order))
        shared.builds.orders.look(home)
        jobs += all
    }

    /** The order [i] is finished, and the builder goes on with the next one. */
    private fun finish(i: Int) {
        service.finish(now(i))
        jobs -= orders[i].id
        send(orders[i + 1].id)
    }

    /** One that was ordered before all others, and that nobody knew of. */
    private fun anotherComesFirst() {
        val first = here(building(hut.blueprint!!, 11, BuildingState.UNDER_CONSTRUCTION)).copy(createdAt = Instant.EPOCH.minusSeconds(1), orderedAt = Instant.EPOCH.minusSeconds(1))
        service.add(first) {}
        jobs[first.id] = jobs[orders[0].id] ?: jobs.values.first()
        send(first.id)
        assertEquals(first.id, shared.builds.current(home)!!.id)
    }

    /** The last step that stands at the order [i] is gone. */
    private fun takeAway(i: Int) = orders[i].run {
        blueprint!!.steps.last { it !== blueprint!!.core && world.stands(site, it) }.parts.keys.forEach { world.blockAt(site.at(it)).type = Material.AIR }
    }
    private fun ticks(count: Int) = server.scheduler.performTicks(count.toLong())

    @Test
    fun `however many ask in a tick, each building is gone over once, and later only the one that the builder is at`() {
        begin()
        fun all() {
            repeat(3) {
                shared.goods.spare(world, service.buildingsOf(home).first())
                shared.goods.orders(world, home)
                shared.wanted.toMake(home)
                shared.wanted.missing(home)
            }
        }
        all()
        assertEquals((0..9).associateWith { 1 }, looks)
        looks.clear()
        ticks(40)
        all()
        assertEquals(mapOf(0 to 1), looks)
    }

    @Test
    fun `the one that the builder is at is always as it is, one that waits after 5 seconds at the latest`() {
        begin()
        val before = listOf(missing(0), missing(1))
        ticks(1)
        change(0)
        change(1)
        assertEquals(listOf(before[0] - 1, before[1]), listOf(missing(0), missing(1)))
        ticks(98)
        assertEquals(before[1], missing(1))
        ticks(1)
        assertEquals(before[1] - 1, missing(1))
    }

    @Test
    fun `while the server runs those that wait are renewed one by one, and never by who asks`() {
        begin(runs = true)
        ticks(15)
        var renewed = 0
        for (tick in 16..415) {
            looks.clear()
            ticks(1)
            // In every 40th the jobs themselves look at their buildings.
            if (tick % 40 > 2) {
                val waiting = looks.filterKeys { it != 0 }.values.sum()
                assertTrue(waiting <= 1, "$waiting in tick $tick")
                renewed += waiting
            }
            looks.clear()
            shared.goods.orders(world, home)
            assertEquals(setOf(0), looks.keys, "in tick $tick")
        }
        assertTrue(renewed in 30..50, "$renewed")
    }

    @Test
    fun `an answer is dropped with every change of the building`() {
        begin()
        val lower = now(1)
        fun stores(building: Building) {
            var isStored = false
            service.replace(building) { isStored = true }
            for (i in 1..500) if (!isStored) {
                Thread.sleep(10)
                ticks(1)
            }
            assertTrue(isStored)
        }
        for (other in listOf(lower.copy(state = BuildingState.UNDER_REPAIR), lower.copy(orderedAt = lower.orderedAt.plusNanos(1000)))) {
            stores(lower)
            val before = missing(1)
            change(1)
            assertEquals(before, missing(1))
            stores(other)
            assertEquals(before - 1, missing(1), "$other")
        }
    }

    @Test
    fun `an answer is dropped when the builder comes to the building, and one that is finished is asked for no more`() {
        begin()
        val before = missing(1)
        ticks(1)
        change(1)
        assertEquals(before, missing(1))
        finish(0)
        assertEquals(before - 1, missing(1))
        assertEquals(9, shared.goods.orders(world, home).size)
    }

    @Test
    fun `an answer is dropped when another building comes before the one that the builder was at`() {
        begin()
        val before = missing(0)
        ticks(1)
        change(0)
        anotherComesFirst()
        assertEquals(before - 1, missing(0))
        ticks(1)
        change(0)
        assertEquals(before - 1, missing(0), "now it waits")
    }

    @Test
    fun `an answer is dropped when the turn changes in the same tick`() {
        begin()
        change(1)
        val before = missing(1)
        takeAway(1)
        assertEquals(before, missing(1))
        finish(0)
        assertEquals(before + 1, missing(1))
        // And the other way round.
        change(1)
        assertEquals(before + 1, missing(1))
        anotherComesFirst()
        assertEquals(before, missing(1))
    }

    @Test
    fun `an answer is dropped when the builder has worked there since, also when nobody has asked meanwhile`() {
        begin(runs = true)
        val order = orders[1]
        put(order, order.blueprint!!.core!!)
        val items = order.blueprint!!.steps.filter { it !== order.blueprint!!.core }.take(Orders.AHEAD).map { plain(it.item).type }.toSet()
        items.forEach { shared.stores.ofColony(world, home)!!.put(it, 64) }
        fun count() = shared.builds.needs(world, now(1))!!.sumOf { it.needed }
        val before = count()
        ticks(1)
        assertEquals(before, missing(1))
        shared.builds.cancel(home)
        var waited = 0
        while (count() == before && waited++ < 95) ticks(1)
        assertTrue(waited < 95, "the builder has put down nothing")
        anotherComesFirst()
        assertEquals(count(), missing(1), "after $waited ticks")
        assertTrue(missing(1) < before)
    }

    @Test
    fun `who takes out of the Builder's Hut leaves there what is needed at that moment, however it was at the last question`() {
        begin()
        val place = service.buildingsOf(home).first()
        change(0)
        val step = orders[0].run { blueprint!!.steps.last { it !== blueprint!!.core && world.stands(site, it) } }
        val type = plain(step.item).type
        val needed = orders.sumOf { one -> itemsBefore(now(orders.indexOf(one))).count { plain(it).type == type } }
        assertEquals(0, shared.stores.ofColony(world, home)!!.put(type, needed + 1))
        val hands = Hands()
        val takers = mapOf<String, () -> Int>(
            "fetch" to { shared.goods.fetch(world, place, hands, type, 5) },
            "toFetch" to { shared.goods.toFetch(world, place).sumOf { it.count(step.item) } },
            "toUseUp" to { shared.goods.toUseUp(world, place)!!.count(step.item) },
        )
        for ((name, take) in takers) {
            put(orders[0], step)
            ticks(1)
            assertEquals(1, shared.goods.spare(world, place)[type], name)
            step.parts.keys.forEach { world.blockAt(orders[0].site.at(it)).type = Material.AIR }
            assertEquals(0, take(), name)
        }
        assertTrue(hands.isBare)
    }

    @Test
    fun `an answer is dropped when a repair gives up a step`() {
        val other = orders[1].copy(state = BuildingState.UNDER_REPAIR)
        begin(listOf(orders[0], other))
        val before = missing(1)
        val jobs = Builds::class.java.getDeclaredField("jobs").apply { isAccessible = true }.get(shared.builds) as Map<*, *>
        @Suppress("UNCHECKED_CAST")
        val gone = BuildJob::class.java.getDeclaredField("gone").apply { isAccessible = true }.get(jobs[other.id]) as MutableSet<Step>
        gone += other.blueprint!!.steps.last { it !== other.blueprint!!.core }
        assertEquals(before - 1, missing(1))
    }

    @Test
    fun `an answer is dropped when a chunk of its place or its world goes, not with one beside it`() {
        begin()
        val before = missing(1)
        ticks(1)
        change(1)
        val (cornerX, cornerZ) = orders[1].corner.run { (x shr 4) to (z shr 4) }
        server.pluginManager.callEvent(ChunkUnloadEvent(world.getChunkAt(cornerX + 1, cornerZ), false))
        assertEquals(before, missing(1))
        val far = orders[1].run { site.at(Cell(blueprint!!.width - 1, 0, blueprint!!.depth - 1)) }
        server.pluginManager.callEvent(ChunkUnloadEvent(world.getChunkAt(far.x shr 4, far.z shr 4), false))
        assertEquals(before - 1, missing(1))
        ticks(1)
        change(1)
        assertEquals(before - 1, missing(1))
        server.pluginManager.callEvent(WorldUnloadEvent(world))
        assertEquals(before - 2, missing(1))
    }

    @Test
    fun `the page for the owner counts at that moment, and what is only thought of is not kept`() {
        begin()
        val before = missing(1)
        ticks(1)
        change(1)
        assertEquals(before - 1, shared.builds.needs(world, now(1))!!.sumOf { it.needed })
        val thought = now(1).copy(state = BuildingState.UNDER_REPAIR)
        val some = shared.builds.missingItems(world, thought).size
        change(1)
        assertEquals(some - 1, shared.builds.missingItems(world, thought).size)
        assertEquals(before, missing(1))
    }

    @Test
    fun `everybody gets the same answers as before for ten orders at all stages`() {
        val random = Random(63)
        val some = orders.mapIndexed { i, one -> if (i % 4 == 3) one.copy(state = BuildingState.UNDER_REPAIR) else one }
        // The ground of the first and of one that waits is not filled up yet.
        for (i in listOf(0, 2)) Groundwork(fill = (0..20 + i).map { BlockPosition(world.key.toString(), it, 60, i) }.toMutableSet()).writeTo(world, some[i].id)
        begin(some)
        assertEquals(listOf(21, 0, 23), (0..2).map { shared.builds.dirtFor(world, now(it)) })
        for ((i, one) in some.withIndex()) for ((number, step) in one.blueprint!!.steps.withIndex()) when {
            number * 10 < one.blueprint!!.steps.size * i -> put(one, step)
            random.nextInt(8) == 0 -> world.blockAt(one.site.at(step.cell)).type = Material.BOOKSHELF
        }
        ticks(MissingCounts.KEEPS)
        val place = service.buildingsOf(home).first()
        val kinds = some.flatMap { it.blueprint!!.steps }.map { it.item }.distinct() + "diamond"
        shared.builds.handsAt(world, here(hut).site)!!.addKnown(Material.OAK_PLANKS, 40)
        var spared = 0
        var ordered = 0
        repeat(40) {
            val store = shared.stores.ofColony(world, home)!!
            store.contents().forEach { (type, count) -> store.take(type.key.key, count) }
            kinds.shuffled(random).take(12).forEach { store.put(plain(it).type, random.nextInt(1, 65)) }
            // About as much as is needed, or nobody sees that it is held back.
            val dirt = some.sumOf { one -> itemsBefore(now(some.indexOf(one))).count { it == "dirt" } }
            store.put(Material.DIRT, dirt + random.nextInt(-5, 15))
            ticks(7)
            // The builder goes on where he is.
            change(0)
            val spare = shared.goods.spare(world, place)
            assertEquals(spareBefore(place), spare)
            val lists = shared.goods.orders(world, home).map { list -> list.map { it.item to it.count } }
            assertEquals(ordersBefore(), lists)
            spared += spare.size
            ordered += lists.sumOf { it.size }
        }
        assertTrue(spared > 40 && ordered > 1000, "$spared $ordered")
    }

    @Test
    fun `what several containers can spare is the same as item by item, and each of them is read only a few times`() {
        begin()
        val random = Random(64)
        val place = service.buildingsOf(home).first()
        val chests = (0..2).map { BlockPosition(world.key.toString(), -40 + it, 90, 60) }
        chests.forEach { world.blockAt(it).type = Material.CHEST }
        val stocks = chests.map { Stock(world, place, it, "a chest") }
        val kinds = listOf(Material.DIRT, Material.OAK_LOG, Material.TORCH, Material.GLASS, Material.COAL, Material.IRON_AXE, Material.BREAD)
        val items = kinds.map { it.key.key }
        repeat(30) {
            chests.forEach { at ->
                val inside = (world.blockAt(at).state as Chest).blockInventory
                inside.clear()
                repeat(9) {
                    val some = ItemStack.of(kinds.random(random)).apply { amount = random.nextInt(1, maxStackSize + 1) }
                    if (random.nextInt(4) == 0) some.editMeta { it.setDisplayName("mine") }
                    inside.addItem(some)
                }
            }
            val keeps = kinds.associateWith { random.nextInt(0, 90) }
            val spares = stocks.map { one -> Spare(one, stocks) { keeps.getValue(it) } }
            // As it was: each kind through all containers again.
            val before = spares.map { one -> kinds.associateWith { one.count(it.key.key) }.filterValues { it > 0 } }
            val store = Several("all", spares.first(), { spares })
            val needsBefore = items.map { listOf(it, 2, store.count(it), store.special(it)) }
            chests.forEachIndexed { i, at -> last[Triple(at.x, at.y, at.z)] = 100 + i }
            for ((one, old) in spares.zip(before)) {
                looks.clear()
                assertEquals(old, one.contents())
                assertTrue(looks.values.all { it <= 2 }, "$looks")
            }
            looks.clear()
            assertEquals(needsBefore, needsOf(items + items, store).map { listOf(it.item, it.needed, it.inChest, it.special) })
            // Once for whether it is there, and once for what is in it.
            assertTrue(looks.values.all { it <= 3 }, "$looks")
            last.keys.removeIf { it.second == 90 }
        }
    }

    // As it was before the answers were kept, over all steps for each question.

    private fun itemsBefore(building: Building) = List(shared.builds.dirtFor(world, building)) { "dirt" } +
        world.missingItems(building.site, building.blueprint!!, building.state == BuildingState.UNDER_REPAIR)

    private fun spareBefore(hut: Building): Map<Material, Int> {
        val hands = shared.builds.handsAt(world, hut.site)
        val needed = service.buildingsOf(home).filter(shared.builds::isUnfinished).flatMap(::itemsBefore)
            .groupingBy { plain(it).type }.eachCount().mapValues { (type, count) -> maxOf(0, count - (hands?.count(type) ?: 0)) }
        return shared.stores.containersOf(world, hut).flatMap { it.contents().entries }.groupBy({ it.key }, { it.value })
            .mapValues { (type, counts) -> counts.sum() - (needed[type] ?: 0) }.filter { (type, count) -> count > 0 && type.maxDurability <= 0 }
    }

    private fun ordersBefore(): List<List<Pair<String, Int>>> {
        val store = shared.stores.ofColony(world, home)!!
        val hands = shared.builds.handsAt(world, here(hut).site)
        val left = HashMap<String, Int>()
        return shared.builds.inTurn(home).map { building ->
            itemsBefore(building).groupingBy { it }.eachCount().mapNotNull { (item, needed) ->
                val there = left.getOrPut(item) { store.count(item) + (hands?.count(plain(item).type) ?: 0) }
                val used = minOf(there, needed)
                left[item] = there - used
                if (used == needed) null else item to needed - used
            }
        }
    }

    private companion object {
        val COLONY: UUID = UUID.randomUUID()
    }
}
