package graycolonycraft.storage

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.building.changedOver
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Claim
import graycolonycraft.colony.Colonies
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyStorage
import graycolonycraft.colony.LandChunk
import graycolonycraft.colony.Life
import graycolonycraft.colony.Member
import graycolonycraft.colony.PassingStorageException
import graycolonycraft.colony.PostOrder
import graycolonycraft.colony.Rank
import graycolonycraft.colony.Refusal
import graycolonycraft.colony.Right
import graycolonycraft.colony.RightOfRank
import graycolonycraft.colony.Settings
import graycolonycraft.colony.TowerLand
import graycolonycraft.colony.UnusableStorageException
import graycolonycraft.colony.WonLand
import graycolonycraft.road.Road
import graycolonycraft.road.RoadKind
import graycolonycraft.road.RoadPart
import graycolonycraft.road.RoadPoint
import graycolonycraft.road.RoadState
import graycolonycraft.road.Spot
import graycolonycraft.road.StoredRoads
import graycolonycraft.road.areACourse
import graycolonycraft.skill.Skill
import graycolonycraft.skill.Skills
import org.sqlite.SQLiteDataSource
import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.ResultSet
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Whether [failure] can pass by itself and comes before a commit takes effect. Everything not listed does not count: errors
 * nobody has thought of, the unspecific SQLITE_IOERR, and the I/O errors that can come after the commit has taken effect:
 * DELETE, DIR_FSYNC, TRUNCATE, FSTAT, RDLOCK and UNLOCK (pager_end_transaction in SQLite's pager.c).
 */
internal fun isPassing(failure: Throwable): Boolean = failure is SQLiteException && failure.resultCode in PASSING

private val PASSING = setOf(
    SQLiteErrorCode.SQLITE_BUSY,
    SQLiteErrorCode.SQLITE_BUSY_RECOVERY,
    SQLiteErrorCode.SQLITE_BUSY_SNAPSHOT,
    SQLiteErrorCode.SQLITE_BUSY_TIMEOUT,
    SQLiteErrorCode.SQLITE_LOCKED,
    SQLiteErrorCode.SQLITE_LOCKED_SHAREDCACHE,
    SQLiteErrorCode.SQLITE_FULL,
    SQLiteErrorCode.SQLITE_IOERR_ACCESS,
    SQLiteErrorCode.SQLITE_IOERR_CHECKRESERVEDLOCK,
    SQLiteErrorCode.SQLITE_IOERR_FSYNC,
    SQLiteErrorCode.SQLITE_IOERR_LOCK,
    SQLiteErrorCode.SQLITE_IOERR_READ,
    SQLiteErrorCode.SQLITE_IOERR_SEEK,
    SQLiteErrorCode.SQLITE_IOERR_WRITE,
)

internal fun runOn(connection: Connection, sql: String) {
    connection.prepareStatement(sql).use { it.execute() }
}

/**
 * Colonies, their buildings and colonists in one SQLite file. The constructor opens or creates the file and brings its schema up to date;
 * it throws, and leaves the content as it was, when the file is damaged, belongs to something else or has a newer schema.
 *
 * [runSql] runs every statement that has no parameters and no result, BEGIN, COMMIT and ROLLBACK among them. Tests let it fail.
 */
class SqliteColonyStorage internal constructor(
    private val file: Path,
    private val migrations: List<List<String>>,
    private val runSql: (Connection, String) -> Unit = ::runOn,
) : ColonyStorage {
    constructor(file: Path) : this(file, MIGRATIONS)

    private val connection: Connection

    init {
        Files.createDirectories(file.toAbsolutePath().parent)
        val source = SQLiteDataSource()
        source.url = "jdbc:sqlite:${file.toAbsolutePath()}"
        source.setBusyTimeout(BUSY_TIMEOUT_MILLIS)
        source.setEnforceForeignKeys(true)
        connection = source.connection
        try {
            migrate()
        } catch (e: Throwable) {
            connection.close()
            throw e
        }
    }

    @Synchronized
    override fun loadAll(): List<Colony> {
        val won = loadRows("SELECT colony_id, chunk_x, chunk_z FROM won_land") { LandChunk(getInt(2), getInt(3)) }.groupBy({ it.first }, { it.second })
        return load("colony") { toColony() }.map { colony -> won[colony.id]?.let { colony.copy(won = WonLand(it)) } ?: colony }
    }

    @Synchronized
    override fun loadBuildings(): List<Building> = load("building") { toBuilding() }

    @Synchronized
    override fun loadColonists(): List<Colonist> = load("colonist") { toColonist() }

    @Synchronized
    override fun loadLives(): Map<UUID, Life> = load("colonist") { UUID.fromString(getString("id")) to toLife() }.toMap()

    @Synchronized
    override fun loadSkills(): Map<UUID, Skills> {
        val points = connection.prepareStatement("SELECT colonist_id, skill, points FROM skill").use { statement ->
            statement.executeQuery().use { rows -> buildList { while (rows.next()) add(rows.getString(1) to (Skill.valueOf(rows.getString(2)) to rows.getDouble(3))) } }
        }.groupBy({ it.first }, { it.second })
        return connection.prepareStatement("SELECT id, gift, weakness, had_work FROM colonist WHERE gift IS NOT NULL").use { statement ->
            statement.executeQuery().use { rows ->
                buildMap {
                    while (rows.next()) {
                        val id = rows.getString(1)
                        put(UUID.fromString(id), Skills(points[id].orEmpty().toMap(), Skill.valueOf(rows.getString(2)), Skill.valueOf(rows.getString(3)), rows.getString(4)))
                    }
                }
            }
        }
    }

    @Synchronized
    override fun loadHadWork(): Map<UUID, String> =
        connection.prepareStatement("SELECT id, had_work FROM colonist WHERE gift IS NULL AND had_work IS NOT NULL").use { statement ->
            statement.executeQuery().use { rows -> buildMap { while (rows.next()) put(UUID.fromString(rows.getString(1)), rows.getString(2)) } }
        }

    private fun <T> load(table: String, read: ResultSet.() -> T): List<T> =
        connection.prepareStatement("SELECT * FROM $table ORDER BY created_at, id").use { statement ->
            statement.executeQuery().use { rows -> buildList { while (rows.next()) add(rows.read()) } }
        }

    @Synchronized
    override fun create(colony: Colony, colonists: List<Colonist>): Refusal? = write {
        val refusal = Colonies(loadAll()).refusalFor(colony)
        if (refusal == null) {
            insert(colony)
            insert(colonists)
        }
        refusal
    }

    @Synchronized
    override fun rename(colony: Colony): Refusal? = write {
        val refusal = Colonies(loadAll()).nameRefusalFor(colony)
        if (refusal == null) {
            val rows = change("UPDATE colony SET name = ? WHERE id = ?", colony.name, colony.id)
            check(rows == 1) { "there is no such colony" }
        }
        refusal
    }

    @Synchronized
    override fun grow(colony: UUID, hall: Int, towers: Collection<TowerLand>): Colony = write {
        val all = loadAll()
        val now = checkNotNull(all.find { it.id == colony }) { "there is no such colony" }
        Colonies(all).grown(now, hall, towers).also { larger ->
            if (larger.level > now.level) change("UPDATE colony SET level = ? WHERE id = ?", larger.level, colony)
            for (new in larger.won.chunks - now.won.chunks) change("INSERT INTO won_land (colony_id, chunk_x, chunk_z) VALUES (?, ?, ?)", colony, new.x, new.z)
        }
    }

    @Synchronized
    override fun restyle(colony: UUID, style: String) = write {
        val rows = change("UPDATE colony SET style = ? WHERE id = ?", style, colony)
        check(rows == 1) { "there is no such colony" }
    }

    @Synchronized
    override fun loadDeadNames(): Map<UUID, Set<String>> = loadSets("SELECT colony_id, name FROM dead_name")

    @Synchronized
    override fun loadKeptFood(): Map<UUID, Set<String>> = loadSets("SELECT colony_id, item FROM kept_food")

    @Synchronized
    override fun keepFood(colony: UUID, item: String, keep: Boolean) {
        val sql = if (keep) "INSERT OR IGNORE INTO kept_food (colony_id, item) VALUES (?, ?)" else "DELETE FROM kept_food WHERE colony_id = ? AND item = ?"
        write { change(sql, colony, item) }
    }

    @Synchronized
    override fun loadTaught(): Map<UUID, Set<String>> = loadSets("SELECT building_id, recipe FROM taught_recipe ORDER BY rowid")

    @Synchronized
    override fun teach(building: UUID, recipe: String, knows: Boolean) {
        // Only of a building that is there: its order may have failed, or it was given up meanwhile.
        val sql = if (knows) "INSERT OR IGNORE INTO taught_recipe (building_id, recipe) SELECT id, ? FROM building WHERE id = ?"
        else "DELETE FROM taught_recipe WHERE recipe = ? AND building_id = ?"
        write { change(sql, recipe, building) }
    }

    @Synchronized
    override fun loadNoSlaughter(): Set<UUID> = connection.prepareStatement("SELECT building_id FROM no_slaughter").use { statement ->
        statement.executeQuery().use { rows -> buildSet { while (rows.next()) add(UUID.fromString(rows.getString(1))) } }
    }

    @Synchronized
    override fun letSlaughter(building: UUID, on: Boolean) {
        val sql = if (on) "DELETE FROM no_slaughter WHERE building_id = ?" else "INSERT OR IGNORE INTO no_slaughter (building_id) SELECT id FROM building WHERE id = ?"
        write { change(sql, building) }
    }

    @Synchronized
    override fun loadMinimumStock(): Map<UUID, Map<String, Int>> = loadNumbers("SELECT colony_id, item, amount FROM minimum_stock ORDER BY rowid")

    @Synchronized
    override fun keepInStore(colony: UUID, item: String, number: Int) = write {
        if (number == 0) change("DELETE FROM minimum_stock WHERE colony_id = ? AND item = ?", colony, item)
        else change("INSERT INTO minimum_stock (colony_id, item, amount) VALUES (?, ?, ?) ON CONFLICT DO UPDATE SET amount = excluded.amount", colony, item, number)
        Unit
    }

    @Synchronized
    override fun loadOrders(): Map<UUID, List<PostOrder>> =
        loadRows("SELECT building_id, id, item, amount FROM postbox_order ORDER BY turn") { PostOrder(UUID.fromString(getString(2)), getString(3), getInt(4)) }
            .groupBy({ it.first }, { it.second })

    @Synchronized
    override fun add(building: UUID, order: PostOrder) = write {
        change("INSERT INTO postbox_order (id, item, amount, building_id) SELECT ?, ?, ?, id FROM building WHERE id = ?", order.id, order.item, order.left, building)
        Unit
    }

    @Synchronized
    override fun leave(order: UUID, left: Int) = write {
        if (left == 0) change("DELETE FROM postbox_order WHERE id = ?", order) else change("UPDATE postbox_order SET amount = ? WHERE id = ?", left, order)
        Unit
    }

    @Synchronized
    override fun loadBuildingSettings(): Map<UUID, Map<String, Int>> = loadNumbers("SELECT building_id, name, value FROM building_setting ORDER BY rowid")

    @Synchronized
    override fun setInBuilding(building: UUID, name: String, value: Int?) = write {
        // Only of a building that is there, as in [teach].
        if (value == null) change("DELETE FROM building_setting WHERE building_id = ? AND name = ?", building, name)
        else change(
            "INSERT INTO building_setting (name, value, building_id) SELECT ?, ?, id FROM building WHERE id = ? ON CONFLICT DO UPDATE SET value = excluded.value",
            name, value, building,
        )
        Unit
    }

    @Synchronized
    override fun loadHolds(): Map<UUID, BlockPosition> =
        loadRows("SELECT building_id, world, x, y, z FROM guard_hold") { BlockPosition(getString(2), getInt(3), getInt(4), getInt(5)) }.toMap()

    @Synchronized
    override fun hold(building: UUID, at: BlockPosition?) = write {
        if (at == null) change("DELETE FROM guard_hold WHERE building_id = ?", building)
        else change("INSERT OR REPLACE INTO guard_hold (world, x, y, z, building_id) SELECT ?, ?, ?, ?, id FROM building WHERE id = ?", at.world, at.x, at.y, at.z, building)
        Unit
    }

    @Synchronized
    override fun loadPlayerSettings(): Map<UUID, Map<String, Int>> = loadNumbers("SELECT player_uuid, name, value FROM player_setting ORDER BY rowid")

    @Synchronized
    override fun setForPlayer(player: UUID, name: String, value: Int?) = write {
        if (value == null) change("DELETE FROM player_setting WHERE player_uuid = ? AND name = ?", player, name)
        else change("INSERT INTO player_setting (player_uuid, name, value) VALUES (?, ?, ?) ON CONFLICT DO UPDATE SET value = excluded.value", player, name, value)
        Unit
    }

    @Synchronized
    override fun loadMembers(): Map<UUID, Map<UUID, Member>> =
        loadRows("SELECT colony_id, player_uuid, rank, name, told FROM colony_member ORDER BY rowid") {
            UUID.fromString(getString(2)) to Member(rankOf(getString(3)), getString(4), getInt(5) != 0)
        }.groupBy({ it.first }, { it.second }).mapValues { it.value.toMap() }

    private fun rankOf(id: String) = checkNotNull(Rank.GIVEN.find { it.id == id }) { "there is no rank \"$id\"" }

    @Synchronized
    override fun setMember(colony: UUID, player: UUID, member: Member?) = write {
        if (member == null) change("DELETE FROM colony_member WHERE colony_id = ? AND player_uuid = ?", colony, player)
        else change(
            "INSERT INTO colony_member (colony_id, player_uuid, rank, name, told) VALUES (?, ?, ?, ?, ?) " +
                "ON CONFLICT DO UPDATE SET rank = excluded.rank, name = excluded.name, told = excluded.told",
            colony, player, member.rank.id, member.name, if (member.told) 1 else 0,
        )
        Unit
    }

    @Synchronized
    override fun loadRights(): Map<UUID, Map<RightOfRank, Boolean>> = loadRows("SELECT colony_id, rank, name, allowed FROM colony_right ORDER BY rowid") {
        val name = getString(3)
        RightOfRank(rankOf(getString(2)), checkNotNull(Right.entries.find { it.id == name }) { "there is no right \"$name\"" }) to (getInt(4) != 0)
    }.groupBy({ it.first }, { it.second }).mapValues { it.value.toMap() }

    @Synchronized
    override fun setRight(colony: UUID, of: RightOfRank, allowed: Boolean?) = write {
        if (allowed == null) change("DELETE FROM colony_right WHERE colony_id = ? AND rank = ? AND name = ?", colony, of.rank.id, of.right.id)
        else change(
            "INSERT INTO colony_right (colony_id, rank, name, allowed) VALUES (?, ?, ?, ?) ON CONFLICT DO UPDATE SET allowed = excluded.allowed",
            colony, of.rank.id, of.right.id, if (allowed) 1 else 0,
        )
        Unit
    }

    /** The first column is the id to which the rest of the row belongs. */
    private fun <T> loadRows(sql: String, read: ResultSet.() -> T): List<Pair<UUID, T>> = connection.prepareStatement(sql).use { statement ->
        statement.executeQuery().use { rows -> buildList { while (rows.next()) add(UUID.fromString(rows.getString(1)) to rows.read()) } }
    }

    private fun loadNumbers(sql: String): Map<UUID, Map<String, Int>> =
        loadRows(sql) { getString(2) to getInt(3) }.groupBy({ it.first }, { it.second }).mapValues { it.value.toMap() }

    private fun loadSets(sql: String): Map<UUID, Set<String>> = connection.prepareStatement(sql).use { statement ->
        statement.executeQuery().use { rows -> buildList { while (rows.next()) add(UUID.fromString(rows.getString(1)) to rows.getString(2)) } }
    }.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }

    @Synchronized
    override fun add(colonists: List<Colonist>) = write { insert(colonists) }

    @Synchronized
    override fun add(colonist: Colonist, life: Life, skills: Skills?, waitedAt: UUID?) = write {
        insert(listOf(colonist))
        set(colonist.id, life)
        if (skills != null) set(colonist.id, skills)
        if (waitedAt != null) change("DELETE FROM building_setting WHERE building_id = ? AND name = ?", waitedAt, Settings.TRAVELER)
    }

    /** Its job, workplace and home are in the same row. */
    @Synchronized
    override fun remove(colonist: Colonist) {
        write {
            // Only of one who is there: it may come twice.
            change("INSERT OR IGNORE INTO dead_name (colony_id, name) SELECT colony_id, name FROM colonist WHERE id = ?", colonist.id)
            change("DELETE FROM skill WHERE colonist_id = ?", colonist.id)
            change("DELETE FROM colonist WHERE id = ?", colonist.id)
        }
    }

    @Synchronized
    override fun update(lives: Map<UUID, Life>) = update(lives, emptyMap())

    @Synchronized
    override fun update(lives: Map<UUID, Life>, skills: Map<UUID, Skills>) = write {
        lives.forEach(::set)
        skills.forEach(::set)
    }

    private fun set(colonist: UUID, skills: Skills) {
        val rows = connection.prepareStatement("UPDATE colonist SET gift = ?, weakness = ?, had_work = ? WHERE id = ?").use {
            it.setString(1, skills.gift.name)
            it.setString(2, skills.weakness.name)
            it.setString(3, skills.hadWork)
            it.setString(4, colonist.toString())
            it.executeUpdate()
        }
        if (rows == 0) return
        connection.prepareStatement("INSERT OR REPLACE INTO skill (colonist_id, skill, points) VALUES (?, ?, ?)").use {
            for ((skill, points) in skills.points) {
                it.setString(1, colonist.toString())
                it.setString(2, skill.name)
                it.setDouble(3, points)
                it.executeUpdate()
            }
        }
    }

    private fun set(colonist: UUID, life: Life) {
        val sql = "UPDATE colonist SET job = ?, workplace_id = ?, home_id = ?, food = ?, happiness = ?, child_since = ?, lived = ?, meals = ? WHERE id = ?"
        connection.prepareStatement(sql).use {
            it.setString(1, life.job)
            it.setString(2, life.workplace?.toString())
            it.setString(3, life.home?.toString())
            it.setDouble(4, life.food)
            it.setDouble(5, life.happiness)
            it.setObject(6, life.childSince?.toEpochMilli())
            it.setInt(7, life.lived)
            it.setString(8, life.meals.entries.joinToString(" ") { (item, at) -> "$item=$at" })
            it.setString(9, colonist.toString())
            it.executeUpdate()
        }
    }

    @Synchronized
    override fun add(building: Building) {
        val sql = "INSERT INTO building (id, colony_id, type, level, world, corner_x, corner_y, corner_z, direction, state, " +
            "created_at, style, ordered_at, replaces) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, nullif(?, ''))"
        write {
            change(
                sql, building.id, building.colony, building.type, building.level, building.corner.world, building.corner.x,
                building.corner.y, building.corner.z, building.look, building.state, building.createdAt.toEpochMilli(),
                building.style, microsOf(building.orderedAt), building.replaces ?: "",
            )
        }
    }

    @Synchronized
    override fun update(building: Building) = write {
        if (!storedAs(building).isAtPlaceOf(building)) throw PassingStorageException(IllegalStateException("the building ${building.id} has moved to another place"))
        change("UPDATE building SET state = ?, level = ?, ordered_at = ? WHERE id = ?", building.state, building.level, microsOf(building.orderedAt), building.id)
        Unit
    }

    private fun storedAs(building: Building): Building = checkNotNull(loadBuildings().find { it.id == building.id }) { "there is no such building" }

    @Synchronized
    override fun changeOver(old: Building, new: Building, at: Instant) = write {
        for (building in listOf(old, new)) {
            val stored = storedAs(building)
            if (stored.isAtPlaceOf(building) && stored.state == building.state && stored.level == building.level) continue
            throw PassingStorageException(IllegalStateException("the building ${building.id} is stored as level ${stored.level}, ${stored.state}, and not as ${building.level}, ${building.state}"))
        }
        for (building in old.changedOver(new, at).toList()) {
            val sql = "UPDATE building SET state = ?, level = ?, ordered_at = ?, style = ?, world = ?, corner_x = ?, corner_y = ?, corner_z = ?, direction = ? WHERE id = ?"
            building.run { change(sql, state, level, microsOf(orderedAt), style, corner.world, corner.x, corner.y, corner.z, look, id) }
        }
    }

    @Synchronized
    override fun remove(building: Building) {
        write {
            change("DELETE FROM taught_recipe WHERE building_id = ?", building.id)
            change("DELETE FROM no_slaughter WHERE building_id = ?", building.id)
            change("DELETE FROM postbox_order WHERE building_id = ?", building.id)
            change("DELETE FROM building_setting WHERE building_id = ?", building.id)
            change("DELETE FROM guard_hold WHERE building_id = ?", building.id)
            change("DELETE FROM building WHERE id = ?", building.id)
        }
    }

    @Synchronized
    override fun loadRoads(): StoredRoads {
        val points = HashMap<String, MutableList<RoadPoint?>>()
        connection.prepareStatement("SELECT * FROM road_point ORDER BY road_id, number").use { statement ->
            statement.executeQuery().use { rows ->
                while (rows.next()) {
                    val part = RoadPart.of(rows.getString("part"))
                    points.getOrPut(rows.getString("road_id")) { mutableListOf() } += part?.let { RoadPoint(Spot(rows.getInt("x"), rows.getInt("y"), rows.getInt("z")), it) }
                }
            }
        }
        val all = load("road") { toRoad(points[getString("id")].orEmpty()) }
        return StoredRoads(all.filterNotNull(), all.count { it == null })
    }

    /** Null: something in it is not known to this version, or is not a road. A colony must not be lost for that. */
    private fun ResultSet.toRoad(points: List<RoadPoint?>): Road? {
        val built = getString("built_kind")
        return Road(
            id = UUID.fromString(getString("id")),
            colony = UUID.fromString(getString("colony_id")),
            world = getString("world"),
            kind = RoadKind.of(getString("kind")) ?: return null,
            builtKind = built?.let { RoadKind.of(it) ?: return null },
            width = getInt("width").takeIf { it in Road.WIDTHS } ?: return null,
            state = getString("state").let { name -> RoadState.entries.find { it.name == name } } ?: return null,
            points = if (null in points) return null else points.filterNotNull().takeIf { it.areACourse() } ?: return null,
            createdAt = Instant.ofEpochMilli(getLong("created_at")),
            orderedAt = Instant.EPOCH.plus(getLong("ordered_at"), ChronoUnit.MICROS),
        )
    }

    @Synchronized
    override fun add(road: Road) = write {
        val sql = "INSERT INTO road (id, colony_id, world, kind, built_kind, width, state, created_at, ordered_at) VALUES (?, ?, ?, ?, nullif(?, ''), ?, ?, ?, ?)"
        road.run { change(sql, id, colony, world, kind.id, builtKind?.id ?: "", width, state, createdAt.toEpochMilli(), microsOf(orderedAt)) }
        road.points.forEachIndexed { number, (at, part) ->
            change("INSERT INTO road_point (road_id, number, x, y, z, part) VALUES (?, ?, ?, ?, ?, ?)", road.id, number, at.x, at.y, at.z, part.id)
        }
    }

    @Synchronized
    override fun update(road: Road) = write {
        road.run { change("UPDATE road SET kind = ?, built_kind = nullif(?, ''), state = ?, ordered_at = ? WHERE id = ?", kind.id, builtKind?.id ?: "", state, microsOf(orderedAt), id) }
        Unit
    }

    @Synchronized
    override fun remove(road: Road) = write {
        change("DELETE FROM road_point WHERE road_id = ?", road.id)
        change("DELETE FROM road WHERE id = ?", road.id)
        Unit
    }

    private fun microsOf(time: Instant) = ChronoUnit.MICROS.between(Instant.EPOCH, time)

    /** [values] are numbers, or stored as the text that they print. The answer is the number of rows. */
    private fun change(sql: String, vararg values: Any): Int = connection.prepareStatement(sql).use {
        values.forEachIndexed { i, value ->
            if (value is Number) it.setLong(i + 1, value.toLong()) else it.setString(i + 1, "$value")
        }
        it.executeUpdate()
    }

    private fun <T> write(work: () -> T): T = try {
        // Forget the pages in memory, or the check would not see what has happened to the file on the disk.
        execute("PRAGMA shrink_memory")
        transaction {
            // The same checks as at opening: the file may have been upgraded or damaged since.
            schemaVersion()
            checkIntegrity()
            work()
        }
    } catch (e: SQLiteException) {
        throw if (isPassing(e)) PassingStorageException(e) else e
    }

    @Synchronized
    override fun close() = connection.close()

    private fun insert(colony: Colony) {
        val sql = "INSERT INTO colony (id, owner_uuid, name, world, center_x, center_y, center_z, level, created_at, style) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
        connection.prepareStatement(sql).use {
            it.setString(1, colony.id.toString())
            it.setString(2, colony.owner.toString())
            it.setString(3, colony.name)
            it.setString(4, colony.centre.world)
            it.setInt(5, colony.centre.x)
            it.setInt(6, colony.centre.y)
            it.setInt(7, colony.centre.z)
            it.setInt(8, colony.level)
            it.setLong(9, colony.createdAt.toEpochMilli())
            it.setString(10, colony.style)
            it.executeUpdate()
        }
    }

    private fun insert(colonists: List<Colonist>) = colonists.forEach {
        val sql = "INSERT INTO colonist (id, colony_id, name, created_at) VALUES (?, ?, ?, ?)"
        change(sql, it.id, it.colony, it.name, it.createdAt.toEpochMilli())
    }

    private fun ResultSet.toColony() = Colony(
        id = UUID.fromString(getString("id")),
        owner = UUID.fromString(getString("owner_uuid")),
        name = getString("name"),
        centre = BlockPosition(getString("world"), getInt("center_x"), getInt("center_y"), getInt("center_z")),
        level = getLong("level").coerceIn(Claim.LEVELS.first.toLong(), Claim.LEVELS.last.toLong()).toInt(),
        createdAt = Instant.ofEpochMilli(getLong("created_at")),
        style = getString("style"),
    )

    private fun ResultSet.toBuilding() = Building(
        id = UUID.fromString(getString("id")),
        colony = UUID.fromString(getString("colony_id")),
        type = getString("type"),
        level = getInt("level"),
        corner = BlockPosition(getString("world"), getInt("corner_x"), getInt("corner_y"), getInt("corner_z")),
        look = Look.valueOf(getString("direction")),
        state = BuildingState.valueOf(getString("state")),
        createdAt = Instant.ofEpochMilli(getLong("created_at")),
        style = getString("style"),
        orderedAt = Instant.EPOCH.plus(getLong("ordered_at"), ChronoUnit.MICROS),
        replaces = getString("replaces")?.let(UUID::fromString),
    )

    private fun ResultSet.toColonist() = Colonist(
        id = UUID.fromString(getString("id")),
        colony = UUID.fromString(getString("colony_id")),
        name = getString("name"),
        createdAt = Instant.ofEpochMilli(getLong("created_at")),
    )

    private fun ResultSet.toLife() = Life(
        job = getString("job"),
        workplace = getString("workplace_id")?.let(UUID::fromString),
        home = getString("home_id")?.let(UUID::fromString),
        food = getDouble("food"),
        happiness = getDouble("happiness"),
        childSince = getLong("child_since").takeUnless { wasNull() }?.let(Instant::ofEpochMilli),
        lived = getInt("lived"),
        meals = getString("meals").split(' ').filter { it.isNotEmpty() }.associate { it.substringBefore('=') to it.substringAfter('=').toInt() },
    )

    /** All of it under the write lock, so no other process can change the file between a check and a migration. */
    private fun migrate() = transaction {
        val found = schemaVersion()
        checkIntegrity()
        for (version in found + 1..migrations.size) {
            migrations[version - 1].forEach(::execute)
            connection.prepareStatement("INSERT INTO schema_version (version, applied_at) VALUES (?, ?)").use {
                it.setInt(1, version)
                it.setLong(2, System.currentTimeMillis())
                it.executeUpdate()
            }
        }
        // Before the commit: if something cannot be read, the older schema stays.
        loadAll()
        loadBuildings()
        loadColonists()
        loadLives()
        loadSkills()
        loadHadWork()
        loadDeadNames()
        loadKeptFood()
        loadTaught()
        loadNoSlaughter()
        loadMinimumStock()
        loadOrders()
        loadBuildingSettings()
        loadHolds()
        loadPlayerSettings()
        loadMembers()
        loadRights()
        loadRoads()
    }

    /** 0 for a new file. Throws when this plugin must not write to the file. Call it before the transaction's first write. */
    private fun schemaVersion(): Int {
        // Only an empty file is new. A database without tables may be anybody's. The size on the disk counts, because
        // SQLite on Unix calls a file of one byte empty too.
        if (Files.size(file) == 0L) return 0
        if (queryInt("PRAGMA application_id") != APPLICATION_ID) {
            throw UnusableStorageException("it is not a database of this plugin")
        }
        val version = queryInt("SELECT coalesce(max(version), 0) FROM schema_version")
        if (version < 1) throw UnusableStorageException("its schema version is missing")
        if (version > migrations.size) {
            throw UnusableStorageException(
                "its schema version is $version, but this plugin knows versions up to ${migrations.size} only; update the plugin",
            )
        }
        return version
    }

    /** Reads the whole file. Belongs before the first write of a transaction: nothing may write to a damaged file. */
    private fun checkIntegrity() {
        val damage = queryString("PRAGMA integrity_check")
        if (damage != "ok") throw UnusableStorageException("it is damaged: $damage")
    }

    private fun queryInt(sql: String): Int = queryString(sql).toInt()

    private fun queryString(sql: String): String = connection.prepareStatement(sql).use { statement ->
        statement.executeQuery().use { rows ->
            rows.next()
            rows.getString(1)
        }
    }

    private fun execute(sql: String) = runSql(connection, sql)

    /**
     * IMMEDIATE takes the write lock before [work] reads, so nobody can write between its check and its change.
     * Written as SQL because the driver's own commit() also begins the next transaction, and can so fail after a
     * successful commit.
     *
     * A failure of [work] or of the commit is thrown as it is only if no transaction is open any more. Otherwise it comes
     * wrapped, so that it does not count as passing: the connection must not be used for another write.
     */
    private fun <T> transaction(work: () -> T): T {
        execute("BEGIN IMMEDIATE")
        try {
            val result = work()
            execute("COMMIT")
            return result
        } catch (e: Throwable) {
            try {
                execute("ROLLBACK")
            } catch (rollback: Exception) {
                e.addSuppressed(rollback)
                // Normal after a full disk: SQLite has already rolled back by itself.
                if (!noTransactionIsOpen()) throw IllegalStateException("${e.message}; the rollback failed too", e)
            }
            throw e
        }
    }

    /** The driver does not tell, but SQLite refuses to begin a transaction inside another one. False if in doubt. */
    private fun noTransactionIsOpen(): Boolean = try {
        execute("BEGIN")
        execute("ROLLBACK")
        true
    } catch (_: Exception) {
        false
    }

    private companion object {
        /** How long to wait for another process that is using the file. Shorter than the wait at server stop. */
        const val BUSY_TIMEOUT_MILLIS = 3000
    }
}
