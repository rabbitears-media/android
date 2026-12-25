package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection

/**
 * Skip Intro and Skip Credits in a snapshot of a server older than 0.60.0, which ships neither
 * media_segment nor account's intro_skip and credits_skip: an empty table and null columns, which
 * read as no segments and the button mode, so the replica holds every name the kit reads. For a
 * snapshot being adopted, before [ReplicaPeople] makes account a view of its columns.
 */
internal object ReplicaSegments {
    private val MODES = listOf("intro_skip", "credits_skip")

    fun install(db: SQLiteConnection) {
        val tables =
            db.rows("SELECT name FROM main.sqlite_schema WHERE type = 'table'") { it.getText(0) }
                .toSet()
        if ("media_segment" !in tables)
            db.execute(
                "CREATE TABLE media_segment (id BLOB, media_file_id BLOB, kind TEXT, " +
                    "start_ms INTEGER, end_ms INTEGER, source TEXT, PRIMARY KEY (id))",
            )
        if ("account" !in tables) return
        val columns =
            db.rows("SELECT name FROM pragma_table_info('account', 'main')") { it.getText(0) }
        for (column in MODES - columns.toSet()) db.execute(
            "ALTER TABLE account ADD COLUMN $column TEXT",
        )
    }
}
