package com.wisetv.mobile.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration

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
    version = 1,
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
        val MIGRATIONS: Array<Migration> = arrayOf()

        fun build(ctx: Context): AppDatabase =
            Room.databaseBuilder(ctx, AppDatabase::class.java, "wisetv.db")
                .addMigrations(*MIGRATIONS)
                .build()
    }
}
