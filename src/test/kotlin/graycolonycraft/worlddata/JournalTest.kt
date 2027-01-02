package graycolonycraft.worlddata

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Hands
import graycolonycraft.building.Look
import graycolonycraft.building.Stock
import graycolonycraft.building.at
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Claim
import org.bukkit.Chunk
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.block.Barrel
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import java.util.logging.Handler
import java.util.logging.LogRecord
import kotlin.random.Random

private const val LOG = 4

/** What a crash leaves on the disk: the data of the world and each chunk of another moment. Nothing may be there twice after it. */
class JournalTest {
    private lateinit var server: ServerMock
    private lateinit var plugin: Plugin
    private lateinit var world: WorldMock
    private lateinit var journal: Journal
    private val log = mutableListOf<String>()
    private var onSave: (Boolean) -> Unit = {}

    /** Three barrels, each in a chunk of its own, and as many pieces of ground and of wall. */
    private val barrels = listOf(3, 40, 75).map { Triple(it, 5, 8) }
    private val ground = IntArray(barrels.size)
    private val wall = IntArray(barrels.size)

    private class Page(val things: List<ItemStack?>, val number: Long?, val lines: String?, val ground: Int, val wall: Int)

    @BeforeEach
    fun setUp() {
        server = MockBukkit.mock()
        plugin = MockBukkit.createMockPlugin()
        plugin.logger.addHandler(object : Handler() {
            override fun publish(record: LogRecord) { log += record.message }
            override fun flush() = Unit
            override fun close() = Unit
        })
        world = object : WorldMock(Material.GRASS_BLOCK, 4) {
            override fun save(flush: Boolean) = onSave(flush)
        }.also { it.name = "land"; server.addWorld(it) }
        barrels.forEach { (x, y, z) -> world.getBlockAt(x, y, z).type = Material.BARREL }
        journal = Journal.begin(world, 12_000)
    }

    @AfterEach
    fun tearDown() {
        Journal.endAll()
        MockBukkit.unmock()
    }

    private fun place(i: Int) = barrels[i].let { (x, y, z) -> world.getBlockAt(x, y, z) }
    private fun barrel(i: Int) = (place(i).getState(false) as Barrel).inventory
    private fun chunk(i: Int): Chunk = place(i).chunk
    private fun beside(i: Int): BlockPosition = place(i).getRelative(0, 3, 0).at()

    private fun store(i: Int) = Stock(
        world, Building(UUID(0, 1), UUID(0, 2), Blueprints.TOWN_HALL.name, 1, place(i).at(), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH, "Medieval"), place(i).at(), "the barrel",
    )

    private fun pageOf(i: Int) = chunk(i).persistentDataContainer.run {
        Page(barrel(i).contents.map { it?.clone() }, get(NUMBER, PersistentDataType.LONG), read(LINES), ground[i], wall[i])
    }

    private fun worldNow(): ByteArray = Entries.of(world.persistentDataContainer)

    /** The server starts with this on its disk. */
    private fun startWith(data: ByteArray, pages: List<Page>) {
        world.persistentDataContainer.keys.toList().forEach(world.persistentDataContainer::remove)
        Entries.putInto(world.persistentDataContainer, data)
        pages.forEachIndexed { i, page ->
            barrel(i).contents = page.things.map { it?.clone() }.toTypedArray()
            ground[i] = page.ground
            wall[i] = page.wall
            chunk(i).persistentDataContainer.run {
                if (page.number == null) remove(NUMBER) else set(NUMBER, PersistentDataType.LONG, page.number)
                if (page.lines == null) remove(LINES) else write(LINES, page.lines)
            }
        }
        AfterCrash(plugin, world, listOf(Claim(world.key.toString(), 2, 0, 5))).run()
    }

    private fun worth(type: Material, count: Int) = if (type == Material.OAK_LOG) count * LOG else if (type == Material.OAK_PLANKS) count else 0

    private fun inHands() = world.persistentDataContainer.keys.filter { it.key.startsWith(Hands.ITEMS) }
        .flatMap { Hands.lotsIn(world.persistentDataContainer, world, UUID.fromString(it.key.removePrefix(Hands.ITEMS))) }.sumOf { worth(it.type, it.count) }

    private fun inBarrels() = barrels.indices.sumOf { i -> barrel(i).contents.filterNotNull().sumOf { worth(it.type, it.amount) } }

    private fun all() = inHands() + inBarrels() + (ground.sum() + wall.sum()) * LOG

    private fun hands(whose: UUID) = Hands().also { it.isCarriedFor(world, whose) }

    /** Each way in which the chests and the world can be of different moments, for one stack that goes from one chest into another. */
    @Test
    fun `a stack that is carried from chest to chest is there once, whatever was saved when`() {
        barrel(0).addItem(ItemStack.of(Material.OAK_LOG, 50))
        val who = hands(UUID(1, 1))
        val moments = mutableListOf<Pair<ByteArray, List<Page>>>()
        fun moment() {
            journal.save()
            moments += worldNow() to barrels.indices.map(::pageOf)
        }
        moment()
        assertTrue(who.takeOutOf(store(0), "oak_log", 50))
        moment()
        who.putInto(store(1), Material.OAK_LOG, 20)
        moment()
        who.putInto(store(1), Material.OAK_LOG)
        moment()
        for (w in moments.indices) for (a in moments.indices) for (b in moments.indices) {
            startWith(moments[w].first, listOf(moments[a].second[0], moments[b].second[1], moments[0].second[2]))
            assertEquals(50 * LOG, all(), "world $w, chests $a and $b")
            // And when that start breaks off as soon as it is saved.
            val hands = inHands()
            startWith(worldNow(), barrels.indices.map(::pageOf))
            assertEquals(50 * LOG to hands, all() to inHands(), "the second time, world $w, chests $a and $b")
        }
    }

    private enum class Act { FETCH, BRING, DIG, BUILD, MAKE, HAND_OVER, SAVE }

    /**
     * Four people at three chests, who do all but what one of [without] is. The only thing that can be there twice is a block that was dug out in one
     * chunk and stands in another one: nobody takes a wall down again.
     */
    private fun crashes(vararg without: Act) {
        val acts = Act.entries - without.toSet()
        var lost = 0
        repeat(ROUNDS) { round ->
            val random = Random(round)
            Journal.endAll()
            startWith(Entries.NONE, barrels.indices.map { Page(listOf(ItemStack.of(Material.OAK_LOG, 64)), null, null, 40, 0) })
            journal = Journal.begin(world, 12_000)
            val start = all()
            val people = List(4) { hands(UUID(2, it.toLong())) }
            val worlds = mutableListOf<ByteArray>()
            val pages = barrels.indices.map { mutableListOf<Page>() }
            fun save() {
                journal.save()
                worlds += worldNow()
            }
            save()
            repeat(STEPS) {
                barrels.indices.forEach { pages[it] += pageOf(it) }
                val one = people.random(random)
                val i = random.nextInt(barrels.size)
                val type = if (random.nextBoolean()) Material.OAK_LOG else Material.OAK_PLANKS
                val some = random.nextInt(1, 20)
                when (acts.random(random)) {
                    Act.FETCH -> one.takeOutOf(store(i), type.key.key, minOf(some, store(i).count(type.key.key)))
                    Act.BRING -> one.putInto(store(i), type)
                    Act.DIG -> if (ground[i] > 0) { ground[i]--; one.add(Material.OAK_LOG, 1, beside(i)) }
                    Act.BUILD -> if (one.pay("oak_log", 1, beside(i))) wall[i]++
                    Act.MAKE -> minOf(some, one.count(Material.OAK_LOG)).let { if (it > 0) one.make(mapOf(Material.OAK_LOG to it), Material.OAK_PLANKS, it * LOG) }
                    Act.HAND_OVER -> people.random(random).let { if (it !== one) one.addAll(it) }
                    Act.SAVE -> save()
                }
                if (random.nextInt(4) == 0) server.scheduler.performTicks(150)
            }
            assertEquals(start, all() - inHands() + people.sumOf { who -> who.contents.entries.sumOf { worth(it.key, it.value) } }, "round $round, without a crash")
            barrels.indices.forEach { pages[it] += pageOf(it) }
            repeat(CRASHES) {
                startWith(worlds.random(random), pages.map { it.random(random) })
                assertTrue(all() <= start, "round $round, crash $it: ${all()} of $start")
                lost += start - all()
            }
        }
        // In quarters of a log: in a crash half a log on the average, out of more than three hundred.
        assertTrue(lost <= 2 * ROUNDS * CRASHES, "$lost are lost in ${ROUNDS * CRASHES} crashes")
    }

    @Test
    fun `nothing is ever there twice when they dig, make things and hand them over`() = crashes(Act.BUILD)

    @Test
    fun `nothing is ever there twice when they build, make things and hand them over`() = crashes(Act.DIG)

    /** All is saved when the server stops, and it may be killed while it does. Only a world whose chunks are all on the disk may say that it has ended. */
    @Test
    fun `a stop that is broken off at any moment loses and doubles nothing`() {
        barrel(0).addItem(ItemStack.of(Material.OAK_LOG, 50))
        val who = hands(UUID(1, 1))
        journal.save()
        val before = barrels.indices.map(::pageOf)
        who.takeOutOf(store(0), "oak_log", 50)
        who.putInto(store(1), Material.OAK_LOG, 30)
        who.saveTo(world, UUID(1, 1))
        val saves = mutableListOf<Pair<ByteArray, List<Page>>>()
        onSave = { flush ->
            assertTrue(flush)
            assertFalse(world.persistentDataContainer.has(ENDED))
            saves += worldNow() to barrels.indices.map(::pageOf)
        }
        Journal.endAll()
        onSave = {}
        assertTrue(world.persistentDataContainer.has(ENDED))
        val data = worldNow()
        val (during, after) = saves.single()
        for (a in listOf(before, after)) for (b in listOf(before, after)) {
            startWith(during, listOf(a[0], b[1], after[2]))
            assertEquals(50 * LOG, all())
        }
        startWith(data, after)
        assertFalse(world.persistentDataContainer.has(ENDED))
        assertEquals(50 * LOG, all())
        assertEquals(20 * LOG, inHands())
        assertEquals(20, Hands.takeFrom(world, UUID(1, 1))!!.count(Material.OAK_LOG))
        assertNull(Hands.takeFrom(world, UUID(1, 1)))
    }

    /** A stop after which the lines and the hands still tell of places in two chunks. */
    private fun stopWithPlaces() {
        barrel(0).addItem(ItemStack.of(Material.OAK_LOG, 50))
        val who = hands(UUID(1, 1))
        who.takeOutOf(store(0), "oak_log", 50)
        who.putInto(store(1), Material.OAK_LOG, 30)
        who.make(mapOf(Material.OAK_LOG to 5), Material.OAK_PLANKS, 5 * LOG)
        who.saveTo(world, UUID(1, 1))
        Journal.endAll()
        assertTrue(world.persistentDataContainer.has(LINES))
        assertTrue(Hands.lotsIn(world.persistentDataContainer, world, UUID(1, 1)).all { lot -> lot.pieces.all { it.at != null } })
        barrels.indices.forEach { assertTrue(world.unloadChunk(chunk(it))) }
    }

    private fun start() = AfterCrash(plugin, world, listOf(Claim(world.key.toString(), 2, 0, 5))).run()

    @Test
    fun `after a clean stop no chunk is loaded, and everybody has what he had`() {
        stopWithPlaces()
        start()
        assertEquals(0, world.loadedChunks.size)
        assertEquals(20 * LOG, inHands())
        assertEquals(50 * LOG, all())
        // And a crash later on finds everything as the stop has left it.
        journal = Journal.begin(world, 12_000)
        journal.save()
        start()
        assertEquals(50 * LOG, all())
        assertEquals(20 * LOG, inHands())
    }

    @Test
    fun `a world that could not be saved at the stop has not ended`() {
        onSave = { error("the disk is full") }
        Journal.endAll()
        assertFalse(world.persistentDataContainer.has(ENDED))
    }

    /** Before the first save with these numbers nobody has done anything that a chunk could know of. */
    @Test
    fun `a world from before all this loads no chunk either`() {
        world.persistentDataContainer.set(key("hands_${UUID(1, 1)}"), PersistentDataType.STRING, "OAK_LOG=7")
        barrels.indices.forEach { assertTrue(world.unloadChunk(chunk(it))) }
        start()
        assertEquals(0, world.loadedChunks.size)
        assertTrue(world.persistentDataContainer.has(NUMBER))
        assertEquals(7, Hands.takeFrom(world, UUID(1, 1))!!.count(Material.OAK_LOG))
    }

    private fun key(name: String) = NamespacedKey(NAMESPACE, name)

    @Test
    fun `what an older version has written is read, and an item that the game does not know is left out`() {
        val whose = UUID(1, 1)
        world.persistentDataContainer.set(key("hands_$whose"), PersistentDataType.STRING, "OAK_LOG=12 MOON_DUST=3 STONE=200")
        // Of a later version, before the older one was there again.
        world.persistentDataContainer.write(key("lots_$whose"), "1,1,oak_log,5")
        startWith(worldNow(), barrels.indices.map(::pageOf))
        val hands = Hands.takeFrom(world, whose)!!
        assertEquals(mapOf(Material.OAK_LOG to 12, Material.STONE to 200), hands.contents.toMap())
        assertTrue(hands.take(Material.STONE, 200))
    }

    @Test
    fun `hands that cannot be read are left to whoever wants them, and the others are there`() {
        world.persistentDataContainer.set(key("hands_${UUID(1, 1)}"), PersistentDataType.STRING, "OAK_LOG=many")
        world.persistentDataContainer.set(key("hands_${UUID(1, 2)}"), PersistentDataType.STRING, "OAK_LOG=7")
        startWith(worldNow(), barrels.indices.map(::pageOf))
        assertEquals(7, Hands.takeFrom(world, UUID(1, 2))!!.count(Material.OAK_LOG))
    }

    /** Nothing of it is left out before the whole world is saved: one chunk may be from before all of it, and the other from after it. */
    @Test
    fun `what gets too long is kept until the whole world is saved, and nothing is there twice`() {
        barrel(0).addItem(ItemStack.of(Material.OAK_LOG, 64))
        val who = hands(UUID(1, 1))
        journal.save()
        val before = barrels.indices.map(::pageOf)
        repeat(1500) {
            who.takeOutOf(store(0), "oak_log", 1)
            who.putInto(store(1), Material.OAK_LOG)
            who.takeOutOf(store(1), "oak_log", 1)
            who.putInto(store(0), Material.OAK_LOG)
        }
        who.takeOutOf(store(0), "oak_log", 64)
        who.putInto(store(1), Material.OAK_LOG)
        fun lines() = chunk(1).persistentDataContainer.read(LINES)!!
        assertTrue(lines().length > LONGEST)
        assertTrue(journal.isFull)
        val data = worldNow()
        val after = barrels.indices.map(::pageOf)
        journal.save()
        val later = worldNow()
        // As soon as all is saved.
        journal.wasSavedWhole()
        assertFalse(journal.isFull)
        server.scheduler.performTicks(201)
        who.add(Material.DIRT, 1, place(1).at())
        assertEquals(1, lines().split('\n').size)
        journal.save()
        assertFalse(world.persistentDataContainer.has(LINES))
        for (one in listOf(data, later)) for (a in listOf(before, after)) for (b in listOf(before, after)) {
            startWith(one, listOf(a[0], b[1], after[2]))
            assertTrue(all() <= 64 * LOG, "${all()}")
        }
    }

    /** Somebody has very many things out of a chest, one by one. */
    @Test
    fun `however much somebody carries, it is known where it comes from`() {
        barrel(0).contents = Array(27) { ItemStack.of(Material.OAK_LOG, 64) }
        val before = barrels.indices.map(::pageOf)
        val who = hands(UUID(1, 1))
        repeat(27 * 64) { who.takeOutOf(store(0), "oak_log", 1) }
        journal.save()
        assertTrue(journal.isFull)
        val data = worldNow()
        startWith(data, before)
        assertEquals(27 * 64 * LOG, all())
    }

    @Test
    fun `old lines go`() {
        val who = hands(UUID(1, 1))
        who.add(Material.OAK_LOG, 1, place(0).at(), inOneGo = true)
        who.take(Material.OAK_LOG, 1, place(0).at(), inOneGo = true)
        server.scheduler.performTicks(12_001)
        who.add(Material.OAK_LOG, 1, place(0).at())
        assertEquals(1, chunk(0).persistentDataContainer.read(LINES)!!.split('\n').size)
        journal.save()
        assertFalse(world.persistentDataContainer.has(LINES))
    }

    @Test
    fun `a world that was unloaded and saved has ended, and one whose unloading was called off has not`() {
        journal.save()
        assertFalse(world.persistentDataContainer.has(ENDED))
        assertFalse(journal.goesOn())
        journal.end { it.save(true) }
        assertTrue(world.persistentDataContainer.has(ENDED))
        assertTrue(journal.goesOn())
        assertFalse(world.persistentDataContainer.has(ENDED))
    }

    /** The server writes the data of the world only when they have changed. */
    @Test
    fun `without a change a save writes nothing`() {
        val who = hands(UUID(1, 1))
        who.add(Material.OAK_LOG, 5, place(0).at())
        journal.save()
        val before = worldNow()
        server.scheduler.performTicks(200)
        journal.save()
        assertTrue(before.contentEquals(worldNow()))
    }

    /** What one does in one go at a wall or in a tunnel is one line, and not one for each block. */
    @Test
    fun `blocks that go one after the other are one line`() {
        val who = hands(UUID(1, 1))
        repeat(20) { who.add(Material.OAK_LOG, 1, beside(0)) }
        repeat(15) { who.pay("oak_log", 1, beside(0)) }
        assertEquals(2, chunk(0).persistentDataContainer.read(LINES)!!.split('\n').size)
    }

    private companion object {
        const val ROUNDS = 300
        const val CRASHES = 20
        const val STEPS = 40
    }
}
