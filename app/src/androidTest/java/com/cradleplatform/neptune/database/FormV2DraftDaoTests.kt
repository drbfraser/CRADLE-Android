package com.cradleplatform.neptune.database

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.cradleplatform.neptune.model.AnswerV2
import com.cradleplatform.neptune.model.FormAnswerV2
import com.cradleplatform.neptune.model.FormClassificationV2
import com.cradleplatform.neptune.model.FormTemplateV2
import com.cradleplatform.neptune.model.FormTemplateV2Entity
import com.cradleplatform.neptune.model.FormV2Draft
import com.cradleplatform.neptune.model.Patient
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class FormV2DraftDaoTests {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var database: CradleDatabase

    @Before
    fun setUp(): Unit = runBlocking {
        context.deleteDatabase(DATABASE)
        database = openDatabase()
        database.patientDao().insert(Patient(id = "patient-1", name = "First patient"))
        database.patientDao().insert(Patient(id = "patient-2", name = "Second patient"))
    }

    @After
    fun tearDown() {
        database.close()
        context.deleteDatabase(DATABASE)
    }

    @Test
    fun upsertReplacesOneDraftAndPreservesCreationTime() = runBlocking {
        val dao = database.formV2DraftDao()
        val original = draft()
        dao.upsert(original)
        val revised = original.copy(
            formTemplateVersion = 2,
            formTemplate = original.formTemplate.copy(version = 2, archived = true),
            answers = listOf(FormAnswerV2(questionId = "q", answer = AnswerV2.createTextAnswer("edited", "note"))),
            language = "French",
            createdAt = 2000L,
            updatedAt = 3000L
        )
        dao.upsert(revised)
        assertEquals(revised.copy(createdAt = original.createdAt), dao.getDraft("patient-1", "patient-1-template-1"))
        assertEquals(1, countDrafts())
        assertNotNull(database.patientDao().getPatientById("patient-1"))

        dao.upsert(revised.copy(answers = emptyList(), updatedAt = 4000L))
        assertEquals(emptyList<FormAnswerV2>(), dao.getDraft("patient-1", "patient-1-template-1")!!.answers)
    }

    @Test
    fun upsertPreservesPreparedSubmissionContextWhenALaterSaveHasNone() = runBlocking {
        val dao = database.formV2DraftDao()
        dao.upsert(draft().copy(submissionId = "submission-1", submissionTimeZoneId = "America/Vancouver"))

        dao.upsert(draft().copy(updatedAt = 2000L))

        assertEquals("submission-1", dao.getDraft("patient-1", "patient-1-template-1")!!.submissionId)
        assertEquals("America/Vancouver", dao.getDraft("patient-1", "patient-1-template-1")!!.submissionTimeZoneId)
        dao.upsert(draft().copy(submissionId = "submission-1", submissionTimeZoneId = "Asia/Tokyo"))
        assertEquals("America/Vancouver", dao.getDraft("patient-1", "patient-1-template-1")!!.submissionTimeZoneId)
        database.close()
        database = openDatabase()
        assertEquals("America/Vancouver", database.formV2DraftDao().getDraft("patient-1", "patient-1-template-1")!!.submissionTimeZoneId)
    }

    @Test
    fun draftIdSeparatesPatientsAndTemplatesAndDeleteChecksPatient() = runBlocking {
        val dao = database.formV2DraftDao()
        dao.upsert(draft())
        dao.upsert(draft(patientId = "patient-2"))
        dao.upsert(draft(templateId = "template-2"))
        val second = draft(draftId = "second-draft").copy(language = "French", updatedAt = 2000L)
        dao.upsert(second)
        assertEquals(4, countDrafts())
        assertEquals("second-draft", dao.observeDraftsByPatientId("patient-1").first().first().draftId)
        assertNull(dao.getDraft("patient-2", "second-draft"))
        assertEquals(0, dao.deleteDraft("patient-2", "second-draft"))
        assertEquals(1, dao.deleteDraft("patient-1", "patient-1-template-1"))
        assertNull(dao.getDraft("patient-1", "patient-1-template-1"))
        assertEquals(second, dao.getDraft("patient-1", "second-draft"))
        assertNotNull(dao.getDraft("patient-2", "patient-2-template-1"))
        assertNotNull(dao.getDraft("patient-1", "patient-1-template-2"))
        assertEquals(0, dao.deleteDraft("patient-1", "patient-1-template-1"))
    }

    @Test
    fun sameTemplateDraftsSurviveReopenAndCanBeUpdatedAndDeletedIndependently() = runBlocking {
        val first = draft(draftId = "first").copy(answers = listOf(
            FormAnswerV2(questionId = "q", answer = AnswerV2.createTextAnswer("first answer"))
        ))
        val second = draft(draftId = "second").copy(language = "French", answers = listOf(
            FormAnswerV2(questionId = "q", answer = AnswerV2.createTextAnswer("second answer"))
        ))
        database.formV2DraftDao().upsert(first)
        database.formV2DraftDao().upsert(second)
        database.close()
        database = openDatabase()
        val dao = database.formV2DraftDao()
        assertEquals(first, dao.getDraft("patient-1", "first"))
        assertEquals(second, dao.getDraft("patient-1", "second"))

        val edited = first.copy(language = "French", updatedAt = 3000L)
        dao.upsert(edited)
        assertEquals(edited, dao.getDraft("patient-1", "first"))
        assertEquals(second, dao.getDraft("patient-1", "second"))
        assertEquals(1, dao.deleteDraft("patient-1", "first"))
        assertNull(dao.getDraft("patient-1", "first"))
        assertEquals(second, dao.getDraft("patient-1", "second"))
        assertEquals(1, countDrafts())
    }

    @Test
    fun duplicateDraftIdIsRejectedByThePrimaryKey() = runBlocking {
        val saved = draft()
        database.formV2DraftDao().upsert(saved)
        try {
            database.openHelper.writableDatabase.execSQL("INSERT INTO FormV2Draft SELECT * FROM FormV2Draft")
            fail("A draft ID must remain unique")
        } catch (_: SQLiteConstraintException) {
            assertEquals(1, countDrafts())
            assertEquals(saved, database.formV2DraftDao().getDraft(saved.patientId, saved.draftId))
        }
    }

    @Test
    fun patientIdUpdateCascadesToEveryDraft() = runBlocking {
        val first = draft(draftId = "first")
        val second = draft(draftId = "second")
        val dao = database.formV2DraftDao()
        dao.upsert(first)
        dao.upsert(second)
        database.openHelper.writableDatabase.execSQL("UPDATE Patient SET id = 'renamed' WHERE id = 'patient-1'")
        assertEquals(first.copy(patientId = "renamed"), dao.getDraft("renamed", "first"))
        assertEquals(second.copy(patientId = "renamed"), dao.getDraft("renamed", "second"))
        assertNull(dao.getDraft("patient-1", "first"))
        assertNull(dao.getDraft("patient-1", "second"))
    }

    @Test
    fun concurrentUpsertsStillCreateOnlyOneRow() = runBlocking {
        val dao = database.formV2DraftDao()
        (1..10).map { value ->
            async {
                dao.upsert(draft().copy(
                    answers = listOf(FormAnswerV2(questionId = "q", answer = AnswerV2.createNumericAnswer(value)))
                ))
            }
        }.awaitAll()
        assertEquals(1, countDrafts())
    }

    @Test
    fun draftSurvivesDatabaseCloseAndReopen() = runBlocking {
        val saved = draft().copy(answers = listOf(
            FormAnswerV2(questionId = "q", answer = AnswerV2.createNumericAnswer(Long.MAX_VALUE))
        ))
        database.formV2DraftDao().upsert(saved)
        database.close()
        database = openDatabase()
        assertEquals(saved, database.formV2DraftDao().getDraft("patient-1", "patient-1-template-1"))
    }

    @Test
    fun clearAllTablesRemovesDraftsAsRequiredByLogout() = runBlocking {
        database.formV2DraftDao().upsert(draft())
        database.clearAllTables()
        assertNull(database.formV2DraftDao().getDraft("patient-1", "patient-1-template-1"))
    }

    @Test
    fun patientDeletionCascadesAndMissingPatientCannotHaveADraft() = runBlocking {
        database.formV2DraftDao().upsert(draft())
        database.formV2DraftDao().upsert(draft(draftId = "second"))
        database.patientDao().deleteById("patient-1")
        assertNull(database.formV2DraftDao().getDraft("patient-1", "patient-1-template-1"))
        assertNull(database.formV2DraftDao().getDraft("patient-1", "second"))
        try {
            database.formV2DraftDao().upsert(draft())
            fail("Expected the patient foreign key to reject the draft")
        } catch (_: SQLiteConstraintException) {
            assertEquals(0, countDrafts())
        }
    }

    @Test
    fun templateSyncKeepsTheOldTemplateAndTheDraftSnapshot() = runBlocking {
        val templateDao = database.formTemplateV2Dao()
        val oldDraft = draft()
        val oldTemplate = oldDraft.formTemplate
        val newTemplate = oldTemplate.copy(id = "template-2", version = 2)
        templateDao.replaceAvailableTemplates(listOf(FormTemplateV2Entity(oldTemplate.id, oldTemplate)))
        database.formV2DraftDao().upsert(oldDraft)

        templateDao.replaceAvailableTemplates(listOf(FormTemplateV2Entity(newTemplate.id, newTemplate)))

        assertEquals(listOf(newTemplate), templateDao.getAvailableTemplates().map { it.template })
        assertEquals(oldTemplate, templateDao.getTemplate(oldTemplate.id)?.template)
        assertEquals(oldDraft, database.formV2DraftDao().getDraft("patient-1", oldDraft.draftId))
    }

    private fun openDatabase(): CradleDatabase = Room.databaseBuilder(
        context, CradleDatabase::class.java, DATABASE
    ).addMigrations(*Migrations.ALL_MIGRATIONS).build()

    private fun countDrafts(): Int = database.openHelper.readableDatabase
        .query("SELECT COUNT(*) FROM FormV2Draft").use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    private fun draft(
        patientId: String = "patient-1",
        templateId: String = "template-1",
        draftId: String = "$patientId-$templateId"
    ) = FormV2Draft(
        draftId = draftId,
        patientId = patientId,
        formTemplateId = templateId,
        formTemplateVersion = 1,
        formTemplate = FormTemplateV2(
            id = templateId,
            version = 1,
            classification = FormClassificationV2("classification-1", mapOf("english" to "Test"), "name-id"),
            dateCreated = 1000L,
            questions = emptyList()
        ),
        answers = emptyList(),
        createdAt = 1000L,
        updatedAt = 1000L
    )

    companion object {
        private const val DATABASE = "form-v2-draft-dao-test"
    }
}
