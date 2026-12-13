package com.cradleplatform.neptune.database

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ReadingLastServerUpdateMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        CradleDatabase::class.java.canonicalName,
        FrameworkSQLiteOpenHelperFactory()
    )

    @Test
    fun migrate10To11CopiesLastEditedForUploadedReadingsOnly() {
        val oldDatabase = helper.createDatabase(DATABASE, 10)
        insertPatient(oldDatabase)
        insertReading(oldDatabase, id = "uploaded", isUploaded = true, lastEdited = 1000L)
        insertReading(oldDatabase, id = "not-uploaded", isUploaded = false, lastEdited = 2000L)
        oldDatabase.close()

        val migrated = helper.runMigrationsAndValidate(DATABASE, 11, true, *Migrations.ALL_MIGRATIONS)

        assertEquals(1000L, lastServerUpdateOf(migrated, "uploaded"))
        assertEquals(null, lastServerUpdateOf(migrated, "not-uploaded"))
        migrated.close()
    }

    private fun insertPatient(database: SupportSQLiteDatabase) {
        val values = ContentValues().apply {
            put("id", PATIENT_ID)
            put("name", "Patient")
            put("sex", "FEMALE")
            put("isPregnant", 0)
            put("drugHistory", "")
            put("medicalHistory", "")
            put("allergy", "")
            put("isArchived", 0)
        }
        database.insert("Patient", SQLiteDatabase.CONFLICT_ABORT, values)
    }

    private fun insertReading(
        database: SupportSQLiteDatabase,
        id: String,
        isUploaded: Boolean,
        lastEdited: Long
    ) {
        val values = ContentValues().apply {
            put("id", id)
            put("patientId", PATIENT_ID)
            put("dateTaken", lastEdited)
            put("bloodPressure", "{}")
            put("symptoms", "")
            put("isFlaggedForFollowUp", 0)
            put("previousReadingIds", "")
            put("isUploadedToServer", if (isUploaded) 1 else 0)
            put("lastEdited", lastEdited)
        }
        database.insert("Reading", SQLiteDatabase.CONFLICT_ABORT, values)
    }

    private fun lastServerUpdateOf(database: SupportSQLiteDatabase, id: String): Long? =
        database.query("SELECT lastServerUpdate FROM Reading WHERE id = ?", arrayOf(id)).use { cursor ->
            cursor.moveToFirst()
            if (cursor.isNull(0)) null else cursor.getLong(0)
        }

    companion object {
        private const val DATABASE = "reading-last-server-update-migration-test"
        private const val PATIENT_ID = "patient-1"
    }
}
