package com.flacsentinel.pro.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL

@Database(
    entities = [
        TrackEntity::class,
        ScanRootEntity::class,
        CueSheetEntity::class,
        EnrichmentQueueEntity::class,
        RemoteServerEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class FlacSentinelDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao
    abstract fun cueSheetDao(): CueSheetDao
    abstract fun enrichmentQueueDao(): EnrichmentQueueDao
    abstract fun remoteServerDao(): RemoteServerDao

    companion object {
        private const val DB_NAME = "flac_sentinel_pro.db"

        fun create(context: Context): FlacSentinelDatabase {
            return Room.databaseBuilder<FlacSentinelDatabase>(
                context = context.applicationContext,
                name = DB_NAME
            )
                .setDriver(BundledSQLiteDriver())
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addCallback(Fts5SchemaCallback)
                .build()
        }

        private object Fts5SchemaCallback : Callback() {
            override fun onCreate(connection: SQLiteConnection) {
                super.onCreate(connection)
                ensureFts5Objects(connection)
            }

            override fun onOpen(connection: SQLiteConnection) {
                super.onOpen(connection)
                connection.execSQL("PRAGMA busy_timeout = 5000;")
                connection.execSQL("PRAGMA synchronous = NORMAL;")
                ensureFts5Objects(connection)
            }

            private fun ensureFts5Objects(connection: SQLiteConnection) {
                connection.execSQL(
                    """
                    CREATE VIRTUAL TABLE IF NOT EXISTS tracks_fts USING fts5(
                        title,
                        artist,
                        album,
                        genre,
                        catalog_number,
                        label,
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
                        INSERT INTO tracks_fts(rowid, title, artist, album, genre, catalog_number, label, file_name)
                        VALUES (new.id, new.title, new.artist, new.album, new.genre, new.catalog_number, new.label, new.file_name);
                    END;
                    """.trimIndent()
                )
                connection.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS tracks_fts_ad AFTER DELETE ON tracks BEGIN
                        INSERT INTO tracks_fts(tracks_fts, rowid, title, artist, album, genre, catalog_number, label, file_name)
                        VALUES ('delete', old.id, old.title, old.artist, old.album, old.genre, old.catalog_number, old.label, old.file_name);
                    END;
                    """.trimIndent()
                )
                connection.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS tracks_fts_au AFTER UPDATE ON tracks BEGIN
                        INSERT INTO tracks_fts(tracks_fts, rowid, title, artist, album, genre, catalog_number, label, file_name)
                        VALUES ('delete', old.id, old.title, old.artist, old.album, old.genre, old.catalog_number, old.label, old.file_name);
                        INSERT INTO tracks_fts(rowid, title, artist, album, genre, catalog_number, label, file_name)
                        VALUES (new.id, new.title, new.artist, new.album, new.genre, new.catalog_number, new.label, new.file_name);
                    END;
                    """.trimIndent()
                )
            }
        }
    }
}
