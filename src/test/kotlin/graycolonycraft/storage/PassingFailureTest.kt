package graycolonycraft.storage

import graycolonycraft.colony.UnusableStorageException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException
import java.io.IOException
import java.sql.SQLException

class PassingFailureTest {
    private val passing = setOf(
        "SQLITE_BUSY", "SQLITE_BUSY_RECOVERY", "SQLITE_BUSY_SNAPSHOT", "SQLITE_BUSY_TIMEOUT",
        "SQLITE_LOCKED", "SQLITE_LOCKED_SHAREDCACHE",
        "SQLITE_FULL",
        "SQLITE_IOERR_ACCESS", "SQLITE_IOERR_CHECKRESERVEDLOCK", "SQLITE_IOERR_FSYNC",
        "SQLITE_IOERR_LOCK", "SQLITE_IOERR_READ", "SQLITE_IOERR_SEEK",
        "SQLITE_IOERR_WRITE",
    )

    @Test
    fun `of all codes of the driver exactly these pass, and an unknown code does not`() {
        val found = SQLiteErrorCode.entries.filter { isPassing(SQLiteException("test", it)) }.map { it.name }.toSet()

        assertEquals(passing, found)
        assertFalse(isPassing(SQLiteException("test", SQLiteErrorCode.getErrorCode(987_654))))
    }

    @Test
    fun `failures that are not SQLite's do not pass`() {
        val others = listOf(
            SQLException("busy"), IOException("disk full"), IllegalArgumentException(), OutOfMemoryError(),
            UnusableStorageException("damaged"),
        )
        for (failure in others) assertFalse(isPassing(failure), "$failure")
    }
}
