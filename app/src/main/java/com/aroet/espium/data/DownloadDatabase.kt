package com.aroet.espium.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {
    @Query("SELECT * FROM download_tasks WHERE status != 'COMPLETED' ORDER BY downloadedAt DESC")
    fun observeActiveDownloads(): Flow<List<DownloadEntry>>

    @Query("SELECT * FROM download_tasks ORDER BY downloadedAt DESC")
    fun observeAllDownloads(): Flow<List<DownloadEntry>>

    @Query("SELECT * FROM download_tasks ORDER BY downloadedAt DESC")
    suspend fun getAllDownloadTasks(): List<DownloadEntry>

    @Query("SELECT * FROM download_tasks WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DownloadEntry?

    @Upsert
    suspend fun upsert(entry: DownloadEntry)

    @Query("DELETE FROM download_tasks WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("UPDATE download_tasks SET status = 'PAUSED', errorMessage = '' WHERE status IN ('DOWNLOADING', 'QUEUED', 'CONNECTING', 'WAITING_FOR_SEGMENTS', 'RECORDING', 'RECONNECTING', 'FINALIZING', 'CONVERTING_AUDIO')")
    suspend fun markInterruptedAsPaused()
}

@Dao
interface TorrentDownloadDao {
    @Query("SELECT * FROM torrent_downloads ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<TorrentDownloadEntry>>

    @Query("SELECT * FROM torrent_downloads ORDER BY createdAt DESC")
    suspend fun getAll(): List<TorrentDownloadEntry>

    @Query("SELECT * FROM torrent_downloads WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): TorrentDownloadEntry?

    @Upsert
    suspend fun upsert(entry: TorrentDownloadEntry)

    @Query("DELETE FROM torrent_downloads WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Database(entities = [DownloadEntry::class, TorrentDownloadEntry::class], version = 9, exportSchema = false)
abstract class DownloadDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao
    abstract fun torrentDownloadDao(): TorrentDownloadDao

    companion object {
        @Volatile private var instance: DownloadDatabase? = null

        fun get(context: Context): DownloadDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                DownloadDatabase::class.java,
                "espium-downloads.db",
            ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9).build().also { instance = it }
        }

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN privateMode INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN useGeckoForResume INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN segmentCount INTEGER NOT NULL DEFAULT 1")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `torrent_downloads` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `sourceUri` TEXT NOT NULL,
                        `sourceType` TEXT NOT NULL,
                        `torrentFilePath` TEXT NOT NULL,
                        `saveDirectory` TEXT NOT NULL,
                        `infoHash` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `totalBytes` INTEGER NOT NULL,
                        `downloadedBytes` INTEGER NOT NULL,
                        `uploadedBytes` INTEGER NOT NULL,
                        `downloadRate` INTEGER NOT NULL,
                        `uploadRate` INTEGER NOT NULL,
                        `seeds` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `errorMessage` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )""".trimIndent(),
                )
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN progressPercent INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE torrent_downloads ADD COLUMN peers INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE torrent_downloads ADD COLUMN filesJson TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE torrent_downloads ADD COLUMN trackersJson TEXT NOT NULL DEFAULT '[]'")
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN requestReferer TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN requestHeadersJson TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN audioConversionBitrateKbps INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE torrent_downloads ADD COLUMN peersJson TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE torrent_downloads ADD COLUMN downloadLimitKbps INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE torrent_downloads ADD COLUMN uploadLimitKbps INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE torrent_downloads ADD COLUMN sequentialDownload INTEGER NOT NULL DEFAULT 0")
            }
        }
    }
}
