package graycolonycraft.colony

import graycolonycraft.building.BuildingState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.logging.Logger

/** What counts while it is on its way to the storage, and after that, whatever of it could be stored. */
class SettledTest {
    private val home = colony()
    private val box = building(home, "postbox").copy(level = 1, state = BuildingState.FINISHED)
    private val other = box.copy(id = UUID.randomUUID())
    private val player = UUID.randomUUID()
    private val stone = "minecraft:stone"
    private val serverWork = LinkedBlockingQueue<Runnable>()
    private val answers = mutableListOf<StoreResult>()

    /** Stores a change only when the next one of [works] says so, and every one after the last of them. */
    private inner class Shaky(vararg works: Boolean) : MemoryStorage(home) {
        val works = CopyOnWriteArrayList(works.toList())

        init {
            buildings += listOf(box, other)
        }

        private fun next() {
            if (works.isNotEmpty() && !works.removeAt(0)) throw PassingStorageException(RuntimeException("planned"))
        }

        override fun keepInStore(colony: UUID, item: String, number: Int) = next().run { super.keepInStore(colony, item, number) }
        override fun setInBuilding(building: UUID, name: String, value: Int?) = next().run { super.setInBuilding(building, name, value) }
        override fun setForPlayer(player: UUID, name: String, value: Int?) = next().run { super.setForPlayer(player, name, value) }
        override fun hold(building: UUID, at: BlockPosition?) = next().run { super.hold(building, at) }
        override fun add(building: UUID, order: PostOrder) = next().run { super.add(building, order) }
        override fun leave(order: UUID, left: Int) = next().run { super.leave(order, left) }
    }

    private fun <T> service(storage: ColonyStorage, work: (ColonyService) -> T): T {
        val service = ColonyService(storage, serverWork::add, Logger.getAnonymousLogger().apply { useParentHandlers = false })
        return try {
            work(service)
        } finally {
            service.close()
        }
    }

    private fun answer(times: Int = 1) = repeat(times) { checkNotNull(serverWork.poll(10, TimeUnit.SECONDS)) { "nothing came back" }.run() }

    private fun bits(number: Int) = (0..2).map { number shr it and 1 == 1 }

    /** Three changes, the second one takes it away. All rows of which of them are stored. */
    private fun <V : Any> assertLastStoredCounts(values: List<V>, set: ColonyService.(V?) -> Unit, now: ColonyService.() -> V?) {
        val changes = listOf(values[0], null, values[1])
        for (works in (0..7).map(::bits)) {
            val storage = Shaky(*works.toBooleanArray())
            service(storage) {
                assertNull(it.now())
                for (value in changes) {
                    it.set(value)
                    assertEquals(value, it.now(), "$works")
                }
                answer(3)
                assertEquals(changes.zip(works).lastOrNull { (_, stored) -> stored }?.first, it.now(), "$works")
            }
            val end = changes.zip(works).lastOrNull { (_, stored) -> stored }?.first
            service(storage) { assertEquals(end, it.now(), "$works, after the next start") }
        }
    }

    @Test
    fun `the last change shows at once, and at the end counts what is stored`() {
        assertLastStoredCounts(listOf(5, 9), { keepInStore(home, stone, it ?: 0, answers::add) }) { minimumStockOf(home)[stone] }
        assertLastStoredCounts(listOf(5, 0), { setIn(box, Settings.USE_UP, it, answers::add) }) { settingIn(box, Settings.USE_UP) }
        assertLastStoredCounts(listOf(1, 0), { setFor(player, Settings.OUTLINE, it, answers::add) }) { settingOf(player, Settings.OUTLINE) }
        assertLastStoredCounts(listOf(home.centre, home.centre.copy(y = 9)), { hold(box, it, answers::add) }) { holdOf(box) }
    }

    @Test
    fun `it counts only for its own building, player, colony and name`() {
        service(Shaky()) {
            it.setIn(box, Settings.USE_UP, 1, answers::add)
            it.setFor(player, Settings.OUTLINE, 1, answers::add)
            it.hold(box, home.centre, answers::add)
            it.keepInStore(home, stone, 3, answers::add)
            it.order(box, stone, 3, answers::add)
            repeat(2) { _ ->
                assertNull(it.settingIn(other, Settings.USE_UP))
                assertNull(it.settingIn(box, Settings.BONE_MEAL))
                assertNull(it.settingOf(home.owner, Settings.OUTLINE))
                assertNull(it.holdOf(other))
                assertEquals(emptyMap<String, Int>(), it.minimumStockOf(colony("Other", x = 5000)))
                assertEquals(emptyList<PostOrder>(), it.ordersIn(other))
                if (answers.isEmpty()) answer(5)
            }
        }
        assertEquals(List(5) { StoreResult.STORED }, answers)
    }

    @Test
    fun `orders stand in their order, what was brought is taken off, and the last piece ends one`() {
        val storage = Shaky()
        service(storage) {
            for (number in listOf(64, 7)) it.order(box, stone, number, answers::add)
            val (first, second) = it.ordersIn(box)
            assertEquals(listOf(64, 7), listOf(first.left, second.left))
            // The caller may still have the order as it was at first.
            it.brought(box, first, 10, now = 0)
            it.brought(box, first, 4, now = 0)
            assertEquals(listOf(first.copy(left = 50), second), it.ordersIn(box))
            it.brought(box, second, 8, now = 0)
            assertEquals(listOf(first.copy(left = 50)), it.ordersIn(box))
            it.brought(box, second, 1, now = 0)
            answer(2)
            // Not before it is on the disk.
            it.storeBrought(99, 100) { true }
            it.storeBrought(100, 100) { one -> one.id != box.id }
            assertEquals(listOf(64, 7), storage.loadOrders().getValue(box.id).map { order -> order.left })
            assertEquals(mapOf(first.id to 50, second.id to 0), it.leftIn(box))
            it.storeBrought(100, 100) { true }
            answer()
            assertEquals(mapOf(first.id to 50), it.leftIn(box))
            assertEquals(listOf(first.copy(left = 50)), it.ordersIn(box))
            assertEquals(mapOf(box.id to it.ordersIn(box)), storage.loadOrders())
            it.cancel(box, first, answers::add)
            assertEquals(emptyList<PostOrder>(), it.ordersIn(box))
            answer()
            // Once more does no harm.
            it.cancel(box, first, answers::add)
            answer()
            it.brought(box, first, 1, now = 0)
            assertEquals(emptyList<PostOrder>(), storage.loadOrders()[box.id])
        }
        assertEquals(List(4) { StoreResult.STORED }, answers)
    }

    @Test
    fun `an order that cannot be stored is gone, and one whose end cannot be stored is there again without what was brought meanwhile`() {
        service(Shaky(false, true, false, true)) {
            it.order(box, stone, 5, answers::add)
            assertEquals(1, it.ordersIn(box).size)
            answer()
            assertEquals(emptyList<PostOrder>(), it.ordersIn(box))
            it.order(box, stone, 20, answers::add)
            val order = it.ordersIn(box).single()
            it.cancel(box, order, answers::add)
            it.brought(box, order, 8, now = 0)
            it.storeBrought(0, 0) { true }
            assertEquals(emptyList<PostOrder>(), it.ordersIn(box))
            answer(3)
            assertEquals(listOf(order.copy(left = 12)), it.ordersIn(box))
        }
        assertEquals(listOf(StoreResult.FAILED, StoreResult.STORED, StoreResult.FAILED), answers)
    }

    @Test
    fun `an order that is cancelled twice does not come back in between when the first time fails`() {
        service(Shaky(true, false, true)) {
            it.order(box, stone, 5, answers::add)
            val order = it.ordersIn(box).single()
            repeat(2) { _ -> it.cancel(box, order, answers::add) }
            repeat(3) { _ ->
                answer()
                assertEquals(emptyList<PostOrder>(), it.ordersIn(box))
            }
        }
        assertEquals(listOf(StoreResult.STORED, StoreResult.FAILED, StoreResult.STORED), answers)
    }

    @Test
    fun `what was brought stays off when it cannot be stored, and the next time makes it good`() {
        val storage = Shaky(true, false)
        service(storage) {
            it.order(box, stone, 20, answers::add)
            val order = it.ordersIn(box).single()
            it.brought(box, order, 8, now = 0)
            it.storeBrought(100, 100) { true }
            answer(2)
            assertEquals(listOf(order.copy(left = 12)), it.ordersIn(box))
            it.storeBrought(199, 100) { true }
            assertEquals(listOf(order), storage.loadOrders()[box.id])
            it.brought(box, order, 2, now = 100)
            it.storeBrought(200, 100) { true }
            answer()
            assertEquals(listOf(order.copy(left = 10)), storage.loadOrders()[box.id])
        }
    }

    @Test
    fun `after a crash the building says what it has got, and never more than was ordered is to come`() {
        val storage = Shaky()
        service(storage) {
            for (number in listOf(64, 7, 20)) it.order(box, stone, number, answers::add)
            answer(3)
            val (first, second, third) = it.ordersIn(box)
            fun now() = it.ordersIn(box).map { order -> order.left }
            // The third one is not in there, and the second has more than the storage knows.
            it.isAsItWas(box, mapOf(first.id to 50, second.id to 9), emptyMap(), 0)
            assertEquals(listOf(50, 7, 20), now())
            it.isAsItWas(box, mapOf(first.id to 50, second.id to 0, third.id to 15), mapOf(stone to 14), 0)
            assertEquals(listOf(52, 7, 20), now())
            it.isAsItWas(box, mapOf(first.id to 50, second.id to 0, third.id to 15), mapOf(stone to 100, "minecraft:dirt" to 4), 0)
            assertEquals(listOf(64, 7, 20), now())
        }
    }

    @Test
    fun `everything goes with the building, also what is on its way when it goes`() {
        val storage = Shaky()
        fun set(service: ColonyService) {
            service.order(box, stone, 3, answers::add)
            service.setIn(box, Settings.BONE_MEAL, 1, answers::add)
            service.hold(box, home.centre, answers::add)
        }
        service(storage) {
            set(it)
            it.remove(box, answers::add)
            set(it)
            answer(7)
            assertEquals(emptyList<PostOrder>(), it.ordersIn(box))
            assertNull(it.settingIn(box, Settings.BONE_MEAL))
            assertNull(it.holdOf(box))
        }
        for (all in listOf(storage.loadOrders(), storage.loadBuildingSettings(), storage.loadHolds())) assertEquals(emptyMap<Any, Any>(), all)
    }
}
