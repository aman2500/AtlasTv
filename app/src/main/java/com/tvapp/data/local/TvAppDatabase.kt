package com.tvapp.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ProfileEntity::class,
        CategoryEntity::class,
        ChannelEntity::class,
        ChannelFtsEntity::class,
        MediaItemEntity::class,
        MediaItemFtsEntity::class,
        EpgProgramEntity::class,
        PinCollectionEntity::class,
        PinnedItemEntity::class,
        WatchProgressEntity::class,
        RecentSearchEntity::class,
        MediaEnrichmentEntity::class
    ],
    version = 5,
    exportSchema = true
)
abstract class TvAppDatabase : RoomDatabase() {
    abstract fun profileDao(): ProfileDao
    abstract fun categoryDao(): CategoryDao
    abstract fun channelDao(): ChannelDao
    abstract fun mediaItemDao(): MediaItemDao
    abstract fun epgDao(): EpgDao
    abstract fun pinDao(): PinDao
    abstract fun watchProgressDao(): WatchProgressDao
    abstract fun recentSearchDao(): RecentSearchDao
    abstract fun mediaEnrichmentDao(): MediaEnrichmentDao

    companion object {
        @Volatile
        private var INSTANCE: TvAppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE media_items ADD COLUMN director TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE media_items ADD COLUMN actors TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE media_items ADD COLUMN country TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE media_items ADD COLUMN originalName TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `media_enrichment` (
                        `cacheKey` TEXT NOT NULL,
                        `tmdbId` INTEGER NOT NULL,
                        `mediaType` TEXT NOT NULL,
                        `primaryPlatform` TEXT NOT NULL,
                        `allPlatformsCsv` TEXT NOT NULL,
                        `originalNetwork` TEXT NOT NULL,
                        `tmdbRating` TEXT NOT NULL,
                        `overview` TEXT NOT NULL,
                        `posterPath` TEXT NOT NULL,
                        `updatedAtEpoch` INTEGER NOT NULL,
                        PRIMARY KEY(`cacheKey`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_media_enrichment_primaryPlatform` ON `media_enrichment` (`primaryPlatform`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_media_enrichment_updatedAtEpoch` ON `media_enrichment` (`updatedAtEpoch`)"
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE media_items ADD COLUMN portalIndex INTEGER NOT NULL DEFAULT 2147483647")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE media_enrichment ADD COLUMN genresCsv TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE media_enrichment ADD COLUMN keywordsCsv TEXT NOT NULL DEFAULT ''")
            }
        }

        fun getInstance(context: Context): TvAppDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    TvAppDatabase::class.java,
                    "tvapp.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                    .addCallback(object : RoomDatabase.Callback() {
                        override fun onOpen(db: SupportSQLiteDatabase) {
                            super.onOpen(db)
                            // Ensure SQLite BEFORE DELETE triggers fire on INSERT OR REPLACE (keeps FTS4 in sync)
                            db.execSQL("PRAGMA recursive_triggers = ON")
                        }
                    })
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
