package graycolonycraft.storage

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.building.changedOver
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.PassingStorageException
import graycolonycraft.colony.Refusal
import graycolonycraft.colony.UnusableStorageException
import graycolonycraft.colony.building
import graycolonycraft.colony.colony
import graycolonycraft.colony.create
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.RandomAccessFile
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.deleteIfExists
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

/** Changes the owner in the index only. The page stays well-formed; only a full integrity check notices. */
fun damageOwnerIndex(file: Path, owner: UUID) {
    val content = file.readBytes().toString(Charsets.ISO_8859_1)
    val places = Regex(owner.toString()).findAll(content).map { it.range.first }.toList()
    check(places.size == 2) { "expected the owner in the table and in its index: $places" }
    RandomAccessFile(file.toFile(), "rw").use {
        it.seek(places.last().toLong())
        it.write("x".toByteArray())
    }
}

class SqliteColonyStorageTest {
    @TempDir
    lateinit var folder: Path

    private val file get() = folder.resolve("data/colonies.db")

    private fun stored(): List<Colony> = SqliteColonyStorage(file).use { it.loadAll() }

    private fun <T> sql(work: (Connection) -> T): T = DriverManager.getConnection("jdbc:sqlite:$file").use(work)

    private fun assertRefusedUntouched(messagePart: String) {
        val before = file.readBytes()
        val error = assertThrows(Exception::class.java) { SqliteColonyStorage(file).close() }
        assertTrue(error.message!!.contains(messagePart), error.message)
        assertArrayEquals(before, file.readBytes())
    }

    @Test
    fun `a colony is the same after closing and opening again`() {
        val colony = Colony(
            UUID.randomUUID(), UUID.randomUUID(), "New Town_1",
            BlockPosition("minecraft:the_end", -1234, -60, 29_999_999), 3,
            Instant.ofEpochMilli(1_800_000_000_123),
        )
        SqliteColonyStorage(file).use { assertNull(it.create(colony)) }

        assertEquals(listOf(colony), stored())
    }

    private fun Connection.run(vararg statements: String) = createStatement().use { statements.forEach(it::execute) }

    private fun versions() = sql { db ->
        db.createStatement().use { statement ->
            statement.executeQuery("SELECT version, applied_at FROM schema_version ORDER BY version").use {
                buildList { while (it.next()) add(it.getInt(1) to it.getLong(2)) }
            }
        }
    }

    /** What version 1 of the plugin wrote: its own statements, and a colony as it stored one. */
    private fun version1(colony: Colony) {
        file.parent.createDirectories()
        sql { db ->
            db.run(*MIGRATIONS[0].toTypedArray(), "INSERT INTO schema_version VALUES (1, 7)")
            db.prepareStatement("INSERT INTO colony VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)").use {
                listOf(
                    colony.id, colony.owner, colony.name, colony.centre.world, colony.centre.x, colony.centre.y, colony.centre.z,
                    colony.level, colony.createdAt.toEpochMilli(),
                ).forEachIndexed { i, value -> it.setObject(i + 1, if (value is UUID) "$value" else value) }
                it.executeUpdate()
            }
        }
    }

    private val home = colony()
    private val old = building(home, "depot", createdAt = 1).copy(state = BuildingState.FINISHED)
    private val new = building(home, "depot", createdAt = 2).copy(
        level = 1, corner = BlockPosition("minecraft:overworld", 5, 6, 7), look = Look.EAST, style = "large", state = BuildingState.FINISHED, replaces = old.id,
    )

    @Test
    fun `a building that moves and its other place come back, before the change-over and after it`() {
        val later = Instant.ofEpochMilli(77)
        SqliteColonyStorage(file).use {
            it.create(home)
            for (one in listOf(old, new)) it.add(one)
        }
        SqliteColonyStorage(file).use {
            assertEquals(listOf(old, new), it.loadBuildings())
            it.changeOver(old, new, later)
        }
        SqliteColonyStorage(file).use {
            val (moved, left) = old.changedOver(new, later)
            assertEquals(listOf(moved, left), it.loadBuildings())
            // Whoever still knows the old place writes nothing.
            assertThrows(PassingStorageException::class.java) { it.update(old.copy(level = 5)) }
            assertThrows(PassingStorageException::class.java) { it.changeOver(old, new, later) }
            assertEquals(listOf(moved, left), it.loadBuildings())
            it.remove(left)
            assertEquals(listOf(moved), it.loadBuildings())
        }
    }

    @Test
    fun `nothing moves when one of the two is stored otherwise than who asks believes`() {
        SqliteColonyStorage(file).use {
            it.create(home)
            for (one in listOf(old, new)) it.add(one)
            val stored = listOf(old.copy(state = BuildingState.UNDER_REPAIR), new.copy(level = 2))
            for (one in stored) it.update(one)
            for ((one, two) in listOf(old to stored[1], stored[0] to new)) {
                assertThrows(PassingStorageException::class.java) { it.changeOver(one, two, Instant.EPOCH) }
                assertEquals(stored, it.loadBuildings())
            }
        }
    }

    @Test
    fun `a file from before the moves keeps every building, none of them moves, and the version before cannot open it any more`() {
        val before = 10
        file.parent.createDirectories()
        sql { db ->
            for (version in 1..before) db.run(*MIGRATIONS[version - 1].toTypedArray(), "INSERT INTO schema_version VALUES ($version, 7)")
            home.run {
                db.run("INSERT INTO colony VALUES ('$id', '$owner', '$name', '${centre.world}', ${centre.x}, ${centre.y}, ${centre.z}, $level, ${createdAt.toEpochMilli()}, 'nordic')")
            }
            for (it in listOf(old, new)) {
                db.run(
                    "INSERT INTO building VALUES ('${it.id}', '${it.colony}', '${it.type}', ${it.level}, '${it.corner.world}', ${it.corner.x}, ${it.corner.y}, " +
                        "${it.corner.z}, '${it.look}', '${it.state}', ${it.createdAt.toEpochMilli()}, '${it.style}', ${it.orderedAt.toEpochMilli() * 1000})",
                )
            }
        }
        val bytes = file.readBytes()
        val broken = MIGRATIONS.take(before) + listOf(MIGRATIONS[before] + "SELECT planted FROM nowhere")
        assertThrows(SQLException::class.java) { SqliteColonyStorage(file, broken).close() }
        assertArrayEquals(bytes, file.readBytes())
        repeat(2) { SqliteColonyStorage(file).use { assertEquals(listOf(old, new.copy(replaces = null)), it.loadBuildings()) } }
        assertThrows(UnusableStorageException::class.java) { SqliteColonyStorage(file, MIGRATIONS.take(before)).close() }
    }

    @Test
    fun `a file of version 1 keeps its colony, takes buildings, and a second start changes nothing`() {
        val old = colony("My Colony")
        version1(old)
        SqliteColonyStorage(file).use {
            assertEquals(listOf(old), it.loadAll())
            assertEquals(emptyList<Building>(), it.loadBuildings())
        }
        assertEquals((1..12).toList(), versions().map { it.first })
        assertEquals(1 to 7L, versions().first())

        val before = file.readBytes()
        assertEquals(listOf(old), stored())
        assertArrayEquals(before, file.readBytes())

        val hut = building(old)
        SqliteColonyStorage(file).use { it.add(hut) }
        SqliteColonyStorage(file).use {
            assertEquals(listOf(old), it.loadAll())
            assertEquals(listOf(hut), it.loadBuildings())
        }
    }

    @Test
    fun `when version 2 cannot be made the file of version 1 stays as it was`() {
        version1(colony())
        val before = file.readBytes()
        val broken = listOf(MIGRATIONS[0], MIGRATIONS[1] + "THIS IS NOT SQL")
        assertThrows(SQLException::class.java) { SqliteColonyStorage(file, broken).close() }
        assertArrayEquals(before, file.readBytes())
    }

    @Test
    fun `buildings come back as they were, the oldest first, change their state and go`() {
        val home = colony()
        val (second, first) = listOf(building(home, createdAt = 20), building(home, "castle", createdAt = 10))
        SqliteColonyStorage(file).use {
            it.create(home)
            it.add(second)
            it.add(first)
        }
        SqliteColonyStorage(file).use {
            assertEquals(listOf(first, second), it.loadBuildings())
            it.update(second.copy(state = BuildingState.FINISHED))
            it.remove(first)
            it.remove(first)
        }
        SqliteColonyStorage(file).use {
            assertEquals(listOf(second.copy(state = BuildingState.FINISHED)), it.loadBuildings())
            assertThrows(IllegalStateException::class.java) { it.update(first) }
        }
    }

    @Test
    fun `a building needs its colony`() {
        val home = colony()
        SqliteColonyStorage(file).use {
            val error = assertThrows(SQLException::class.java) { it.add(building(home)) }
            assertTrue("FOREIGNKEY" in error.message!!, error.message)
            it.create(home)
            it.add(building(home))
        }
    }

    @Test
    fun `a building that cannot be read makes the file unusable and leaves it as it is`() {
        for (change in listOf("state = 'BURNT'", "direction = 'UP'", "id = 'broken'")) {
            file.deleteIfExists()
            val home = colony()
            SqliteColonyStorage(file).use {
                it.create(home)
                it.add(building(home))
            }
            sql { it.run("UPDATE building SET $change") }
            assertRefusedUntouched("")
        }
    }

    @Test
    fun `no write of a building goes into a damaged file`() {
        val home = colony()
        val hut = building(home)
        SqliteColonyStorage(file).use { storage ->
            storage.create(home)
            storage.add(hut)
            damageOwnerIndex(file, home.owner)
            val damaged = file.readBytes()
            for (write in listOf({ storage.add(building(home)) }, { storage.update(hut) }, { storage.remove(hut) })) {
                assertThrows(UnusableStorageException::class.java) { write() }
            }
            assertArrayEquals(damaged, file.readBytes())
        }
    }

    @Test
    fun `what a rule forbids is not stored`() {
        val first = colony("Alpha")
        SqliteColonyStorage(file).use {
            assertNull(it.create(first))
            assertEquals(Refusal.OwnerHasColony(first), it.create(colony("Beta", owner = first.owner, x = 5000)))
            assertEquals(Refusal.NameTaken(first), it.create(colony("ALPHA", x = 5000)))
            assertEquals(Refusal.TooClose(first, 192, 16, "east"), it.create(colony("Beta", x = 23 * 16)))
        }
        assertEquals(listOf(first), stored())
    }

    @Test
    fun `colonies far enough apart and the same place in another world are stored`() {
        SqliteColonyStorage(file).use {
            assertNull(it.create(colony("Alpha")))
            assertNull(it.create(colony("Beta", x = 24 * 16)))
            assertNull(it.create(colony("Gamma", world = "minecraft:the_nether")))
        }
        assertEquals(3, stored().size)
    }

    @Test
    fun `the database itself refuses a second row for an owner or a name`() {
        val first = colony("Alpha")
        SqliteColonyStorage(file).use { it.create(first) }
        val insert = "INSERT INTO colony SELECT 'other', ?, ?, world, 0, 0, 0, 1, 0, style FROM colony"
        for ((owner, name) in listOf(first.owner.toString() to "Beta", "someone" to "aLPHA")) {
            val error = assertThrows(SQLException::class.java) {
                sql { db ->
                    db.prepareStatement(insert).use {
                        it.setString(1, owner)
                        it.setString(2, name)
                        it.executeUpdate()
                    }
                }
            }
            assertTrue(error.message!!.contains("UNIQUE"), error.message)
        }
        assertEquals(listOf(first), stored())
    }

    @Test
    fun `of two simultaneous creations exactly one wins`() {
        val owner = UUID.randomUUID()
        val rivals = listOf(
            "owner" to { n: Int -> colony("Owner $n", owner = owner, x = n * 5000) },
            "name" to { n: Int -> colony(if (n == 0) "same name" else "SAME NAME", x = 20_000 + n * 5000) },
            "area" to { n: Int -> colony("Area $n", x = 40_000 + n * 16) },
        )
        // Two connections, so the database decides and not a lock inside one storage object.
        val storages = List(2) { SqliteColonyStorage(file) }
        val threads = Executors.newFixedThreadPool(2)
        try {
            for ((what, make) in rivals) {
                val start = CyclicBarrier(2)
                val refusals = storages.mapIndexed { n, storage ->
                    threads.submit(
                        Callable {
                            start.await(10, TimeUnit.SECONDS)
                            storage.create(make(n))
                        },
                    )
                }.map { it.get(20, TimeUnit.SECONDS) }
                assertEquals(1, refusals.count { it == null }, "$what: $refusals")
            }
        } finally {
            threads.shutdownNow()
            storages.forEach { it.close() }
        }
        assertEquals(3, stored().size)
    }

    @Test
    fun `a locked file is reported and the storage stays usable`() {
        SqliteColonyStorage(file).use { storage ->
            sql { other ->
                other.createStatement().use { it.execute("BEGIN IMMEDIATE") }
                val error = assertThrows(PassingStorageException::class.java) { storage.create(colony()) }
                assertTrue(error.message!!.contains("BUSY"), error.message)
                other.createStatement().use { it.execute("ROLLBACK") }
            }
            assertNull(storage.create(colony()))
        }
    }

    @Test
    fun `a damaged file is refused and not changed`() {
        SqliteColonyStorage(file).close()
        for (content in listOf("this is not a database ".repeat(100), "xyz")) {
            file.writeText(content)
            assertRefusedUntouched("NOTADB")
        }
    }

    @Test
    fun `a file of one byte is refused and not changed`() {
        SqliteColonyStorage(file).close()
        file.writeText("x")

        assertRefusedUntouched("") // SQLite's words on Windows, ours on Unix
    }

    @Test
    fun `an empty file is used as a new database`() {
        SqliteColonyStorage(file).close()
        file.writeText("")

        assertEquals(emptyList<Colony>(), stored())
    }

    @Test
    fun `a newer schema is refused and not changed`() {
        SqliteColonyStorage(file).use { it.create(colony()) }
        val newer = MIGRATIONS.size + 1
        sql { db -> db.createStatement().use { it.execute("INSERT INTO schema_version VALUES ($newer, 0)") } }

        assertRefusedUntouched("schema version is $newer")
    }

    @Test
    fun `a database of something else is refused and not changed, even with tables of the same names`() {
        SqliteColonyStorage(file).close()
        for (id in listOf(0, 7)) {
            sql { db -> db.createStatement().use { it.execute("PRAGMA application_id = $id") } }
            assertRefusedUntouched("not a database of this plugin")
        }
        sql { db -> db.createStatement().use { it.execute("DROP TABLE schema_version") } }
        assertRefusedUntouched("not a database of this plugin")
    }

    @Test
    fun `an empty database of something else is refused and not changed`() {
        SqliteColonyStorage(file).close()
        file.deleteExisting()
        sql { db ->
            db.createStatement().use {
                it.execute("CREATE TABLE other (x)")
                it.execute("DROP TABLE other")
            }
        }

        assertRefusedUntouched("not a database of this plugin")
    }

    /** Opens the storage while another connection holds the write lock, makes [change] and commits. Returns the error. */
    private fun errorOfOpeningDuring(change: String): Throwable? {
        val more = MIGRATIONS + listOf(listOf("CREATE TABLE extra (x INTEGER)"))
        val opening = FutureTask { SqliteColonyStorage(file, more).close() }
        val opener = Thread(opening)
        sql { other ->
            other.createStatement().use {
                it.execute("BEGIN IMMEDIATE")
                it.execute(change)
                opener.start()
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
                while (opener.stackTrace.none { frame -> frame.methodName == "transaction" }) {
                    check(System.nanoTime() < deadline && opener.isAlive) { "the opener never asked for the lock" }
                    Thread.onSpinWait()
                }
                it.execute("COMMIT")
            }
        }
        return assertThrows(ExecutionException::class.java) { opening.get(20, TimeUnit.SECONDS) }.cause
    }

    @Test
    fun `an upgrade by a newer plugin during the wait for the write lock is noticed`() {
        SqliteColonyStorage(file).close()

        val error = errorOfOpeningDuring("INSERT INTO schema_version VALUES (${MIGRATIONS.size + 2}, 0)")

        assertTrue(error is UnusableStorageException, "$error")
    }

    @Test
    fun `nothing is stored after a newer plugin has upgraded the open file`() {
        SqliteColonyStorage(file).use { storage ->
            sql { db -> db.createStatement().use { it.execute("INSERT INTO schema_version VALUES (${MIGRATIONS.size + 1}, 0)") } }

            assertThrows(UnusableStorageException::class.java) { storage.create(colony()) }
            assertEquals(emptyList<Colony>(), storage.loadAll())
        }
    }

    @Test
    fun `damage done while the storage is open is noticed before anything is written`() {
        val first = colony()
        SqliteColonyStorage(file).use { storage ->
            storage.create(first)
            damageOwnerIndex(file, first.owner)
            val damaged = file.readBytes()
            // Neither reading the colonies nor an insert would stumble over it.
            assertEquals(listOf(first), storage.loadAll())

            repeat(2) {
                assertThrows(UnusableStorageException::class.java) { storage.create(colony("Beta", x = 5000)) }
            }
            assertArrayEquals(damaged, file.readBytes())
        }
    }

    @Test
    fun `an open file that is no database any more is not a passing failure`() {
        SqliteColonyStorage(file).use { storage ->
            RandomAccessFile(file.toFile(), "rw").use { it.write(ByteArray(100) { -1 }) }

            val error = assertThrows(SQLException::class.java) { storage.create(colony()) }
            assertTrue(error.message!!.contains("NOTADB"), error.message)
        }
    }

    @Test
    fun `an empty file that becomes something else during the wait for the write lock is refused`() {
        SqliteColonyStorage(file).close()
        file.writeText("")

        val error = errorOfOpeningDuring("PRAGMA user_version = 7") // makes a database without tables

        assertTrue(error is UnusableStorageException, "$error")
        assertEquals(0, sql { db -> db.createStatement().use { it.executeQuery("SELECT count(*) FROM sqlite_master").getInt(1) } })
    }

    @Test
    fun `a damaged older database is refused before any migration`() {
        SqliteColonyStorage(file).use { it.create(colony()) }
        // The last page: an index, which reading the colonies does not touch.
        val bytes = file.readBytes()
        bytes.fill(-1, bytes.size - 4096, bytes.size)
        file.writeBytes(bytes)

        val more = MIGRATIONS + listOf(listOf("CREATE TABLE extra (x INTEGER)"))
        assertThrows(Exception::class.java) { SqliteColonyStorage(file, more).close() }
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test
    fun `a full disk passes, although the rollback after it fails`() {
        var pages = 1000
        val storage = SqliteColonyStorage(file, MIGRATIONS) { connection, sql ->
            runOn(connection, sql)
            if (sql == "BEGIN IMMEDIATE") connection.createStatement().use { it.execute("PRAGMA max_page_count = $pages") }
        }
        storage.use {
            val large = colony().let { it.copy(centre = it.centre.copy(world = "w".repeat(10_000))) }

            pages = 1 // SQLite takes the size the file has, so not one page can be added.
            val failure = assertThrows(PassingStorageException::class.java) { storage.create(large) }.cause!!
            assertTrue(failure.message!!.contains("FULL"), failure.message)
            // SQLite has rolled back by itself, so there was nothing left to roll back.
            assertTrue(failure.suppressed.single().message!!.contains("no transaction is active"))
            assertEquals(emptyList<Colony>(), storage.loadAll())

            pages = 1000
            assertNull(storage.create(large))
            assertEquals(listOf(large), storage.loadAll())
        }
    }

    @Test
    fun `a colony that cannot be read takes the migrations of that start back`() {
        SqliteColonyStorage(file).use { it.create(colony()) }
        sql { db -> db.createStatement().use { it.execute("UPDATE colony SET id = 'broken'") } }
        val before = file.readBytes()

        val more = MIGRATIONS + listOf(listOf("CREATE TABLE extra (x INTEGER)"))
        // As the plugin does at the start: open, then read.
        assertThrows(IllegalArgumentException::class.java) { SqliteColonyStorage(file, more).use { it.loadAll() } }

        val version = sql { db ->
            db.createStatement().use { it.executeQuery("SELECT max(version) FROM schema_version").getInt(1) }
        }
        assertEquals(MIGRATIONS.size, version)
        assertArrayEquals(before, file.readBytes())
    }

    @Test
    fun `later migrations run once, in order, and keep the colonies`() {
        val first = colony()
        SqliteColonyStorage(file).use { it.create(first) }
        val more = MIGRATIONS + listOf(
            listOf("CREATE TABLE extra (x INTEGER)"),
            listOf("ALTER TABLE extra ADD COLUMN y INTEGER"),
        )

        repeat(2) { SqliteColonyStorage(file, more).use { assertEquals(listOf(first), it.loadAll()) } }

        val versions = sql { db ->
            db.createStatement().use { statement ->
                statement.executeQuery("SELECT version FROM schema_version ORDER BY version").use {
                    buildList { while (it.next()) add(it.getInt(1)) }
                }
            }
        }
        assertEquals((1..MIGRATIONS.size + 2).toList(), versions)
    }

    @Test
    fun `a failing migration leaves the old schema whole`() {
        val first = colony()
        SqliteColonyStorage(file).use { it.create(first) }
        val broken = MIGRATIONS + listOf(listOf("CREATE TABLE extra (x INTEGER)", "THIS IS NOT SQL"))

        assertThrows(SQLException::class.java) { SqliteColonyStorage(file, broken).close() }

        // Would fail with "extra already exists" if the first statement had stayed.
        val repaired = MIGRATIONS + listOf(listOf("CREATE TABLE extra (x INTEGER)"))
        SqliteColonyStorage(file, repaired).use { assertEquals(listOf(first), it.loadAll()) }
    }
}
