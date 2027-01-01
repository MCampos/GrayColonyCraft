package graycolonycraft.colony

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.storage.SqliteColonyStorage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import java.sql.DriverManager
import java.time.Instant
import java.util.UUID
import java.util.logging.Logger

private val SIZES = listOf(176, 208, 240, 272, 336)

/** How large the land of a colony is, and how far colonies are apart. On a real database file where something is stored. */
class LandTest {
    @TempDir
    lateinit var folder: Path
    private val file get() = folder.resolve("colonies.db")
    private val home = colony("Alpha")

    private fun hall(colony: Colony, level: Int, state: BuildingState = BuildingState.FINISHED) = Building(
        UUID.randomUUID(), colony.id, Blueprints.TOWN_HALL.name, level, colony.centre, Look.SOUTH, state, Instant.ofEpochMilli(1_800_000_000_456),
    )

    /** As a stop or a crash leaves it: nothing but what is in the file goes over to the next one. */
    private fun <T> run(work: (ColonyService) -> T): T {
        val service = ColonyService(SqliteColonyStorage(file), { it.run() }, Logger.getAnonymousLogger().apply { useParentHandlers = false })
        return try {
            work(service)
        } finally {
            service.close()
        }
    }

    private fun store(vararg colonies: Colony, work: (SqliteColonyStorage) -> Unit = {}) = SqliteColonyStorage(file).use { storage ->
        // From a time when colonies could be nearer to each other: no rule is asked.
        colonies.forEachIndexed { i, colony ->
            assertNull(storage.create(colony.copy(centre = colony.centre.copy(x = 100_000 * (i + 1)))))
            sql("UPDATE colony SET center_x = ${colony.centre.x} WHERE id = '${colony.id}'")
        }
        work(storage)
    }

    private fun sql(sql: String) = DriverManager.getConnection("jdbc:sqlite:$file").use { it.createStatement().use { one -> one.execute(sql) } }
    private fun levels() = SqliteColonyStorage(file).use { it.loadAll() }.associate { it.name to it.level }

    @ParameterizedTest
    @ValueSource(ints = [1, 2, 3, 4, 5])
    fun `each level has its size, the same to all sides of the centre chunk`(level: Int) {
        val land = home.claimAt(level)
        assertEquals(SIZES[level - 1], land.blocks)
        val (from, to) = land.square.xs.run { first to last }
        assertEquals(SIZES[level - 1], to - from + 1)
        assertEquals(0 - from, to - 15)
        for ((x, z) in listOf(from to from, to to to, from to to)) assertTrue(land.containsBlock(home.centre.world, x, z))
        for ((x, z) in listOf(from - 1 to 0, to + 1 to 0, 0 to from - 1, 0 to to + 1)) assertFalse(land.containsBlock(home.centre.world, x, z))
    }

    @Test
    fun `199 blocks are too few and 200 are enough, straight and from corner to corner`() {
        val one = Square(0..175, 0..175)
        fun away(x: Int, z: Int) = one.distanceTo(Square(176 + x..176 + x + 175, 176 + z..176 + z + 175))
        for (blocks in listOf(199, 200, 201)) {
            for (found in listOf(away(blocks, -176), away(-176, blocks), away(blocks, blocks), away(blocks, 0), away(-352 - blocks, 0), away(0, -352 - blocks))) {
                assertEquals(blocks, found)
            }
        }
        assertEquals(144, away(144, 144))
        assertEquals(0, away(0, 0))
        assertEquals(0, away(-10, -10))
    }

    /** Land is made of whole chunks: 192 blocks are the last that are too few, and 208 the first that are enough. */
    @ParameterizedTest
    @CsvSource("23,0", "0,23", "23,23", "-23,0", "0,-23", "-23,23", "20,20")
    fun `a new colony that is too near is refused, and where it is sent to there is room`(x: Int, z: Int) {
        val colonies = Colonies(listOf(home))
        val new = colony("Beta", x = x * 16 + 7, z = z * 16 + 11)
        val refusal = colonies.refusalFor(new) as Refusal.TooClose
        assertEquals(home, refusal.existing)
        assertEquals(16 * (maxOf(kotlin.math.abs(x), kotlin.math.abs(z)) - 11), refusal.distance)
        fun moved(blocks: Int) = new.copy(
            centre = when (refusal.way) {
                "east" -> new.centre.copy(x = new.centre.x + blocks)
                "west" -> new.centre.copy(x = new.centre.x - blocks)
                "south" -> new.centre.copy(z = new.centre.z + blocks)
                else -> new.centre.copy(z = new.centre.z - blocks)
            },
        )
        assertNull(colonies.refusalFor(moved(refusal.blocks)))
        assertTrue(colonies.refusalFor(moved(refusal.blocks - 1)) is Refusal.TooClose)
    }

    @Test
    fun `it counts from the edge as it is now, in the same world only, and the way out is clear of everybody`() {
        val large = home.copy(level = 5)
        val spot = colony("Beta", x = 24 * 16)
        assertNull(Colonies(listOf(home)).refusalFor(spot))
        assertEquals(128, (Colonies(listOf(large)).refusalFor(spot) as Refusal.TooClose).distance)
        assertNull(Colonies(listOf(large)).refusalFor(colony("Beta", world = "minecraft:the_nether")))
        // East would be nearest, but there is another one.
        val colonies = Colonies(listOf(home, colony("Gamma", x = 60 * 16)))
        val refusal = colonies.refusalFor(colony("Beta", x = 20 * 16)) as Refusal.TooClose
        assertEquals(home to 144, refusal.existing to refusal.distance)
        assertEquals("east" to 64, refusal.way to refusal.blocks)
        val between = Colonies(listOf(home, colony("Gamma", x = 46 * 16)))
        assertFalse((between.refusalFor(colony("Beta", x = 22 * 16)) as Refusal.TooClose).way == "east")
    }

    @ParameterizedTest
    @CsvSource("1,1", "3,3", "5,5")
    fun `a colony from before gets the size of its Town Hall at the first start, and keeps it`(level: Int, land: Int) {
        store(home) { it.add(hall(home, level)) }
        assertEquals(mapOf("Alpha" to 1), levels())
        repeat(2) {
            run { service ->
                assertEquals(land, service.all().single().level)
                assertEquals(SIZES[land - 1], service.all().single().claim.blocks)
                assertEquals(level, service.hallLevelOf(home))
            }
            assertEquals(mapOf("Alpha" to land), levels())
        }
    }

    @Test
    fun `it grows when the level is finished and not before, and a repair changes nothing`() {
        val ordered = hall(home, 3, BuildingState.UNDER_CONSTRUCTION)
        store(home) { it.add(ordered) }
        run { service ->
            // While it goes up it has the level below.
            assertEquals(2 to 2, service.hallLevelOf(home) to service.all().single().level)
            service.finish(ordered)
            service.untilWritten()
            assertEquals(3, service.all().single().level)
            service.replace(ordered.copy(state = BuildingState.UNDER_REPAIR)) {}
            service.untilWritten()
            assertEquals(3 to 3, service.hallLevelOf(home) to service.all().single().level)
        }
        run { assertEquals(3, it.all().single().level) }
    }

    /** What is handed in now comes after everything before. */
    private fun ColonyService.untilWritten() {
        val done = java.util.concurrent.CountDownLatch(1)
        restyle(all().first(), all().first().style) { done.countDown() }
        assertTrue(done.await(20, java.util.concurrent.TimeUnit.SECONDS))
    }

    @Test
    fun `a crash after the land is stored and before the Town Hall is leaves the land as large as it was`() {
        val ordered = hall(home, 3, BuildingState.UNDER_CONSTRUCTION)
        store(home) { it.add(ordered) }
        run {
            it.finish(ordered)
            it.untilWritten()
        }
        // That it is finished is not in the file: it goes up again.
        run { assertEquals(2 to 3, it.hallLevelOf(home) to it.all().single().level) }
        run {
            it.finish(ordered)
            it.untilWritten()
            assertEquals(3, it.all().single().level)
        }
    }

    @Test
    fun `a crash after the Town Hall is stored and before the land is, and the next start makes up for it`() {
        store(home) { it.add(hall(home, 3)) }
        sql("UPDATE colony SET level = 2")
        run { assertEquals(3, it.all().single().level) }
        assertEquals(mapOf("Alpha" to 3), levels())
    }

    @ParameterizedTest
    @CsvSource("-7,1", "0,1", "6,5", "9999999999,5")
    fun `a level in the file that there is not counts as the nearest one`(stored: Long, level: Int) {
        store(home)
        sql("UPDATE colony SET level = $stored")
        run { assertEquals(level, it.all().single().level) }
    }

    @Test
    fun `of two neighbours the one that grows later stops before the other, also after a restart`() {
        // 32 blocks between them: room for one step of each, or two of one.
        val other = colony("Beta", x = 13 * 16)
        val (first, second) = hall(home, 2, BuildingState.UNDER_CONSTRUCTION) to hall(other, 5, BuildingState.UNDER_CONSTRUCTION)
        store(home, other) {
            it.add(first)
            it.add(second)
        }
        // Level 5 under construction is level 4 until then, and has room for 3 only.
        run { service ->
            fun levels() = service.all().associate { it.name to it.level }
            assertEquals(mapOf("Alpha" to 1, "Beta" to 3), levels())
            service.finish(first)
            service.finish(second)
            service.untilWritten()
            assertEquals(mapOf("Alpha" to 1, "Beta" to 3), levels())
            assertEquals("Beta" to "Alpha", service.inTheWayOf(home)?.name to service.inTheWayOf(other)?.name)
            assertEquals(2 to 5, service.hallLevelOf(home) to service.hallLevelOf(other))
            val (one, two) = service.all().map { it.claim }
            assertFalse(one.overlaps(two))
        }
        repeat(2) { run { service -> assertEquals(mapOf("Alpha" to 1, "Beta" to 3), service.all().associate { it.name to it.level }) } }
    }

    @Test
    fun `two that finish at the same moment never overlap`() {
        val other = colony("Beta", x = 12 * 16)
        val halls = listOf(hall(home, 2, BuildingState.UNDER_CONSTRUCTION), hall(other, 2, BuildingState.UNDER_CONSTRUCTION))
        store(home, other) { halls.forEach(it::add) }
        run { service ->
            halls.forEach(service::finish)
            service.untilWritten()
            assertEquals(mapOf("Alpha" to 2, "Beta" to 1), service.all().associate { it.name to it.level })
        }
    }
}
