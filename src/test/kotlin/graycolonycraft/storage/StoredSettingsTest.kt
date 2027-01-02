package graycolonycraft.storage

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.PostOrder
import graycolonycraft.colony.Settings
import graycolonycraft.colony.StoreResult
import graycolonycraft.colony.UnusableStorageException
import graycolonycraft.colony.building
import graycolonycraft.colony.colony
import graycolonycraft.skill.Traveler
import java.nio.file.Path
import java.sql.DriverManager
import java.sql.SQLException
import java.sql.Statement
import java.time.Instant
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.logging.Logger
import kotlin.io.path.readBytes
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

/** The minimum stock, the orders of a postbox, the settings and where guards stand, in the file. */
class StoredSettingsTest {
    @TempDir
    lateinit var folder: Path

    private val file get() = folder.resolve("colonies.db")
    private val home = colony()
    private val one = finished("postbox", 1)
    private val two = finished("guard_tower", 2)
    private val player = UUID.randomUUID()
    private val place = BlockPosition("minecraft:the_nether", -5, -60, 29_999_999)

    /** The number of the last step without any of this. */
    private val before = 11

    private fun finished(type: String, at: Long): Building = building(home, type, createdAt = at).copy(level = 1, state = BuildingState.FINISHED)

    private fun <T> sql(work: (Statement) -> T): T = DriverManager.getConnection("jdbc:sqlite:$file").use { db -> db.createStatement().use(work) }

    private fun count(table: String) = sql { it.executeQuery("SELECT count(*) FROM $table").getInt(1) }

    private fun <T> open(migrations: List<List<String>> = MIGRATIONS, work: (SqliteColonyStorage) -> T): T = SqliteColonyStorage(file, migrations).use(work)

    private fun founded() = open {
        it.create(home, emptyList())
        it.add(one)
        it.add(two)
    }

    /** With everything of [building] set, and something of the colony and of a player. */
    private fun SqliteColonyStorage.fill(building: Building, order: PostOrder = PostOrder(UUID.randomUUID(), "minecraft:stone", 9)) {
        keepInStore(home.id, "minecraft:oak_log", 64)
        add(building.id, order)
        setInBuilding(building.id, Settings.USE_UP, 1)
        hold(building.id, place)
        setForPlayer(player, Settings.OUTLINE, 0)
    }

    /** As the version before has written it. */
    private fun oldFile() {
        for (version in 1..before) for (statement in MIGRATIONS[version - 1] + "INSERT INTO schema_version VALUES ($version, 7)") sql { it.execute(statement) }
        home.run { sql { it.execute("INSERT INTO colony VALUES ('$id', '$owner', '$name', '${centre.world}', ${centre.x}, ${centre.y}, ${centre.z}, $level, ${createdAt.toEpochMilli()}, 'nordic')") } }
        for (it in listOf(one, two)) sql { db ->
            db.execute(
                "INSERT INTO building VALUES ('${it.id}', '${it.colony}', '${it.type}', ${it.level}, '${it.corner.world}', ${it.corner.x}, ${it.corner.y}, ${it.corner.z}, " +
                    "'${it.look}', '${it.state}', ${it.createdAt.toEpochMilli()}, '${it.style}', ${it.orderedAt.toEpochMilli() * 1000}, NULL)",
            )
        }
        sql { it.execute("INSERT INTO taught_recipe VALUES ('${one.id}', 'minecraft:oak_stairs')") }
        sql { it.execute("INSERT INTO no_slaughter VALUES ('${two.id}')") }
    }

    @Test
    fun `a file from before keeps what it has, and nothing is set in it`() {
        oldFile()
        repeat(2) {
            open {
                assertEquals(listOf(home.copy(style = "nordic")), it.loadAll())
                assertEquals(listOf(one, two), it.loadBuildings())
                assertEquals(mapOf(one.id to setOf("minecraft:oak_stairs")), it.loadTaught())
                assertEquals(setOf(two.id), it.loadNoSlaughter())
                for (all in listOf(it.loadMinimumStock(), it.loadOrders(), it.loadBuildingSettings(), it.loadHolds(), it.loadPlayerSettings())) assertEquals(emptyMap<Any, Any>(), all)
            }
        }
        open { it.fill(one) }
    }

    @Test
    fun `when the step breaks off anywhere the file stays as it was`() {
        oldFile()
        val bytes = file.readBytes()
        for (done in 0..MIGRATIONS[before].size) {
            val broken = MIGRATIONS.take(before) + listOf(MIGRATIONS[before].take(done) + "SELECT planted FROM nowhere")
            assertThrows(SQLException::class.java) { open(broken) { } }
            assertArrayEquals(bytes, file.readBytes(), "after $done")
        }
    }

    @Test
    fun `the version before cannot open it any more, and leaves it alone`() {
        oldFile()
        open { it.fill(one) }
        val bytes = file.readBytes()
        assertThrows(UnusableStorageException::class.java) { open(MIGRATIONS.take(before)) { } }
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test
    fun `the minimum stock comes back in its order, a new number keeps the place of the item, and it goes with the colony`() {
        val other = colony("Other", x = 5000)
        open {
            it.create(home, emptyList())
            it.create(other, emptyList())
            for ((item, number) in listOf("minecraft:stone" to 1, "minecraft:glass" to 2, "minecraft:bread" to 3, "minecraft:stone" to 640)) it.keepInStore(home.id, item, number)
            it.keepInStore(home.id, "minecraft:glass", 0)
            it.keepInStore(home.id, "minecraft:never", 0)
            it.keepInStore(other.id, "minecraft:stone", 5)
        }
        open {
            assertEquals(listOf("minecraft:stone" to 640, "minecraft:bread" to 3), it.loadMinimumStock().getValue(home.id).toList())
            assertEquals(mapOf("minecraft:stone" to 5), it.loadMinimumStock()[other.id])
        }
        sql {
            it.execute("PRAGMA foreign_keys = ON")
            it.execute("DELETE FROM colony WHERE id = '${home.id}'")
        }
        open { assertEquals(setOf(other.id), it.loadMinimumStock().keys) }
    }

    @Test
    fun `orders come back in their order with what is still to come, also two of the same item`() {
        founded()
        val orders = listOf("minecraft:stone" to 64, "minecraft:bread" to 5, "minecraft:stone" to 7).map { (item, left) -> PostOrder(UUID.randomUUID(), item, left) }
        open {
            for (order in orders) it.add(one.id, order)
            it.add(UUID.randomUUID(), PostOrder(UUID.randomUUID(), "minecraft:stone", 1))
            it.leave(orders[0].id, 60)
            it.leave(orders[1].id, 0)
            it.leave(UUID.randomUUID(), 3)
        }
        val last = PostOrder(UUID.randomUUID(), "minecraft:glass", 1)
        open {
            assertEquals(mapOf(one.id to listOf(orders[0].copy(left = 60), orders[2])), it.loadOrders())
            it.add(one.id, last)
        }
        open { assertEquals(listOf(orders[0].copy(left = 60), orders[2], last), it.loadOrders()[one.id]) }
    }

    @Test
    fun `a traveler becomes a colonist and waits no more in one step, or nothing of both happens`() {
        founded()
        val new = Colonist(UUID.randomUUID(), home.id, "Ada", Instant.ofEpochMilli(5))
        val skills = Traveler(13).skills
        open {
            it.setInBuilding(one.id, Settings.TRAVELER, 13)
            it.setInBuilding(two.id, Settings.TRAVELER, 21)
            it.add(new, Life(), skills, one.id)
            assertThrows<Exception> { it.add(new, Life(), skills, two.id) }
        }
        open {
            assertEquals(mapOf(two.id to mapOf(Settings.TRAVELER to 21)), it.loadBuildingSettings())
            assertEquals(listOf(new), it.loadColonists())
            assertEquals(mapOf(new.id to skills), it.loadSkills())
        }
    }

    @Test
    fun `settings and the place of the guards come back, can be changed and be as at first again`() {
        founded()
        open {
            it.setInBuilding(one.id, Settings.USE_UP, 1)
            it.setInBuilding(one.id, Settings.USE_UP, 0)
            it.setInBuilding(one.id, Settings.USE_UP_ABOVE, 2_000_000_000)
            it.setInBuilding(one.id, Settings.BONE_MEAL, 1)
            it.setInBuilding(one.id, Settings.BONE_MEAL, null)
            it.setInBuilding(UUID.randomUUID(), Settings.BONE_MEAL, 1)
            it.hold(one.id, place)
            it.hold(two.id, place)
            it.hold(two.id, place.copy(x = 7))
            it.hold(one.id, null)
            it.hold(UUID.randomUUID(), place)
            it.setForPlayer(player, Settings.OUTLINE, 1)
            it.setForPlayer(player, Settings.OUTLINE, 0)
            it.setForPlayer(home.owner, Settings.OUTLINE, 1)
            it.setForPlayer(home.owner, Settings.OUTLINE, null)
        }
        open {
            assertEquals(mapOf(one.id to mapOf(Settings.USE_UP to 0, Settings.USE_UP_ABOVE to 2_000_000_000)), it.loadBuildingSettings())
            assertEquals(mapOf(two.id to place.copy(x = 7)), it.loadHolds())
            assertEquals(mapOf(player to mapOf(Settings.OUTLINE to 0)), it.loadPlayerSettings())
        }
    }

    @Test
    fun `everything of a building goes with it, and nothing of another one`() {
        founded()
        val left = PostOrder(UUID.randomUUID(), "minecraft:stone", 3)
        open {
            it.fill(one)
            it.fill(two, left)
            it.remove(one)
            it.fill(one)
        }
        for (table in listOf("postbox_order", "building_setting", "guard_hold")) assertEquals(1, count(table), table)
        open {
            assertEquals(mapOf(two.id to listOf(left)), it.loadOrders())
            assertEquals(setOf(two.id), it.loadBuildingSettings().keys)
            assertEquals(setOf(two.id), it.loadHolds().keys)
        }
    }

    @Test
    fun `everything stays with a building that moves, and what is left of the old place takes nothing along when it goes`() {
        val new = finished("guard_tower", 3).copy(corner = BlockPosition("minecraft:overworld", 5, 6, 7), look = Look.EAST, replaces = two.id)
        val order = PostOrder(UUID.randomUUID(), "minecraft:stone", 3)
        founded()
        open {
            it.fill(two, order)
            it.add(new)
        }
        val answers = LinkedBlockingQueue<Runnable>()
        val service = ColonyService(SqliteColonyStorage(file), answers::add, Logger.getAnonymousLogger())
        fun assertThere(service: ColonyService, tower: Building) {
            assertEquals(listOf(order), service.ordersIn(tower))
            assertEquals(1, service.settingIn(tower, Settings.USE_UP))
            assertEquals(place, service.holdOf(tower))
        }
        try {
            var result: StoreResult? = null
            service.changeOver(new, Instant.ofEpochMilli(9)) { result = it }
            checkNotNull(answers.poll(10, TimeUnit.SECONDS)).run()
            assertEquals(StoreResult.STORED, result)
            val (moved, left) = service.buildingsOf(home).let { all -> all.single { it.id == two.id } to all.single { it.id == new.id } }
            assertEquals(new.corner, moved.corner)
            assertThere(service, moved)
            service.remove(left) { result = it }
            checkNotNull(answers.poll(10, TimeUnit.SECONDS)).run()
            assertEquals(StoreResult.STORED, result)
            assertThere(service, moved)
        } finally {
            service.close()
        }
        val again = ColonyService(SqliteColonyStorage(file), answers::add, Logger.getAnonymousLogger())
        try {
            assertThere(again, again.buildingsOf(home).single { it.id == two.id })
        } finally {
            again.close()
        }
    }

    @Test
    fun `items, settings and types of buildings that nobody knows do not stop the start and stay`() {
        val types = listOf("crusher", "composter", "school", "postbox", "of_a_later_version")
        val buildings = types.mapIndexed { i, type -> finished(type, 10L + i) }
        val order = PostOrder(UUID.randomUUID(), "gone:item", 3)
        founded()
        open {
            buildings.forEach(it::add)
            it.keepInStore(home.id, "gone:item", 4)
            it.add(one.id, order)
            it.setInBuilding(one.id, "no such setting", -7)
            it.setForPlayer(player, "no such setting", 7)
            it.hold(two.id, BlockPosition("gone:world", 1, 2, 3))
        }
        repeat(2) {
            val service = ColonyService(SqliteColonyStorage(file), { it.run() }, Logger.getAnonymousLogger())
            try {
                assertEquals(types, service.buildingsOf(home).map { it.type }.drop(2))
                assertEquals(mapOf("gone:item" to 4), service.minimumStockOf(home))
                assertEquals(listOf(order), service.ordersIn(one))
                assertEquals(-7, service.settingIn(one, "no such setting"))
                assertNull(service.settingIn(one, Settings.USE_UP))
                assertEquals(7, service.settingOf(player, "no such setting"))
                assertEquals("gone:world", service.holdOf(two)?.world)
                assertTrue(service.canWrite())
            } finally {
                service.close()
            }
        }
    }
}
