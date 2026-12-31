package graycolonycraft.storage

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Life
import graycolonycraft.colony.Refusal
import graycolonycraft.colony.UnusableStorageException
import graycolonycraft.colony.building
import graycolonycraft.colony.colony
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.io.path.readBytes

class ColonistStorageTest {
    @TempDir
    lateinit var folder: Path

    private val file get() = folder.resolve("colonies.db")

    private fun sql(statement: String) =
        DriverManager.getConnection("jdbc:sqlite:$file").use { db -> db.createStatement().use { it.execute(statement) } }

    private fun <T> open(migrations: List<List<String>> = MIGRATIONS, work: (SqliteColonyStorage) -> T): T =
        SqliteColonyStorage(file, migrations).use(work)

    @Test
    fun `they come back as they were, in the order in which they were made`() {
        val home = colony()
        val four = Colonist.firstOf(home)
        val later = Colonist(UUID(0, 0), home.id, "Zoe", four[0].createdAt.plusMillis(1))
        open { assertNull(it.create(home, four.reversed())) }
        open { it.add(listOf(later)) }
        repeat(2) { open { assertEquals(four + later, it.loadColonists()) } }
    }

    @Test
    fun `a file of version 2 keeps its colony and takes colonists`() {
        val home = colony()
        for (statement in MIGRATIONS.take(2).flatten() + (1..2).map { "INSERT INTO schema_version VALUES ($it, 7)" }) sql(statement)
        sql(insert(home))
        open {
            assertEquals(listOf(home), it.loadAll())
            assertEquals(emptyList<Colonist>(), it.loadColonists())
            it.add(Colonist.firstOf(home))
        }
        val before = file.readBytes()
        open { assertEquals(4, it.loadColonists().size) }
        assertArrayEquals(before, file.readBytes())
    }

    /** A file as version 3 has left it, with [count] colonists, a building that is finished and one that goes up. */
    private fun version3(home: Colony, count: Int): Triple<List<Colonist>, Building, Building> {
        for (statement in MIGRATIONS.take(3).flatten() + (1..3).map { "INSERT INTO schema_version VALUES ($it, 7)" }) sql(statement)
        sql(insert(home))
        val people = List(count) { Colonist(UUID.randomUUID(), home.id, Colonist.NAMES[it], Instant.ofEpochMilli(1000L + it)) }
        people.forEach { sql("INSERT INTO colonist VALUES ('${it.id}', '${it.colony}', '${it.name}', ${it.createdAt.toEpochMilli()})") }
        val hut = building(home, "builders_hut", createdAt = 5).copy(level = 1, state = BuildingState.FINISHED)
        val lodge = building(home, "lumberjacks_hut", createdAt = 6).copy(level = 1)
        for (it in listOf(hut, lodge)) {
            sql(
                "INSERT INTO building VALUES ('${it.id}', '${it.colony}', '${it.type}', ${it.level}, '${it.corner.world}', ${it.corner.x}, " +
                    "${it.corner.y}, ${it.corner.z}, '${it.look}', '${it.state}', ${it.createdAt.toEpochMilli()})",
            )
        }
        return Triple(people, hut, lodge)
    }

    /** As [buildings] are after step 8, none of them an open Builder's Hut: ordered one after the other, a millisecond apart. */
    private fun updated(vararg buildings: Building) = buildings.mapIndexed { i, building -> building.copy(orderedAt = Instant.ofEpochMilli(i + 1L)) }

    @ParameterizedTest
    @ValueSource(ints = [0, 1, 4, 7])
    fun `a file of version 3 keeps all of its colonists and buildings, however many there are`(count: Int) {
        val home = colony()
        val (people, hut, lodge) = version3(home, count)
        open {
            assertEquals(listOf(home), it.loadAll())
            assertEquals(people, it.loadColonists())
            assertEquals(people.associate { who -> who.id to Life() }, it.loadLives())
            assertEquals(updated(hut, lodge), it.loadBuildings())
        }
        val before = file.readBytes()
        open { assertEquals(people, it.loadColonists()) }
        assertArrayEquals(before, file.readBytes())
    }

    @Test
    fun `when the step to version 4 breaks off, the file stays as it was`() {
        version3(colony(), 4)
        val before = file.readBytes()
        for (done in 0..MIGRATIONS[3].size) {
            val broken = MIGRATIONS.take(3) + listOf(MIGRATIONS[3].take(done) + "SELECT planted FROM nowhere")
            assertThrows(SQLException::class.java) { open(broken) { } }
            assertArrayEquals(before, file.readBytes())
        }
        open { assertEquals(4, it.loadColonists().size) }
    }

    @Test
    fun `how they live comes back, and who is not there is left out`() {
        val home = colony()
        val four = Colonist.firstOf(home)
        val child = Colonist(UUID.randomUUID(), home.id, "Zoe", Instant.ofEpochMilli(5))
        val meals = mapOf("bread" to 17, "cooked_beef" to 0)
        val life = Life("farmer", UUID.randomUUID(), UUID.randomUUID(), 3.25, 7.5, Instant.ofEpochMilli(1_800_000_000_123), 18, meals)
        open {
            it.create(home, four)
            it.add(child, Life(childSince = Instant.ofEpochMilli(9)))
            it.update(mapOf(four[1].id to life, UUID.randomUUID() to life))
        }
        open {
            assertEquals(four.associate { who -> who.id to Life() } + (four[1].id to life) + (child.id to Life(childSince = Instant.ofEpochMilli(9))), it.loadLives())
            assertEquals(5, it.loadColonists().size)
        }
    }

    @Test
    fun `a file of version 4 keeps everything it has, and its colony and its buildings are in the standard style`() {
        val home = colony()
        val (people, hut, lodge) = version3(home, 4)
        for (statement in MIGRATIONS[3] + "INSERT INTO schema_version VALUES (4, 7)") sql(statement)
        val life = Life("farmer", hut.id, lodge.id, 3.25, 7.5, Instant.ofEpochMilli(9))
        sql(
            "UPDATE colonist SET job = 'farmer', workplace_id = '${hut.id}', home_id = '${lodge.id}', food = 3.25, happiness = 7.5, " +
                "child_since = 9 WHERE id = '${people[2].id}'",
        )
        sql("UPDATE building SET style = 'nordic', level = 3 WHERE id = '${lodge.id}'")
        val before = file.readBytes()
        for (done in 0..MIGRATIONS[4].size) {
            val broken = MIGRATIONS.take(4) + listOf(MIGRATIONS[4].take(done) + "SELECT planted FROM nowhere")
            assertThrows(SQLException::class.java) { open(broken) { } }
            assertArrayEquals(before, file.readBytes())
        }
        repeat(2) {
            open {
                assertEquals(listOf(home), it.loadAll())
                assertEquals("standard", it.loadAll().single().style)
                assertEquals(people, it.loadColonists())
                assertEquals(people.associate { who -> who.id to Life() } + (people[2].id to life), it.loadLives())
                assertEquals(updated(hut, lodge.copy(style = "nordic", level = 3)), it.loadBuildings())
                assertEquals(emptyMap<UUID, Set<String>>(), it.loadDeadNames())
            }
        }
    }

    @Test
    fun `a file of version 5 keeps everything, and only its farms get the style of the small ones`() {
        val home = colony().copy(style = "nordic")
        val (people, hut, lodge) = version3(home, 4)
        for (statement in MIGRATIONS[3] + MIGRATIONS[4] + (4..5).map { "INSERT INTO schema_version VALUES ($it, 7)" }) sql(statement)
        sql("UPDATE colony SET style = 'nordic'")
        sql("INSERT INTO dead_name VALUES ('${home.id}', 'Zoe')")
        val farms = listOf(BuildingState.FINISHED to 2, BuildingState.UNDER_CONSTRUCTION to 1).mapIndexed { i, (state, level) ->
            building(home, "farm", createdAt = 7L + i).copy(state = state, level = level)
        }
        for (farm in farms) {
            sql(
                "INSERT INTO building (id, colony_id, type, level, world, corner_x, corner_y, corner_z, direction, state, created_at, style) VALUES ('${farm.id}', '${farm.colony}', " +
                    "'farm', ${farm.level}, '${farm.corner.world}', ${farm.corner.x}, ${farm.corner.y}, ${farm.corner.z}, '${farm.look}', '${farm.state}', " +
                    "${farm.createdAt.toEpochMilli()}, '${farm.style}')",
            )
        }
        val before = file.readBytes()
        for (done in 0..MIGRATIONS[5].size) {
            val broken = MIGRATIONS.take(5) + listOf(MIGRATIONS[5].take(done) + "SELECT planted FROM nowhere")
            assertThrows(SQLException::class.java) { open(broken) { } }
            assertArrayEquals(before, file.readBytes())
        }
        val new = building(home, "farm", createdAt = 9)
        for (added in listOf(emptyList(), listOf(new))) {
            open {
                assertEquals(listOf(home), it.loadAll())
                assertEquals(people, it.loadColonists())
                assertEquals(updated(hut, lodge, *farms.map { farm -> farm.copy(style = "small") }.toTypedArray()) + added, it.loadBuildings())
                assertEquals(mapOf(home.id to setOf("Zoe")), it.loadDeadNames())
                if (added.isEmpty()) it.add(new)
            }
        }
    }

    @Test
    fun `a file from before the meals keeps everything it has, and nobody has eaten and nothing is kept`() {
        val home = colony()
        val older = 6
        val (people, hut, lodge) = version3(home, 4)
        for (version in 4..older) for (statement in MIGRATIONS[version - 1] + "INSERT INTO schema_version VALUES ($version, 7)") sql(statement)
        sql("UPDATE colonist SET job = 'farmer', workplace_id = '${hut.id}', food = 3.25, happiness = 7.5 WHERE id = '${people[2].id}'")
        sql("UPDATE colony SET style = 'nordic'")
        sql("INSERT INTO dead_name VALUES ('${home.id}', 'Zoe')")
        val before = file.readBytes()
        for (done in 0..MIGRATIONS[older].size) {
            val broken = MIGRATIONS.take(older) + listOf(MIGRATIONS[older].take(done) + "SELECT planted FROM nowhere")
            assertThrows(SQLException::class.java) { open(broken) { } }
            assertArrayEquals(before, file.readBytes())
        }
        repeat(2) {
            open {
                assertEquals(listOf(home.copy(style = "nordic")), it.loadAll())
                assertEquals(people, it.loadColonists())
                assertEquals(people.associate { who -> who.id to Life() } + (people[2].id to Life("farmer", hut.id, food = 3.25, happiness = 7.5)), it.loadLives())
                assertEquals(updated(hut, lodge), it.loadBuildings())
                assertEquals(mapOf(home.id to setOf("Zoe")), it.loadDeadNames())
                assertEquals(emptyMap<UUID, Set<String>>(), it.loadKeptFood())
            }
        }
    }

    @Test
    fun `what an owner keeps for himself comes back, for his colony only`() {
        val (one, two) = listOf(colony("One"), colony("Two", x = 5000))
        open {
            for (home in listOf(one, two)) it.create(home, emptyList())
            // Twice does no harm.
            for (item in listOf("bread", "apple", "bread")) it.keepFood(one.id, item, true)
            it.keepFood(two.id, "apple", true)
            it.keepFood(one.id, "apple", false)
            it.keepFood(one.id, "carrot", false)
        }
        open { assertEquals(mapOf(one.id to setOf("bread"), two.id to setOf("apple")), it.loadKeptFood()) }
    }

    @Test
    fun `a file from before the repairs keeps every row, and the version before cannot open it any more`() {
        val home = colony()
        val older = 7
        val (people, hut, lodge) = version3(home, 4)
        for (version in 4..older) for (statement in MIGRATIONS[version - 1] + "INSERT INTO schema_version VALUES ($version, 7)") sql(statement)
        sql("UPDATE colonist SET job = 'farmer', lived = 9, meals = 'bread=3' WHERE id = '${people[2].id}'")
        sql("INSERT INTO kept_food VALUES ('${home.id}', 'bread')")
        val before = file.readBytes()
        for (done in 0..MIGRATIONS[older].size) {
            val broken = MIGRATIONS.take(older) + listOf(MIGRATIONS[older].take(done) + "SELECT planted FROM nowhere")
            assertThrows(SQLException::class.java) { open(broken) { } }
            assertArrayEquals(before, file.readBytes())
        }
        repeat(2) {
            open {
                assertEquals(listOf(home), it.loadAll())
                assertEquals(people, it.loadColonists())
                assertEquals(9 to mapOf("bread" to 3), it.loadLives().getValue(people[2].id).run { lived to meals })
                assertEquals(updated(hut, lodge), it.loadBuildings())
                assertEquals(mapOf(home.id to setOf("bread")), it.loadKeptFood())
                assertEquals(emptyMap<UUID, Set<String>>(), it.loadTaught())
            }
        }
        open { it.update(hut.copy(state = BuildingState.UNDER_REPAIR)) }
        assertThrows(UnusableStorageException::class.java) { open(MIGRATIONS.take(older)) { } }
        open { assertEquals(BuildingState.UNDER_REPAIR, it.loadBuildings().first().state) }
    }

    @Test
    fun `what is open in a file from before keeps the order that the builder has followed until then`() {
        val home = colony()
        val older = 7
        version3(home, 4)
        for (version in 4..older) for (statement in MIGRATIONS[version - 1] + "INSERT INTO schema_version VALUES ($version, 7)") sql(statement)
        fun insert(type: String, level: Int, state: BuildingState, at: Long, of: Colony = home) = sql(
            "INSERT INTO building (id, colony_id, type, level, world, corner_x, corner_y, corner_z, direction, state, created_at, style) VALUES ('${UUID.randomUUID()}', " +
                "'${of.id}', '$type', $level, 'minecraft:overworld', 0, 0, 0, 'SOUTH', '$state', $at, 'standard')",
        )
        sql("UPDATE building SET level = 2, state = 'UNDER_CONSTRUCTION', created_at = 50 WHERE type = 'builders_hut'")
        insert("residence", 2, BuildingState.UNDER_CONSTRUCTION, 20)
        insert("mine", 1, BuildingState.UNDER_CONSTRUCTION, 40)
        insert("farm", 2, BuildingState.UNDER_CONSTRUCTION, 30)
        // Two at the same time.
        insert("depot", 2, BuildingState.UNDER_CONSTRUCTION, 40)
        insert("town_hall", 2, BuildingState.FINISHED, 1)
        fun open(all: List<Building>) = all.filter { it.state != BuildingState.FINISHED }
        // As Builds has done it until version 7: the Builder's Hut, then the oldest.
        val before = listOf("builders_hut", "lumberjacks_hut", "residence", "farm") + open { it.loadBuildings() }.filter { it.createdAt.toEpochMilli() == 40L }.map { it.type }
        assertEquals(6, before.size)
        repeat(2) {
            open {
                val all = it.loadBuildings()
                assertEquals(before, open(all).sortedBy { one -> one.orderedAt }.map { one -> one.type })
                // Between any two there is room for a repair.
                assertTrue(all.map { one -> one.orderedAt }.sorted().zipWithNext { a, b -> Duration.between(a, b).toMillis() }.all { it >= 1 })
                // The day on which it was placed stays, and so does the place in every list.
                assertEquals(listOf(1L, 6, 20, 30, 40, 40, 50), all.map { one -> one.createdAt.toEpochMilli() })
            }
        }
        // And what is ordered from now on is later than all of that, and comes back as it was.
        val later = Instant.ofEpochMilli(60).plusNanos(1000)
        open { it.update(it.loadBuildings().first().copy(level = 3, state = BuildingState.UNDER_CONSTRUCTION, orderedAt = later)) }
        open {
            assertEquals(before + "town_hall", open(it.loadBuildings()).sortedBy { one -> one.orderedAt }.map { one -> one.type })
            assertEquals(later, it.loadBuildings().first().orderedAt)
        }
    }

    @Test
    fun `what a building has been taught comes back in its order, and goes with the building`() {
        val home = colony()
        val (one, two) = listOf("sawmill", "smeltery").map { building(home, it) }
        open {
            it.create(home, emptyList())
            it.add(one)
            it.add(two)
            // Twice does no harm.
            for (recipe in listOf("minecraft:oak_stairs", "minecraft:oak_fence", "minecraft:barrel", "minecraft:oak_stairs")) it.teach(one.id, recipe, true)
            it.teach(one.id, "minecraft:oak_fence", false)
            it.teach(two.id, "minecraft:glass", true)
            // It was never stored, or is gone already.
            it.teach(UUID.randomUUID(), "minecraft:glass", true)
        }
        open {
            assertEquals(mapOf(one.id to listOf("minecraft:oak_stairs", "minecraft:barrel"), two.id to listOf("minecraft:glass")), it.loadTaught().mapValues { (_, all) -> all.toList() })
            it.remove(one)
            it.teach(one.id, "minecraft:barrel", true)
        }
        open { assertEquals(setOf(two.id), it.loadTaught().keys) }
    }

    @Test
    fun `in a file from before the switch every hut slaughters, and the version before cannot open it any more`() {
        val home = colony()
        val older = 8
        val (_, hut, lodge) = version3(home, 4)
        for (version in 4..older) for (statement in MIGRATIONS[version - 1] + "INSERT INTO schema_version VALUES ($version, 7)") sql(statement)
        for (type in listOf("cowhands_hut", "pig_hut")) sql(
            "INSERT INTO building (id, colony_id, type, level, world, corner_x, corner_y, corner_z, direction, state, created_at, style) VALUES ('${UUID.randomUUID()}', " +
                "'${home.id}', '$type', 1, 'minecraft:overworld', 0, 0, 0, 'SOUTH', 'FINISHED', 9, 'standard')",
        )
        val before = file.readBytes()
        val broken = MIGRATIONS.take(older) + listOf(MIGRATIONS[older] + "SELECT planted FROM nowhere")
        assertThrows(SQLException::class.java) { open(broken) { } }
        assertArrayEquals(before, file.readBytes())
        repeat(2) {
            open {
                assertEquals(listOf(hut.type, lodge.type, "cowhands_hut", "pig_hut").sorted(), it.loadBuildings().map { one -> one.type }.sorted())
                assertEquals(emptySet<UUID>(), it.loadNoSlaughter())
            }
        }
        val now = file.readBytes()
        assertThrows(UnusableStorageException::class.java) { open(MIGRATIONS.take(older)) { } }
        assertArrayEquals(now, file.readBytes())
    }

    @Test
    fun `a hut that is switched off comes back so, at every level and in repair, and the row goes with the building`() {
        val home = colony()
        val (one, two) = listOf("cowhands_hut", "pig_hut").map { building(home, it) }
        open {
            it.create(home, emptyList())
            it.add(one)
            it.add(two)
            // Twice does no harm.
            repeat(2) { _ -> it.letSlaughter(one.id, false) }
            it.letSlaughter(two.id, false)
            it.letSlaughter(two.id, true)
            // It was never stored, or is gone already.
            it.letSlaughter(UUID.randomUUID(), false)
        }
        open {
            assertEquals(setOf(one.id), it.loadNoSlaughter())
            it.update(one.copy(level = 2, state = BuildingState.UNDER_REPAIR))
        }
        open {
            assertEquals(setOf(one.id), it.loadNoSlaughter())
            it.remove(one)
            it.letSlaughter(one.id, false)
        }
        open { assertEquals(emptySet<UUID>(), it.loadNoSlaughter()) }
    }

    @Test
    fun `the style of a colony comes back, for that colony only, and a new name leaves it as it is`() {
        val (one, two) = listOf(colony("One").copy(style = "medieval"), colony("Two", x = 5000))
        open {
            for (home in listOf(one, two)) it.create(home, emptyList())
            assertEquals(setOf(one, two), it.loadAll().toSet())
            it.restyle(two.id, "nordic")
            it.rename(two.copy(name = "Three"))
            assertThrows(IllegalStateException::class.java) { it.restyle(UUID.randomUUID(), "nordic") }
        }
        open { assertEquals(setOf(one, two.copy(name = "Three", style = "nordic")), it.loadAll().toSet()) }
    }

    @Test
    fun `the names of the dead come back, each for its colony, and only of those who were there`() {
        val (one, two) = listOf(colony("One"), colony("Two", x = 5000))
        val (ada, ben) = listOf("Ada", "Ben").map { Colonist(UUID.randomUUID(), one.id, it, Instant.EPOCH) }
        val zoe = Colonist(UUID.randomUUID(), two.id, "Zoe", Instant.EPOCH)
        open {
            it.create(one, listOf(ada, ben))
            it.create(two, listOf(zoe))
            it.remove(ada)
            it.remove(ben)
            it.remove(zoe)
            it.remove(Colonist(UUID.randomUUID(), one.id, "Nobody", Instant.EPOCH))
            // The name was given again, because no other was free.
            val second = ada.copy(id = UUID.randomUUID())
            it.add(second, Life())
            it.remove(second)
        }
        open { assertEquals(mapOf(one.id to setOf("Ada", "Ben"), two.id to setOf("Zoe")), it.loadDeadNames()) }
    }

    @Test
    fun `one that is removed is gone with its job, its name can be used again, and the others are as they were`() {
        val home = colony()
        val four = Colonist.firstOf(home)
        val life = Life(job = "builder", home = UUID(1, 1))
        open {
            it.create(home, four)
            it.update(four.associate { who -> who.id to life })
            it.remove(four[1])
            // It may be on the way twice, and a change of it may come after it.
            it.remove(four[1])
            it.update(mapOf(four[1].id to life))
        }
        open {
            val left = four - four[1]
            assertEquals(left, it.loadColonists())
            assertEquals(left.associate { who -> who.id to life }, it.loadLives())
            it.add(four[1].copy(id = UUID.randomUUID()), Life())
        }
    }

    @Test
    fun `the level and the style of a building come back`() {
        val home = colony()
        val hut = building(home).copy(style = "round")
        open {
            it.create(home, emptyList())
            it.add(hut)
            it.update(hut.copy(level = 3, state = BuildingState.FINISHED))
        }
        open { assertEquals(listOf(hut.copy(level = 3, state = BuildingState.FINISHED)), it.loadBuildings()) }
    }

    private fun insert(colony: Colony) = colony.run {
        "INSERT INTO colony VALUES ('$id', '$owner', '$name', '${centre.world}', ${centre.x}, ${centre.y}, ${centre.z}, $level, " +
            "${createdAt.toEpochMilli()})"
    }

    @Test
    fun `when one colonist cannot be stored, the colony and the others are not stored either`() {
        val home = colony()
        val four = Colonist.firstOf(home)
        val sameName = four.dropLast(1) + four.last().copy(name = four[0].name)
        open { storage ->
            assertThrows(SQLException::class.java) { storage.create(home, sameName) }
            assertEquals(emptyList<Colony>(), storage.loadAll())
            assertEquals(emptyList<Colonist>(), storage.loadColonists())
            assertNull(storage.create(home, emptyList()))
            assertThrows(SQLException::class.java) { storage.add(sameName) }
            assertEquals(emptyList<Colonist>(), storage.loadColonists())
        }
    }

    @Test
    fun `a refused colony leaves no colonists`() {
        val first = colony("Alpha")
        val second = colony("alpha", x = 5000)
        open {
            it.create(first, Colonist.firstOf(first))
            assertTrue(it.create(second, Colonist.firstOf(second)) is Refusal)
            assertEquals(setOf(first.id), it.loadColonists().map(Colonist::colony).toSet())
        }
    }

    @Test
    fun `a colonist needs its colony, and two colonies may have the same name in them`() {
        val (one, two) = listOf(colony("One"), colony("Two", x = 5000))
        open {
            assertThrows(SQLException::class.java) { it.add(Colonist.firstOf(one)) }
            for (home in listOf(one, two)) it.create(home, listOf(Colonist(UUID.randomUUID(), home.id, "Ada", Instant.EPOCH)))
            assertEquals(2, it.loadColonists().size)
        }
    }

    @Test
    fun `one that cannot be read makes the file unusable and takes the migrations of that start back`() {
        val home = colony()
        open { it.create(home, Colonist.firstOf(home)) }
        sql("UPDATE colonist SET id = 'broken' WHERE id = (SELECT min(id) FROM colonist)")
        val before = file.readBytes()
        assertThrows(Exception::class.java) { open(MIGRATIONS + listOf(listOf("CREATE TABLE extra (x INTEGER)"))) { } }
        assertArrayEquals(before, file.readBytes())
    }
}
