package com.wisetv.mobile

import com.wisetv.mobile.data.db.AppDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards against an update erasing people's data: every database version must have its layout saved,
 * and every step up from an older version must have a migration.
 */
class DatabaseSchemaTest {
    private val dir = File("schemas/${AppDatabase::class.java.name}")

    private fun versions(): List<Int> =
        dir.listFiles().orEmpty().mapNotNull { it.name.removeSuffix(".json").toIntOrNull() }.sorted()

    @Test
    fun everyVersionHasItsLayoutSaved() {
        val v = versions()
        assertTrue("No saved layouts in $dir", v.isNotEmpty())
        assertEquals("Saved layouts should run 1..${v.last()} with no gaps", (1..v.last()).toList(), v)
    }

    @Test
    fun everyVersionStepHasAMigration() {
        val steps = AppDatabase.MIGRATIONS.map { it.startVersion to it.endVersion }.toSet()
        for (v in 2..(versions().lastOrNull() ?: 1)) {
            assertTrue("Missing Migration(${v - 1}, $v) in AppDatabase.MIGRATIONS", (v - 1 to v) in steps)
        }
    }
}
