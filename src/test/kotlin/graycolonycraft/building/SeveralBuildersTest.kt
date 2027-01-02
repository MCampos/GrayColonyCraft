package graycolonycraft.building

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.untilStored
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Chest
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Villager
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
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
import java.util.logging.Handler
import java.util.logging.LogRecord

/** Colonies with one Builder's Hut or several. After each tick nothing may be there twice and nothing may be gone, and no two builders are at one building. */
internal class SeveralBuildersTest {
    private inner class Carrier(val who: UUID?, override val hands: Hands?) : Builder {
        override val ticksOnTheWay = 0
        override val remark = ""
        private var released = false

        override fun goTo(place: BlockPosition, answer: (Boolean) -> Unit) {
            walks++
            buildings.find { it.site.corner == place || place in cellsOf(it) }?.let { came.getOrPut(it.id) { LinkedHashSet() } += who }
            server.scheduler.runTaskLater(plugin, Runnable { if (!released) answer(true) }, 3)
        }

        override fun goToChest(chest: BlockPosition, building: Building, answer: (Boolean) -> Unit) {
            walks++
            server.scheduler.runTaskLater(plugin, Runnable { if (!released) answer(true) }, 3)
        }

        override fun putsAside(being: LivingEntity): Boolean {
            aside++
            being.teleport(Location(world, 0.5, 5.0, 45.5))
            return true
        }

        override fun release() {
            released = true
        }
    }

    /** The mock cannot save. */
    private class SavingWorld : WorldMock(Material.GRASS_BLOCK, 4) {
        override fun save() = Unit
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var builds: Builds
    private lateinit var colony: Colony
    private lateinit var storage: MemoryStorage
    private val small = Blueprints.BUILDERS_HUT
    private val large = Blueprints.LUMBERJACKS_HUT
    private var created = 0L
    private var aside = 0

    /** How often somebody was sent anywhere. */
    private var walks = 0
    private val log = mutableListOf<Throwable>()

    /** All that a test has made, also what is gone since. */
    private val buildings = mutableListOf<Building>()
    private val given = HashMap<Material, Int>()

    /** What somebody took along who is gone. */
    private val away = HashMap<Material, Int>()

    /** By the building: who was sent there to build. */
    private val came = HashMap<UUID, LinkedHashSet<UUID?>>()

    private fun position(x: Int, z: Int) = BlockPosition(world.key.toString(), x, 5, z)
    private fun building(type: Blueprint, x: Int, z: Int, state: BuildingState = BuildingState.UNDER_CONSTRUCTION) =
        Building(UUID.randomUUID(), colony.id, type.name, 1, position(x, z), Look.SOUTH, state, Instant.EPOCH.plusSeconds(created++)).also {
            buildings += it
            world.blockAt(it.site.at(type.core!!.cell)).type = Material.CHEST
        }

    private fun cellsOf(building: Building) = building.blueprint!!.parts.keys.map(building.site::at)
    private fun hut(number: Int) = building(small, -40 + 8 * number, -30, BuildingState.FINISHED)
    private fun order(number: Int, type: Blueprint = large) = building(type, -40 + 10 * (number % 7), -15 + 12 * (number / 7))

    private fun costOf(type: Blueprint) = type.steps.filter { it !== type.core }.groupingBy { plain(it.item).type }.eachCount()
    private val cost by lazy { costOf(large) }

    private fun standingAt(building: Building) =
        building.blueprint!!.run { steps.filter { it !== core && world.stands(building.site, it) } }.groupingBy { plain(it.item).type }.eachCount()

    private fun isReady(building: Building) = standingAt(building) == costOf(building.blueprint!!)
    private fun chestOf(building: Building): Inventory = (world.blockAt(building.site.at(building.blueprint!!.core!!.cell)).state as Chest).blockInventory

    private fun give(hut: Building, things: Map<Material, Int>) = things.forEach { (type, count) ->
        var left = count
        while (left > 0) {
            val some = minOf(left, type.maxStackSize)
            assertTrue(chestOf(hut).addItem(ItemStack.of(type, some)).isEmpty())
            left -= some
        }
        given.merge(type, count, Int::plus)
    }

    private operator fun Map<Material, Int>.times(times: Int) = mapValues { (_, count) -> count * times }

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        plugin.logger.addHandler(object : Handler() {
            override fun publish(record: LogRecord) {
                record.thrown?.let(log::add)
            }

            override fun flush() = Unit
            override fun close() = Unit
        })
        world = SavingWorld()
        server.addWorld(world)
        for (x in -4..4) for (z in -4..4) world.loadChunk(x, z)
        player = server.addPlayer()
        player.location = Location(world, 0.5, 5.0, 40.5)
        colony = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", position(0, 0), 1, Instant.EPOCH)
        storage = MemoryStorage(colony)
    }

    @AfterEach
    fun stop() {
        service.close()
        MockBukkit.unmock()
    }

    /** With a builder for each of [huts], and as many others. */
    private fun begin(huts: List<Building>, orders: List<Building>, others: Int = 0) {
        storage.buildings += huts + orders
        repeat(huts.size + others) { i ->
            val who = Colonist(UUID(0, i.toLong()), colony.id, "P$i", Instant.EPOCH.plusSeconds(i.toLong()))
            storage.colonists += who
            huts.getOrNull(i)?.let { storage.lives[who.id] = Life(job = Job.BUILDER.id, workplace = it.id) }
        }
        load()
    }

    private fun load() {
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        val stores = Stores(service)
        // All Builder's Huts are one store, the own one first.
        stores.instead = { building, own ->
            Several(own.name, own, { own.from + service.buildingsOf(colony).filter { it.type == small.name && it.isInUse && it.id != building.id }.flatMap { stores.containersOf(world, it) } })
        }
        builds = Builds(plugin, service, { 6000 }, stores) { world, site, _ -> builds.builderAt(site).let { if (it == null) NobodyBuilds else Carrier(it.id, builds.handsAt(world, site)) } }
        builds.resume()
    }

    private fun restart() {
        builds.close()
        server.scheduler.cancelTasks(plugin)
        service.untilStored(storage)
        service.close()
        load()
    }

    private fun workers(hut: Building) = service.workerOf(hut)!!
    private fun handsOf(hut: Building) = builds.handsOf(workers(hut))!!

    private fun heldNow() = builds.orders.of(colony).filter { it.post != null }.associate { it.post!!.hut?.id to it.building.id }

    private fun carried(): Map<Material, Int> =
        builds.allHands(world, colony).flatMap { it.contents.entries }.groupBy({ it.key }, { it.value }).mapValues { (_, counts) -> counts.sum() }

    /** What no builder has in his hands, and is in no chest either. */
    private fun carriedByNobody(): Set<Material> {
        val inHands = service.colonistsOf(colony).mapNotNull(builds::handsOf)
        return builds.allHands(world, colony).filter { hands -> inHands.none { it === hands } }.flatMapTo(HashSet()) { it.contents.keys }
    }

    private fun check() {
        val now = HashMap<Material, Int>()
        fun add(things: Map<Material, Int>) = things.forEach { (type, count) -> now.merge(type, count, Int::plus) }
        add(away)
        add(carried())
        for (building in buildings) {
            chestOf(building).contents.filterNotNull().forEach { add(mapOf(it.type to it.amount)) }
            add(standingAt(building))
        }
        assertEquals(given.filterValues { it > 0 }, now.filterValues { it > 0 })
        val held = heldNow().values
        assertEquals(held.size, held.toSet().size)
    }

    private fun tick(count: Int) = repeat(count) {
        server.scheduler.performOneTick()
        if (it % 10 == 0) check()
    }

    private fun until(what: String, most: Int = 20000, done: () -> Boolean) {
        repeat(most / 10) { if (done()) return else tick(10) }
        assertTrue(done()) { "$what: ${buildings.map(builds::state)}" }
    }

    @ParameterizedTest
    @ValueSource(ints = [2, 4])
    fun `as many buildings go up at once as there are builders, and each has one builder only`(count: Int) {
        val huts = List(count, ::hut)
        val orders = List(count + 1) { order(it) }
        huts.forEach { give(it, cost) }
        give(huts[0], cost)
        begin(huts, orders)
        tick(200)
        assertEquals(orders.take(count).map { it.id }.toSet(), heldNow().values.toSet())
        until("all but the last have begun") { orders.take(count).all { standingAt(it).isNotEmpty() } }
        assertTrue(standingAt(orders.last()).isEmpty())
        until("all stand", 40000) { orders.all(::isReady) }
        orders.forEach { assertEquals(1, came.getValue(it.id).size) }
        until("all is back") { huts.all { handsOf(it).isBare } }
    }

    /** There is stone in the place of each order. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `no builder takes the tool of another one`(hasOwn: Boolean) {
        val huts = List(2, ::hut)
        val orders = List(2) { order(it) }
        val stones = orders.map { order -> large.cells.filter { it.y == 1 }.take(4).map { world.blockAt(order.site.at(it)).also { block -> block.type = Material.STONE } } }
        orders.zip(stones).forEach { (order, its) -> Groundwork(its.associateTo(LinkedHashMap()) { it.at() to Taken(Material.STONE, yours = true) }).writeTo(world, order.id) }
        val own = listOf(Material.DIAMOND_PICKAXE, if (hasOwn) Material.IRON_PICKAXE else null)
        huts.zip(own).forEach { (hut, tool) -> tool?.let { chestOf(hut).addItem(ItemStack.of(it)) } }
        begin(huts, orders)
        val seen = List(2) { HashSet<Material?>() }
        var ticks = 0
        while (ticks++ < 20000 && !stones.flatten().all { it.type.isAir }) {
            server.scheduler.performOneTick()
            huts.forEachIndexed { i, hut -> seen[i] += handsOf(hut).tool?.type }
        }
        assertTrue(stones.flatten().all { it.type.isAir }) { "${orders.map(builds::state)}" }
        assertEquals(own.map { setOf(null, it) }, seen)
        repeat(400) { server.scheduler.performOneTick() }
        assertEquals(own.map { setOfNotNull(it) }, huts.map { hut -> chestOf(hut).contents.filterNotNull().map { it.type }.filter { it.maxDurability > 0 }.toSet() })
    }

    @Test
    fun `an order that waits for material holds up nobody, and is finished when that comes`() {
        val huts = List(2, ::hut)
        val (first, second, third) = List(3) { order(it) }
        val withoutTorch = cost - Material.TORCH
        give(huts[0], withoutTorch * 2)
        begin(huts, listOf(first, second, third))
        until("two wait for the torch") { listOf(first, second).all { "has no torch" in builds.state(it) } }
        val before = standingAt(first)
        give(huts[1], withoutTorch)
        until("the third has come as far") { standingAt(third) == before }
        // One of them is enough for that.
        assertEquals(1, came.getValue(third.id).size)
        give(huts[1], mapOf(Material.TORCH to cost.getValue(Material.TORCH) * 3))
        until("all stand", 40000) { listOf(first, second, third).all(::isReady) }
    }

    private val torch = Material.TORCH

    /** All that the owner has read since the last time. */
    private fun read() = generateSequence { player.nextMessage() }.toList()

    private fun heldBy(hut: Building?) = heldNow()[hut?.id]

    @Test
    fun `the only builder leaves an order that waits for material, and comes back when that is there`() {
        val hut = hut(0)
        val (first, second) = List(2) { order(it) }
        give(hut, cost - torch)
        begin(listOf(hut), listOf(first, second))
        until("it waits for the torch") { "has no torch" in builds.state(first) }
        // The next one cannot go on either, so he stays.
        tick(Orders.STANDSTILL * 3)
        assertEquals(first.id, heldBy(hut))
        assertTrue(standingAt(second).isEmpty())
        give(hut, cost - torch)
        until("he goes to the second", 100) { heldBy(hut) == second.id }
        tick(60)
        assertTrue("waits: it could not go on for lack of torches, and meanwhile the builder is building the Lumberjack's Hut #2" in builds.state(first), builds.state(first))
        val half = standingAt(first)
        until("the second waits too") { "has no torch" in builds.state(second) }
        assertEquals(half, standingAt(first))
        give(hut, mapOf(torch to 2 * cost.getValue(torch)))
        until("the first stands") { isReady(first) }
        until("both stand") { isReady(second) }
        until("all is back") { handsOf(hut).isBare }
    }

    @Test
    fun `the only builder takes the first of the list that can go on, and finishes it before he looks again`() {
        val hut = hut(0)
        val orders = List(4) { order(it) }
        give(hut, (cost - torch) * 3)
        begin(listOf(hut), orders)
        until("three are as far as they come") { orders.take(3).all { standingAt(it).isNotEmpty() } && "has no torch" in builds.state(orders[2]) }
        assertTrue(standingAt(orders[3]).isEmpty())
        give(hut, cost)
        // There are torches for one. They are for the one that is first in the list.
        until("the first stands") { isReady(orders[0]) }
        assertTrue(orders.drop(1).none { (standingAt(it)[torch] ?: 0) > 0 })
        give(hut, mapOf(torch to 3 * cost.getValue(torch)))
        val done = mutableListOf<UUID>()
        until("all stand", 40000) { orders.filter { isReady(it) && it.id !in done }.forEach { done += it.id }; done.size == 4 }
        // While the two in between waited, he went on with the last one.
        assertEquals(listOf(0, 3, 1, 2).map { orders[it].id }, done)
    }

    @Test
    fun `while no order can go on the only builder stands still, and the owner reads once what each of them lacks`() {
        val hut = hut(0)
        val orders = List(3) { order(it) }
        give(hut, (cost - torch) * 2)
        begin(listOf(hut), orders)
        until("two wait for the torch") { orders.take(2).all { standingAt(it).isNotEmpty() } && "has no torch" in builds.state(orders[1]) }
        tick(Orders.STANDSTILL * 2)
        read()
        val before = walks
        val at = heldBy(hut)
        tick(Orders.NOT_AGAIN * 2)
        assertEquals(before, walks)
        assertEquals(at, heldBy(hut))
        assertEquals(emptyList<String>(), read())
        assertTrue("for lack of torches" in builds.state(orders[0]), builds.state(orders[0]))
        assertTrue("has no torch" in builds.state(orders[1]), builds.state(orders[1]))
        assertTrue("the builder is building the Lumberjack's Hut #2 first" in builds.state(orders[2]), builds.state(orders[2]))
    }

    @Test
    fun `one order alone is not left, whatever it waits for`() {
        val hut = hut(0)
        val only = order(0)
        give(hut, cost - torch)
        begin(listOf(hut), listOf(only))
        until("it waits for the torch") { "has no torch" in builds.state(only) }
        tick(Orders.STANDSTILL * 2)
        val before = walks
        tick(Orders.STANDSTILL * 4)
        assertEquals(before, walks)
        assertEquals(only.id, heldBy(hut))
        give(hut, mapOf(torch to cost.getValue(torch)))
        until("it stands") { isReady(only) }
    }

    @Test
    fun `what an order lacks that the only builder has left is not used up by the next ones`() {
        val hut = hut(0)
        val orders = List(2) { order(it) }
        give(hut, cost - torch)
        begin(listOf(hut), orders)
        until("it waits for the torch") { "has no torch" in builds.state(orders[0]) }
        give(hut, cost - torch)
        until("he is at the second") { standingAt(orders[1]).isNotEmpty() }
        // Less than the first one needs for its next steps.
        give(hut, mapOf(torch to 1))
        until("the second waits") { "holds its torches for another building first" in builds.state(orders[1]) || (standingAt(orders[0])[torch] ?: 0) > 0 }
        tick(Orders.STANDSTILL * 2)
        assertEquals(0, standingAt(orders[1])[torch] ?: 0)
        give(hut, mapOf(torch to 2 * cost.getValue(torch) - 1))
        until("both stand", 40000) { orders.all(::isReady) }
    }

    @Test
    fun `after a stop while the only builder is at a later order nothing is gone, and both are finished`() {
        val hut = hut(0)
        val orders = List(2) { order(it) }
        give(hut, cost - torch)
        begin(listOf(hut), orders)
        until("it waits for the torch") { "has no torch" in builds.state(orders[0]) }
        give(hut, cost - torch)
        until("he is at the second, and carries") { standingAt(orders[1]).isNotEmpty() && !handsOf(hut).isEmpty }
        val stood = orders.map(::standingAt)
        restart()
        check()
        until("he is at the second again") { heldBy(hut) == orders[1].id }
        assertEquals(stood[0], standingAt(orders[0]))
        until("it goes on") { standingAt(orders[1]).values.sum() > stood[1].values.sum() }
        give(hut, mapOf(torch to 2 * cost.getValue(torch)))
        until("both stand", 40000) { orders.all(::isReady) }
    }

    @Test
    fun `the next order begins in the tick in which one ends, and the builder brings nothing back in between`() {
        val hut = hut(0)
        val orders = List(3) { order(it) }
        give(hut, cost * 3)
        begin(listOf(hut), orders)
        for ((now, next) in listOf(orders[0] to orders[1].id, orders[1] to orders[2].id)) {
            repeat(40000) { if (heldBy(hut) == now.id) server.scheduler.performOneTick() }
            assertEquals(next, heldBy(hut))
            assertNull(builds.bringsBack(builds.postOf(workers(hut))!!))
        }
        assertNull(builds.cancel(colony))
        until("nothing is left") { heldNow().isEmpty() }
        assertTrue(read().none { "something else" in it })
    }

    @Test
    fun `without a hut the builder goes to the first Builder's Hut at once, and nothing else begins before`() {
        val hall = order(0)
        val first = building(small, -30, -30)
        begin(listOf(), listOf(hall), others = 1)
        until("he is at the only order", 100) { heldBy(null) == hall.id }
        until("it says what is missing", 200) { "this needs a finished Builder's Hut, and there is none" in builds.state(hall) }
        service.add(first) {}
        builds.close()
        server.scheduler.cancelTasks(plugin)
        service.untilStored(storage)
        service.close()
        load()
        tick(60)
        // It lacks everything itself.
        assertEquals(first.id, heldBy(null))
        tick(Orders.STANDSTILL * 3)
        assertEquals(first.id, heldBy(null))
        assertTrue("its chest has no " in builds.state(first), builds.state(first))
        assertTrue("the builder is building the Builder's Hut first" in builds.state(hall), builds.state(hall))
        give(first, costOf(small))
        until("it is finished") { service.buildingsOf(colony).first { it.id == first.id }.isInUse }
        give(first, cost)
        until("the other one stands") { isReady(hall) }
    }

    @Test
    fun `a half-built next level of the only Builder's Hut is left as it is, and the hut pays for what comes meanwhile`() {
        val hut = hut(0)
        small.steps.filter { it !== small.core }.forEach { step ->
            step.parts.forEach { (cell, part) -> world.blockAt(hut.site.at(cell)).type = Material.matchMaterial(part.block)!! }
        }
        val higher = hut.copy(level = 2, state = BuildingState.UNDER_CONSTRUCTION, orderedAt = Instant.EPOCH.plusSeconds(created++))
        val next = order(0)
        begin(listOf(higher), listOf(next))
        val needed = builds.missingItems(world, higher).groupingBy { plain(it).type }.eachCount()
        // Something late that the other one does not need.
        val scarce = builds.missingItems(world, higher).map { plain(it).type }.distinct().last { it !in cost && it != Material.LANTERN }
        (needed - scarce).forEach { (type, count) -> give(higher, mapOf(type to count)) }
        fun steps(most: Int, done: () -> Boolean) = (1..most).any { done().also { if (!it) server.scheduler.performTicks(10) } }
        steps(4000) { "has no " in builds.state(higher) }
        assertTrue("has no " in builds.state(higher), builds.state(higher))
        cost.forEach { (type, count) -> give(higher, mapOf(type to count)) }
        val stood = higher.blueprint!!.steps.filter { world.stands(higher.site, it) }
        steps(4000) { isReady(next) }
        assertTrue(isReady(next), builds.state(next))
        assertEquals(stood, higher.blueprint!!.steps.filter { world.stands(higher.site, it) })
        steps(10) { heldBy(hut) == hut.id }
        assertEquals(hut.id, heldBy(hut))
        give(higher, mapOf(scarce to needed.getValue(scarce)))
        steps(400) { higher.blueprint!!.steps.count { world.stands(higher.site, it) } > stood.size }
        assertTrue(higher.blueprint!!.steps.count { world.stands(higher.site, it) } > stood.size, builds.state(higher))
    }

    @Test
    fun `with nobody to build no order is left, and all of them say so`() {
        val hut = hut(0)
        val orders = List(2) { order(it) }
        give(hut, cost * 2)
        // The only one there is has other work.
        val mill = building(large, 20, -30, BuildingState.FINISHED)
        val who = Colonist(UUID(0, 9), colony.id, "P9", Instant.EPOCH)
        storage.colonists += who
        storage.lives[who.id] = Life(job = Job.LUMBERJACK.id, workplace = mill.id)
        begin(listOf(), listOf(hut, mill) + orders)
        tick(Orders.STANDSTILL * 3)
        assertEquals(orders[0].id, heldBy(hut))
        assertEquals(0, came.size + walks)
        assertTrue(orders.all { standingAt(it).isEmpty() })
    }

    @Test
    fun `once the only builder is at a later order the owner says by its number what he cancels`() {
        val hut = hut(0)
        val orders = List(2) { order(it) }
        give(hut, cost - torch)
        begin(listOf(hut), orders)
        until("it waits for the torch") { "has no torch" in builds.state(orders[0]) }
        give(hut, cost - torch)
        until("he is at the second") { standingAt(orders[1]).isNotEmpty() }
        assertEquals(orders[1].id, builds.current(colony)!!.id)
        assertEquals(orders[1].id, builds.paidFrom(world.blockAt(hut.site.at(small.core!!.cell)))!!.id)
        val name = workers(hut).name
        assertEquals("Type /colony build cancel and the number of the building: 1: Lumberjack's Hut #2 ($name is there) and 2: Lumberjack's Hut #1.", builds.cancel(colony))
        assertEquals(2, builds.progress(colony).size)
        assertNull(builds.cancel(colony, 2, colony.owner))
        until("it is gone") { builds.progress(colony).size == 1 }
        assertEquals(orders[1].id, heldBy(hut))
        assertNull(builds.cancel(colony))
        until("all are gone") { builds.progress(colony).isEmpty() }
    }

    @Test
    fun `after a stop in the middle all go on, each with his own things`() {
        val huts = List(2, ::hut)
        val orders = List(3) { order(it) }
        give(huts[0], cost * 2)
        give(huts[1], cost)
        begin(huts, orders)
        until("both carry") { huts.none { handsOf(it).isEmpty } && orders.count { standingAt(it).isNotEmpty() } == 2 }
        val before = huts.map { handsOf(it).contents.toMap() }
        restart()
        assertEquals(before, huts.map { handsOf(it).contents.toMap() })
        check()
        until("all stand", 40000) { orders.all(::isReady) }
    }

    @Test
    fun `when a builder dies his order goes on with the next one, and the other does not notice`() {
        val huts = List(2, ::hut)
        val orders = List(2) { order(it) }
        huts.forEach { give(it, cost * 2) }
        begin(huts, orders, others = 1)
        until("both carry") { huts.none { handsOf(it).isEmpty } }
        val dead = workers(huts[1])
        val others = handsOf(huts[0]).contents.toMap()
        service.lose(dead, { builds.lost(dead)!!.contents.forEach { (type, count) -> away.merge(type, count, Int::plus) } }) {}
        until("the next one is there") { service.workerOf(huts[1])?.let { it.id != dead.id } == true }
        check()
        assertTrue(away.isNotEmpty())
        assertTrue(others.keys.containsAll(handsOf(huts[0]).contents.keys) && !handsOf(huts[0]).isEmpty)
        until("both stand", 40000) { orders.all(::isReady) }
    }

    @Test
    fun `who gets other work leaves his things for the next one, or in the chest when nobody comes`() {
        val huts = List(2, ::hut)
        val mill = building(large, 20, -30, BuildingState.FINISHED)
        val order = List(2) { order(it) }
        huts.forEach { give(it, cost) }
        // Its own blocks do not count.
        begin(huts + mill, order)
        until("both carry") { huts.none { handsOf(it).isEmpty } }
        val who = workers(huts[1])
        assertNull(service.send(who, mill, service.workerOf(mill)) { builds.handsOver(it) })
        check()
        until("both stand", 40000) { order.all(::isReady) }
        assertNotNull(builds.postOf(service.colonistsOf(colony).first()))
    }

    @Test
    fun `the things of a hut that is gone are nobody else's, and come into a chest as soon as there is room`() {
        val huts = List(2, ::hut)
        val orders = List(2) { order(it) }
        huts.forEach { give(it, cost) }
        begin(huts, orders)
        until("both carry") { huts.none { handsOf(it).isEmpty } }
        val things = handsOf(huts[0]).contents.toMap()
        val others = handsOf(huts[1]).contents.toMap()
        val chest = chestOf(huts[1])
        for (slot in 0 until chest.size) if (chest.getItem(slot) == null) chest.setItem(slot, ItemStack.of(Material.DIRT, 64)).also { given.merge(Material.DIRT, 64, Int::plus) }
        service.remove(huts[0]) {}
        until("the hut is gone") { huts[0] !in service.buildingsOf(colony) }
        tick(40)
        // Nobody has them, and nobody's were overwritten.
        assertTrue(others.all { (type, count) -> handsOf(huts[1]).count(type) <= count })
        assertTrue(things.keys.any { it in carriedByNobody() })
        restart()
        tick(40)
        assertTrue(things.keys.any { it in carriedByNobody() })
        val third = hut(2)
        service.add(third) {}
        until("it has a builder") { service.workerOf(third) != null }
        until("the things are in its chest") { carriedByNobody().isEmpty() }
        chest.remove(Material.DIRT)
        given -= Material.DIRT
        until("all stand", 40000) { orders.all(::isReady) }
        until("all is in chests") { carried().isEmpty() }
    }

    @Test
    fun `with no hut left the builder without one has the things of all`() {
        val huts = List(2, ::hut)
        val orders = List(2) { order(it) }
        huts.forEach { give(it, cost) }
        begin(huts, orders)
        until("both carry") { huts.none { handsOf(it).isEmpty } }
        huts.forEach { service.remove(it) {} }
        until("they are gone") { service.buildingsOf(colony).none { it in huts } }
        tick(60)
        assertTrue(carriedByNobody().isEmpty())
        restart()
        tick(60)
        val next = hut(3)
        service.add(next) {}
        until("it has a builder") { service.workerOf(next) != null }
        buildings.filter { it in huts }.forEach { old -> give(next, chestOf(old).contents.filterNotNull().groupBy { it.type }.mapValues { (_, all) -> all.sumOf { it.amount } }) }
        until("all stand", 40000) { orders.all(::isReady) }
    }

    private fun whyNoSecond() = builds.look(world, Site(position(10, 30), Look.SOUTH), small, colony).first

    /** Puts [things] into the hands of who works in [hut], before he has done anything. */
    private fun carries(hut: Building, things: Map<Material, Int>) = things.forEach { (type, count) ->
        handsOf(hut).add(type, count)
        given.merge(type, count, Int::plus)
    }

    @Test
    fun `two who hold what the other one needs both finish, and nobody helps them`() {
        val huts = List(2, ::hut)
        val orders = List(2) { order(it) }
        begin(huts, orders)
        val (some, others) = cost.entries.withIndex().partition { it.index % 2 == 0 }.let { (a, b) -> a.associate { it.value.toPair() } to b.associate { it.value.toPair() } }
        carries(huts[0], some * 2)
        carries(huts[1], others * 2)
        until("both stand", 40000) { orders.all(::isReady) }
    }

    @Test
    fun `who cannot go on gives back his half of the last stack when an order before his waits for it`() {
        val huts = List(2, ::hut)
        val orders = List(2) { order(it) }
        begin(huts, orders)
        val scarce = Material.OAK_LOG
        val half = cost.getValue(scarce) / 2
        give(huts[0], cost - scarce)
        carries(huts[0], mapOf(scarce to half))
        // He needs them too, but not before the first kind of block, of which there is no more.
        carries(huts[1], mapOf(scarce to cost.getValue(scarce) - half))
        until("the first stands") { isReady(orders[0]) }
        assertTrue(standingAt(orders[1]).isEmpty())
        give(huts[0], cost)
        until("the second stands") { isReady(orders[1]) }
    }

    @Test
    fun `a large order that was left for one thing gets the first of it, also while new orders come all the time`() {
        val huts = List(2, ::hut)
        val orders = MutableList(3) { order(it) }
        huts.forEach { give(it, (cost - torch) * 2) }
        begin(huts, orders)
        until("the first one was left") { builds.orders.wasLeft(orders[0]) }
        repeat(3) { i ->
            orders += order(3 + i).also { service.add(it) {} }
            give(huts[0], cost - torch)
            tick(200)
        }
        // There is enough for one only. It is for the one that has waited longest.
        give(huts[1], mapOf(torch to cost.getValue(torch)))
        until("the first stands", 40000) { isReady(orders[0]) }
        assertTrue(orders.drop(1).none { (standingAt(it)[torch] ?: 0) > 0 })
    }

    @Test
    fun `one builder makes the other one's hut larger, out of the chests of both, while that one goes on`() {
        val huts = List(2, ::hut)
        val first = order(0)
        small.steps.filter { it !== small.core }.forEach { step ->
            step.parts.forEach { (cell, part) -> world.blockAt(huts[0].site.at(cell)).type = Material.matchMaterial(part.block)!! }
        }
        val higher = huts[0].copy(level = 2, state = BuildingState.UNDER_CONSTRUCTION, orderedAt = Instant.EPOCH.plusSeconds(created++))
        begin(listOf(higher, huts[1]), listOf(first))
        // The first one is at his own order already.
        val needed = builds.missingItems(world, higher).groupingBy { plain(it).type }.eachCount()
        var turn = 0
        for ((type, count) in needed + cost.mapValues { (type, count) -> count + (needed[type] ?: 0) }) give(huts[turn++ % 2], mapOf(type to count))
        server.scheduler.performTicks(5)
        assertEquals(mapOf<UUID?, UUID>(huts[0].id to first.id), heldNow().filterValues { it == first.id })
        repeat(4000) { if (!isReady(first) || log.isEmpty()) server.scheduler.performTicks(10) }
        assertTrue(isReady(first))
        // Only its last steps are left: the server of the tests knows no lantern that hangs.
        assertTrue(log.isNotEmpty() && log.all { "minecraft:lantern" in it.message.orEmpty() }, "$log")
        assertTrue(builds.orders.holderOf(higher, colony)?.hut?.id == huts[1].id, builds.state(higher))
        assertEquals(setOf<UUID?>(workers(huts[1]).id), came.getValue(huts[0].id).toSet())
        assertEquals(Material.CHEST, world.blockAt(huts[0].site.at(small.core!!.cell)).type)
    }

    @Test
    fun `two at neighbouring buildings get past each other, and touch nothing of each other's`() {
        val huts = List(2, ::hut)
        val orders = listOf(building(large, 0, 0), building(large, 7, 0))
        huts.forEach { give(it, cost) }
        begin(huts, orders)
        // Each of them stands where the other one's first block comes, and neither goes by himself.
        val bodies = orders.map { order ->
            val at = world.blockAt(order.site.at(large.steps.first { it !== large.core }.cell))
            world.spawn(at.location.add(0.5, 0.0, 0.5), Villager::class.java)
        }
        until("both stand", 40000) { orders.all(::isReady) }
        assertEquals(2, aside)
        assertTrue(bodies.all { it.isValid })
    }

    @Test
    fun `with several builders the owner says by its number what he cancels, and a list that is old cancels nothing`() {
        val huts = List(2, ::hut)
        val orders = List(3) { order(it) }
        begin(huts, orders)
        tick(40)
        val names = huts.map { workers(it).name }
        val list = "Type /colony build cancel and the number of the building: 1: Lumberjack's Hut #1 (${names[0]} is there), " +
            "2: Lumberjack's Hut #2 (${names[1]} is there) and 3: Lumberjack's Hut #3."
        // Nobody has read a number yet.
        assertEquals(list, builds.cancel(colony, 2, colony.owner))
        assertEquals(list, builds.cancel(colony))
        assertEquals(3, builds.progress(colony).size)
        assertTrue("${names[1]} builds it" in builds.state(orders[1]), builds.state(orders[1]))
        assertNull(builds.cancel(colony, 1, colony.owner))
        until("it is gone") { orders[0].id !in service.buildingsOf(colony).map { it.id } }
        val old = builds.cancel(colony, 1, colony.owner).orEmpty()
        assertTrue(old.startsWith("There is no number 1 any more, so nothing was cancelled. Type "), old)
        assertEquals(2, builds.progress(colony).size)
        // This goes by the list in that answer.
        assertTrue(builds.cancel(colony, 3, colony.owner).orEmpty().startsWith("There is no number 3 any more"))
        assertNull(builds.cancel(colony, 2, colony.owner))
        until("one is left") { builds.progress(colony).size == 1 }
        assertNull(builds.cancel(colony))
        until("all are gone") { builds.progress(colony).isEmpty() }
    }

    @Test
    fun `a second hut can be ordered only when the first one is in use`() {
        val first = building(small, -30, -30)
        begin(listOf(), listOf(first), others = 2)
        assertTrue("has to be finished" in whyNoSecond().orEmpty())
        give(first, costOf(small))
        until("it is finished") { service.buildingsOf(colony).single().isInUse }
        assertNull(whyNoSecond())
        repeat(3) { service.add(hut(1 + it)) {} }
        until("all are there") { service.buildingsOf(colony).size == 4 }
        assertTrue("4" in whyNoSecond().orEmpty())
    }

    @Test
    fun `four builders and twelve orders take little more time than one builder`() {
        fun nanosWith(count: Int): Long {
            val huts = List(count, ::hut)
            huts.forEach { give(it, cost) }
            begin(huts, List(12) { order(it) })
            server.scheduler.performTicks(400)
            val start = System.nanoTime()
            server.scheduler.performTicks(2000)
            return (System.nanoTime() - start) / 2000
        }
        nanosWith(1)
        next()
        val one = nanosWith(1)
        next()
        val four = nanosWith(4)
        println("Microseconds for a tick: one builder ${one / 1000}, four builders ${four / 1000}")
        // A tick has 50 milliseconds. Here it is the server of the tests, so this only finds what grows without measure.
        assertTrue(four < 5_000_000) { "$one $four" }
    }

    /** Everything from the beginning. */
    private fun next() {
        stop()
        buildings.clear()
        given.clear()
        start()
    }
}
