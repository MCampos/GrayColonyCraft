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

/** Colonies with several Builder's Huts. After each tick nothing may be there twice and nothing may be gone, and no two builders are at one building. */
internal class SeveralBuildersTest {
    private inner class Carrier(val who: UUID?, override val hands: Hands?) : Builder {
        override val ticksOnTheWay = 0
        override val remark = ""
        private var released = false

        override fun goTo(place: BlockPosition, answer: (Boolean) -> Unit) {
            buildings.find { it.site.corner == place || place in cellsOf(it) }?.let { came.getOrPut(it.id) { LinkedHashSet() } += who }
            server.scheduler.runTaskLater(plugin, Runnable { if (!released) answer(true) }, 3)
        }

        override fun goToChest(chest: BlockPosition, building: Building, answer: (Boolean) -> Unit) {
            server.scheduler.runTaskLater(plugin, Runnable { if (!released) answer(true) }, 3)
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
        builds = Builds(plugin, service, { 6000 }, stores) { world, site, _ -> Carrier(builds.builderAt(site)?.id, builds.handsAt(world, site)) }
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

    @Test
    fun `the only builder stays at the first order, whatever it waits for`() {
        val hut = hut(0)
        val (first, second) = List(2) { order(it) }
        give(hut, cost - Material.TORCH)
        begin(listOf(hut), listOf(first, second))
        until("it waits for the torch") { standingAt(first) == cost - Material.TORCH || "has no torch" in builds.state(first) }
        give(hut, cost - Material.TORCH)
        tick(Orders.STANDSTILL * 3)
        assertEquals(mapOf<UUID?, UUID>(hut.id to first.id), heldNow())
        assertTrue(standingAt(second).isEmpty())
        builds.orders.leavesWithOneHut = true
        tick(Orders.STANDSTILL + 100)
        assertEquals(mapOf<UUID?, UUID>(hut.id to second.id), heldNow())
        give(hut, mapOf(Material.TORCH to 2 * cost.getValue(Material.TORCH)))
        until("both stand", 40000) { isReady(first) && isReady(second) }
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
}
