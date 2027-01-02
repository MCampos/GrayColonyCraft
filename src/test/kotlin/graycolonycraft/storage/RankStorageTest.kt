package graycolonycraft.storage

import graycolonycraft.building.BuildingState
import graycolonycraft.colony.Member
import graycolonycraft.colony.Rank
import graycolonycraft.colony.Right
import graycolonycraft.colony.RightOfRank
import graycolonycraft.colony.UnusableStorageException
import graycolonycraft.colony.building
import graycolonycraft.colony.colony
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.DriverManager
import java.sql.SQLException
import java.sql.Statement
import java.util.UUID
import kotlin.io.path.deleteIfExists
import kotlin.io.path.readBytes

/** The ranks and switches of a colony in the file, and the step that brings them. */
class RankStorageTest {
    @TempDir
    lateinit var folder: Path

    private val file get() = folder.resolve("colonies.db")
    private val home = colony()
    private val other = colony("Other", x = 5000)
    private val ada = UUID.randomUUID()
    private val ben = UUID.randomUUID()

    /** The number of the last step without any of this. */
    private val before = 12

    private fun <T> sql(work: (Statement) -> T): T = DriverManager.getConnection("jdbc:sqlite:$file").use { db -> db.createStatement().use(work) }

    private fun <T> open(migrations: List<List<String>> = MIGRATIONS, work: (SqliteColonyStorage) -> T): T = SqliteColonyStorage(file, migrations).use(work)

    private fun tables() = sql { db ->
        db.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name <> 'schema_version' ORDER BY name").use { rows -> generateSequence { if (rows.next()) rows.getString(1) else null }.toList() }
    }

    private fun rowsOf(table: String): List<List<String?>> = sql { db ->
        db.executeQuery("SELECT * FROM $table").use { rows -> generateSequence { if (rows.next()) (1..rows.metaData.columnCount).map(rows::getString) else null }.toList() }
    }

    /** As the plugin of that time has written it, with a row in everything that hangs on a building or a colony. */
    private fun oldFile(version: Int) {
        file.deleteIfExists()
        for (step in 1..version) for (statement in MIGRATIONS[step - 1] + "INSERT INTO schema_version VALUES ($step, 7)") sql { it.execute(statement) }
        for (one in listOf(home, other)) one.run {
            sql { it.execute("INSERT INTO colony VALUES ('$id', '$owner', '$name', '${centre.world}', ${centre.x}, ${centre.y}, ${centre.z}, $level, ${createdAt.toEpochMilli()}, 'nordic')") }
        }
        val box = building(home, "postbox").copy(level = 1, state = BuildingState.FINISHED)
        box.run {
            sql {
                it.execute(
                    "INSERT INTO building VALUES ('$id', '$colony', '$type', $level, '${corner.world}', ${corner.x}, ${corner.y}, ${corner.z}, '$look', '$state', " +
                        "${createdAt.toEpochMilli()}, '$style', ${orderedAt.toEpochMilli() * 1000}, NULL)",
                )
                it.execute("INSERT INTO taught_recipe VALUES ('$id', 'minecraft:oak_stairs')")
                it.execute("INSERT INTO no_slaughter VALUES ('$id')")
                if (version > 11) {
                    it.execute("INSERT INTO building_setting VALUES ('$id', 'bone_meal', 1)")
                    it.execute("INSERT INTO guard_hold VALUES ('$id', 'minecraft:overworld', 1, 2, 3)")
                    it.execute("INSERT INTO player_setting VALUES ('$ada', 'outline', 0)")
                }
            }
        }
    }

    @Test
    fun `a file of each version before keeps every row, and nobody has a rank in it`() {
        for (version in listOf(before - 1, before)) {
            oldFile(version)
            val old = tables().associateWith(::rowsOf)
            assertTrue(old.values.sumOf { it.size } >= 5)
            repeat(2) {
                open {
                    assertEquals(setOf(home.id, other.id), it.loadAll().map { one -> one.id }.toSet())
                    assertEquals(emptyMap<Any, Any>(), it.loadMembers())
                    assertEquals(emptyMap<Any, Any>(), it.loadRights())
                }
                assertEquals(old, old.keys.associateWith(::rowsOf), "version $version")
            }
            for (new in listOf("colony_member", "colony_right", "road", "road_point")) assertEquals(emptyList<Any>(), rowsOf(new))
        }
    }

    @Test
    fun `when the step breaks off anywhere the file stays as it was`() {
        oldFile(before)
        val bytes = file.readBytes()
        for (done in 0..MIGRATIONS[before].size) {
            val broken = MIGRATIONS.take(before) + listOf(MIGRATIONS[before].take(done) + "SELECT planted FROM nowhere")
            assertThrows(SQLException::class.java) { open(broken) { } }
            assertArrayEquals(bytes, file.readBytes(), "after $done")
        }
    }

    @Test
    fun `the version before cannot open it any more, and leaves it alone`() {
        oldFile(before)
        open { it.setMember(home.id, ada, Member(Rank.FRIEND, "Ada", true)) }
        val bytes = file.readBytes()
        assertThrows(UnusableStorageException::class.java) { open(MIGRATIONS.take(before)) { } }
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test
    fun `ranks and switches come back, can be changed and taken away, and go with their colony`() {
        val off = RightOfRank(Rank.FRIEND, Right.CHESTS)
        val on = RightOfRank(Rank.NEUTRAL, Right.BLOCKS)
        open {
            for (one in listOf(home, other)) it.create(one, emptyList())
            it.setMember(home.id, ada, Member(Rank.FRIEND, "Ada", false))
            it.setMember(home.id, ada, Member(Rank.OFFICER, "Ada2", true))
            it.setMember(home.id, ben, Member(Rank.HOSTILE, "Ben", false))
            it.setMember(other.id, ada, Member(Rank.NEUTRAL, "Ada2", false))
            it.setMember(other.id, ben, Member(Rank.FRIEND, "Ben", false))
            it.setMember(other.id, ben, null)
            it.setRight(home.id, off, false)
            it.setRight(home.id, on, false)
            it.setRight(home.id, on, true)
            it.setRight(other.id, on, true)
            it.setRight(other.id, on, null)
        }
        open {
            val mine = mapOf(ada to Member(Rank.OFFICER, "Ada2", true), ben to Member(Rank.HOSTILE, "Ben", false))
            assertEquals(mapOf(home.id to mine, other.id to mapOf(ada to Member(Rank.NEUTRAL, "Ada2", false))), it.loadMembers())
            assertEquals(mapOf(home.id to mapOf(off to false, on to true)), it.loadRights())
        }
        sql {
            it.execute("PRAGMA foreign_keys = ON")
            it.execute("INSERT INTO road VALUES ('r', '${home.id}', 'minecraft:overworld', 'gravel', NULL, 3, 'FINISHED', 1, 1)")
            it.execute("INSERT INTO road_point VALUES ('r', 0, 1, 2, 3, 'way')")
            it.execute("DELETE FROM colony WHERE id = '${home.id}'")
        }
        open { assertEquals(setOf(other.id), it.loadMembers().keys) }
        for (gone in listOf("colony_right", "road", "road_point")) assertEquals(emptyList<Any>(), rowsOf(gone), gone)
    }
}
