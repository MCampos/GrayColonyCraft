package graycolonycraft.colony

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.guard.GuardFeature
import graycolonycraft.storage.MIGRATIONS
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.logging.Logger

/** The land that Guard Towers add around the square of a colony, on a real database file. The square of Alpha has the chunks -5 to 5 along x and z. */
class TowerLandTest {
    @TempDir
    lateinit var folder: Path
    private val file get() = folder.resolve("colonies.db")
    private val home = colony("Alpha")

    private fun hall(level: Int, state: BuildingState = BuildingState.FINISHED) = Building(
        UUID.randomUUID(), home.id, Blueprints.TOWN_HALL.name, level, home.centre, Look.SOUTH, state, Instant.ofEpochMilli(1_800_000_000_456),
    )

    /** All its walls are in the chunk [x], [z]. */
    private fun tower(x: Int, z: Int, level: Int = 1, state: BuildingState = BuildingState.FINISHED, of: Colony = home): Building {
        val at = Building(UUID.randomUUID(), of.id, GuardFeature.TYPE, level, home.centre, Look.SOUTH, state, Instant.ofEpochMilli(1_800_000_000_789))
        val design = at.design!!
        val corners = listOf(Cell(0, 0, 0), Cell(design.width - 1, 0, design.depth - 1)).map(at.site::at)
        val corner = at.corner.copy(x = at.corner.x + 16 * x + 1 - corners.minOf { it.x }, z = at.corner.z + 16 * z + 1 - corners.minOf { it.z })
        return at.copy(corner = corner)
    }

    private fun <T> run(work: (ColonyService) -> T): T {
        val service = ColonyService(SqliteColonyStorage(file), { it.run() }, Logger.getAnonymousLogger().apply { useParentHandlers = false })
        return try {
            work(service)
        } finally {
            service.close()
        }
    }

    private fun sql(sql: String) = DriverManager.getConnection("jdbc:sqlite:$file").use { it.createStatement().use { one -> one.execute(sql) } }

    private fun store(vararg colonies: Colony, work: (SqliteColonyStorage) -> Unit = {}) = SqliteColonyStorage(file).use { storage ->
        colonies.forEachIndexed { i, colony ->
            assertNull(storage.create(colony.copy(centre = colony.centre.copy(x = 100_000 * (i + 1)))))
            sql("UPDATE colony SET center_x = ${colony.centre.x} WHERE id = '${colony.id}'")
        }
        work(storage)
    }

    private fun ColonyService.untilWritten() {
        val done = CountDownLatch(1)
        restyle(all().first(), all().first().style) { done.countDown() }
        assertTrue(done.await(20, TimeUnit.SECONDS))
    }

    private fun ColonyService.home() = all().single { it.name == "Alpha" }
    private fun chunks(xs: IntRange, zs: IntRange) = xs.flatMap { x -> zs.map { z -> LandChunk(x, z) } }.toSet()

    @ParameterizedTest
    @CsvSource("1,1", "2,1", "3,2", "4,2", "5,3")
    fun `a tower at the edge adds so many chunks each way, once it is finished`(level: Int, reach: Int) {
        val ordered = tower(5, 0, level, BuildingState.UNDER_CONSTRUCTION)
        store(home) { it.add(ordered) }
        run { service ->
            // While it goes up it has the land of the level below.
            val before = listOf(0, 1, 1, 2, 2)[level - 1]
            assertEquals(if (before == 0) emptySet<LandChunk>() else chunks(6..5 + before, -before..before), service.home().won.chunks)
            service.finish(ordered)
            service.untilWritten()
            assertEquals(chunks(6..5 + reach, -reach..reach), service.home().won.chunks)
        }
        run { assertEquals(chunks(6..5 + reach, -reach..reach), it.home().claim.outer.toSet()) }
    }

    @Test
    fun `towers from before win their land at the first start, and it stays when they are gone`() {
        val tower = tower(5, 5, 5)
        store(home) { it.add(tower) }
        val land = chunks(2..8, 2..8).filterTo(HashSet()) { it.x > 5 || it.z > 5 }
        run { service ->
            assertEquals(land, service.home().won.chunks)
            service.replace(tower.copy(state = BuildingState.UNDER_REPAIR)) {}
            service.untilWritten()
            service.remove(tower) {}
            service.untilWritten()
            assertEquals(land, service.home().won.chunks)
        }
        repeat(2) { run { assertEquals(land, it.home().won.chunks) } }
    }

    @ParameterizedTest
    @ValueSource(ints = [11, 12])
    fun `a file of an older version keeps its square, and its tower wins`(version: Int) {
        SqliteColonyStorage(file, MIGRATIONS).close()
        java.nio.file.Files.delete(file)
        DriverManager.getConnection("jdbc:sqlite:$file").use { connection ->
            connection.createStatement().use { one ->
                (MIGRATIONS.take(version).flatten() + (1..version).map { "INSERT INTO schema_version VALUES ($it, 7)" }).forEach(one::execute)
                val tower = tower(-5, 0, 3)
                one.execute("INSERT INTO colony (id, owner_uuid, name, world, center_x, center_y, center_z, level, created_at) VALUES ('${home.id}', '${home.owner}', 'Alpha', '${home.centre.world}', 0, 64, 0, 1, 5)")
                tower.corner.run {
                    one.execute(
                        "INSERT INTO building (id, colony_id, type, level, world, corner_x, corner_y, corner_z, direction, state, created_at) " +
                            "VALUES ('${tower.id}', '${home.id}', '${tower.type}', 3, '$world', $x, $y, $z, 'SOUTH', 'FINISHED', 6)",
                    )
                }
            }
        }
        SqliteColonyStorage(file).use { assertEquals(home.claim, it.loadAll().single().claim) }
        run { assertEquals(1 to chunks(-7..-6, -2..2), it.home().run { level to won.chunks }) }
    }

    @Test
    fun `it ends 3 chunks beyond the square, and goes on when the square has grown`() {
        // A tower on won land.
        store(home) { storage -> listOf(tower(5, 0, 5), tower(8, 0, 5)).forEach(storage::add) }
        run { service ->
            assertEquals(chunks(6..8, -3..3), service.home().won.chunks)
            val hall = hall(1, BuildingState.UNDER_CONSTRUCTION)
            service.add(hall) {}
            service.finish(hall)
            val higher = hall.copy(level = 2, state = BuildingState.UNDER_CONSTRUCTION)
            service.replace(higher) {}
            service.untilWritten()
            service.finish(higher)
            service.untilWritten()
            assertEquals(2, service.home().level)
            // What the square has grown over stays, and counts once.
            assertEquals(chunks(6..9, -3..3), service.home().won.chunks)
            val claim = service.home().claim
            assertEquals(chunks(7..9, -3..3), claim.outer.toSet())
            assertEquals(13 * 13 + 21, claim.chunks().size)
            assertEquals(claim.chunks().size, claim.chunks().toSet().size)
        }
    }

    @Test
    fun `it stops before the land of others, and takes nothing behind that`() {
        // The square of the other one begins at chunk 7, and has won a strip between the two, which leaves the corner behind it cut off.
        val other = colony("Beta", x = 12 * 16, z = 9 * 16)
        store(home, other) { it.add(tower(5, 3, 5)) }
        sql("INSERT INTO won_land VALUES ('${other.id}', 6, 4)")
        run { service ->
            val (one, two) = service.home() to service.all().single { it.name == "Beta" }
            assertFalse(one.claim.overlaps(two.claim) || two.claim.overlaps(one.claim))
            // Beta has x 7 to 17 and z 4 to 14, so what is left are the rows 0 to 3, and nothing of x 6 behind its strip but what hangs on the square.
            assertEquals(chunks(6..8, 0..3) + chunks(5..5, 6..6).let { chunks(2..6, 6..6) } + LandChunk(6, 5), one.won.chunks)
            assertTrue(service.at(home.centre.world, 6 * 16, 4 * 16)?.name == "Beta")
        }
    }

    @Test
    fun `land that no way leads to is not won`() {
        val colonies = Colonies(listOf(home, colony("Beta", x = 0, z = 11 * 16).copy(won = WonLand(chunks(6..6, -4..5)))))
        assertEquals(emptySet<LandChunk>(), colonies.grown(home, 1, listOf(TowerLand(6..8, -2..2))).won.chunks)
        assertEquals(chunks(6..8, -5..-5), colonies.grown(home, 1, listOf(TowerLand(6..8, -5..-5))).won.chunks.filter { it.z == -5 }.toSet())
    }

    @Test
    fun `the square of a neighbour does not grow over won land`() {
        // Four chunks between the squares: the tower takes three of them.
        val other = colony("Beta", x = 15 * 16)
        store(home, other) { it.add(tower(5, 0, 5)) }
        run { service ->
            val beta = service.all().single { it.name == "Beta" }
            assertEquals(9..9, service.home().claim.let { land -> (6..9).filter { !land.containsChunk(it, 0) }.let { it.first()..it.last() } })
            val colonies = Colonies(service.all())
            assertEquals(2, colonies.levelFor(beta, 5))
            assertEquals("Alpha", colonies.inTheWay(beta, 3)?.name)
        }
    }

    @Test
    fun `a new colony keeps its distance from won land too`() {
        val won = home.copy(won = WonLand(chunks(6..8, -3..3)))
        // The first square that is far enough from the plain one ends at 24 chunks.
        for ((z, distance) in listOf(0 to 160, 8 to 160, -8 to 160)) {
            val new = colony("Beta", x = 24 * 16, z = z * 16)
            assertNull(Colonies(listOf(home)).refusalFor(new))
            val refusal = Colonies(listOf(won)).refusalFor(new) as Refusal.TooClose
            assertEquals(distance, refusal.distance)
        }
        assertNull(Colonies(listOf(won)).refusalFor(colony("Beta", x = -24 * 16)))
        assertNull(Colonies(listOf(won)).refusalFor(colony("Beta", x = 27 * 16)))
        assertTrue(Colonies(listOf(won)).refusalFor(colony("Beta", x = 26 * 16)) is Refusal.TooClose)
    }

    @Test
    fun `a tower that moves wins at its new place, and keeps what it had`() {
        val tower = tower(5, 0)
        val new = tower(-5, 0, state = BuildingState.UNDER_CONSTRUCTION).copy(replaces = tower.id)
        store(home) {
            it.add(tower)
            it.add(new)
        }
        run { service ->
            service.finish(new)
            service.storeFinished(new)
            service.untilWritten()
            assertEquals(chunks(6..6, -1..1), service.home().won.chunks)
            var result: StoreResult? = null
            service.changeOver(new.copy(state = BuildingState.FINISHED), Instant.EPOCH) { result = it }
            service.untilWritten()
            service.untilWritten()
            assertEquals(StoreResult.STORED, result)
            assertEquals(chunks(6..6, -1..1) + chunks(-6..-6, -1..1), service.home().won.chunks)
        }
    }

    @Test
    fun `how much a tower would win is what it wins`() {
        store(home) { it.add(tower(5, 0)) }
        run { service ->
            fun promised(x: Int, z: Int, level: Int) = tower(x, z, level).let { service.landByTower(home, it.site, it.design!!) }
            assertEquals(listOf(0, 0, 3, 5, 7), listOf(promised(0, 0, 5), promised(5, 0, 1), promised(-5, 0, 1), promised(5, 5, 1), promised(5, 0, 3)))
            assertEquals(3, service.home().won.chunks.size)
        }
    }

    @Test
    fun `every chunk is asked for rightly, also those with gaps around them`() {
        val won = setOf(LandChunk(6, 0), LandChunk(7, 0), LandChunk(7, 1), LandChunk(7, 2), LandChunk(6, 2), LandChunk(-6, -6), LandChunk(0, -8))
        val claim = home.copy(won = WonLand(won)).claim
        val all = claim.chunks().toSet()
        for (x in -12..12) for (z in -12..12) {
            val isIn = x in -5..5 && z in -5..5 || LandChunk(x, z) in won
            assertEquals(isIn, LandChunk(x, z) in all)
            for (dx in listOf(0, 15)) for (dz in listOf(0, 15)) assertEquals(isIn, claim.containsBlock(home.centre.world, 16 * x + dx, 16 * z + dz), "$x $z")
        }
        assertFalse(claim.containsBlock("minecraft:the_nether", 0, 0))
        // Its corners are in, and the gap between them is not.
        assertFalse(claim.containsAll(home.centre.world, 6 * 16..8 * 16 - 1, 0..47))
        assertTrue(claim.containsAll(home.centre.world, 7 * 16..8 * 16 - 1, 0..47))
        assertEquals(16, claim.outsideBetween(5 * 16 + 8, 24, 7 * 16 + 8, 24))
        assertEquals(0, claim.outsideBetween(5 * 16 + 8, 8, 7 * 16 + 8, 8))
    }
}
