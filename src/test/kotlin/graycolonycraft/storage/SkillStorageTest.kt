package graycolonycraft.storage

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.UnusableStorageException
import graycolonycraft.colony.building
import graycolonycraft.colony.colony
import graycolonycraft.skill.Act
import graycolonycraft.skill.Skill
import graycolonycraft.skill.Skills
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Instant
import java.util.UUID
import java.util.logging.Logger
import kotlin.io.path.readBytes

/** A file from before the skills, with eight people, two of them children, and what becomes of it. */
class SkillStorageTest {
    @TempDir
    lateinit var folder: Path

    private val file get() = folder.resolve("colonies.db")
    private val home = colony()

    /** The number of the last step without skills. */
    private val before = 9

    private val hut = finished("builders_hut", 1)
    private val mine = finished("mine", 2)
    private val farm = finished("farm", 3)
    private val tower = finished("guard_tower", 4)
    private val cows = finished("cowhands_hut", 5)
    private val residence = finished("residence", 6)
    private val buildings = listOf(hut, mine, farm, tower, cows, residence)

    private val people = List(8) { Colonist(UUID.randomUUID(), home.id, Colonist.NAMES[it], Instant.ofEpochMilli(1000L + it)) }
    private val builder = people[0]
    private val miner = people[1]
    private val farmer = people[2]
    private val guard = people[3]
    private val cowhand = people[4]
    private val idle = people[5]
    private val children = people.takeLast(2)
    private val lives = mapOf(
        builder.id to Life("builder", hut.id, residence.id, 12.5, 7.25, lived = 400, meals = mapOf("bread" to 390, "carrot" to 12)),
        miner.id to Life("miner", mine.id, residence.id, 3.0, 9.0),
        farmer.id to Life("farmer", farm.id, null, 20.0, 5.0),
        guard.id to Life("guard", tower.id, residence.id),
        cowhand.id to Life("herder", cows.id),
        idle.id to Life(food = 8.0),
        children[0].id to Life(home = residence.id, childSince = Instant.ofEpochMilli(77)),
        children[1].id to Life(childSince = Instant.ofEpochMilli(78), lived = 3),
    )

    private fun finished(type: String, at: Int): Building = building(home, type, createdAt = at.toLong()).copy(level = 2, state = BuildingState.FINISHED)

    private fun <T> sql(work: (java.sql.Statement) -> T): T = DriverManager.getConnection("jdbc:sqlite:$file").use { db -> db.createStatement().use(work) }

    private fun run(statement: String) = sql { it.execute(statement) }

    private fun <T> open(migrations: List<List<String>> = MIGRATIONS, work: (SqliteColonyStorage) -> T): T = SqliteColonyStorage(file, migrations).use(work)

    private fun <T> serve(work: (ColonyService) -> T): T {
        val service = ColonyService(SqliteColonyStorage(file), { it.run() }, Logger.getAnonymousLogger().apply { useParentHandlers = false })
        return try {
            work(service)
        } finally {
            service.close()
        }
    }

    /** As that version has written it: its own steps, then rows with its own columns. */
    private fun oldFile() {
        for (version in 1..before) (MIGRATIONS[version - 1] + "INSERT INTO schema_version VALUES ($version, 7)").forEach(::run)
        home.run {
            run("INSERT INTO colony VALUES ('$id', '$owner', '$name', '${centre.world}', ${centre.x}, ${centre.y}, ${centre.z}, $level, ${createdAt.toEpochMilli()}, 'nordic')")
        }
        for (it in buildings) {
            run(
                "INSERT INTO building VALUES ('${it.id}', '${it.colony}', '${it.type}', ${it.level}, '${it.corner.world}', ${it.corner.x}, ${it.corner.y}, " +
                    "${it.corner.z}, '${it.look}', '${it.state}', ${it.createdAt.toEpochMilli()}, 'standard', ${it.createdAt.toEpochMilli() * 1000})",
            )
        }
        fun text(value: Any?) = value?.let { "'$it'" } ?: "NULL"
        for (who in people) {
            val life = lives.getValue(who.id)
            run(
                "INSERT INTO colonist (id, colony_id, name, created_at, job, workplace_id, home_id, food, happiness, child_since, lived, meals) VALUES ('${who.id}', " +
                    "'${who.colony}', '${who.name}', ${who.createdAt.toEpochMilli()}, ${text(life.job)}, ${text(life.workplace)}, ${text(life.home)}, ${life.food}, " +
                    "${life.happiness}, ${life.childSince?.toEpochMilli() ?: "NULL"}, ${life.lived}, '${life.meals.entries.joinToString(" ") { "${it.key}=${it.value}" }}')",
            )
        }
        run("INSERT INTO dead_name VALUES ('${home.id}', 'Wilma')")
        run("INSERT INTO kept_food VALUES ('${home.id}', 'cookie')")
        run("INSERT INTO taught_recipe VALUES ('${hut.id}', 'minecraft:oak_stairs')")
        run("INSERT INTO no_slaughter VALUES ('${cows.id}')")
    }

    /** Every row of every table, as text, with the columns that there were before. */
    private fun rows(): Map<String, List<String>> = sql { statement ->
        TABLES.associateWith { table ->
            val columns = statement.executeQuery("SELECT * FROM $table LIMIT 0").use { rows -> (1..rows.metaData.columnCount).map(rows.metaData::getColumnName) } - NEW
            statement.executeQuery("SELECT ${columns.joinToString()} FROM $table ORDER BY rowid").use { rows ->
                buildList { while (rows.next()) add(columns.indices.joinToString("|") { "${columns[it]}=${rows.getString(it + 1)}" }) }
            }
        }
    }

    @Test
    fun `the step to the skills keeps every row, and marks who had work`() {
        oldFile()
        val rows = rows()
        assertEquals(8, rows.getValue("colonist").size)
        open {
            assertEquals(listOf(home.copy(style = "nordic")), it.loadAll())
            assertEquals(people, it.loadColonists())
            assertEquals(lives, it.loadLives())
            assertEquals(buildings, it.loadBuildings())
            assertEquals(emptyMap<UUID, Skills>(), it.loadSkills())
            assertEquals(listOf(builder, miner, farmer, guard, cowhand).associate { who -> who.id to lives.getValue(who.id).workplace.toString() }, it.loadHadWork())
        }
        assertEquals(rows, rows())
        assertEquals(MIGRATIONS.size, sql { it.executeQuery("SELECT max(version) FROM schema_version").getInt(1) })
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
        open { assertEquals(8, it.loadColonists().size) }
    }

    @Test
    fun `the version before cannot open it any more, and leaves it alone`() {
        oldFile()
        open { }
        val bytes = file.readBytes()
        assertThrows(UnusableStorageException::class.java) { open(MIGRATIONS.take(before)) { } }
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test
    fun `everybody begins at the first start, workers better in their trade, and nobody anew at the second`() {
        oldFile()
        val rows = rows()
        val first = serve { service ->
            fun levels(who: Colonist, vararg skills: Skill) = skills.map { service.skills.levelOf(who, it) }
            assertEquals(listOf(20, 10), levels(builder, Skill.ADAPTABILITY, Skill.ATHLETICS))
            assertEquals(listOf(20, 10), levels(miner, Skill.STRENGTH, Skill.STAMINA))
            assertEquals(listOf(20, 10), levels(farmer, Skill.STAMINA, Skill.ATHLETICS))
            assertEquals(listOf(20, 20, 10), levels(guard, Skill.STRENGTH, Skill.AGILITY, Skill.STAMINA))
            assertEquals(listOf(20, 10), levels(cowhand, Skill.ATHLETICS, Skill.STAMINA))
            for (who in children + idle) assertTrue(Skill.entries.all { service.skills.levelOf(who, it) in 1..9 }, who.name)
            assertEquals(5, people.count { service.skills.of(it).hadWork != null })
            assertEquals(lives, people.associate { it.id to service.lifeOf(it) })
            people.map(service.skills::of)
        }
        assertEquals(rows, rows())
        serve { service -> assertEquals(first, people.map(service.skills::of)) }
        assertEquals(8 * Skill.entries.size, sql { it.executeQuery("SELECT count(*) FROM skill").getInt(1) })
    }

    @Test
    fun `a stop right after the step, before anybody has begun, changes nothing for them`() {
        oldFile()
        open { }
        serve { service ->
            assertEquals(20, service.skills.levelOf(miner, Skill.STRENGTH))
            assertEquals(mine.id.toString(), service.skills.of(miner).hadWork)
        }
    }

    @Test
    fun `skills come back as they were, together with the lives, and go with who dies`() {
        oldFile()
        val some = Skills(mapOf(Skill.FOCUS to 12.345678, Skill.MANA to 0.0), Skill.FOCUS, Skill.MANA, "mine")
        val other = Skills(Skill.entries.associateWith { it.ordinal * 1.5 }, Skill.AGILITY, Skill.STRENGTH)
        val life = Life("miner", mine.id, residence.id, 2.5, 8.0)
        open { it.update(mapOf(miner.id to life), mapOf(miner.id to some, farmer.id to other, UUID.randomUUID() to other)) }
        open {
            assertEquals(mapOf(miner.id to some, farmer.id to other), it.loadSkills())
            assertEquals(life, it.loadLives()[miner.id])
            assertNull(it.loadHadWork()[miner.id])
            it.update(emptyMap(), mapOf(miner.id to some.copy(hadWork = null)))
            it.remove(farmer)
        }
        open { assertEquals(mapOf(miner.id to some.copy(hadWork = null)), it.loadSkills()) }
        assertEquals(2, sql { it.executeQuery("SELECT count(*) FROM skill").getInt(1) })
    }

    @Test
    fun `when one of them cannot be stored, neither lives nor skills are`() {
        oldFile()
        open { }
        val rows = rows()
        run("CREATE TRIGGER planted BEFORE INSERT ON skill WHEN NEW.skill = 'MANA' BEGIN SELECT RAISE(ABORT, 'planted'); END")
        open {
            val skills = Skills(Skill.entries.associateWith { 1.0 }, Skill.AGILITY, Skill.STRENGTH)
            assertThrows(SQLException::class.java) { it.update(mapOf(miner.id to Life(food = 1.0)), mapOf(miner.id to skills)) }
        }
        assertEquals(rows, rows())
        assertEquals(0, sql { it.executeQuery("SELECT count(*) FROM skill").getInt(1) })
    }

    @Test
    fun `what a worker has learnt is in the file after the server has stopped`() {
        oldFile()
        val learnt = serve { service ->
            val from = service.skills.of(miner)
            service.skills.learns(miner, Act.BLOCK_MINED, times = 10)
            assertTrue(service.skills.of(miner).points.getValue(Skill.STRENGTH) > from.points.getValue(Skill.STRENGTH))
            service.skills.of(miner)
        }
        open { assertEquals(learnt, it.loadSkills()[miner.id]) }
    }

    private companion object {
        val TABLES = listOf("colony", "building", "colonist", "dead_name", "kept_food", "taught_recipe", "no_slaughter")
        val NEW = setOf("gift", "weakness", "had_work", "replaces")
    }
}
