package graycolonycraft.road

import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.colony
import graycolonycraft.storage.SqliteColonyStorage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.DriverManager
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.logging.Logger

/** The roads in a real file. */
class RoadStorageTest {
    @TempDir
    lateinit var folder: Path
    private val file get() = folder.resolve("colonies.db")
    private val home = colony("Home")

    private fun road(kind: RoadKind = RoadKind.GRAVEL, state: RoadState = RoadState.LAYING) = Road(
        UUID.randomUUID(), home.id, "minecraft:overworld", kind, null, 3, state,
        listOf(
            RoadPoint(Spot(0, 64, 0), RoadPart.WAY), RoadPoint(Spot(8, 64, 0), RoadPart.BRIDGE), RoadPoint(Spot(12, 64, 0), RoadPart.WAY),
            RoadPoint(Spot(14, 66, 0), RoadPart.WAY), RoadPoint(Spot(14, 66, -9), RoadPart.WAY), RoadPoint(Spot(3, 65, 2), RoadPart.TORCH),
        ),
        Instant.ofEpochMilli(1000), Instant.ofEpochMilli(2000).plus(7, ChronoUnit.MICROS),
    )

    private fun <T> open(work: (SqliteColonyStorage) -> T): T = SqliteColonyStorage(file).use(work)
    private fun sql(vararg all: String) = DriverManager.getConnection("jdbc:sqlite:$file").use { db -> db.createStatement().use { one -> all.forEach(one::execute) } }

    @Test
    fun `a road comes back as it was, with its points in their order, and can change and go`() {
        val (one, two) = road() to road(RoadKind.PATH, RoadState.FINISHED).copy(createdAt = Instant.ofEpochMilli(1001))
        open {
            it.create(home, emptyList())
            it.add(one)
            it.add(two)
        }
        open { assertEquals(listOf(one, two), it.loadRoads().roads) }
        val better = two.copy(kind = RoadKind.STONE_BRICKS, builtKind = RoadKind.PATH, state = RoadState.LAYING, orderedAt = Instant.ofEpochMilli(5000))
        open {
            it.update(better)
            it.remove(one)
        }
        open { assertEquals(listOf(better), it.loadRoads().roads) }
        open { it.update(better.copy(builtKind = null)) }
        open { assertEquals(null, it.loadRoads().roads.single().builtKind) }
    }

    @Test
    fun `what this version does not know costs only that road, and stays in the file`() {
        val good = road()
        val changes = listOf(
            "UPDATE road SET state = 'DANCING' WHERE id = ", "UPDATE road SET kind = 'glass' WHERE id = ", "UPDATE road SET built_kind = 'glass' WHERE id = ",
            "UPDATE road SET width = 4 WHERE id = ", "UPDATE road_point SET part = 'tunnel' WHERE number = 1 AND road_id = ", "DELETE FROM road_point WHERE road_id = ",
            "UPDATE road_point SET z = 5 WHERE number = 0 AND road_id = ", "UPDATE road_point SET part = 'torch' WHERE number = 1 AND road_id = ",
        )
        val bad = changes.map { road() }
        open {
            it.create(home, emptyList())
            (bad + good).forEach(it::add)
        }
        sql(*changes.zip(bad) { change, road -> "$change'${road.id}'" }.toTypedArray())
        repeat(2) {
            open {
                assertEquals(listOf(home.id), it.loadAll().map { one -> one.id })
                val stored = it.loadRoads()
                assertEquals(listOf(good) to bad.size, stored.roads to stored.unknown)
            }
        }
        val service = ColonyService(SqliteColonyStorage(file), { it.run() }, Logger.getAnonymousLogger().apply { useParentHandlers = false })
        try {
            assertEquals(listOf(good), service.roads.of(home))
            assertEquals(1, service.roads.numberOf(good))
        } finally {
            service.close()
        }
        assertFalse(open { it.loadRoads().unknown } == 0)
    }
}
