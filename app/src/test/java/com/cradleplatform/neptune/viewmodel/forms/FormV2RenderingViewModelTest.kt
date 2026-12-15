package com.cradleplatform.neptune.viewmodel.forms

import androidx.lifecycle.SavedStateHandle
import com.cradleplatform.neptune.activities.forms.FormTemplateListV2Activity
import com.cradleplatform.neptune.activities.forms.FormV2RenderingActivity
import com.cradleplatform.neptune.database.daos.FormV2DraftDao
import com.cradleplatform.neptune.database.daos.FormTemplateV2Dao
import com.cradleplatform.neptune.manager.FormTemplateV2Manager
import com.cradleplatform.neptune.viewmodel.UserViewModel
import com.cradleplatform.neptune.manager.FormSubmissionV2Manager
import com.cradleplatform.neptune.model.FormTemplateV2Entity
import com.cradleplatform.neptune.http_sms_service.http.SMSTimeoutException
import com.cradleplatform.neptune.http_sms_service.http.SmsSetupException
import com.cradleplatform.neptune.http_sms_service.http.NetworkResult
import com.cradleplatform.neptune.http_sms_service.http.RestApi
import com.cradleplatform.neptune.model.AnswerV2
import com.cradleplatform.neptune.model.CreateFormSubmissionRequestV2
import com.cradleplatform.neptune.model.FormAnswerV2
import com.cradleplatform.neptune.model.FormClassificationV2
import com.cradleplatform.neptune.model.FormSubmissionV2
import com.cradleplatform.neptune.model.FormTemplateQuestionV2
import com.cradleplatform.neptune.model.FormTemplateV2
import com.cradleplatform.neptune.model.FormTemplateLanguagesV2Response
import com.cradleplatform.neptune.model.FormV2Draft
import com.cradleplatform.neptune.model.MCOptionV2
import com.cradleplatform.neptune.model.QRelationalEnum
import com.cradleplatform.neptune.model.QuestionTypeEnum
import com.cradleplatform.neptune.model.VisibleConditionV2
import com.cradleplatform.neptune.testutils.MockWebServerUtils
import com.google.gson.Gson
import io.mockk.every
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import com.cradleplatform.neptune.utilities.Protocol
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
internal class FormV2RenderingViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var restApi: RestApi
    private lateinit var draftDao: FormV2DraftDao
    private lateinit var templateDao: FormTemplateV2Dao
    private lateinit var submissionManager: FormSubmissionV2Manager

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        restApi = mockk()
        draftDao = mockk()
        templateDao = mockk()
        submissionManager = mockk()
        coEvery { submissionManager.getSubmission(any(), any()) } coAnswers {
            restApi.getFormSubmissionV2(firstArg())
        }
        coEvery { submissionManager.cacheSubmittedForm(any(), any(), any()) } returns Unit
        coEvery { submissionManager.cacheVerifiedSubmission(any(), any(), any()) } returns Unit
        coEvery { templateDao.getTemplate(any()) } returns null
        coEvery { templateDao.saveTemplate(any()) } returns Unit
        coEvery { templateDao.getAvailableTemplates() } returns emptyList()
        coEvery { restApi.getFormTemplateV2("template-1") } returns NetworkResult.Success(template(), 200)
        coEvery { restApi.getFormTemplateLanguagesV2("template-1") } returns NetworkResult.Success(
            FormTemplateLanguagesV2Response(listOf("English", "French", "swahili")), 200
        )
        coEvery { draftDao.getDraft("patient-1", "draft-1") } returns null
        coEvery { draftDao.upsert(any()) } returns Unit
        coEvery { draftDao.deleteDraft("patient-1", "draft-1") } returns 1
        coEvery { restApi.getFormSubmissionV2(any()) } returns NetworkResult.Failure(ByteArray(0), 404)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `editing loads server answers and language without reading or writing the new form draft`() =
        runTest(testDispatcher) {
            val serverAnswer = com.cradleplatform.neptune.model.AnswerWithQuestionV2(
                "a1", "q1", "submission-1", AnswerV2.createTextAnswer("Existing answer"),
                QuestionTypeEnum.STRING, "Symptoms", emptyList(), 0
            )
            val record = com.cradleplatform.neptune.model.FormSubmissionWithAnswersV2(
                "submission-1", "template-1", "patient-1", 1, 100, 100, "French", false,
                listOf(serverAnswer), 3
            )
            coEvery { restApi.getFormSubmissionV2("submission-1") } returns NetworkResult.Success(record, 200)
            val viewModel = createViewModel(language = "English", editingSubmissionId = "submission-1")
            runCurrent()
            assertEquals(FormV2RenderingState.Success(template()), viewModel.state.value)
            assertEquals("French", viewModel.language)
            assertEquals(serverAnswer.answer, viewModel.answerState.getAnswer("q1"))
            assertEquals(record, viewModel.editingSubmission)
            assertFalse(viewModel.hasUnsavedChanges)
            viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Changed"))
            assertTrue(viewModel.hasUnsavedChanges)
            assertFalse(viewModel.canSaveDraft)
            assertFalse(viewModel.canDeleteDraft)
            assertTrue(viewModel.canSubmit)
            viewModel.saveDraft()
            runCurrent()
            coVerify(exactly = 0) { draftDao.getDraft(any(), any()) }
            coVerify(exactly = 0) { draftDao.upsert(any()) }
            coVerify(exactly = 0) { restApi.postFormSubmissionV2(any()) }
        }

    @Test
    fun `failed edit loading never falls back to a new form draft`() = runTest(testDispatcher) {
        val viewModel = createViewModel(editingSubmissionId = "submission-1")
        runCurrent()
        assertTrue(viewModel.state.value is FormV2RenderingState.Error)
        assertFalse(viewModel.canSaveDraft)
        coVerify(exactly = 0) { draftDao.getDraft(any(), any()) }
    }

    @Test
    fun `cached submission can be edited offline and retried after update failure`() = runTest(testDispatcher) {
        val record = editableSubmission()
        coEvery { submissionManager.getSubmission("submission-1", "patient-1") } returns
            NetworkResult.Success(record, 200)
        coEvery { templateDao.getTemplate("template-1") } returns FormTemplateV2Entity("template-1", template())
        coEvery { restApi.getFormSubmissionV2(any()) } throws IOException("Offline")
        coEvery { restApi.putFormSubmissionV2(any(), any()) } throws IOException("Offline")
        val viewModel = createViewModel(editingSubmissionId = "submission-1")
        runCurrent()

        assertEquals(FormV2RenderingState.Success(template()), viewModel.state.value)
        assertEquals(record.lang, viewModel.language)
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Offline edit"))
        viewModel.submitForm()
        runCurrent()
        assertTrue(viewModel.submissionState.value is FormV2SubmissionState.Error)
        assertEquals("Offline edit", viewModel.answerState.getAnswer("q1")?.textAnswer)
        assertTrue(viewModel.canSubmit)

        coEvery { restApi.putFormSubmissionV2(any(), any()) } returns
            NetworkResult.Success(submission().copy(revision = 4), 200)
        viewModel.submitForm()
        runCurrent()
        assertEquals(FormV2SubmissionState.Submitted, viewModel.submissionState.value)
        coVerify(exactly = 2) {
            restApi.putFormSubmissionV2("submission-1", match { it.expectedRevision == 3L })
        }
        coVerify(exactly = 0) { restApi.getFormSubmissionV2(any()) }
        coVerify(exactly = 0) { restApi.getFormTemplateV2(any()) }
        coVerify(exactly = 0) { draftDao.getDraft(any(), any()) }
        coVerify(exactly = 0) { draftDao.upsert(any()) }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `failed edit loading can retry when a complete submission becomes available`() = runTest(testDispatcher) {
        coEvery { submissionManager.getSubmission("submission-1", "patient-1") } throws IOException("Offline")
        val viewModel = createViewModel(editingSubmissionId = "submission-1")
        runCurrent()
        assertTrue(viewModel.state.value is FormV2RenderingState.Error)
        assertFalse(viewModel.canSubmit)

        coEvery { submissionManager.getSubmission("submission-1", "patient-1") } returns
            NetworkResult.Success(editableSubmission(), 200)
        viewModel.retryLoadSubmissionForEditing()
        assertEquals(FormV2RenderingState.Loading, viewModel.state.value)
        runCurrent()
        assertEquals(FormV2RenderingState.Success(template()), viewModel.state.value)
        assertTrue(viewModel.canSubmit)
        coVerify(exactly = 0) { draftDao.getDraft(any(), any()) }
    }

    @Test
    fun `editing over HTTP or SMS uses the loaded revision without changing same-template drafts`() = runTest(testDispatcher) {
        val stored = storeDrafts()
        val firstDraft = FormV2Draft(
            draftId = "draft-a",
            patientId = "patient-1",
            formTemplateId = "template-1",
            formTemplateVersion = 1,
            formTemplate = template(),
            answers = listOf(FormAnswerV2(questionId = "q1", answer = AnswerV2.createTextAnswer("Draft A"))),
            language = "French",
            createdAt = 1,
            updatedAt = 2,
            submissionId = "pending-submission-a",
            submissionTimeZoneId = "America/Vancouver"
        )
        val secondDraft = firstDraft.copy(
            draftId = "draft-b",
            answers = listOf(FormAnswerV2(questionId = "q1", answer = AnswerV2.createTextAnswer("Draft B"))),
            submissionId = null,
            submissionTimeZoneId = null
        )
        stored[firstDraft.draftId] = firstDraft
        stored[secondDraft.draftId] = secondDraft
        val originalDrafts = stored.toMap()
        val existing = editableSubmission()
        coEvery { restApi.getFormSubmissionV2("submission-1") } returns NetworkResult.Success(existing, 200)

        for (protocol in listOf(Protocol.HTTP, Protocol.SMS)) {
            coEvery { restApi.putFormSubmissionV2(any(), any(), protocol) } returns NetworkResult.Success(
                submission().copy(revision = 4), 200
            )
            val viewModel = createViewModel(editingSubmissionId = "submission-1")
            runCurrent()
            viewModel.updateAnswer("q1", AnswerV2.createTextAnswer("Changed"))
            assertEquals(null, viewModel.saveDraft())
            assertEquals(null, viewModel.deleteDraft())

            viewModel.submitForm(protocol)
            runCurrent()

            assertEquals(FormV2SubmissionState.Submitted, viewModel.submissionState.value)
            assertEquals(null, viewModel.saveDraft())
            assertEquals(originalDrafts, stored)
            coVerify(exactly = 1) {
                restApi.putFormSubmissionV2("submission-1", match {
                    it.expectedRevision == 3L && it.answers.single().answer.textAnswer == "Changed"
                }, protocol)
            }
        }
        coVerify(exactly = 2) {
            submissionManager.cacheSubmittedForm(submission().copy(revision = 4), match {
                it.id == "submission-1" && it.answers.single().answer.textAnswer == "Changed"
            }, any())
        }
        coVerify(exactly = 0) { draftDao.getDraft(any(), any()) }
        coVerify(exactly = 0) { draftDao.upsert(any()) }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `editing another answer preserves server date seconds and comments`() = runTest(testDispatcher) {
        for (type in listOf(QuestionTypeEnum.DATE, QuestionTypeEnum.DATETIME)) {
            val original = editableSubmission()
            val date = original.answers!!.single().copy(
                questionId = "date", questionType = type,
                answer = AnswerV2.createDateAnswer("1700000001", "Historical date")
            )
            val text = original.answers.single().copy(answer = AnswerV2.createTextAnswer("Existing", "Keep note"))
            val record = original.copy(answers = listOf(text, date))
            val dateTemplate = template().copy(questions = template().questions.orEmpty() +
                template().questions!!.single().copy(
                    id = "date", questionType = type, allowPastDates = false
                ))
            coEvery { submissionManager.getSubmission("submission-1", "patient-1") } returns
                NetworkResult.Success(record, 200)
            coEvery { restApi.getFormTemplateV2("template-1") } returns NetworkResult.Success(dateTemplate, 200)
            coEvery { restApi.putFormSubmissionV2(any(), any()) } returns
                NetworkResult.Success(submission().copy(revision = 4), 200)
            val viewModel = createViewModel(editingSubmissionId = "submission-1")
            runCurrent()
            viewModel.updateAnswer("q1", AnswerV2.createTextAnswer("Changed"))
            viewModel.submitForm()
            runCurrent()

            assertEquals(FormV2SubmissionState.Submitted, viewModel.submissionState.value)
            coVerify {
                restApi.putFormSubmissionV2("submission-1", match { request ->
                    request.answers.any { it.questionId == "date" && it.answer == date.answer } &&
                        request.answers.any {
                            it.questionId == "q1" && it.answer.textAnswer == "Changed" && it.answer.comment == "Keep note"
                        }
                })
            }
        }
        coVerify(exactly = 0) { draftDao.upsert(any()) }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `editing conflict preserves answers and requires an explicit review`() = runTest(testDispatcher) {
        coEvery { restApi.getFormSubmissionV2("submission-1") } returnsMany listOf(
            NetworkResult.Success(editableSubmission(), 200),
            NetworkResult.Success(editableSubmission("Changed on server", revision = 4), 200)
        )
        coEvery { restApi.putFormSubmissionV2(any(), any()) } returns NetworkResult.Failure(ByteArray(0), 409)
        val viewModel = createViewModel(editingSubmissionId = "submission-1")
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Changed"))

        viewModel.submitForm()
        runCurrent()

        assertEquals(
            FormV2SubmissionState.Error("This form changed on the server. Review the differences before updating it."),
            viewModel.submissionState.value
        )
        assertEquals("Changed", viewModel.answerState.getAnswer("q1")?.textAnswer)
        assertEquals(4, viewModel.editSubmissionConflict.value?.server?.revision)
        assertTrue(viewModel.canSubmit)
        coVerify(exactly = 0) { draftDao.upsert(any()) }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `accepted edits stay completed when local caching fails`() = runTest(testDispatcher) {
        coEvery { submissionManager.getSubmission("submission-1", "patient-1") } returns
            NetworkResult.Success(editableSubmission(), 200)
        coEvery { submissionManager.cacheSubmittedForm(any(), any(), any()) } throws
            IllegalStateException("Cache unavailable")
        coEvery { submissionManager.cacheVerifiedSubmission(any(), any(), any()) } throws
            IllegalStateException("Cache unavailable")
        // Cover direct PUT, confirmed PUT, and an already matching server record after 409.
        for (mode in 0..2) {
            coEvery { restApi.getFormSubmissionV2("submission-1") } returns NetworkResult.Success(
                editableSubmission(if (mode == 2) "Changed" else "Server change", revision = 4), 200
            )
            coEvery { restApi.putFormSubmissionV2(any(), any()) } returnsMany listOf(
                if (mode == 0) NetworkResult.Success(submission().copy(revision = 4), 200)
                else NetworkResult.Failure(ByteArray(0), 409),
                NetworkResult.Success(submission().copy(revision = 5), 200)
            )
            val viewModel = createViewModel(editingSubmissionId = "submission-1")
            runCurrent()
            viewModel.updateAnswer("q1", AnswerV2.createTextAnswer("Changed"))
            viewModel.submitForm()
            runCurrent()
            if (mode == 1) {
                viewModel.confirmEditSubmissionUpdate()
                runCurrent()
            }
            assertEquals(FormV2SubmissionState.Submitted, viewModel.submissionState.value)
            assertTrue(viewModel.editCacheSaveFailed)
            assertFalse(viewModel.canSubmit)
            assertFalse(viewModel.canEditAnswers)
            viewModel.submitForm()
            runCurrent()
        }
        coVerify(exactly = 4) { restApi.putFormSubmissionV2(any(), any()) }
        coVerify(exactly = 0) { draftDao.upsert(any()) }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `editing conflict confirmation uses the revision returned by GET`() = runTest(testDispatcher) {
        coEvery { restApi.getFormSubmissionV2("submission-1") } returnsMany listOf(
            NetworkResult.Success(editableSubmission(), 200),
            NetworkResult.Success(editableSubmission("Changed on server", revision = 4), 200)
        )
        coEvery { restApi.putFormSubmissionV2(any(), any()) } returnsMany listOf(
            NetworkResult.Failure(ByteArray(0), 409),
            NetworkResult.Success(submission().copy(revision = 5), 200)
        )
        val viewModel = createViewModel(editingSubmissionId = "submission-1")
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Changed"))

        viewModel.submitForm()
        runCurrent()
        viewModel.confirmEditSubmissionUpdate()
        runCurrent()

        assertEquals(FormV2SubmissionState.Submitted, viewModel.submissionState.value)
        coVerify {
            restApi.putFormSubmissionV2("submission-1", match { it.expectedRevision == 4L })
        }
        coVerify(exactly = 0) { draftDao.upsert(any()) }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `cancelling SMS edit requests retains answers and stops the update job`() = runTest(testDispatcher) {
        for (confirmConflict in listOf(false, true)) {
            coEvery { submissionManager.getSubmission("submission-1", "patient-1") } returns
                NetworkResult.Success(editableSubmission(), 200)
            coEvery { restApi.getFormSubmissionV2("submission-1", Protocol.SMS) } returns
                NetworkResult.Success(editableSubmission("Server change", revision = 4), 200)
            var cancelled = false
            var requests = 0
            coEvery { restApi.putFormSubmissionV2(any(), any(), Protocol.SMS) } coAnswers {
                requests++
                if (confirmConflict && requests == 1) NetworkResult.Failure(ByteArray(0), 409) else {
                    try {
                        kotlinx.coroutines.awaitCancellation()
                    } finally {
                        cancelled = true
                    }
                }
            }
            val viewModel = createViewModel(editingSubmissionId = "submission-1")
            runCurrent()
            viewModel.updateAnswer("q1", AnswerV2.createTextAnswer("Changed"))
            viewModel.submitForm(Protocol.SMS)
            runCurrent()
            if (confirmConflict) {
                viewModel.confirmEditSubmissionUpdate()
                runCurrent()
            }
            viewModel.cancelSubmission()
            runCurrent()
            assertTrue(cancelled)
            assertEquals(FormV2SubmissionState.Idle, viewModel.submissionState.value)
            assertEquals("Changed", viewModel.answerState.getAnswer("q1")?.textAnswer)
            assertTrue(viewModel.canSubmit)
        }
        coVerify(exactly = 0) { draftDao.upsert(any()) }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `SMS edit retry and conflict confirmation keep the selected protocol`() = runTest(testDispatcher) {
        coEvery { submissionManager.getSubmission("submission-1", "patient-1") } returns
            NetworkResult.Success(editableSubmission(), 200)
        coEvery { restApi.putFormSubmissionV2(any(), any(), Protocol.SMS) } throws SMSTimeoutException("Timeout")
        coEvery { restApi.getFormSubmissionV2("submission-1", Protocol.SMS) } returns
            NetworkResult.Success(editableSubmission("Server change", revision = 4), 200)
        val viewModel = createViewModel(editingSubmissionId = "submission-1")
        runCurrent()
        viewModel.updateAnswer("q1", AnswerV2.createTextAnswer("Changed"))
        val error = backgroundScope.async { viewModel.submissionErrors.first() }
        viewModel.submitForm(Protocol.SMS)
        runCurrent()

        assertEquals(FormV2SubmissionState.Error("Timeout"), viewModel.submissionState.value)
        assertTrue(error.isCompleted)
        assertEquals(FormV2SubmissionErrorType.SMS_TIMEOUT, error.await())
        assertEquals("Changed", viewModel.answerState.getAnswer("q1")?.textAnswer)
        assertTrue(viewModel.canSubmit)
        assertFalse(viewModel.canSaveDraft)
        coEvery { restApi.putFormSubmissionV2(any(), any(), Protocol.SMS) } returnsMany listOf(
            NetworkResult.Failure(ByteArray(0), 409),
            NetworkResult.Success(submission().copy(revision = 5), 200)
        )
        viewModel.submitForm(viewModel.lastSubmissionProtocol)
        runCurrent()
        assertEquals(4L, viewModel.editSubmissionConflict.value?.server?.revision)
        viewModel.confirmEditSubmissionUpdate()
        runCurrent()

        assertEquals(FormV2SubmissionState.Submitted, viewModel.submissionState.value)
        coVerify(exactly = 3) { restApi.putFormSubmissionV2("submission-1", any(), Protocol.SMS) }
        coVerify(exactly = 1) {
            restApi.putFormSubmissionV2("submission-1", match { it.expectedRevision == 4L }, Protocol.SMS)
        }
        coVerify(exactly = 1) { restApi.getFormSubmissionV2("submission-1", Protocol.SMS) }
        coVerify(exactly = 0) { restApi.putFormSubmissionV2(any(), any(), Protocol.HTTP) }
        coVerify(exactly = 0) { restApi.getFormSubmissionV2(any(), Protocol.HTTP) }
        coVerify(exactly = 0) { draftDao.upsert(any()) }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `editing conflict retries do not overwrite a newer server revision automatically`() = runTest(testDispatcher) {
        coEvery { restApi.getFormSubmissionV2("submission-1") } returnsMany listOf(
            NetworkResult.Success(editableSubmission(), 200),
            NetworkResult.Success(editableSubmission("First server change", revision = 4), 200),
            NetworkResult.Success(editableSubmission("Second server change", revision = 5), 200)
        )
        coEvery { restApi.putFormSubmissionV2(any(), any()) } returns NetworkResult.Failure(ByteArray(0), 409)
        val viewModel = createViewModel(editingSubmissionId = "submission-1")
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Changed"))

        viewModel.submitForm()
        runCurrent()
        viewModel.confirmEditSubmissionUpdate()
        runCurrent()

        assertEquals(5, viewModel.editSubmissionConflict.value?.server?.revision)
        coVerify(exactly = 2) { restApi.putFormSubmissionV2(any(), any()) }
        coVerify(exactly = 0) { draftDao.upsert(any()) }
    }

    @Test
    fun `editing conflict completes when the server already has the same answers`() = runTest(testDispatcher) {
        coEvery { restApi.getFormSubmissionV2("submission-1") } returnsMany listOf(
            NetworkResult.Success(editableSubmission(), 200),
            NetworkResult.Success(editableSubmission("Changed", revision = 4), 200)
        )
        coEvery { restApi.putFormSubmissionV2(any(), any()) } returns NetworkResult.Failure(ByteArray(0), 409)
        val viewModel = createViewModel(editingSubmissionId = "submission-1")
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Changed"))

        viewModel.submitForm()
        runCurrent()

        assertEquals(FormV2SubmissionState.Submitted, viewModel.submissionState.value)
        assertEquals(null, viewModel.editSubmissionConflict.value)
        coVerify { submissionManager.cacheVerifiedSubmission(any(), any(), any()) }
        coVerify(exactly = 0) { draftDao.upsert(any()) }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `edit confirmation compares original dates while PUT uses normalized dates`() = runTest(testDispatcher) {
        val dateTemplate = template().copy(questions = template().questions?.map {
            it.copy(questionType = QuestionTypeEnum.DATE)
        })
        coEvery { restApi.getFormTemplateV2("template-1") } returns NetworkResult.Success(dateTemplate, 200)
        coEvery { restApi.getFormSubmissionV2("submission-1") } returnsMany listOf(
            NetworkResult.Success(editableSubmission(), 200),
            NetworkResult.Success(editableSubmission("Server change", revision = 4), 200)
        )
        coEvery { restApi.putFormSubmissionV2(any(), any()) } returnsMany listOf(
            NetworkResult.Failure(ByteArray(0), 409),
            NetworkResult.Success(submission().copy(revision = 5), 200)
        )
        val viewModel = createViewModel(editingSubmissionId = "submission-1")
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createDateAnswer("2026-11-30"))
        viewModel.submitForm()
        runCurrent()

        val conflict = requireNotNull(viewModel.editSubmissionConflict.value)
        assertEquals("2026-11-30", conflict.originalAnswers.single().answer.dateAnswer)
        assertTrue(conflict.request.answers.single().answer.dateAnswer?.toLongOrNull() != null)
        viewModel.confirmEditSubmissionUpdate()
        runCurrent()

        assertEquals(FormV2SubmissionState.Submitted, viewModel.submissionState.value)
        coVerify {
            restApi.putFormSubmissionV2("submission-1", match {
                it.expectedRevision == 4L && it.answers.single().answer == conflict.request.answers.single().answer
            })
        }
        coVerify(exactly = 0) { draftDao.upsert(any()) }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `edit confirmation accepts cleared optional input and sends an empty replacement`() = runTest(testDispatcher) {
        val optionalTemplate = template().copy(questions = template().questions?.map { it.copy(required = false) })
        coEvery { restApi.getFormTemplateV2("template-1") } returns NetworkResult.Success(optionalTemplate, 200)
        coEvery { restApi.getFormSubmissionV2("submission-1") } returnsMany listOf(
            NetworkResult.Success(editableSubmission(), 200),
            NetworkResult.Success(editableSubmission("Server change", revision = 4), 200)
        )
        coEvery { restApi.putFormSubmissionV2(any(), any()) } returnsMany listOf(
            NetworkResult.Failure(ByteArray(0), 409),
            NetworkResult.Success(submission().copy(revision = 5), 200)
        )
        val viewModel = createViewModel(editingSubmissionId = "submission-1")
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer(""))
        viewModel.submitForm()
        runCurrent()
        assertEquals("", viewModel.editSubmissionConflict.value?.originalAnswers?.single()?.answer?.textAnswer)
        assertTrue(requireNotNull(viewModel.editSubmissionConflict.value).request.answers.isEmpty())

        viewModel.confirmEditSubmissionUpdate()
        runCurrent()
        assertEquals(FormV2SubmissionState.Submitted, viewModel.submissionState.value)
        coVerify {
            restApi.putFormSubmissionV2("submission-1", match { it.expectedRevision == 4L && it.answers.isEmpty() })
        }
        coVerify(exactly = 0) { draftDao.upsert(any()) }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `edit confirmation rejects input changed after reviewing the conflict`() = runTest(testDispatcher) {
        coEvery { restApi.getFormSubmissionV2("submission-1") } returnsMany listOf(
            NetworkResult.Success(editableSubmission(), 200),
            NetworkResult.Success(editableSubmission("Server change", revision = 4), 200)
        )
        coEvery { restApi.putFormSubmissionV2(any(), any()) } returns NetworkResult.Failure(ByteArray(0), 409)
        val viewModel = createViewModel(editingSubmissionId = "submission-1")
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Reviewed edit"))
        viewModel.submitForm()
        runCurrent()

        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Later edit"))
        viewModel.confirmEditSubmissionUpdate()
        runCurrent()

        assertEquals(FormV2SubmissionState.Error(
            "Answers changed. Update again to review the latest differences."
        ), viewModel.submissionState.value)
        assertEquals("Later edit", viewModel.answerState.getAnswer("q1")?.textAnswer)
        coVerify(exactly = 1) { restApi.putFormSubmissionV2(any(), any()) }
        coVerify(exactly = 0) { draftDao.upsert(any()) }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `save reports success only after the write completes and captures answers at the request`() =
        runTest(testDispatcher) {
            val writeCompleted = CompletableDeferred<Unit>()
            coEvery { templateDao.getTemplate("template-1") } returns FormTemplateV2Entity("template-1", template())
            var savedDraft: FormV2Draft? = null
            coEvery { draftDao.upsert(any()) } coAnswers {
                savedDraft = firstArg()
                writeCompleted.await()
            }
            val viewModel = createViewModel()
            runCurrent()
            coVerify(exactly = 0) { restApi.getFormTemplateV2(any()) }
            viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))
            assertTrue(viewModel.hasUnsavedChanges)

            viewModel.saveDraft()
            viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Fever"))
            runCurrent()

            assertEquals(FormV2DraftSaveState.Saving, viewModel.draftSaveState.value)
            assertFalse(viewModel.canDeleteDraft)
            assertEquals("Headache", savedDraft?.answers?.single()?.answer?.textAnswer)
            assertEquals("patient-1", savedDraft?.patientId)
            assertEquals(template(), savedDraft?.formTemplate)
            writeCompleted.complete(Unit)
            runCurrent()
            assertEquals(FormV2DraftSaveState.Saved, viewModel.draftSaveState.value)
            assertEquals("Fever", viewModel.answerState.getAnswer("q1")?.textAnswer)
            assertTrue(viewModel.hasUnsavedChanges)
        }

    @Test
    fun `save failure retains answers and allows retry`() = runTest(testDispatcher) {
        coEvery { draftDao.upsert(any()) } throws IllegalStateException("Database unavailable")
        val viewModel = createViewModel()
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

        viewModel.saveDraft()
        runCurrent()
        assertEquals(FormV2DraftSaveState.Error, viewModel.draftSaveState.value)
        assertTrue(viewModel.hasUnsavedChanges)
        assertEquals("Headache", viewModel.answerState.getAnswer("q1")?.textAnswer)

        coEvery { draftDao.upsert(any()) } returns Unit
        viewModel.saveDraft()
        runCurrent()
        assertEquals(FormV2DraftSaveState.Saved, viewModel.draftSaveState.value)
        assertFalse(viewModel.hasUnsavedChanges)
        coVerify(exactly = 2) { draftDao.upsert(any()) }
    }

    @Test
    fun `return confirmation is needed only while answers differ from the saved draft`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        runCurrent()
        assertFalse(viewModel.hasUnsavedChanges)

        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))
        assertTrue(viewModel.hasUnsavedChanges)
        viewModel.answerState.removeAnswer("q1")
        assertFalse(viewModel.hasUnsavedChanges)

        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))
        viewModel.saveDraft()?.join()
        assertFalse(viewModel.hasUnsavedChanges)
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Fever"))
        assertTrue(viewModel.hasUnsavedChanges)
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))
        assertFalse(viewModel.hasUnsavedChanges)
    }

    @Test
    fun `only a saved draft can be deleted and deletion prevents later saves`() = runTest(testDispatcher) {
        val deleted = CompletableDeferred<Unit>()
        coEvery { draftDao.deleteDraft("patient-1", "draft-1") } coAnswers {
            deleted.await()
            1
        }
        val viewModel = createViewModel()
        runCurrent()
        assertFalse(viewModel.hasSavedDraft)
        assertFalse(viewModel.canDeleteDraft)
        assertEquals(null, viewModel.deleteDraft())
        viewModel.saveDraft()?.join()
        assertTrue(viewModel.hasSavedDraft)
        assertTrue(viewModel.canDeleteDraft)

        viewModel.deleteDraft()
        runCurrent()
        assertEquals(FormV2DraftDeleteState.Deleting, viewModel.draftDeleteState.value)
        assertFalse(viewModel.canEditAnswers)
        assertFalse(viewModel.canSubmit)
        assertEquals(null, viewModel.saveDraft())
        assertEquals(null, viewModel.deleteDraft())

        deleted.complete(Unit)
        runCurrent()
        assertEquals(FormV2DraftDeleteState.Deleted, viewModel.draftDeleteState.value)
        assertFalse(viewModel.hasSavedDraft)
        assertFalse(viewModel.canSaveDraft)
        assertEquals(null, viewModel.saveDraft())
        coVerify(exactly = 1) { draftDao.upsert(any()) }
        coVerify(exactly = 1) { draftDao.deleteDraft("patient-1", "draft-1") }
    }

    @Test
    fun `delete failure retains the draft and allows retry`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))
        viewModel.saveDraft()?.join()
        coEvery { draftDao.deleteDraft(any(), any()) } throws IllegalStateException("Database unavailable")

        viewModel.deleteDraft()?.join()
        assertEquals(FormV2DraftDeleteState.Error, viewModel.draftDeleteState.value)
        assertTrue(viewModel.hasSavedDraft)
        assertTrue(viewModel.canSaveDraft)
        assertTrue(viewModel.canEditAnswers)
        assertTrue(viewModel.canDeleteDraft)
        assertEquals("Headache", viewModel.answerState.getAnswer("q1")?.textAnswer)

        coEvery { draftDao.deleteDraft(any(), any()) } returns 1
        viewModel.deleteDraft()?.join()
        assertEquals(FormV2DraftDeleteState.Deleted, viewModel.draftDeleteState.value)
        coVerify(exactly = 2) { draftDao.deleteDraft("patient-1", "draft-1") }
    }

    @Test
    fun `button and background saves write snapshots in order`() = runTest(testDispatcher) {
        val firstWriteCompleted = CompletableDeferred<Unit>()
        val writes = mutableListOf<FormV2Draft>()
        coEvery { draftDao.upsert(any()) } coAnswers {
            writes.add(firstArg())
            if (writes.size == 1) firstWriteCompleted.await()
        }
        val viewModel = createViewModel()
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))
        viewModel.saveDraft()
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Fever"))
        viewModel.saveDraft()
        runCurrent()

        assertEquals(1, writes.size)
        firstWriteCompleted.complete(Unit)
        runCurrent()
        assertEquals(listOf("Headache", "Fever"), writes.map { it.answers.single().answer.textAnswer })
        assertEquals(FormV2DraftSaveState.Saved, viewModel.draftSaveState.value)
    }

    @Test
    fun `unfinished required answers can be saved as a draft`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        runCurrent()

        viewModel.saveDraft()
        runCurrent()

        assertEquals(FormV2DraftSaveState.Saved, viewModel.draftSaveState.value)
        coVerify { draftDao.upsert(match { it.answers.isEmpty() }) }
    }

    @Test
    fun `selected language is saved with the draft`() = runTest(testDispatcher) {
        val viewModel = createViewModel(language = "French")
        runCurrent()

        viewModel.saveDraft()
        runCurrent()

        coVerify { draftDao.upsert(match { it.language == "French" }) }
    }

    @Test
    fun `saving is unavailable before restoration finishes or without a patient`() = runTest(testDispatcher) {
        val restorationCompleted = CompletableDeferred<FormV2Draft?>()
        coEvery { draftDao.getDraft("patient-1", "draft-1") } coAnswers { restorationCompleted.await() }
        val viewModel = createViewModel()
        runCurrent()
        assertFalse(viewModel.canSaveDraft)
        viewModel.saveDraft()
        runCurrent()
        coVerify(exactly = 0) { draftDao.upsert(any()) }

        restorationCompleted.complete(null)
        runCurrent()
        assertTrue(viewModel.canSaveDraft)

        val noPatientViewModel = createViewModel(patientId = null)
        runCurrent()
        assertFalse(noPatientViewModel.canSaveDraft)
        noPatientViewModel.saveDraft()
        runCurrent()
        coVerify(exactly = 0) { draftDao.upsert(any()) }
    }

    @Test
    fun `successful submission persists its ID then removes the draft`() = runTest(testDispatcher) {
        coEvery { restApi.postFormSubmissionV2(any()) } returns NetworkResult.Success(submission(), 201)
        val viewModel = createViewModel(language = "French")
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

        viewModel.submitForm()
        runCurrent()

        assertEquals(FormV2SubmissionState.Submitted, viewModel.submissionState.value)
        assertFalse(viewModel.canSaveDraft)
        assertFalse(viewModel.hasSavedDraft)
        coVerify {
            restApi.postFormSubmissionV2(match {
                !it.id.isNullOrBlank() &&
                    it.patientId == "patient-1" &&
                    it.formTemplateId == "template-1" &&
                    it.lang == "French" &&
                    it.answers.single().answer.textAnswer == "Headache"
            })
        }
        coVerify { draftDao.deleteDraft("patient-1", "draft-1") }

        coVerify { submissionManager.cacheSubmittedForm(submission(), match {
            it.answers.single().answer.textAnswer == "Headache"
        }, any()) }

        viewModel.saveDraft()
        runCurrent()
        coVerify(exactly = 1) { draftDao.upsert(any()) }
    }

    @Test
    fun `failed submission retains the draft and reuses its submission ID`() = runTest(testDispatcher) {
        coEvery { restApi.postFormSubmissionV2(any()) } returns NetworkResult.Failure(ByteArray(0), 500)
        val requests = mutableListOf<CreateFormSubmissionRequestV2>()
        val viewModel = createViewModel()
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

        viewModel.submitForm()
        runCurrent()
        viewModel.submitForm()
        runCurrent()

        assertEquals(FormV2SubmissionState.Error("Server error (500)"), viewModel.submissionState.value)
        assertEquals(FormV2SubmissionErrorType.SERVER_ERROR, viewModel.submissionErrors.first())
        assertTrue(viewModel.canSaveDraft)
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
        coVerify { restApi.postFormSubmissionV2(capture(requests)) }
        assertEquals(2, requests.size)
        assertEquals(1, requests.map { it.id }.distinct().size)
        coVerify(exactly = 2) { draftDao.upsert(any()) }
    }

    @Test
    fun `validation failure does not save or post a submission`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        runCurrent()

        viewModel.submitForm()
        runCurrent()

        assertEquals(
            FormV2SubmissionState.ValidationError("q1", "An answer is required."),
            viewModel.submissionState.value
        )
        coVerify(exactly = 0) { draftDao.upsert(any()) }
        coVerify(exactly = 0) { restApi.postFormSubmissionV2(any()) }
    }

    @Test
    fun `pending submission locks editing and ignores repeated submit until failure`() = runTest(testDispatcher) {
        val response = CompletableDeferred<NetworkResult<FormSubmissionV2>>()
        coEvery { restApi.postFormSubmissionV2(any()) } coAnswers { response.await() }
        val viewModel = createViewModel()
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

        viewModel.submitForm()
        assertFalse(viewModel.canEditAnswers)
        assertFalse(viewModel.canSubmit)
        viewModel.submitForm()
        runCurrent()
        coVerify(exactly = 1) { restApi.postFormSubmissionV2(any()) }

        response.complete(NetworkResult.Failure(ByteArray(0), 500))
        runCurrent()
        assertTrue(viewModel.canEditAnswers)
        assertTrue(viewModel.canSubmit)
        assertEquals("Headache", viewModel.answerState.getAnswer("q1")?.textAnswer)
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `successful POST with cleanup failure cannot be edited or submitted again`() = runTest(testDispatcher) {
        coEvery { restApi.postFormSubmissionV2(any()) } returns NetworkResult.Success(submission(), 201)
        coEvery { draftDao.deleteDraft(any(), any()) } throws IllegalStateException("Database unavailable")
        val viewModel = createViewModel()
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

        viewModel.submitForm()
        runCurrent()

        assertEquals(
            FormV2SubmissionState.Error("Form submitted, but the local draft could not be removed."),
            viewModel.submissionState.value
        )
        assertFalse(viewModel.canEditAnswers)
        assertFalse(viewModel.canSubmit)
        assertFalse(viewModel.canSaveDraft)
        viewModel.submitForm()
        runCurrent()
        coVerify(exactly = 1) { restApi.postFormSubmissionV2(any()) }
    }

    @Test
    fun `failed draft write prevents POST and unlocks editing`() = runTest(testDispatcher) {
        coEvery { draftDao.upsert(any()) } throws IllegalStateException("Database unavailable")
        val viewModel = createViewModel()
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

        viewModel.submitForm()
        runCurrent()

        assertEquals(
            FormV2SubmissionState.Error("Unable to save form before submission."),
            viewModel.submissionState.value
        )
        assertTrue(viewModel.canEditAnswers)
        coVerify(exactly = 0) { restApi.postFormSubmissionV2(any()) }
    }

    @Test
    fun `restored draft language is preserved when no language is selected`() = runTest(testDispatcher) {
        val draft = FormV2Draft(
            draftId = "draft-1",
            patientId = "patient-1",
            formTemplateId = "template-1",
            formTemplateVersion = 1,
            formTemplate = template(),
            answers = emptyList(),
            language = "French",
            createdAt = 1,
            updatedAt = 1,
            submissionId = "saved-submission-id"
        )
        coEvery { draftDao.getDraft("patient-1", "draft-1") } returns draft
        coEvery { restApi.postFormSubmissionV2(any()) } returns NetworkResult.Failure(ByteArray(0), 500)
        val viewModel = createViewModel()
        runCurrent()
        assertEquals("French", viewModel.language)
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

        viewModel.submitForm()
        runCurrent()

        coVerify { draftDao.upsert(match { it.language == "French" }) }
        coVerify {
            restApi.postFormSubmissionV2(match {
                it.lang == "French" && it.id == "saved-submission-id"
            })
        }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `reopening a draft uses its saved template snapshot when the server template has changed`() =
        runTest(testDispatcher) {
            val savedAnswers = listOf(
                FormAnswerV2(questionId = "q1", answer = AnswerV2.createTextAnswer("Headache"))
            )
            val savedTemplate = template()
            val draft = FormV2Draft(
                draftId = "draft-1",
                patientId = "patient-1",
                formTemplateId = "template-1",
                formTemplateVersion = savedTemplate.version,
                formTemplate = savedTemplate,
                answers = savedAnswers,
                language = "French",
                createdAt = 1,
                updatedAt = 1,
                submissionId = "saved-submission-id"
            )
            coEvery { draftDao.getDraft("patient-1", "draft-1") } returns draft
            coEvery { restApi.getFormTemplateV2("template-1") } returns
                NetworkResult.Success(template().copy(version = savedTemplate.version + 1), 200)

            val viewModel = createViewModel()
            runCurrent()

            assertEquals(FormV2RenderingState.Success(savedTemplate), viewModel.state.value)
            assertFalse(viewModel.hasUnsavedChanges)
            assertTrue(viewModel.hasSavedDraft)
            assertTrue(viewModel.canDeleteDraft)
            assertEquals("Headache", viewModel.answerState.getAnswer("q1")?.textAnswer)
            assertEquals("French", viewModel.language)
            viewModel.answerState.removeAnswer("q1")
            assertTrue(viewModel.hasUnsavedChanges)
            coVerify(exactly = 0) { restApi.getFormTemplateV2("template-1") }
        }

    @Test
    fun `reopened draft shows the newer template notice only when its form has a newer cached version`() =
        runTest(testDispatcher) {
            val draftTemplate = template()
            coEvery { draftDao.getDraft("patient-1", "draft-1") } returns FormV2Draft(
                draftId = "draft-1",
                patientId = "patient-1",
                formTemplateId = "template-1",
                formTemplateVersion = draftTemplate.version,
                formTemplate = draftTemplate,
                answers = emptyList(),
                createdAt = 1,
                updatedAt = 1
            )
            val otherForm = draftTemplate.classification.copy(id = "class-2")
            data class Case(val name: String, val availableTemplate: FormTemplateV2, val expectedNotice: Boolean)
            val cases = listOf(
                Case(
                    name = "same form has a newer version",
                    availableTemplate = draftTemplate.copy(id = "template-2", version = 2),
                    expectedNotice = true
                ),
                Case(
                    name = "draft version is still the newest",
                    availableTemplate = draftTemplate,
                    expectedNotice = false
                ),
                Case(
                    name = "only another form has a newer version",
                    availableTemplate = draftTemplate.copy(id = "template-3", version = 2, classification = otherForm),
                    expectedNotice = false
                ),
            )

            for (case in cases) {
                coEvery { templateDao.getAvailableTemplates() } returns listOf(
                    FormTemplateV2Entity(case.availableTemplate.id, case.availableTemplate, availableForNewForms = true)
                )

                val viewModel = createViewModel()
                runCurrent()

                assertEquals(
                    FormV2RenderingState.Success(draftTemplate, hasNewerTemplate = case.expectedNotice),
                    viewModel.state.value,
                    case.name
                )
            }
        }

    @Test
    fun `explicit language selection overrides draft language without losing answers or submission ID`() =
        runTest(testDispatcher) {
            val savedAnswers = listOf(
                FormAnswerV2(questionId = "q1", answer = AnswerV2.createTextAnswer("Headache"))
            )
            val draft = FormV2Draft(
                draftId = "draft-1",
                patientId = "patient-1",
                formTemplateId = "template-1",
                formTemplateVersion = 1,
                formTemplate = template(),
                answers = savedAnswers,
                language = "French",
                createdAt = 1,
                updatedAt = 1,
                submissionId = "saved-submission-id"
            )
            coEvery { draftDao.getDraft("patient-1", "draft-1") } returns draft
            coEvery { restApi.postFormSubmissionV2(any()) } returns NetworkResult.Failure(ByteArray(0), 500)

            for (selection in listOf("English", "swahili")) {
                val viewModel = createViewModel(language = selection)
                runCurrent()

                assertEquals(selection, viewModel.language)
                assertEquals("Headache", viewModel.answerState.getAnswer("q1")?.textAnswer)
                viewModel.submitForm()
                runCurrent()

                coVerify { draftDao.upsert(match {
                    it.language == selection && it.answers == savedAnswers &&
                        it.submissionId == "saved-submission-id"
                }) }
                coVerify { restApi.postFormSubmissionV2(match {
                    it.lang == selection && it.id == "saved-submission-id" && it.answers == savedAnswers
                }) }
            }
            coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
        }

    @Test
    fun `lowercase language is saved and submitted using the Platform spelling`() = runTest(testDispatcher) {
        coEvery { restApi.postFormSubmissionV2(any()) } returns NetworkResult.Failure(ByteArray(0), 500)
        val viewModel = createViewModel(language = "french")
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

        viewModel.submitForm()
        runCurrent()

        assertEquals("French", viewModel.language)
        coVerify { draftDao.upsert(match { it.language == "French" && it.submissionId != null }) }
        coVerify(exactly = 1) { restApi.postFormSubmissionV2(match { it.lang == "French" }) }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `unavailable language retains draft and does not submit in another language`() = runTest(testDispatcher) {
        val viewModel = createViewModel(language = "missing")
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

        viewModel.submitForm()
        runCurrent()

        assertTrue(viewModel.submissionState.value is FormV2SubmissionState.Error)
        assertTrue(viewModel.canEditAnswers)
        coVerify { draftDao.upsert(match { it.language == "missing" }) }
        coVerify(exactly = 0) { restApi.postFormSubmissionV2(any()) }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `submission uses cached template languages when language endpoint fails`() = runTest(testDispatcher) {
        coEvery { restApi.getFormTemplateLanguagesV2("template-1") } returns
            NetworkResult.Failure(ByteArray(0), 503)
        coEvery { restApi.postFormSubmissionV2(any()) } returns NetworkResult.Failure(ByteArray(0), 503)
        val viewModel = createViewModel(language = "french")
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

        viewModel.submitForm()
        runCurrent()

        assertTrue(viewModel.submissionState.value is FormV2SubmissionState.Error)
        assertTrue(viewModel.canSubmit)
        assertEquals(FormV2SubmissionErrorType.SERVER_ERROR, viewModel.submissionErrors.first())
        coVerify { draftDao.upsert(match { it.language == "French" }) }
        coVerify(exactly = 0) { restApi.getFormTemplateLanguagesV2(any()) }
        coVerify(exactly = 1) { restApi.postFormSubmissionV2(match { it.lang == "French" }) }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `connection failure offers a choice and permits retry with the same ID`() = runTest(testDispatcher) {
        coEvery { restApi.postFormSubmissionV2(any()) } throws IOException("Offline")
        var queuedDraft: FormV2Draft? = null
        coEvery { draftDao.upsert(any()) } coAnswers {
            queuedDraft = firstArg<FormV2Draft>()
        }
        val viewModel = createViewModel()
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

        val errorEvent = async { viewModel.submissionErrors.first() }
        viewModel.submitForm()
        runCurrent()
        assertEquals(FormV2SubmissionState.Error("Offline"), viewModel.submissionState.value)
        assertEquals(FormV2SubmissionErrorType.NETWORK_ERROR, errorEvent.await())
        coVerify(exactly = 1) { draftDao.upsert(any()) }
        assertFalse(queuedDraft!!.submissionId.isNullOrBlank())
        assertEquals("Headache", queuedDraft!!.answers.single().answer.textAnswer)
        assertTrue(viewModel.canEditAnswers)
        assertTrue(viewModel.canSubmit)
        val requestId = queuedDraft!!.submissionId
        coEvery { restApi.getFormTemplateLanguagesV2("template-1") } returns NetworkResult.Success(
            FormTemplateLanguagesV2Response(listOf("English")), 200
        )
        coEvery { restApi.postFormSubmissionV2(any()) } returns NetworkResult.Success(submission(), 201)
        viewModel.submitForm()
        runCurrent()
        coVerify { restApi.postFormSubmissionV2(match { it.id == requestId }) }
        assertEquals(FormV2SubmissionState.Submitted, viewModel.submissionState.value)
    }

    @Test
    fun `POST connection failure saves an editable draft with the same request ID and language`() = runTest(testDispatcher) {
        val postRequest = CompletableDeferred<CreateFormSubmissionRequestV2>()
        val (api, server) = MockWebServerUtils.createRestApiWithServerBlock {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.method) {
                    "GET" -> MockResponse().setBody("""{"langVersions":["French"]}""")
                    "POST" -> {
                        postRequest.complete(Gson().fromJson(
                            request.body.readUtf8(), CreateFormSubmissionRequestV2::class.java
                        ))
                        MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        try {
            restApi = api
            coEvery { templateDao.getTemplate("template-1") } returns FormTemplateV2Entity("template-1", template())
            val viewModel = createViewModel(language = "french")
            runCurrent()
            viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

            viewModel.submitForm()
            val state = viewModel.submissionState.first {
                it != FormV2SubmissionState.Idle && it != FormV2SubmissionState.Submitting
            }

            assertTrue(state is FormV2SubmissionState.Error)
            assertEquals(FormV2SubmissionErrorType.NETWORK_ERROR, viewModel.submissionErrors.first())
            val request = postRequest.await()
            coVerify { draftDao.upsert(match {
                it.submissionId == request.id &&
                    it.answers == request.answers && it.language == request.lang
            }) }
            coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `saving a draft after submission failure reports write errors and permits retry`() = runTest(testDispatcher) {
        coEvery { restApi.postFormSubmissionV2(any()) } throws IOException("Offline")
        var writes = 0
        coEvery { draftDao.upsert(any()) } coAnswers {
            writes++
            if (writes > 1) error("Storage full")
        }
        val viewModel = createViewModel()
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

        viewModel.submitForm()
        runCurrent()
        assertEquals(FormV2SubmissionErrorType.NETWORK_ERROR, viewModel.submissionErrors.first())
        viewModel.saveDraft()?.join()

        assertEquals(FormV2DraftSaveState.Error, viewModel.draftSaveState.value)
        assertTrue(viewModel.canEditAnswers)
        assertTrue(viewModel.canSubmit)
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `SMS setup failures and timeout retain drafts and report actionable errors`() = runTest(testDispatcher) {
        val failures = listOf(
            SmsSetupException(
                SmsSetupException.Reason.MISSING_RELAY
            ) to FormV2SubmissionErrorType.SMS_RELAY_MISSING,
            SmsSetupException(
                SmsSetupException.Reason.MISSING_PERMISSION
            ) to FormV2SubmissionErrorType.SMS_PERMISSION_MISSING,
            SMSTimeoutException("Timeout") to
                FormV2SubmissionErrorType.SMS_TIMEOUT
        )
        for ((cause, expected) in failures) {
            val context = mockk<android.content.Context>(relaxed = true)
            val preferences = mockk<android.content.SharedPreferences>(relaxed = true)
            every { preferences.getString(UserViewModel.RELAY_PHONE_NUMBER, null) } returns "+15555555555"
            val urls = mockk<com.cradleplatform.neptune.manager.UrlManager>()
            every { urls.formsV2Submissions } returns "https://example.test/api/forms/v2/submissions"
            val reporter = mockk<com.cradleplatform.neptune.http_sms_service.sms.SmsStateReporter>(relaxed = true)
            every { reporter.stateToCollect } returns mockk(relaxed = true)
            val processor = mockk<com.cradleplatform.neptune.http_sms_service.sms.utils.SMSDataProcessor>()
            // Exercise RestApi's real NetworkException return without MockK unboxing the value class.
            every { processor.processRequestDataToJSON(any(), any(), any(), any()) } throws cause
            val smsApi = RestApi(context, preferences, urls, mockk(), reporter,
                mockk(relaxed = true), mockk(relaxed = true), processor)
            val viewModel = createViewModel(submissionApi = smsApi)
            runCurrent()
            viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

            viewModel.submitForm(Protocol.SMS)
            runCurrent()

            assertEquals(expected, viewModel.submissionErrors.first(), viewModel.submissionState.value.toString())
            assertTrue(viewModel.canSaveDraft)
            assertTrue(viewModel.canSubmit)
            coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
        }
    }

    @Test
    fun `authentication failure while posting requests login`() = runTest(testDispatcher) {
        coEvery { restApi.postFormSubmissionV2(any()) } returns NetworkResult.Failure(ByteArray(0), 401)
        val viewModel = createViewModel()
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

        viewModel.submitForm()
        runCurrent()

        assertEquals(FormV2SubmissionErrorType.AUTH_ERROR, viewModel.submissionErrors.first())
        assertTrue(viewModel.canSaveDraft)
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `forbidden submission request reports a permission error and retains the draft`() =
        runTest(testDispatcher) {
            coEvery { restApi.postFormSubmissionV2(any()) } returns NetworkResult.Failure(ByteArray(0), 403)
            val viewModel = createViewModel()
            runCurrent()
            viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

            viewModel.submitForm()
            runCurrent()

            assertEquals(FormV2SubmissionErrorType.PERMISSION_ERROR, viewModel.submissionErrors.first())
            assertEquals(FormV2SubmissionState.Error("Server error (403)"), viewModel.submissionState.value)
            assertTrue(viewModel.canSaveDraft)
            assertTrue(viewModel.canEditAnswers)
            coVerify { draftDao.upsert(match { it.answers.single().answer.textAnswer == "Headache" }) }
            coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
        }

    @Test
    fun `offline draft can be reopened and submitted with its saved answers language and ID`() = runTest(testDispatcher) {
        var savedDraft: FormV2Draft? = null
        coEvery { draftDao.upsert(any()) } coAnswers { savedDraft = firstArg() }
        coEvery { draftDao.getDraft("patient-1", "draft-1") } coAnswers { savedDraft }
        coEvery { restApi.postFormSubmissionV2(any()) } throws IOException("Offline")
        val viewModel = createViewModel(language = "French")
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

        viewModel.submitForm()
        runCurrent()
        assertEquals(FormV2SubmissionErrorType.NETWORK_ERROR, viewModel.submissionErrors.first())
        viewModel.saveDraft()?.join()
        assertEquals(FormV2DraftSaveState.Saved, viewModel.draftSaveState.value)
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
        val draft = requireNotNull(savedDraft)
        assertFalse(draft.submissionId.isNullOrBlank())

        val reopenedViewModel = createViewModel()
        runCurrent()
        assertEquals(FormV2RenderingState.Success(draft.formTemplate), reopenedViewModel.state.value)
        assertEquals("French", reopenedViewModel.language)
        assertEquals(draft.answers, reopenedViewModel.answerState.toFormAnswers())
        assertTrue(reopenedViewModel.canSubmit)

        val response = CompletableDeferred<NetworkResult<FormSubmissionV2>>()
        coEvery { restApi.postFormSubmissionV2(any()) } coAnswers { response.await() }
        reopenedViewModel.submitForm()
        runCurrent()
        coVerify(exactly = 2) {
            restApi.postFormSubmissionV2(match {
                it.id == draft.submissionId && it.patientId == draft.patientId &&
                    it.formTemplateId == draft.formTemplateId &&
                    it.lang == draft.language && it.answers == draft.answers
            })
        }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }

        response.complete(NetworkResult.Success(submission().copy(
            id = requireNotNull(draft.submissionId), lang = draft.language
        ), 201))
        runCurrent()
        assertEquals(FormV2SubmissionState.Submitted, reopenedViewModel.submissionState.value)
        assertFalse(reopenedViewModel.canSaveDraft)
        coVerify(exactly = 1) { draftDao.deleteDraft(draft.patientId, draft.draftId) }
    }

    @Test
    fun `non-network submission exception does not queue the draft`() = runTest(testDispatcher) {
        coEvery { restApi.postFormSubmissionV2(any()) } throws IllegalStateException("Invalid response")
        val viewModel = createViewModel()
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

        viewModel.submitForm()
        runCurrent()

        assertEquals(FormV2SubmissionState.Error("Invalid response"), viewModel.submissionState.value)
        assertEquals(FormV2SubmissionErrorType.SERVER_ERROR, viewModel.submissionErrors.first())
        assertTrue(viewModel.canEditAnswers)
        coVerify(exactly = 1) { draftDao.upsert(any()) }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
    }

    @Test
    fun `question feedback starts after submit and clears only when corrected`() = runTest(testDispatcher) {
        val viewModel = createViewModel()
        runCurrent()
        viewModel.refreshValidationError()
        assertEquals(FormV2SubmissionState.Idle, viewModel.submissionState.value)

        viewModel.submitForm()
        runCurrent()
        val requiredError = FormV2SubmissionState.ValidationError("q1", "An answer is required.")
        assertEquals(requiredError, viewModel.submissionState.value)
        viewModel.submitForm()
        runCurrent()
        assertEquals(requiredError, viewModel.submissionState.value)
        viewModel.refreshValidationError()
        assertEquals(requiredError, viewModel.submissionState.value)

        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))
        viewModel.refreshValidationError()
        assertEquals(FormV2SubmissionState.Idle, viewModel.submissionState.value)
        coVerify(exactly = 0) { restApi.postFormSubmissionV2(any()) }
        coVerify(exactly = 0) { draftDao.upsert(any()) }
    }

    @Test
    fun `conditional question error remains until its question is hidden`() = runTest(testDispatcher) {
        val question = template().questions!!.single()
        coEvery { restApi.getFormTemplateV2("template-1") } returns NetworkResult.Success(
            template().copy(
                questions = listOf(
                    question.copy(id = "parent", questionType = QuestionTypeEnum.MULTIPLE_CHOICE, mcOptions = listOf(
                        MCOptionV2("yes", mapOf("English" to "Yes")),
                        MCOptionV2("no", mapOf("English" to "No")),
                    )),
                    question.copy(id = "child", order = 1, visibleCondition = listOf(
                        VisibleConditionV2(0, QRelationalEnum.EQUAL_TO, AnswerV2.createMcAnswer(listOf(0)))
                    )),
                )
            ),
            200
        )
        val viewModel = createViewModel()
        runCurrent()
        viewModel.answerState.setAnswer("parent", AnswerV2.createMcAnswer(listOf(0)))
        viewModel.submitForm()
        runCurrent()
        val requiredError = FormV2SubmissionState.ValidationError("child", "An answer is required.")
        assertEquals(requiredError, viewModel.submissionState.value)

        viewModel.refreshValidationError()
        assertEquals(requiredError, viewModel.submissionState.value)

        viewModel.answerState.setAnswer("parent", AnswerV2.createMcAnswer(listOf(1)))
        viewModel.refreshValidationError()
        assertEquals(FormV2SubmissionState.Idle, viewModel.submissionState.value)
    }

    @Test
    fun `cache failure after accepted POST does not enable resubmission`() = runTest(testDispatcher) {
        coEvery { restApi.postFormSubmissionV2(any()) } returns NetworkResult.Success(submission(), 201)
        coEvery { submissionManager.cacheSubmittedForm(any(), any(), any()) } throws IllegalStateException("Disk full")
        val viewModel = createViewModel()
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))
        viewModel.submitForm()
        runCurrent()
        assertEquals(FormV2SubmissionState.Submitted, viewModel.submissionState.value)
        assertFalse(viewModel.canSubmit)
        viewModel.submitForm()
        coVerify(exactly = 1) { restApi.postFormSubmissionV2(any()) }
    }

    @Test
    fun `separate drafts keep their own submission context through HTTP and SMS retries`() = runTest(testDispatcher) {
        for (protocol in listOf(Protocol.HTTP, Protocol.SMS)) {
            val stored = storeDrafts()
            val requests = mutableListOf<CreateFormSubmissionRequestV2>()
            coEvery { restApi.getFormSubmissionV2(any(), any()) } returns NetworkResult.Failure(ByteArray(0), 404)
            coEvery { restApi.postFormSubmissionV2(any(), protocol) } coAnswers {
                val request = firstArg<CreateFormSubmissionRequestV2>()
                requests.add(request)
                if (requests.size == 1) NetworkResult.Failure(ByteArray(0), 503) else {
                    NetworkResult.Success(submission().copy(id = requireNotNull(request.id)), 201)
                }
            }
            val first = createViewModel(savedState = newFormState())
            val second = createViewModel(savedState = newFormState("French"))
            runCurrent()
            assertEquals(emptyList<FormAnswerV2>(), second.answerState.toFormAnswers())
            first.answerState.setAnswer("q1", AnswerV2.createTextAnswer("First visit"))
            first.saveDraft()?.join()
            second.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Second visit"))
            second.saveDraft()?.join()
            assertEquals(2, stored.size)
            val otherDraft = stored.values.single { it.language == "French" }

            first.submitForm(protocol)
            runCurrent()
            val pending = stored.values.single { it.language == "English" }
            assertEquals(requests.single().id, pending.submissionId)
            assertEquals(otherDraft, stored[otherDraft.draftId])
            first.submitForm(protocol)
            runCurrent()

            assertEquals(FormV2SubmissionState.Submitted, first.submissionState.value)
            assertEquals(2, requests.size)
            assertEquals(requests[0].id, requests[1].id)
            first.saveDraft()?.join()
            assertEquals(listOf(otherDraft), stored.values.toList())
        }
    }

    @Test
    fun `recreation reuses a draft and explicit reopening deletes only the chosen draft`() = runTest(testDispatcher) {
        val stored = storeDrafts()
        val firstState = newFormState()
        val first = createViewModel(savedState = firstState)
        runCurrent()
        first.answerState.setAnswer("q1", AnswerV2.createTextAnswer("First visit"))
        first.saveDraft()?.join()
        val original = stored.values.single()
        val second = createViewModel(savedState = newFormState("French"))
        runCurrent()
        assertFalse(second.hasSavedDraft)
        assertEquals(null, second.answerState.getAnswer("q1"))
        second.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Second visit"))
        second.saveDraft()?.join()
        val other = stored.values.single { it.draftId != original.draftId }

        val restoredState = SavedStateHandle(firstState.keys().associateWith { firstState.get<Any?>(it) })
        val recreated = createViewModel(savedState = restoredState)
        val reopened = createViewModel(savedState = newFormState().apply {
            set(FormV2RenderingActivity.EXTRA_DRAFT_ID, other.draftId)
        })
        runCurrent()
        assertEquals("First visit", recreated.answerState.getAnswer("q1")?.textAnswer)
        assertEquals("Second visit", reopened.answerState.getAnswer("q1")?.textAnswer)
        assertEquals("French", reopened.language)
        recreated.saveDraft()?.join()
        assertEquals(original.createdAt, stored[original.draftId]?.createdAt)
        assertEquals(2, stored.size)
        reopened.deleteDraft()?.join()
        assertEquals(setOf(original.draftId), stored.keys)
    }

    @Test
    fun `missing or mismatched resume targets cannot become new drafts`() = runTest(testDispatcher) {
        val stored = storeDrafts()
        val draft = FormV2Draft(
            draftId = "wrong-template", patientId = "patient-1", formTemplateId = "other",
            formTemplateVersion = 1, formTemplate = template().copy(id = "other"),
            answers = emptyList(), createdAt = 0, updatedAt = 0
        )
        stored[draft.draftId] = draft
        stored["other-patient"] = draft.copy(draftId = "other-patient", patientId = "patient-2")
        for (id in listOf("missing", "wrong-template", "other-patient")) {
            val model = createViewModel(savedState = newFormState().apply {
                set(FormV2RenderingActivity.EXTRA_DRAFT_ID, id)
            })
            runCurrent()
            assertTrue(model.state.value is FormV2RenderingState.Error)
            assertFalse(model.canSaveDraft)
            assertFalse(model.canSubmit)
            model.saveDraft()
            model.submitForm()
        }
        coVerify(exactly = 0) { restApi.getFormTemplateV2(any()) }
        coVerify(exactly = 0) { draftDao.upsert(any()) }
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
        coVerify(exactly = 0) { restApi.postFormSubmissionV2(any(), any()) }
    }

    private fun newFormState(language: String? = null) = SavedStateHandle(mapOf(
        FormTemplateDetailV2ViewModel.EXTRA_TEMPLATE_ID to "template-1",
        FormTemplateListV2Activity.EXTRA_PATIENT_ID to "patient-1",
        FormV2RenderingActivity.EXTRA_LANGUAGE to language
    ))

    private fun storeDrafts(): MutableMap<String, FormV2Draft> {
        val stored = mutableMapOf<String, FormV2Draft>()
        coEvery { draftDao.getDraft(any(), any()) } coAnswers {
            stored[secondArg<String>()]?.takeIf { it.patientId == firstArg<String>() }
        }
        coEvery { draftDao.upsert(any()) } answers {
            val draft = firstArg<FormV2Draft>()
            stored[draft.draftId] = draft
        }
        coEvery { draftDao.deleteDraft(any(), any()) } coAnswers {
            val id = secondArg<String>()
            if (stored[id]?.patientId == firstArg<String>()) {
                stored.remove(id)
                1
            } else 0
        }
        return stored
    }

    private fun createViewModel(
        patientId: String? = "patient-1",
        language: String? = null,
        editingSubmissionId: String? = null,
        submissionApi: RestApi = restApi,
        savedState: SavedStateHandle? = null
    ) = FormV2RenderingViewModel(
        submissionApi,
        draftDao,
        FormTemplateV2Manager(restApi, templateDao),
        submissionManager,
        savedState ?: SavedStateHandle(mapOf(
            "form_v2_active_draft_id" to "draft-1",
            FormTemplateDetailV2ViewModel.EXTRA_TEMPLATE_ID to "template-1",
            FormTemplateListV2Activity.EXTRA_PATIENT_ID to patientId,
            FormV2RenderingActivity.EXTRA_LANGUAGE to language,
            FormV2RenderingActivity.EXTRA_EDIT_SUBMISSION_ID to editingSubmissionId,
        )),
    )

    private fun template() = FormTemplateV2(
        id = "template-1",
        availableLanguages = listOf("English", "French", "swahili"),
        version = 1,
        classification = FormClassificationV2(
            "class-1", mapOf("English" to "Antenatal", "French" to "Antenatal", "swahili" to "Antenatal"), null
        ),
        dateCreated = 1700000000L,
        questions = listOf(FormTemplateQuestionV2(
            id = "q1",
            formTemplateId = "template-1",
            questionType = QuestionTypeEnum.STRING,
            order = 0,
            questionText = mapOf("English" to "Symptoms", "French" to "Symptoms", "swahili" to "Symptoms"),
            questionStringId = null,
            categoryIndex = null,
            required = true,
            allowFutureDates = null,
            allowPastDates = null,
            stringMaxLength = null,
            stringMaxLines = null,
            numMin = null,
            numMax = null,
            units = null,
            userQuestionId = null,
            mcOptions = null,
        )),
    )

    @Test
    fun `SMS submission uses cached language without any HTTP language lookup`() = runTest(testDispatcher) {
        coEvery { restApi.postFormSubmissionV2(any(), Protocol.SMS) } returns
            NetworkResult.Success(submission(), 201)
        val viewModel = createViewModel(language = "French")
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("answer"))

        viewModel.submitForm(Protocol.SMS)
        runCurrent()

        coVerify(exactly = 0) { restApi.getFormTemplateLanguagesV2(any()) }
        coVerify(exactly = 1) {
            restApi.postFormSubmissionV2(match { it.lang == "French" && !it.id.isNullOrBlank() }, Protocol.SMS)
        }
        coVerify(exactly = 1) { draftDao.deleteDraft("patient-1", "draft-1") }
    }

    @Test
    fun `SMS validation failure retains draft and stable submission ID`() = runTest(testDispatcher) {
        coEvery { restApi.getFormSubmissionV2(any()) } throws IOException("HTTP unavailable")
        coEvery { restApi.getFormSubmissionV2(any(), Protocol.SMS) } returns NetworkResult.Failure(ByteArray(0), 404)
        coEvery { restApi.postFormSubmissionV2(any(), Protocol.SMS) } returns
            NetworkResult.Failure("invalid answers".toByteArray(), 422)
        val viewModel = createViewModel()
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("answer"))
        viewModel.submitForm(Protocol.SMS)
        runCurrent()
        viewModel.submitForm(Protocol.SMS)
        runCurrent()

        val requests = mutableListOf<CreateFormSubmissionRequestV2>()
        coVerify(exactly = 2) { restApi.postFormSubmissionV2(capture(requests), Protocol.SMS) }
        assertEquals(requests[0].id, requests[1].id)
        assertFalse(requests[0].id.isNullOrBlank())
        coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
        assertTrue(viewModel.submissionState.value is FormV2SubmissionState.Error)
    }

    private fun submission() = FormSubmissionV2(
        id = "submission-1",
        formTemplateId = "template-1",
        patientId = "patient-1",
        userId = 1,
        dateSubmitted = 0,
        lastEdited = 0,
        lang = "English",
        archived = false,
    )

    private fun editableSubmission(answer: String = "Existing", revision: Long = 3) = com.cradleplatform.neptune.model.FormSubmissionWithAnswersV2(
        "submission-1", "template-1", "patient-1", 1, 100, 100, "English", false,
        listOf(com.cradleplatform.neptune.model.AnswerWithQuestionV2(
            "answer-1", "q1", "submission-1", AnswerV2.createTextAnswer(answer),
            QuestionTypeEnum.STRING, "Symptoms", emptyList(), 0
        )), revision
    )

    private val ageMismatchBody = """{"description":"Age does not match date of birth"}""".toByteArray()

    @Test
    fun `server 422 on submit shows its message as a validation error and keeps the draft`() =
        runTest(testDispatcher) {
            coEvery { restApi.postFormSubmissionV2(any()) } returns NetworkResult.Failure(ageMismatchBody, 422)
            val viewModel = createViewModel()
            runCurrent()
            viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

            viewModel.submitForm()
            runCurrent()

            assertEquals(
                FormV2SubmissionState.ValidationError(null, "Age does not match date of birth"),
                viewModel.submissionState.value
            )
            coVerify(exactly = 0) { draftDao.deleteDraft(any(), any()) }
        }

    @Test
    fun `server 422 without a description still reports a server error`() = runTest(testDispatcher) {
        coEvery { restApi.postFormSubmissionV2(any()) } returns
            NetworkResult.Failure("not json".toByteArray(), 422)
        val viewModel = createViewModel()
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Headache"))

        viewModel.submitForm()
        runCurrent()

        assertEquals(FormV2SubmissionState.Error("Server error (422)"), viewModel.submissionState.value)
        assertEquals(FormV2SubmissionErrorType.SERVER_ERROR, viewModel.submissionErrors.first())
    }

    @Test
    fun `server 422 on an edit shows its message and keeps the edited answers`() = runTest(testDispatcher) {
        coEvery { restApi.getFormSubmissionV2("submission-1") } returns
            NetworkResult.Success(editableSubmission(), 200)
        coEvery { restApi.putFormSubmissionV2(any(), any()) } returns NetworkResult.Failure(ageMismatchBody, 422)
        val viewModel = createViewModel(editingSubmissionId = "submission-1")
        runCurrent()
        viewModel.answerState.setAnswer("q1", AnswerV2.createTextAnswer("Changed"))

        viewModel.submitForm()
        runCurrent()

        assertEquals(
            FormV2SubmissionState.ValidationError(null, "Age does not match date of birth"),
            viewModel.submissionState.value
        )
        assertEquals("Changed", viewModel.answerState.getAnswer("q1")?.textAnswer)
    }

    @Test
    fun `server validation message reads only a non-blank description`() {
        assertEquals("Bad age", serverValidationMessage("""{"description":"Bad age"}""".toByteArray()))
        assertEquals(null, serverValidationMessage("""{"description":"  "}""".toByteArray()))
        assertEquals(null, serverValidationMessage("""{"message":"Bad age"}""".toByteArray()))
        assertEquals(null, serverValidationMessage("invalid answers".toByteArray()))
        assertEquals(null, serverValidationMessage(ByteArray(0)))
        assertEquals(null, serverValidationMessage(null))
    }
}
