package com.cradleplatform.neptune.viewmodel.forms

import androidx.lifecycle.SavedStateHandle
import com.cradleplatform.neptune.database.daos.FormV2DraftDao
import com.cradleplatform.neptune.model.FormTemplateV2
import com.cradleplatform.neptune.model.FormV2Draft
import com.google.gson.Gson
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class FormV2DraftChoiceViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val dao = mockk<FormV2DraftDao>()
    private val template = Gson().fromJson(
        """{"id":"template-2","version":2,"classification":{"id":"class-1",
            "name":{"English":"Form"}},"questions":[],"archived":false,"dateCreated":1}""",
        FormTemplateV2::class.java
    )

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        coEvery { dao.getDraftsByPatientId("patient-1") } returns emptyList()
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `no matching drafts opens new without writing to the database`() = runTest(dispatcher) {
        coEvery { dao.getDraftsByPatientId(any()) } returns listOf(
            draft("other", classification = "other-class"), draft("other-patient").copy(patientId = "patient-2")
        )
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(FormV2DraftChoiceState.Open(null), vm.state.value)
        assertNoWrites()
    }

    @Test
    fun `all versions and multiple current drafts are sorted by edited time then identity`() = runTest(dispatcher) {
        val old = draft("old", version = 1, updated = 3)
        val currentA = draft("a", updated = 2)
        val currentB = draft("b", updated = 2)
        coEvery { dao.getDraftsByPatientId(any()) } returns listOf(currentB, old, currentA)
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(FormV2DraftChoiceState.Choices(listOf(old, currentA, currentB)), vm.state.value)
        vm.startNew()
        assertEquals(FormV2DraftChoiceState.Open(null), vm.state.value)
        assertNoWrites()
    }

    @Test
    fun `missing classification matches exact template rather than names or null classifications`() =
        runTest(dispatcher) {
            val exact = draft("exact", classification = null)
            val other = draft("other", version = 1, classification = null)
            coEvery { dao.getDraftsByPatientId(any()) } returns listOf(other, exact)
            val vm = viewModel(classification = null)
            advanceUntilIdle()
            assertEquals(FormV2DraftChoiceState.Choices(listOf(exact)), vm.state.value)
        }

    @Test
    fun `lookup failure requires retry instead of silently creating a new form`() = runTest(dispatcher) {
        coEvery { dao.getDraftsByPatientId(any()) } throws IllegalStateException("database unavailable")
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(FormV2DraftChoiceState.Error, vm.state.value)
        vm.startNew()
        assertEquals(FormV2DraftChoiceState.Error, vm.state.value)
        val saved = draft("saved")
        coEvery { dao.getDraftsByPatientId(any()) } returns listOf(saved)
        vm.retry()
        advanceUntilIdle()
        assertEquals(FormV2DraftChoiceState.Choices(listOf(saved)), vm.state.value)
    }

    @Test
    fun `continue reloads the selected identity preserving language and submission context`() = runTest(dispatcher) {
        val saved = draft("saved", version = 1)
        val refreshed = saved.copy(language = "French", submissionId = "pending", submissionTimeZoneId = "UTC")
        coEvery { dao.getDraftsByPatientId(any()) } returns listOf(saved, draft("another"))
        coEvery { dao.getDraft("patient-1", "saved") } returns refreshed
        val vm = viewModel()
        advanceUntilIdle()
        vm.continueDraft("saved")
        advanceUntilIdle()
        assertEquals(FormV2DraftChoiceState.Open(refreshed), vm.state.value)
        vm.consumeOpen()
        assertEquals(FormV2DraftChoiceState.Finished, vm.state.value)
        assertNoWrites()
    }

    @Test
    fun `deleted draft refreshes choices without opening another draft or a new form`() = runTest(dispatcher) {
        coEvery { dao.getDraftsByPatientId(any()) } returns listOf(draft("removed"))
        coEvery { dao.getDraft("patient-1", "removed") } returns null
        val vm = viewModel()
        advanceUntilIdle()
        coEvery { dao.getDraftsByPatientId(any()) } returns emptyList()
        vm.continueDraft("removed")
        advanceUntilIdle()
        assertEquals(FormV2DraftChoiceState.Choices(emptyList(), missingDraft = true), vm.state.value)
        assertNoWrites()
    }

    @Test
    fun `retry after a failed resume never silently creates a new form`() = runTest(dispatcher) {
        coEvery { dao.getDraftsByPatientId(any()) } returns listOf(draft("saved"))
        coEvery { dao.getDraft("patient-1", "saved") } throws IllegalStateException("unavailable")
        val vm = viewModel()
        advanceUntilIdle()
        vm.continueDraft("saved")
        advanceUntilIdle()
        assertEquals(FormV2DraftChoiceState.Error, vm.state.value)
        coEvery { dao.getDraftsByPatientId(any()) } returns emptyList()
        vm.retry()
        advanceUntilIdle()
        assertEquals(FormV2DraftChoiceState.Choices(emptyList(), missingDraft = true), vm.state.value)
        assertNoWrites()
    }

    @Test
    fun `repeated selection and new clicks cannot race an existing resume lookup`() = runTest(dispatcher) {
        val saved = draft("saved")
        val pending = CompletableDeferred<FormV2Draft?>()
        coEvery { dao.getDraftsByPatientId(any()) } returns listOf(saved)
        coEvery { dao.getDraft("patient-1", "saved") } coAnswers { pending.await() }
        val vm = viewModel()
        advanceUntilIdle()
        vm.continueDraft("not-listed")
        assertEquals(FormV2DraftChoiceState.Choices(listOf(saved)), vm.state.value)
        vm.continueDraft("saved")
        runCurrent()
        vm.continueDraft("saved")
        vm.startNew()
        assertEquals(FormV2DraftChoiceState.Loading, vm.state.value)
        pending.complete(saved)
        advanceUntilIdle()
        assertEquals(FormV2DraftChoiceState.Open(saved), vm.state.value)
        coVerify(exactly = 1) { dao.getDraft("patient-1", "saved") }
    }

    @Test
    fun `retry distinguishes missing selection from other remaining drafts`() = runTest(dispatcher) {
        val saved = draft("saved")
        val another = draft("another")
        coEvery { dao.getDraftsByPatientId(any()) } returns listOf(saved, another)
        coEvery { dao.getDraft("patient-1", "saved") } throws IllegalStateException("unavailable")
        val vm = viewModel()
        advanceUntilIdle()
        vm.continueDraft("saved")
        advanceUntilIdle()
        assertEquals(FormV2DraftChoiceState.Error, vm.state.value)
        vm.retry()
        advanceUntilIdle()
        assertEquals(FormV2DraftChoiceState.Choices(listOf(another, saved)), vm.state.value)

        vm.continueDraft("saved")
        advanceUntilIdle()
        coEvery { dao.getDraftsByPatientId(any()) } returns listOf(another)
        vm.retry()
        advanceUntilIdle()
        assertEquals(FormV2DraftChoiceState.Choices(listOf(another), missingDraft = true), vm.state.value)
        assertNoWrites()
    }

    private fun viewModel(classification: String? = "class-1") = FormV2DraftChoiceViewModel(dao,
        SavedStateHandle(mapOf(
            FormV2DraftChoiceViewModel.PATIENT_ID to "patient-1",
            FormV2DraftChoiceViewModel.TEMPLATE_ID to "template-2",
            FormV2DraftChoiceViewModel.CLASSIFICATION_ID to classification
        )))

    private fun draft(
        id: String, version: Int = 2, classification: String? = "class-1", updated: Long = 1
    ): FormV2Draft {
        val snapshot = template.copy(
            id = if (classification == "other-class") "other-template" else "template-$version",
            version = version, classification = template.classification.copy(id = classification))
        return FormV2Draft(id, "patient-1", snapshot.id, version, snapshot, emptyList(),
            createdAt = 1, updatedAt = updated)
    }

    private fun assertNoWrites() {
        coVerify(exactly = 0) { dao.upsert(any()) }
        coVerify(exactly = 0) { dao.deleteDraft(any(), any()) }
    }
}
