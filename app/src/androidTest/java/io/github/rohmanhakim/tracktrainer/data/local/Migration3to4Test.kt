package io.github.rohmanhakim.tracktrainer.data.local

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Migration 3→4: `loop_points` + `presets` are added; the pre-existing `tracks` rows must
 * survive. Builds a real file-backed v3 database (DDL mirrors the exported 3.json), then lets
 * Room open it through 3→4→5 and validate the result against the current v5 schema — the same
 * path an install-over-old-build takes on the device. A broken 3→4 surfaces here as a schema
 * validation error (v5 builds on v4's tables) or a missing-table failure on the queries below.
 *
 * Rewritten from the earlier `MigrationTestHelper` version, which targeted a Room API that no
 * longer compiles (constructor/`runMigrationsAndValidate` signature changes). This uses the
 * same raw-DDL + `Room.databaseBuilder` pattern as the unit `AppDatabaseMigration45Test`.
 */
@RunWith(AndroidJUnit4::class)
class Migration3to4Test {
    private lateinit var dbFile: File

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        dbFile = context.getDatabasePath(DB_NAME)
        dbFile.parentFile?.mkdirs()
        dbFile.delete()
        val raw = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        V3_DDL.forEach { raw.execSQL(it) }
        raw.execSQL(
            "INSERT INTO tracks (id, sourceType, sourceRef, title, durationMs, offline, pinned, needsRefresh, cacheBytes) " +
                "VALUES (1, 'LOCAL', 'local-ref', 'Track One', 120000, 0, 0, 0, 0)"
        )
        raw.version = 3
        raw.close()
    }

    @After
    fun tearDown() {
        dbFile.delete()
    }

    @Test
    fun migrateFrom3To4PreservesTracksAndAddsTables() {
        val database = Room.databaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            AppDatabase::class.java,
            dbFile.path,
        )
            .addMigrations(AppDatabase.MIGRATION_3_4, AppDatabase.MIGRATION_4_5)
            .build()
        try {
            // Opening + querying runs the migration and validates the schema (throws on mismatch).
            val cursor = database.query(SimpleSQLiteQuery("SELECT title FROM tracks WHERE id = 1"))
            assertTrue("track row should survive migration", cursor.moveToFirst())
            assertEquals("Track One", cursor.getString(0))
            cursor.close()

            // The new Phase 3 tables exist (querying a missing table throws).
            database.query(SimpleSQLiteQuery("SELECT * FROM loop_points LIMIT 0")).close()
            database.query(SimpleSQLiteQuery("SELECT * FROM presets LIMIT 0")).close()
        } finally {
            database.close()
        }
    }

    companion object {
        private const val DB_NAME = "track-trainer.db"

        /** v3 schema: `tracks` only — `loop_points`/`presets` are added by the 3→4 migration. */
        private val V3_DDL = listOf(
            "CREATE TABLE IF NOT EXISTS `tracks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`sourceType` TEXT NOT NULL, `sourceRef` TEXT NOT NULL, `streamUrl` TEXT, `title` TEXT NOT NULL, " +
                "`youtubeId` TEXT, `itag` TEXT, `durationMs` INTEGER NOT NULL, `thumbnailPath` TEXT, " +
                "`offline` INTEGER NOT NULL, `pinned` INTEGER NOT NULL, `needsRefresh` INTEGER NOT NULL, " +
                "`cacheBytes` INTEGER NOT NULL, `lastPlayedAt` INTEGER)",
        )
    }
}
