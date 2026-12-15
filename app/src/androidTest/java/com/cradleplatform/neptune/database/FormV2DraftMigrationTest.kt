package com.cradleplatform.neptune.database

import android.content.ContentValues
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test

class FormV2DraftMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        CradleDatabase::class.java.canonicalName,
        FrameworkSQLiteOpenHelperFactory()
    )

    @Test
    fun migrate3To4PreservesExistingDataAndAddsAnEmptyDraftTable() {
        val oldDatabase = helper.createDatabase(DATABASE, 3)
        oldDatabase.execSQL("PRAGMA foreign_keys = ON")
        insertPatient(oldDatabase)
        insertV1FormResponse(oldDatabase)
        oldDatabase.close()

        val migrated = helper.runMigrationsAndValidate(DATABASE, 4, true, *Migrations.ALL_MIGRATIONS)
        migrated.execSQL("PRAGMA foreign_keys = ON")
        assertEquals(1, count(migrated, "Patient"))
        assertEquals(1, count(migrated, "FormResponse"))
        assertEquals("Existing patient", value(migrated, "Patient", "name"))
        assertEquals("{\"q1\":{\"text\":\"existing answer\"}}", value(migrated, "FormResponse", "answers"))
        assertTrue(rows(migrated, "FormV2Draft").isEmpty())

        migrated.execSQL(
            """
            INSERT INTO FormV2Draft VALUES ('patient-1', 'template-1', 1, '{}', '[]', 'English', 1000, 1000)
            """.trimIndent()
        )
        assertCompositeKeyAndPatientCascade(migrated)
        migrated.close()
    }

    @Test
    fun migrate4To5KeepsExistingDraftAndAddsAnEmptySubmissionId() {
        val oldDatabase = helper.createDatabase("form-v2-submission-id-migration-test", 4)
        insertPatient(oldDatabase)
        oldDatabase.execSQL(
            "INSERT INTO FormV2Draft VALUES ('patient-1', 'template-1', 1, '{}', '[]', 'English', 1000, 1000)"
        )
        oldDatabase.close()

        val migrated = helper.runMigrationsAndValidate(
            "form-v2-submission-id-migration-test", 5, true, *Migrations.ALL_MIGRATIONS
        )
        assertEquals(null, value(migrated, "FormV2Draft", "submissionId"))
        assertEquals("English", value(migrated, "FormV2Draft", "language"))
        migrated.close()
    }

    @Test
    fun migrate7To8PreservesDraftsAndV1ResponsesAndAddsSubmissionCache() {
        val databaseName = "form-v2-submission-cache-migration-test"
        val oldDatabase = helper.createDatabase(databaseName, 7)
        insertPatient(oldDatabase)
        insertV1FormResponse(oldDatabase)
        oldDatabase.execSQL(
            """
            INSERT INTO FormV2Draft VALUES
                ('patient-1', 'template-1', 1, '{}', '[]', 'French', 1000, 2000, 'stable-id')
            """.trimIndent()
        )
        oldDatabase.close()

        val migrated = helper.runMigrationsAndValidate(databaseName, 8, true, *Migrations.ALL_MIGRATIONS)
        assertEquals(1, count(migrated, "Patient"))
        assertEquals(1, count(migrated, "FormResponse"))
        assertEquals("{\"q1\":{\"text\":\"existing answer\"}}", value(migrated, "FormResponse", "answers"))
        assertEquals(1, count(migrated, "FormV2Draft"))
        assertEquals("stable-id", value(migrated, "FormV2Draft", "submissionId"))
        assertEquals("French", value(migrated, "FormV2Draft", "language"))
        assertEquals("1000", value(migrated, "FormV2Draft", "createdAt"))
        assertEquals("2000", value(migrated, "FormV2Draft", "updatedAt"))
        assertEquals(0, count(migrated, "FormSubmissionV2Entity"))
        migrated.close()
    }

    @Test
    fun migrate8To9PreservesSubmissionsWithUnknownRevision() {
        val databaseName = "$DATABASE-8-to-9"
        val oldDatabase = helper.createDatabase(databaseName, 8)
        insertPatient(oldDatabase)
        oldDatabase.execSQL(
            """
            INSERT INTO FormSubmissionV2Entity
                (id, formTemplateId, patientId, userId, dateSubmitted, lastEdited, lang, archived, name, answers)
            VALUES ('s1', 't1', 'patient-1', 1, 1000, 1000, 'English', 0, 'Form', '[]')
            """.trimIndent()
        )
        oldDatabase.close()
        val migrated = helper.runMigrationsAndValidate(databaseName, 9, true, *Migrations.ALL_MIGRATIONS)
        assertEquals(1, count(migrated, "Patient"))
        assertEquals("[]", value(migrated, "FormSubmissionV2Entity", "answers"))
        migrated.query("SELECT revision FROM FormSubmissionV2Entity WHERE id = 's1'").use {
            assertEquals(true, it.moveToFirst())
            assertEquals(true, it.isNull(0))
        }
        migrated.close()
    }

    @Test
    fun migrate9To10PreservesDraftsAndAddsAnUnknownSubmissionTimeZone() {
        val databaseName = "$DATABASE-9-to-10"
        val oldDatabase = helper.createDatabase(databaseName, 9)
        insertPatient(oldDatabase)
        oldDatabase.execSQL(
            """
            INSERT INTO FormV2Draft VALUES
                ('patient-1', 'template-1', 1, '{}', '[]', 'French', 1000, 2000, 'stable-id')
            """.trimIndent()
        )
        oldDatabase.close()

        val migrated = helper.runMigrationsAndValidate(databaseName, 10, true, *Migrations.ALL_MIGRATIONS)
        assertEquals(1, count(migrated, "Patient"))
        assertEquals("stable-id", value(migrated, "FormV2Draft", "submissionId"))
        assertEquals("French", value(migrated, "FormV2Draft", "language"))
        assertEquals(null, value(migrated, "FormV2Draft", "submissionTimeZoneId"))
        migrated.close()
    }

    @Test
    fun migrateV1ToCurrentRemovesLegacyFormsAndPreservesPatient() {
        val oldDatabase = helper.createDatabase(DATABASE, 3)
        oldDatabase.execSQL("PRAGMA foreign_keys = ON")
        insertPatient(oldDatabase)
        insertV1FormResponse(oldDatabase)
        oldDatabase.close()

        val migrated = helper.runMigrationsAndValidate(
            DATABASE, CURRENT_DATABASE_VERSION, true, *Migrations.ALL_MIGRATIONS
        )
        migrated.execSQL("PRAGMA foreign_keys = ON")
        assertLegacyFormTablesRemoved(migrated)
        assertEquals(1, count(migrated, "Patient"))
        assertEquals("Existing patient", value(migrated, "Patient", "name"))
        assertTrue(rows(migrated, "FormV2Draft").isEmpty())
        assertEquals(0, count(migrated, "FormSubmissionV2Entity"))

        migrated.close()
    }

    @Test
    fun migrate10ToCurrentPreservesV2DataAndRemovesLegacyForms() {
        val databaseName = "$DATABASE-10-to-current"
        val oldDatabase = helper.createDatabase(databaseName, 10)
        oldDatabase.execSQL("PRAGMA foreign_keys = ON")
        insertPatient(oldDatabase)
        insertV1FormResponse(oldDatabase)
        insertVersion10Draft(oldDatabase, "template-1", true)
        insertVersion10Draft(oldDatabase, "template-2", false)
        oldDatabase.execSQL(
            """
            INSERT INTO Reading
                (id, patientId, dateTaken, bloodPressure, symptoms, isFlaggedForFollowUp,
                 previousReadingIds, isUploadedToServer, lastEdited)
            VALUES ('reading-1', 'patient-1', 1000, '{}', '', 0, '', 1, 2000)
            """.trimIndent()
        )
        oldDatabase.execSQL("INSERT INTO FormTemplateV2Entity VALUES ('template-1', '{\"cached\":true}', 1)")
        oldDatabase.execSQL(
            """
            INSERT INTO FormSubmissionV2Entity
                (id, formTemplateId, patientId, userId, dateSubmitted, lastEdited, lang, archived, name, answers, revision)
            VALUES ('submitted-1', 'template-1', 'patient-1', 1, 1000, 2000, 'French', 0, 'Saved form', '[]', 7)
            """.trimIndent()
        )
        val expectedDrafts = snapshot(oldDatabase, "FormV2Draft")
        val unchangedTables = listOf("Patient", "FormResponse", "FormTemplateV2Entity", "FormSubmissionV2Entity")
        val expectedData = unchangedTables.associateWith { snapshot(oldDatabase, it) }
        oldDatabase.close()

        val migrated = helper.runMigrationsAndValidate(databaseName, 11, true, *Migrations.ALL_MIGRATIONS)
        val drafts = snapshot(migrated, "FormV2Draft")
        assertEquals(expectedDrafts.toSet(), drafts.map { it - "draftId" }.toSet())
        val ids = drafts.map { it.getValue("draftId") }
        assertEquals(2, ids.toSet().size)
        assertTrue(ids.all { !it.isNullOrBlank() })
        unchangedTables.forEach { assertEquals(expectedData.getValue(it), snapshot(migrated, it)) }
        migrated.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
        migrated.close()

        // Reopening must not regenerate migrated identities or lose retry metadata.
        val reopened = helper.runMigrationsAndValidate(databaseName, 11, true, *Migrations.ALL_MIGRATIONS)
        assertEquals(drafts.toSet(), snapshot(reopened, "FormV2Draft").toSet())
        reopened.close()

        val current = helper.runMigrationsAndValidate(
            databaseName, CURRENT_DATABASE_VERSION, true, *Migrations.ALL_MIGRATIONS
        )
        assertLegacyFormTablesRemoved(current)
        assertEquals("2000", value(current, "Reading", "lastServerUpdate"))
        assertEquals(drafts.toSet(), snapshot(current, "FormV2Draft").toSet())
        (unchangedTables - "FormResponse").forEach {
            assertEquals(expectedData.getValue(it), snapshot(current, it))
        }
        current.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
        current.close()
    }

    @Test
    fun migrateEmpty10To11ValidatesSchemaAndKeepsDraftTableEmpty() {
        val databaseName = "$DATABASE-empty-10"
        helper.createDatabase(databaseName, 10).close()
        val migrated = helper.runMigrationsAndValidate(databaseName, 11, true, *Migrations.ALL_MIGRATIONS)
        assertEquals(0, count(migrated, "FormV2Draft"))
        migrated.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
        migrated.close()
    }

    private fun assertLegacyFormTablesRemoved(database: SupportSQLiteDatabase) {
        database.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name IN ('FormResponse', 'FormClassification')"
        ).use { assertFalse(it.moveToFirst()) }
    }

    private fun insertVersion10Draft(database: SupportSQLiteDatabase, templateId: String, hasSubmission: Boolean) {
        val values = ContentValues().apply {
            put("patientId", "patient-1")
            put("formTemplateId", templateId)
            put("formTemplateVersion", 3)
            put("formTemplate", "{\"id\":\"$templateId\",\"version\":3}")
            put("answers", "[{\"questionId\":\"q1\",\"text\":\"saved answer\"}]")
            put("language", "French")
            put("createdAt", 1000L)
            put("updatedAt", 2000L)
            if (hasSubmission) {
                put("submissionId", "retry-submission-1")
                put("submissionTimeZoneId", "America/Vancouver")
            }
        }
        database.insert("FormV2Draft", SQLiteDatabase.CONFLICT_ABORT, values)
    }

    private fun snapshot(database: SupportSQLiteDatabase, table: String): List<Map<String, String?>> =
        database.query("SELECT * FROM `$table`").use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(cursor.columnNames.associateWith { column ->
                        val index = cursor.getColumnIndexOrThrow(column)
                        if (cursor.isNull(index)) null else cursor.getString(index)
                    })
                }
            }
        }

    private fun insertPatient(database: SupportSQLiteDatabase) {
        val values = ContentValues().apply {
            put("id", "patient-1")
            put("name", "Existing patient")
            put("sex", "FEMALE")
            put("isPregnant", 0)
            put("drugHistory", "existing drug history")
            put("medicalHistory", "existing medical history")
            put("allergy", "existing allergy")
            put("isArchived", 0)
        }
        database.insert("Patient", SQLiteDatabase.CONFLICT_ABORT, values)
    }

    private fun insertV1FormResponse(database: SupportSQLiteDatabase) {
        val values = ContentValues().apply {
            put("formTemplate", "{\"existing\":true}")
            put("answers", "{\"q1\":{\"text\":\"existing answer\"}}")
            put("saveResponseToSendLater", 1)
            put("archived", 0)
            put("formClassificationId", "classification-1")
            put("formClassificationName", "Existing classification")
            put("dateCreated", 1000L)
            put("language", "English")
            put("questionResponses", "[]")
            put("patientId", "patient-1")
            put("dateEdited", 1000L)
        }
        database.insert("FormResponse", SQLiteDatabase.CONFLICT_ABORT, values)
    }

    private fun assertCompositeKeyAndPatientCascade(database: SupportSQLiteDatabase) {
        try {
            database.execSQL(
                """
                INSERT INTO FormV2Draft VALUES ('patient-1', 'template-1', 2, '{}', '[]', 'English', 2000, 2000)
                """.trimIndent()
            )
            fail("The composite key must reject a second draft for the same patient and template")
        } catch (_: SQLiteConstraintException) {
            assertEquals(1, count(database, "FormV2Draft"))
        }
        database.execSQL("DELETE FROM Patient WHERE id = 'patient-1'")
        assertEquals(0, count(database, "FormV2Draft"))
        database.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
    }

    private fun count(database: SupportSQLiteDatabase, table: String): Int =
        database.query("SELECT COUNT(*) FROM `$table`").use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    private fun rows(database: SupportSQLiteDatabase, table: String): List<String> =
        database.query("SELECT * FROM `$table`").use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }

    private fun value(database: SupportSQLiteDatabase, table: String, column: String): String? =
        database.query("SELECT `$column` FROM `$table`").use { cursor ->
            cursor.moveToFirst()
            if (cursor.isNull(0)) null else cursor.getString(0)
        }

    companion object {
        private const val DATABASE = "form-v2-draft-migration-test"
    }
}
