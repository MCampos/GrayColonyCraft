package graycolonycraft.postbox

import graycolonycraft.building.Building
import graycolonycraft.building.Hands
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.PassingStorageException
import graycolonycraft.colony.PostOrder
import graycolonycraft.composter.HutsWorld
import graycolonycraft.courier.CourierFeature
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.worlddata.ENDED
import graycolonycraft.worlddata.Entries
import graycolonycraft.worlddata.Journal
import graycolonycraft.worlddata.Journals
import graycolonycraft.worlddata.isOnDisk
import org.bukkit.Chunk
import org.bukkit.Material
import org.bukkit.block.Container
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataContainer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID

private val LOG = Material.OAK_LOG
private val STONE = Material.STONE

/** Of each there is so much in the Warehouse. */
private const val THERE = 1000

private const val AUTOSAVE = 6000

/**
 * The server is gone at once while a courier fills the orders of a Postbox. The data of the world, the chunk of the box and all other chunks are on the
 * disk as they were at one of two moments each, and the database as it was at the end.
 */
internal class OrdersAfterCrashTest : HutsWorld() {
    private lateinit var box: Building
    private var canStore = true
    override val storage = object : MemoryStorage() {
        override fun leave(order: UUID, left: Int) = if (canStore) super.leave(order, left) else throw PassingStorageException(RuntimeException("planned"))
    }
    private lateinit var atFirst: List<() -> Unit>

    override fun features(shared: Shared): List<Running> {
        Journals(plugin, shared.colonies) { AUTOSAVE }.start()
        return listOf(CourierFeature.start(shared), PostboxFeature.start(shared))
    }

    @BeforeEach
    fun setUp() {
        box = building(POSTBOX, 20, -20)
        building(CourierFeature.TYPE, -10, -40).also { worker(it, "courier") }
        begin()
        put(house, LOG, THERE)
        put(house, STONE, THERE)
        atFirst = saved()
    }

    @AfterEach
    fun forget() = Journal.endAll()

    private fun order(type: Material, count: Int) = service.order(box, type.key.toString(), count) {}

    private fun left(type: Material) = service.orderedIn(box)[type] ?: 0

    private fun PersistentDataContainer.becomes(entries: ByteArray) {
        keys.toList().forEach(::remove)
        Entries.putInto(this, entries)
    }

    /** What is there now, as a function that puts it back. */
    private fun savedWorld(): () -> Unit {
        Journal.of(world)!!.save()
        val data = Entries.of(world.persistentDataContainer)
        return { world.persistentDataContainer.becomes(data) }
    }

    private fun savedChunks(ofBox: Boolean): () -> Unit {
        val its = world.getBlockAt(place(box.corner)).chunk.chunkKey
        val chunks: List<Chunk> = (-5..5).flatMap { x -> (-5..5).map { z -> world.getChunkAt(x, z) } }.filter { (it.chunkKey == its) == ofBox }
        val data = chunks.map { Entries.of(it.persistentDataContainer) }
        val keys = chunks.map { it.chunkKey }.toSet()
        val blocks = storage.buildings.flatMap { stores.containersOf(world, it) }.map { world.getBlockAt(place(it.chest)) }.filter { it.chunk.chunkKey in keys }
            .map { block -> Triple(block, block.blockData.clone(), (block.getState(false) as Container).inventory.contents.map { it?.clone() }) }
        return {
            chunks.zip(data).forEach { (chunk, own) -> chunk.persistentDataContainer.becomes(own) }
            for ((block, state, things) in blocks) {
                block.blockData = state
                (block.getState(false) as Container).inventory.contents = things.map { it?.clone() }.toTypedArray()
            }
        }
    }

    private fun saved() = listOf(savedWorld(), savedChunks(true), savedChunks(false))

    private fun inHands(type: Material) = world.persistentDataContainer.keys.filter { it.key.startsWith(Hands.ITEMS) }
        .sumOf { key -> Hands.lotsIn(world.persistentDataContainer, world, UUID.fromString(key.key.removePrefix(Hands.ITEMS))).filter { it.type == type }.sumOf { it.count } }

    /** Nobody puts anything down or stores anything. */
    private fun kill(): Map<UUID, List<PostOrder>> {
        waitForStorage()
        val stored = storage.loadOrders()
        ends()
        service.close()
        Journal.endAll()
        return stored
    }

    /** The next start, with [parts] on the disk. */
    private fun start(parts: List<() -> Unit>, stored: Map<UUID, List<PostOrder>>) {
        parts.forEach { it() }
        world.persistentDataContainer.remove(ENDED)
        storage.orders.clear()
        storage.orders.putAll(stored)
        begin()
    }

    private fun waitForStorage() {
        var done = false
        service.keepInStore(colony, "minecraft:dirt", 0) { done = true }
        for (i in 1..2000) if (!done) {
            Thread.sleep(1)
            ticks(1)
        }
        assertTrue(done)
    }

    private fun isDone() = service.ordersIn(box).isEmpty() && Journal.of(world)!!.save().let { inHands(LOG) + inHands(STONE) == 0 }

    private fun assertFits(ordered: Map<Material, Int>, what: String) {
        for ((type, count) in ordered) assertEquals(count, count(box, type) + left(type), "$type in the box ${count(box, type)} and still to come ${left(type)}, $what")
    }

    /** What was ordered is in the box or still to come, and all is there once. */
    private fun assertRight(ordered: Map<Material, Int>, what: String) {
        assertFits(ordered, what)
        for (type in ordered.keys) assertEquals(THERE, all(type) + inHands(type), "$type in all, $what")
    }

    /**
     * Kills it [late] ticks after the second of two saves with [between] ticks in between, the first one at each of [moments]. Each choice of what is on the
     * disk from which save. [meanwhile] does something between the two.
     */
    private fun kills(
        ordered: Map<Material, Int>, moments: Iterable<Int>, between: Int = 20, late: Int = 20, goesOn: Boolean = true,
        meanwhile: () -> Unit = {}, check: (String) -> Unit = { assertRight(ordered, it) },
    ) {
        kill()
        val seen = HashSet<Int>()
        for (moment in moments) {
            start(atFirst, emptyMap())
            ordered.forEach(::order)
            ticks(moment)
            val first = saved()
            ticks(between / 2)
            meanwhile()
            ticks(between / 2)
            val second = saved()
            ticks(late)
            val stored = kill()
            for (which in 0..7) {
                val what = "killed $late ticks after $moment + $between, later are $which"
                start(List(3) { if (which shr it and 1 == 1) second[it] else first[it] }, stored)
                check(what)
                seen += ordered.keys.sumOf { count(box, it) }
                // To the end only now and then: it takes long.
                if (goesOn && (moment + which) % 5 == 0) {
                    until("all is brought, $what") { isDone() }
                    check("at the end, $what")
                }
                kill()
            }
        }
        // There were kills before the first load and after it.
        assertTrue(0 in seen && seen.size > 1, "$seen")
    }

    @Test
    fun `after a kill what is still to come fits to what is in the box`() = kills(mapOf(LOG to 900, STONE to 300), 0..80 step 3)

    @Test
    fun `an order that was full is open again when the box was not saved`() = kills(mapOf(LOG to 64), 0..40 step 3, late = 300)

    @Test
    fun `a full box gets what it has no room for when there is some`() {
        val inventory = { chestsOf(box).single() }
        kills(mapOf(LOG to 900, STONE to 300), 0..60 step 6, goesOn = false, meanwhile = {
            for (i in 0 until inventory().size) if (inventory().getItem(i) == null) inventory().setItem(i, ItemStack.of(Material.SHIELD))
        })
    }

    @Test
    fun `a cancelled order stays cancelled, and the other one goes on`() {
        fun isCancelled() {
            service.ordersIn(box).filter { it.item == "minecraft:stone" }.forEach { service.cancel(box, it) {} }
        }
        kills(mapOf(LOG to 900, STONE to 300), 0..60 step 6, meanwhile = ::isCancelled) { what ->
            assertFits(mapOf(LOG to 900), what)
            assertTrue(left(STONE) == 0 || count(box, STONE) + left(STONE) == 300, what)
            for (type in listOf(LOG, STONE)) assertEquals(THERE, all(type) + inHands(type), "$type in all, $what")
        }
    }

    @Test
    fun `the orders of a broken box do not come back`() {
        var gone = false
        kill()
        for (moment in 0..60 step 10) {
            if (box !in storage.buildings) storage.buildings += box
            start(atFirst, emptyMap())
            order(LOG, 900)
            ticks(moment)
            val before = saved()
            gone = false
            service.remove(box) { gone = true }
            until("it is gone") { Thread.sleep(1); gone }
            ticks(2 * AUTOSAVE + 400)
            val stored = kill()
            assertEquals(emptyMap<UUID, List<PostOrder>>(), stored)
            start(before, stored)
            assertEquals(emptyMap<Material, Int>(), service.orderedIn(box))
            ticks(2 * AUTOSAVE + 400)
            val lying = (world.getBlockAt(place(box.corner)).getState(false) as Container).inventory.contents.filterNotNull().sumOf { it.amount }
            Journal.of(world)!!.save()
            assertEquals(THERE, all(LOG) + lying + inHands(LOG), "broken at $moment")
            assertEquals(emptyMap<UUID, List<PostOrder>>(), kill())
        }
    }

    /** What came into the Warehouse after its last save was not there after all, so it cannot be in the box either. */
    @Test
    fun `what is taken out of the box again after a kill is still to come`() {
        val bricks = Material.BRICKS
        var wasTaken = false
        kills(mapOf(bricks to 50), 0..20 step 5, between = 160, goesOn = false, meanwhile = { put(house, bricks, 50) }) { what ->
            assertFits(mapOf(bricks to 50), what)
            assertTrue(all(bricks) + inHands(bricks) <= 50, what)
            if (what.endsWith(" 2")) wasTaken = wasTaken || left(bricks) == 50
        }
        assertTrue(wasTaken)
    }

    @Test
    fun `a second kill right after the start changes nothing`() {
        val ordered = mapOf(LOG to 900)
        kill()
        for (moment in 0..60 step 10) {
            start(atFirst, emptyMap())
            order(LOG, 900)
            ticks(moment)
            val first = saved()
            ticks(20)
            val second = saved()
            val stored = kill()
            for (which in 0..7) {
                val parts = List(3) { if (which shr it and 1 == 1) second[it] else first[it] }
                for (again in 0..7) {
                    start(parts, stored)
                    val third = saved()
                    val then = kill()
                    start(List(3) { if (again shr it and 1 == 1) third[it] else parts[it] }, then)
                    assertFits(ordered, "killed after $moment, $which and $again")
                    kill()
                }
            }
        }
    }

    @Test
    fun `it is stored when the box is surely on the disk, and not before`() {
        order(LOG, 64)
        until("all has come") { left(LOG) == 0 }
        ticks(2 * AUTOSAVE)
        waitForStorage()
        assertEquals(listOf(64), storage.loadOrders().getValue(box.id).map { it.left })
        ticks(300)
        waitForStorage()
        assertEquals(emptyList<PostOrder>(), storage.loadOrders()[box.id])
        assertEquals(emptyMap<UUID, Int>(), service.leftIn(box))
    }

    @Test
    fun `when the storage fails at a clean stop the next start asks the box`() {
        order(LOG, 900)
        until("the first load has come") { left(LOG) in 1..899 }
        ends()
        canStore = false
        Journal.endAll { service.isOnDisk(it) }
        assertFalse(world.persistentDataContainer.has(ENDED))
        service.close()
        assertEquals(listOf(900), storage.loadOrders().getValue(box.id).map { it.left })
        begin()
        assertRight(mapOf(LOG to 900), "after the start")
        canStore = true
        until("all is brought") { isDone() }
        assertRight(mapOf(LOG to 900), "at the end")
    }

    @Test
    fun `after a clean stop the storage knows all, and no chunk is loaded for it`() {
        order(LOG, 900)
        until("the first load has come") { left(LOG) in 1..899 }
        ends()
        Journal.endAll { service.isOnDisk(it) }
        assertTrue(world.persistentDataContainer.has(ENDED))
        val before = left(LOG)
        service.close()
        assertEquals(listOf(before), storage.loadOrders().getValue(box.id).map { it.left })
        val chunk = world.getBlockAt(place(box.corner)).chunk
        world.unloadChunk(chunk)
        begin()
        assertFalse(world.isChunkLoaded(chunk.x, chunk.z))
        world.loadChunk(chunk)
        assertRight(mapOf(LOG to 900), "after the start")
        until("all is brought") { isDone() }
        assertRight(mapOf(LOG to 900), "at the end")
    }
}
