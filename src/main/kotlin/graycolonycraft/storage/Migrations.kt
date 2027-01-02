package graycolonycraft.storage

/** Marks a SQLite file as ours, in the header field that SQLite keeps for this: "GCCr" in ASCII. Never change it. */
internal const val APPLICATION_ID = 0x47434372

/**
 * The steps that build the schema; the first one makes version 1. Each step is a list of SQL statements. All steps
 * that a file still needs run in one transaction. Only ever add a step at the end: a step that has been released is never changed.
 */
internal val MIGRATIONS: List<List<String>> = listOf(
    listOf(
        "PRAGMA application_id = $APPLICATION_ID",
        "CREATE TABLE schema_version (version INTEGER PRIMARY KEY, applied_at INTEGER NOT NULL) STRICT",
        """
        CREATE TABLE colony (
            id         TEXT    NOT NULL PRIMARY KEY,
            owner_uuid TEXT    NOT NULL UNIQUE,
            name       TEXT    NOT NULL COLLATE NOCASE UNIQUE,
            world      TEXT    NOT NULL,
            center_x   INTEGER NOT NULL,
            center_y   INTEGER NOT NULL,
            center_z   INTEGER NOT NULL,
            level      INTEGER NOT NULL,
            created_at INTEGER NOT NULL
        ) STRICT
        """,
    ),
    listOf(
        // The corner is where the first cell of the blueprint is, the direction the way that leads into the building.
        """
        CREATE TABLE building (
            id         TEXT    NOT NULL PRIMARY KEY,
            colony_id  TEXT    NOT NULL REFERENCES colony (id),
            type       TEXT    NOT NULL,
            level      INTEGER NOT NULL,
            world      TEXT    NOT NULL,
            corner_x   INTEGER NOT NULL,
            corner_y   INTEGER NOT NULL,
            corner_z   INTEGER NOT NULL,
            direction  TEXT    NOT NULL,
            state      TEXT    NOT NULL,
            created_at INTEGER NOT NULL
        ) STRICT
        """,
    ),
    listOf(
        """
        CREATE TABLE colonist (
            id         TEXT    NOT NULL PRIMARY KEY,
            colony_id  TEXT    NOT NULL REFERENCES colony (id),
            name       TEXT    NOT NULL,
            created_at INTEGER NOT NULL,
            UNIQUE (colony_id, name)
        ) STRICT
        """,
    ),
    // Who has which job is seen to at the start, see ColonyService. The two buildings are no REFERENCES: a colonist may be stored before
    // it is known that a building could not be, and that must not make the file unusable.
    listOf(
        "ALTER TABLE colonist ADD COLUMN job TEXT",
        "ALTER TABLE colonist ADD COLUMN workplace_id TEXT",
        "ALTER TABLE colonist ADD COLUMN home_id TEXT",
        "ALTER TABLE colonist ADD COLUMN food REAL NOT NULL DEFAULT 20",
        "ALTER TABLE colonist ADD COLUMN happiness REAL NOT NULL DEFAULT 5",
        "ALTER TABLE colonist ADD COLUMN child_since INTEGER",
        "ALTER TABLE building ADD COLUMN style TEXT NOT NULL DEFAULT 'standard'",
    ),
    // The style of a colony is the one that its owner is offered first. The names are of colonists who have died, so that no new one gets them.
    listOf(
        "ALTER TABLE colony ADD COLUMN style TEXT NOT NULL DEFAULT 'standard'",
        """
        CREATE TABLE dead_name (
            colony_id TEXT NOT NULL REFERENCES colony (id),
            name      TEXT NOT NULL,
            PRIMARY KEY (colony_id, name)
        ) STRICT
        """,
    ),
    // From here on an ordinary farm is larger. Those that were ordered before keep their ground under this name, see Styles.SMALL.
    listOf("UPDATE building SET style = 'small' WHERE type = 'farm'"),
    // The minutes that somebody has lived through, and for each food at which of them it was eaten the last time, as in "bread=12 carrot=30".
    listOf(
        "ALTER TABLE colonist ADD COLUMN lived INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE colonist ADD COLUMN meals TEXT NOT NULL DEFAULT ''",
        """
        CREATE TABLE kept_food (
            colony_id TEXT NOT NULL REFERENCES colony (id),
            item      TEXT NOT NULL,
            PRIMARY KEY (colony_id, item)
        ) STRICT
        """,
    ),
    // From here on a building may be UNDER_REPAIR, which an older version cannot read. What its owner has taught the workers of a building, by the
    // keys of the recipes; the order is that of the rows. No REFERENCES, as with the workplaces: the building may be gone by then.
    listOf(
        """
        CREATE TABLE taught_recipe (
            building_id TEXT NOT NULL,
            recipe      TEXT NOT NULL,
            PRIMARY KEY (building_id, recipe)
        ) STRICT
        """,
        // In microseconds: when the builder's work there was ordered, and by that it goes from here on. Until now it went by the day on which a building
        // was placed, and to the Builder's Hut first. What is open at this moment keeps that order. No two get the same time, also when they were placed
        // at the same: each is a millisecond after the one before, so there is room for a repair between them.
        "ALTER TABLE building ADD COLUMN ordered_at INTEGER NOT NULL DEFAULT 0",
        """
        UPDATE building SET ordered_at = 1000 * turn.n FROM (
            SELECT id, row_number() OVER (ORDER BY type = 'builders_hut' AND state <> 'FINISHED' DESC, created_at, id) AS n FROM building
        ) AS turn WHERE turn.id = building.id
        """,
    ),
    // The animal huts in which the owner has switched off that anything is slaughtered. A hut without a row is on, also one from before.
    // No REFERENCES, as with what is taught.
    listOf("CREATE TABLE no_slaughter (building_id TEXT NOT NULL PRIMARY KEY) STRICT"),
    // What everybody can. Who has no gift has not begun yet: it gets its skills when the colonies are loaded. Who had work before this step gets
    // better ones then, and had_work, the id of its workplace or of its job, stays there until its tool has been looked at. No REFERENCES, as with
    // the workplaces; what is written goes to who is there only.
    listOf(
        """
        CREATE TABLE skill (
            colonist_id TEXT NOT NULL,
            skill       TEXT NOT NULL,
            points      REAL NOT NULL,
            PRIMARY KEY (colonist_id, skill)
        ) STRICT
        """,
        "ALTER TABLE colonist ADD COLUMN gift TEXT",
        "ALTER TABLE colonist ADD COLUMN weakness TEXT",
        "ALTER TABLE colonist ADD COLUMN had_work TEXT",
        "UPDATE colonist SET had_work = coalesce(workplace_id, job) WHERE job IS NOT NULL AND child_since IS NULL",
    ),
    // From here on a building can move: a second row stands for its other place and has the id of the building here, see Building.replaces. It may be
    // TAKEN_DOWN, which an older version cannot read.
    listOf("ALTER TABLE building ADD COLUMN replaces TEXT"),
    // What an owner sets. Items and names are plain text here: one that this version does not know stays as it is. What belongs to a building has no
    // REFERENCES, as with what is taught, and goes by the id of the building, so it stays when the building moves.
    listOf(
        // So many of each item a colony is to have in store. The order is that of the rows.
        """
        CREATE TABLE minimum_stock (
            colony_id TEXT    NOT NULL REFERENCES colony (id) ON DELETE CASCADE,
            item      TEXT    NOT NULL,
            amount    INTEGER NOT NULL,
            PRIMARY KEY (colony_id, item)
        ) STRICT
        """,
        // What is still to be brought to a building. The oldest order has the lowest turn.
        """
        CREATE TABLE postbox_order (
            turn        INTEGER PRIMARY KEY,
            id          TEXT    NOT NULL UNIQUE,
            building_id TEXT    NOT NULL,
            item        TEXT    NOT NULL,
            amount      INTEGER NOT NULL
        ) STRICT
        """,
        // Without a row it is as the plugin has it at first. A switch is 0 or 1.
        """
        CREATE TABLE building_setting (
            building_id TEXT    NOT NULL,
            name        TEXT    NOT NULL,
            value       INTEGER NOT NULL,
            PRIMARY KEY (building_id, name)
        ) STRICT
        """,
        // Where the guards of a tower stand. A tower without a row patrols.
        """
        CREATE TABLE guard_hold (
            building_id TEXT    NOT NULL PRIMARY KEY,
            world       TEXT    NOT NULL,
            x           INTEGER NOT NULL,
            y           INTEGER NOT NULL,
            z           INTEGER NOT NULL
        ) STRICT
        """,
        // As building_setting. A player needs no colony for it.
        """
        CREATE TABLE player_setting (
            player_uuid TEXT    NOT NULL,
            name        TEXT    NOT NULL,
            value       INTEGER NOT NULL,
            PRIMARY KEY (player_uuid, name)
        ) STRICT
        """,
    ),
    // Who may do what in a colony, the roads, and the land that towers have won.
    listOf(
        // Players by their ids; the name is only to show. Who is not in it is neutral. One who is neutral here has lost his rank and was not told yet.
        """
        CREATE TABLE colony_member (
            colony_id   TEXT    NOT NULL REFERENCES colony (id) ON DELETE CASCADE,
            player_uuid TEXT    NOT NULL,
            rank        TEXT    NOT NULL,
            name        TEXT    NOT NULL,
            told        INTEGER NOT NULL,
            PRIMARY KEY (colony_id, player_uuid)
        ) STRICT
        """,
        // Only what the owner has switched: without a row it is as the plugin has it at first. allowed is 0 or 1.
        """
        CREATE TABLE colony_right (
            colony_id TEXT    NOT NULL REFERENCES colony (id) ON DELETE CASCADE,
            rank      TEXT    NOT NULL,
            name      TEXT    NOT NULL,
            allowed   INTEGER NOT NULL,
            PRIMARY KEY (colony_id, rank, name)
        ) STRICT
        """,
        // A road is no building: it has no level, no worker and no block to click. kind is what it is made of, and built_kind what lies there from before, when
        // a better one was ordered over it. ordered_at is as that of a building, in microseconds.
        """
        CREATE TABLE road (
            id         TEXT    NOT NULL PRIMARY KEY,
            colony_id  TEXT    NOT NULL REFERENCES colony (id) ON DELETE CASCADE,
            world      TEXT    NOT NULL,
            kind       TEXT    NOT NULL,
            built_kind TEXT,
            width      INTEGER NOT NULL,
            state      TEXT    NOT NULL,
            created_at INTEGER NOT NULL,
            ordered_at INTEGER
        ) STRICT
        """,
        // The course of a road in this order: its start, each bend, each change of the slope, each end of a bridge, and its end. part says what lies from a point to the
        // next one, 'way' or 'bridge'. After them come the torches beside it, with the part 'torch': those are no points of the course.
        """
        CREATE TABLE road_point (
            road_id TEXT    NOT NULL REFERENCES road (id) ON DELETE CASCADE,
            number  INTEGER NOT NULL,
            x       INTEGER NOT NULL,
            y       INTEGER NOT NULL,
            z       INTEGER NOT NULL,
            part    TEXT    NOT NULL,
            PRIMARY KEY (road_id, number)
        ) STRICT
        """,
        // The chunks that the towers of a colony have added to its land, outside of the square. They stay when the tower goes. The square may have grown over one since.
        """
        CREATE TABLE won_land (
            colony_id TEXT    NOT NULL REFERENCES colony (id) ON DELETE CASCADE,
            chunk_x   INTEGER NOT NULL,
            chunk_z   INTEGER NOT NULL,
            PRIMARY KEY (colony_id, chunk_x, chunk_z)
        ) STRICT
        """,
    ),
)
