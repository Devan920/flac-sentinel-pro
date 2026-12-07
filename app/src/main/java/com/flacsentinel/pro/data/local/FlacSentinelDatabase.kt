package com.flacsentinel.pro.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL

@Database(
    entities = [
        TrackEntity::class,
        ScanRootEntity::class,
        CueSheetEntity::class,
        EnrichmentQueueEntity::class,
        RemoteServerEntity::class,
        PlaylistEntity::class,
        PlaylistTrackEntity::class
    ],
    version = 2,
    exportSchema = true
)
abstract class FlacSentinelDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao
    abstract fun cueSheetDao(): CueSheetDao
    abstract fun enrichmentQueueDao(): EnrichmentQueueDao
    abstract fun remoteServerDao(): RemoteServerDao
    abstract fun playlistDao(): PlaylistDao

    companion object {
        private const val DB_NAME = "flac_sentinel_pro.db"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE tracks ADD COLUMN codec TEXT NOT NULL DEFAULT ''")
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS playlists (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        created_at_ms INTEGER NOT NULL,
                        updated_at_ms INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_playlists_updated_at_ms ON playlists (updated_at_ms)"
                )
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS playlist_tracks (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        playlist_id INTEGER NOT NULL,
                        track_id INTEGER NOT NULL,
                        position INTEGER NOT NULL,
                        added_at_ms INTEGER NOT NULL,
                        FOREIGN KEY(playlist_id) REFERENCES playlists(id) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(track_id) REFERENCES tracks(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_playlist_tracks_playlist_id_position ON playlist_tracks (playlist_id, position)"
                )
                connection.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_playlist_tracks_track_id ON playlist_tracks (track_id)"
                )
                // Drop old v1 FTS5 table/triggers so ensureFts5Objects rebuilds with album_artist + codec
                connection.execSQL("DROP TRIGGER IF EXISTS tracks_fts_ai")
                connection.execSQL("DROP TRIGGER IF EXISTS tracks_fts_ad")
                connection.execSQL("DROP TRIGGER IF EXISTS tracks_fts_au")
                connection.execSQL("DROP TABLE IF EXISTS tracks_fts")
            }
        }

        fun create(context: Context): FlacSentinelDatabase {
            return Room.databaseBuilder<FlacSentinelDatabase>(
                context = context.applicationContext,
                name = DB_NAME
            )
                .setDriver(BundledSQLiteDriver())
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(MIGRATION_1_2)
                .addCallback(Fts5SchemaCallback)
                .build()
        }

        private object Fts5SchemaCallback : Callback() {
            override fun onCreate(connection: SQLiteConnection) {
                super.onCreate(connection)
                ensureFts5Objects(connection, forceRebuildIfCreated = false)
            }

            override fun onOpen(connection: SQLiteConnection) {
                super.onOpen(connection)
                connection.execSQL("PRAGMA busy_timeout = 5000;")
                connection.execSQL("PRAGMA synchronous = NORMAL;")
                ensureFts5Objects(connection, forceRebuildIfCreated = true)
            }

            private fun ensureFts5Objects(connection: SQLiteConnection, forceRebuildIfCreated: Boolean) {
                var existed = true
                connection.prepare("SELECT 1 FROM sqlite_master WHERE type='table' AND name='tracks_fts' LIMIT 1").use { stmt ->
                    existed = stmt.step()
                }
                connection.execSQL(
                    """
                    CREATE VIRTUAL TABLE IF NOT EXISTS tracks_fts USING fts5(
                        title,
                        artist,
                        album,
                        album_artist,
                        genre,
                        catalog_number,
                        label,
                        codec,
                        file_name,
                        content='tracks',
                        content_rowid='id',
                        tokenize='unicode61 remove_diacritics 2'
                    );
                    """.trimIndent()
                )
                connection.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS tracks_fts_ai AFTER INSERT ON tracks BEGIN
                        INSERT INTO tracks_fts(rowid, title, artist, album, album_artist, genre, catalog_number, label, codec, file_name)
                        VALUES (new.id, new.title, new.artist, new.album, new.album_artist, new.genre, new.catalog_number, new.label, new.codec, new.file_name);
                    END;
                    """.trimIndent()
                )
                connection.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS tracks_fts_ad AFTER DELETE ON tracks BEGIN
                        INSERT INTO tracks_fts(tracks_fts, rowid, title, artist, album, album_artist, genre, catalog_number, label, codec, file_name)
                        VALUES ('delete', old.id, old.title, old.artist, old.album, old.album_artist, old.genre, old.catalog_number, old.label, old.codec, old.file_name);
                    END;
                    """.trimIndent()
                )
                connection.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS tracks_fts_au AFTER UPDATE ON tracks BEGIN
                        INSERT INTO tracks_fts(tracks_fts, rowid, title, artist, album, album_artist, genre, catalog_number, label, codec, file_name)
                        VALUES ('delete', old.id, old.title, old.artist, old.album, old.album_artist, old.genre, old.catalog_number, old.label, old.codec, old.file_name);
                        INSERT INTO tracks_fts(rowid, title, artist, album, album_artist, genre, catalog_number, label, codec, file_name)
                        VALUES (new.id, new.title, new.artist, new.album, new.album_artist, new.genre, new.catalog_number, new.label, new.codec, new.file_name);
                    END;
                    """.trimIndent()
                )
                if (!existed && forceRebuildIfCreated) {
                    connection.execSQL("INSERT INTO tracks_fts(tracks_fts) VALUES('rebuild');")
                }
            }
        }
    }
}
