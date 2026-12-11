package com.wisetv.mobile.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        PlaylistEntity::class,
        ChannelEntity::class,
        GroupEntity::class,
        ProgramEntity::class,
        VodEntity::class,
        SeriesEntity::class,
        FavoriteEntity::class,
        ProgressEntity::class,
    ],
    version = 2,
    // Each version's layout is saved in app/schemas (CI fails if it isn't committed).
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun playlists(): PlaylistDao
    abstract fun channels(): ChannelDao
    abstract fun groups(): GroupDao
    abstract fun programs(): ProgramDao
    abstract fun vod(): VodDao
    abstract fun series(): SeriesDao
    abstract fun favorites(): FavoriteDao
    abstract fun progress(): ProgressDao

    companion object {
        /**
         * How to bring an older database up to date. WiseTV updates itself, so the user's playlists,
         * favorites and progress must survive every layout change:
         *
         * 1. Change the entities and raise `version` above.
         * 2. Add a Migration(old, new) here that converts the existing tables (ALTER TABLE ... ADD COLUMN etc).
         * 3. Commit the new app/schemas/.../<version>.json that the build writes.
         *
         * There is deliberately no destructive fallback: a missing migration makes the app fail loudly in
         * the emulator test instead of quietly erasing everyone's data. DatabaseSchemaTest checks step 2.
         */
        val MIGRATIONS: Array<Migration> = arrayOf(
            // 1 -> 2: catch-up (days of past programs per channel, the provider's time zone).
            object : Migration(1, 2) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE channels ADD COLUMN archiveDays INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("ALTER TABLE playlists ADD COLUMN serverTimezone TEXT NOT NULL DEFAULT ''")
                }
            },
        )

        fun build(ctx: Context): AppDatabase =
            Room.databaseBuilder(ctx, AppDatabase::class.java, "wisetv.db")
                .addMigrations(*MIGRATIONS)
                .build()
    }
}
