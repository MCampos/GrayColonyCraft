package graycolonycraft.storage

import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.ColonyStorage
import graycolonycraft.colony.CreateResult
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.Refusal
import graycolonycraft.colony.colony
import graycolonycraft.colony.create
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException
import java.io.RandomAccessFile
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.sql.DriverManager
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger

/** Failures that are not known to pass, each through the service: creating goes off, once and for all. */
class SwitchingOffTest {
    @TempDir
    lateinit var folder: Path

    @TestFactory
    fun `what is done to the open database switches creating off`(): List<DynamicTest> = listOf(
        "schema_version is missing" to "DROP TABLE schema_version",
        "colony is missing" to "DROP TABLE colony",
        "a row cannot be read" to "UPDATE colony SET id = 'broken'",
        "a constraint nobody expected" to
            "CREATE TRIGGER no BEFORE INSERT ON colony BEGIN SELECT RAISE(ABORT, 'no'); END",
    ).mapIndexed { n, (name, sql) ->
        dynamicTest(name) {
            val file = folder.resolve("$n.db")
            val storage = SqliteColonyStorage(file)
            storage.create(colony("First"))
            assertSwitchedOffAfter(storage) {
                DriverManager.getConnection("jdbc:sqlite:$file").use { db -> db.createStatement().use { it.execute(sql) } }
            }
        }
    }

    /** Otherwise a colony would be reported as created and be gone after the restart. */
    @Test
    fun `replacing the open file by an empty one switches creating off`() {
        val file = folder.resolve("colonies.db")
        val empty = Files.createFile(folder.resolve("empty.db"))
        val storage = SqliteColonyStorage(file)
        storage.create(colony("First"))
        val replace: () -> Unit = { Files.move(empty, file, StandardCopyOption.REPLACE_EXISTING) }

        if (OS.WINDOWS.isCurrentOs) {
            // Windows does not let anybody replace the file while SQLite has it open.
            storage.use { assertThrows(FileSystemException::class.java, replace) }
        } else {
            assertSwitchedOffAfter(storage, replace)
            assertEquals(0, Files.size(file))
        }
    }

    @Test
    fun `emptying the open file switches creating off`() {
        val file = folder.resolve("colonies.db")
        val storage = SqliteColonyStorage(file)
        storage.create(colony("First"))

        assertSwitchedOffAfter(storage) { RandomAccessFile(file.toFile(), "rw").use { it.setLength(0) } }
        assertEquals(0, Files.size(file))
    }

    /** The commit fails with an error that passes by itself; what counts is that the rollback fails too. */
    @TestFactory
    fun `a failed rollback switches creating off unless no transaction is open`(): List<DynamicTest> = listOf(
        // SQLite itself answers the next BEGIN: the transaction is still open.
        "the transaction is still open" to setOf("COMMIT", "ROLLBACK"),
        "nobody can tell" to setOf("COMMIT", "ROLLBACK", "BEGIN"),
    ).mapIndexed { n, (name, failing) ->
        dynamicTest(name) {
            var sabotaged = false
            val storage = SqliteColonyStorage(folder.resolve("rollback$n.db"), MIGRATIONS) { connection, sql ->
                if (sabotaged && sql in failing) throw SQLiteException("$sql fails", SQLiteErrorCode.SQLITE_BUSY)
                runOn(connection, sql)
            }
            assertSwitchedOffAfter(storage) { sabotaged = true }
        }
    }

    @TestFactory
    fun `what the storage throws switches creating off`(): List<DynamicTest> = listOf(
        SQLiteException("unknown", SQLiteErrorCode.UNKNOWN_ERROR),
        IllegalStateException("not SQL at all"),
        NoClassDefFoundError("an error, not an exception"),
    ).map { failure ->
        dynamicTest("$failure") {
            assertSwitchedOffAfter(object : MemoryStorage() {
                override fun create(colony: Colony, colonists: List<Colonist>): Refusal? = throw failure
            }) {}
        }
    }

    private fun assertSwitchedOffAfter(storage: ColonyStorage, sabotage: () -> Unit) {
        val log = LinkedBlockingQueue<String>()
        val logger = Logger.getAnonymousLogger().apply {
            useParentHandlers = false
            addHandler(object : Handler() {
                override fun publish(record: LogRecord) = log.put(record.message)
                override fun flush() = Unit
                override fun close() = Unit
            })
        }
        val serverWork = LinkedBlockingQueue<Runnable>()
        val answers = mutableListOf<CreateResult>()
        val service = ColonyService(storage, serverWork::add, logger)
        try {
            sabotage()
            repeat(2) { n ->
                val centre = BlockPosition("minecraft:overworld", 5000 + n * 5000, 64, 0)
                service.create(UUID.randomUUID(), "Later $n", centre) { answers += it }
            }
            // The second is answered at once if the first has failed by then, otherwise from the queue.
            while (answers.size < 2) checkNotNull(serverWork.poll(10, TimeUnit.SECONDS)) { "no answer" }.run()
        } finally {
            service.close()
        }
        assertEquals(List(2) { CreateResult.SwitchedOff }, answers)
        // Logged once: the second creation did not reach the storage.
        assertEquals(1, log.count { "Storing is switched off" in it }, "$log")
    }
}
