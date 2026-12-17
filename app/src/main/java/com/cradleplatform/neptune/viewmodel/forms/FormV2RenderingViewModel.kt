package com.cradleplatform.neptune.viewmodel.forms

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cradleplatform.neptune.activities.forms.FormTemplateListV2Activity
import com.cradleplatform.neptune.activities.forms.FormV2RenderingActivity
import com.cradleplatform.neptune.database.daos.FormV2DraftDao
import com.cradleplatform.neptune.http_sms_service.http.NetworkResult
import com.cradleplatform.neptune.http_sms_service.http.SMSTimeoutException
import com.cradleplatform.neptune.http_sms_service.http.SmsSetupException
import com.cradleplatform.neptune.http_sms_service.http.RestApi
import com.cradleplatform.neptune.manager.FormSubmissionV2Manager
import com.cradleplatform.neptune.manager.FormTemplateV2Manager
import com.cradleplatform.neptune.model.AnswerV2
import com.cradleplatform.neptune.model.CreateFormSubmissionRequestV2
import com.cradleplatform.neptune.model.FormAnswerV2
import com.cradleplatform.neptune.model.FormV2Draft
import com.cradleplatform.neptune.model.FormSubmissionV2
import com.cradleplatform.neptune.model.FormSubmissionWithAnswersV2
import com.cradleplatform.neptune.model.FormTemplateV2
import com.cradleplatform.neptune.model.FormV2AnswerState
import com.cradleplatform.neptune.model.FormV2SubmissionComparison
import com.cradleplatform.neptune.model.FormV2SubmissionValidationResult
import com.cradleplatform.neptune.model.FormV2SubmissionValidator
import com.cradleplatform.neptune.model.FormV2Visibility
import com.cradleplatform.neptune.model.ReplaceFormRequestBodyV2
import com.cradleplatform.neptune.utilities.Protocol
import com.cradleplatform.neptune.model.ReplacementFormAnswerV2
import com.google.gson.JsonParseException
import com.google.gson.Gson
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.TimeZone
import java.util.UUID
import javax.inject.Inject

sealed class FormV2RenderingState {
    object Loading : FormV2RenderingState()
    data class Success(
        val template: FormTemplateV2,
        val hasNewerTemplate: Boolean = false
    ) : FormV2RenderingState()
    data class Error(val message: String) : FormV2RenderingState()
}

sealed class FormV2DraftSaveState {
    object Idle : FormV2DraftSaveState()
    object Saving : FormV2DraftSaveState()
    object Saved : FormV2DraftSaveState()
    object Error : FormV2DraftSaveState()
}

sealed class FormV2DraftDeleteState {
    object Idle : FormV2DraftDeleteState()
    object Deleting : FormV2DraftDeleteState()
    object Deleted : FormV2DraftDeleteState()
    object Error : FormV2DraftDeleteState()
}

sealed class FormV2SubmissionState {
    object Idle : FormV2SubmissionState()
    object Submitting : FormV2SubmissionState()
    object Submitted : FormV2SubmissionState()
    data class ValidationError(val questionId: String?, val message: String) : FormV2SubmissionState()
    data class Error(val message: String) : FormV2SubmissionState()
}

@HiltViewModel
class FormV2RenderingViewModel @Inject constructor(
    private val restApi: RestApi,
    private val formV2DraftDao: FormV2DraftDao,
    private val formTemplateManager: FormTemplateV2Manager,
    private val submissionManager: FormSubmissionV2Manager,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val formTemplateId: String = requireNotNull(
        savedStateHandle[FormTemplateDetailV2ViewModel.EXTRA_TEMPLATE_ID]
    ) {
        "FormV2RenderingActivity requires ${FormTemplateDetailV2ViewModel.EXTRA_TEMPLATE_ID} as an Intent extra"
    }

    private val patientId: String? = savedStateHandle[FormTemplateListV2Activity.EXTRA_PATIENT_ID]
    private val requestedDraftId: String? = savedStateHandle[FormV2RenderingActivity.EXTRA_DRAFT_ID]
    private val draftId: String = requestedDraftId ?: savedStateHandle.get<String>(STATE_DRAFT_ID)
        ?: UUID.randomUUID().toString().also { savedStateHandle[STATE_DRAFT_ID] = it }
    private var draftCreatedAt: Long = savedStateHandle.get<Long>(STATE_DRAFT_CREATED_AT)
        ?: System.currentTimeMillis().also { savedStateHandle[STATE_DRAFT_CREATED_AT] = it }
    private val editingSubmissionId: String? = savedStateHandle[FormV2RenderingActivity.EXTRA_EDIT_SUBMISSION_ID]
    val isEditingSubmission: Boolean get() = editingSubmissionId != null
    var editingSubmission: FormSubmissionWithAnswersV2? = null
        private set
    private val requestedLanguage: String? = savedStateHandle.get<String>(FormV2RenderingActivity.EXTRA_LANGUAGE)
        ?.takeIf { it.isNotBlank() }
    private var selectedLanguage: String = requestedLanguage ?: "English"
    val language: String
        get() = selectedLanguage
    private var loadedTemplate: FormTemplateV2? = null

    private val _state = MutableStateFlow<FormV2RenderingState>(FormV2RenderingState.Loading)
    val state: StateFlow<FormV2RenderingState> = _state.asStateFlow()
    val answerState = FormV2AnswerState()
    private val _draftSaveState = MutableStateFlow<FormV2DraftSaveState>(FormV2DraftSaveState.Idle)
    val draftSaveState: StateFlow<FormV2DraftSaveState> = _draftSaveState.asStateFlow()
    private val _draftDeleteState = MutableStateFlow<FormV2DraftDeleteState>(FormV2DraftDeleteState.Idle)
    val draftDeleteState: StateFlow<FormV2DraftDeleteState> = _draftDeleteState.asStateFlow()
    private val _submissionState = MutableStateFlow<FormV2SubmissionState>(FormV2SubmissionState.Idle)
    val submissionState: StateFlow<FormV2SubmissionState> = _submissionState.asStateFlow()
    private val _submissionConflict = MutableStateFlow<FormV2SubmissionConflict?>(null)
    val submissionConflict: StateFlow<FormV2SubmissionConflict?> = _submissionConflict.asStateFlow()
    private val _editSubmissionConflict = MutableStateFlow<FormV2EditSubmissionConflict?>(null)
    val editSubmissionConflict: StateFlow<FormV2EditSubmissionConflict?> = _editSubmissionConflict.asStateFlow()
    private val _submissionErrors = Channel<FormV2SubmissionErrorType>(Channel.BUFFERED)
    val submissionErrors = _submissionErrors.receiveAsFlow()
    private val draftSaveMutex = Mutex()
    private var clearSavedDraftStatusJob: Job? = null
    private var hasSubmitted = false
    var editCacheSaveFailed = false
        private set
    private var submissionId: String? = null
    private var submissionJob: Job? = null
    private var submissionTimeZoneId: String? = null
    private val answerTimeZone: TimeZone
        get() = submissionTimeZoneId?.let(TimeZone::getTimeZone) ?: TimeZone.getDefault()
    private var savedAnswers: Map<String, AnswerV2> = emptyMap()

    private var savedLanguage: String = selectedLanguage
    var hasSavedDraft: Boolean = false
        private set
    private val hasFinishedForm: Boolean
        get() = hasSubmitted || _draftDeleteState.value == FormV2DraftDeleteState.Deleted

    val hasUnsavedChanges: Boolean
        get() = !hasFinishedForm && _state.value is FormV2RenderingState.Success &&
            (answerState.toFormAnswers().associate { it.questionId to it.answer } != savedAnswers ||
                selectedLanguage != savedLanguage)

    val canSaveDraft: Boolean
        get() = !isEditingSubmission && !hasFinishedForm &&
            _draftDeleteState.value != FormV2DraftDeleteState.Deleting &&
            !patientId.isNullOrBlank() &&
            _state.value is FormV2RenderingState.Success

    val canSubmit: Boolean
        get() = (canSaveDraft || canUpdateSubmission) &&
            _submissionState.value != FormV2SubmissionState.Submitting

    private val canUpdateSubmission: Boolean
        get() = isEditingSubmission && !hasFinishedForm &&
            _state.value is FormV2RenderingState.Success && editingSubmission != null

    val canEditAnswers: Boolean
        get() = !hasFinishedForm && _draftDeleteState.value != FormV2DraftDeleteState.Deleting &&
            _submissionState.value != FormV2SubmissionState.Submitting

    val canDeleteDraft: Boolean
        get() = hasSavedDraft && canSubmit && _draftSaveState.value != FormV2DraftSaveState.Saving

    init {
        if (isEditingSubmission) loadSubmissionForEditing() else loadTemplate()
    }

    private fun loadSubmissionForEditing() {
        _state.value = FormV2RenderingState.Loading
        viewModelScope.launch {
            _state.value = try {
                // Cached answers and their revision can be edited offline; PUT detects stale revisions.
                val result = submissionManager.getSubmission(
                    requireNotNull(editingSubmissionId), requireNotNull(patientId)
                )
                require(result is NetworkResult.Success) {
                    when (result) {
                        is NetworkResult.Failure -> when (result.statusCode) {
                            401 -> "Your session has expired. Please log in again."
                            403 -> "You do not have permission to edit this form."
                            else -> "Unable to load this form for editing. Please try again."
                        }
                        else -> "Unable to load this form. Connect to the internet and try again."
                    }
                }
                val submission = result.value
                require(submission.id == editingSubmissionId && submission.patientId == patientId &&
                    submission.formTemplateId == formTemplateId && !submission.archived &&
                    submission.revision != null && submission.revision > 0) { "This form cannot be edited." }
                val templateResult = formTemplateManager.getTemplate(submission.formTemplateId)
                require(templateResult is NetworkResult.Success && templateResult.value.id == formTemplateId &&
                    templateResult.value.questions != null) {
                    "Unable to load the complete form template. Connect to the internet and try again."
                }
                val answers = requireNotNull(submission.answers).map {
                    FormAnswerV2(questionId = it.questionId, answer = it.answer)
                }
                answerState.replaceAnswers(answers)
                selectedLanguage = submission.lang
                savedLanguage = submission.lang
                savedAnswers = answers.associate { it.questionId to it.answer }
                editingSubmission = submission
                loadedTemplate = templateResult.value
                FormV2RenderingState.Success(templateResult.value)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                FormV2RenderingState.Error(exception.message ?: "Unable to load this form for editing.")
            }
        }
    }

    fun retryLoadSubmissionForEditing() {
        if (isEditingSubmission && _state.value is FormV2RenderingState.Error) loadSubmissionForEditing()
    }

    private fun loadTemplate() {
        viewModelScope.launch {
            val savedDraft = try {
                patientId?.let { formV2DraftDao.getDraft(it, draftId) }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.e(javaClass.simpleName, "Failed to load V2 draft", exception)
                _state.value = FormV2RenderingState.Error("Unable to load saved form.")
                return@launch
            }

            if (savedDraft != null) {
                if (savedDraft.draftId != draftId || savedDraft.patientId != patientId ||
                    savedDraft.formTemplateId != formTemplateId
                ) {
                    _state.value = FormV2RenderingState.Error("This draft does not belong to the selected form.")
                    return@launch
                }
                loadedTemplate = savedDraft.formTemplate
                restoreDraft(savedDraft)
                _state.value = FormV2RenderingState.Success(
                    savedDraft.formTemplate,
                    hasNewerTemplate = formTemplateManager.hasNewerTemplate(savedDraft.formTemplate)
                )
                return@launch
            }

            if (requestedDraftId != null) {
                _state.value = FormV2RenderingState.Error("This draft is no longer available.")
                return@launch
            }

            _state.value = when (val result = formTemplateManager.getTemplate(formTemplateId)) {
                is NetworkResult.Success -> {
                    loadedTemplate = result.value
                    FormV2RenderingState.Success(result.value)
                }
                is NetworkResult.Failure -> FormV2RenderingState.Error("Server error (${result.statusCode})")
                is NetworkResult.NetworkException -> FormV2RenderingState.Error(
                    result.cause.message ?: "Network error"
                )
            }
        }
    }

    private fun restoreDraft(draft: FormV2Draft) {
        draftCreatedAt = draft.createdAt
        answerState.replaceAnswers(draft.answers)
        submissionId = draft.submissionId
        submissionTimeZoneId = draft.submissionTimeZoneId
        // Keep the saved language unless the user explicitly selected one for this form.
        selectedLanguage = requestedLanguage ?: draft.language
        rememberSavedDraft(draft)
    }

    /** Saves a patient draft and returns the write job so navigation can wait for it. */
    fun saveDraft(): Job? {
        // Avoid overwriting a stored draft before its answers finish restoring
        if (!canSaveDraft) return null
        val patient = patientId?.takeIf { it.isNotBlank() } ?: return null
        val template = loadedTemplate ?: return null
        // Capture the answers at the save request, before a queued write or further edits
        val draft = createDraft(patient, template, answerState.toFormAnswers())
        clearSavedDraftStatusJob?.cancel()
        _draftSaveState.value = FormV2DraftSaveState.Saving
        return viewModelScope.launch {
            // Keep manual and lifecycle saves in order
            draftSaveMutex.withLock {
                if (hasFinishedForm) {
                    _draftSaveState.value = FormV2DraftSaveState.Idle
                    return@withLock
                }
                _draftSaveState.value = FormV2DraftSaveState.Saving
                try {
                    // The DAO preserves createdAt on updates. Success follows the completed transaction.
                    val currentDraft = draft.copy(
                        submissionId = submissionId,
                        submissionTimeZoneId = submissionTimeZoneId
                    )
                    formV2DraftDao.upsert(currentDraft)
                    rememberSavedDraft(currentDraft)
                    _draftSaveState.value = FormV2DraftSaveState.Saved
                    clearSavedDraftStatusJob = viewModelScope.launch {
                        delay(DRAFT_SAVE_SUCCESS_VISIBLE_MILLIS)
                        if (_draftSaveState.value == FormV2DraftSaveState.Saved) {
                            _draftSaveState.value = FormV2DraftSaveState.Idle
                        }
                    }
                } catch (exception: CancellationException) {
                    throw exception
                } catch (exception: Exception) {
                    Log.e(javaClass.simpleName, "Failed to save V2 draft", exception)
                    _draftSaveState.value = FormV2DraftSaveState.Error
                }
            }
        }
    }

    fun refreshValidationError() {
        val error = _submissionState.value as? FormV2SubmissionState.ValidationError ?: return
        val questionId = error.questionId ?: return
        val template = loadedTemplate ?: return
        val result = FormV2SubmissionValidator.validate(
            template,
            answerState.toFormAnswers(),
            timeZone = answerTimeZone,
            existingDateAnswers = existingEditDates(),
            onlyQuestionId = questionId,
            referenceSeconds = editingSubmission?.dateSubmitted
        )
        _submissionState.value = when (result) {
            is FormV2SubmissionValidationResult.Success -> FormV2SubmissionState.Idle
            is FormV2SubmissionValidationResult.Error ->
                error.copy(questionId = result.questionId, message = result.message)
        }
    }

    fun updateAnswer(questionId: String?, answer: AnswerV2) {
        // Preserve comments because this screen only edits answer values.
        val comment = answerState.getAnswer(questionId)?.comment
            ?: editingSubmission?.answers?.firstOrNull { it.questionId == questionId }?.answer?.comment
        answerState.setAnswer(questionId, answer.copy(comment = answer.comment ?: comment))
    }

    private fun existingEditDates(): Map<String, String> = editingSubmission?.answers.orEmpty().mapNotNull {
        it.answer.dateAnswer?.let { date -> it.questionId to date }
    }.toMap()

    fun getVisibleQuestionIds(): Set<String> = FormV2Visibility.getVisibleQuestionIds(
        loadedTemplate?.questions.orEmpty(), answerState.toFormAnswers(), answerTimeZone
    )

    fun deleteDraft(): Job? {
        if (!canDeleteDraft) return null
        _submissionConflict.value = null
        val patient = patientId ?: return null
        _draftDeleteState.value = FormV2DraftDeleteState.Deleting
        return viewModelScope.launch {
            draftSaveMutex.withLock {
                try {
                    // Serialize deletion with saves so an older write cannot recreate the draft.
                    formV2DraftDao.deleteDraft(patient, draftId)
                    hasSavedDraft = false
                    clearSavedDraftStatusJob?.cancel()
                    _draftDeleteState.value = FormV2DraftDeleteState.Deleted
                } catch (exception: CancellationException) {
                    throw exception
                } catch (exception: Exception) {
                    Log.e(javaClass.simpleName, "Failed to delete V2 draft", exception)
                    _draftDeleteState.value = FormV2DraftDeleteState.Error
                }
            }
        }
    }

    var lastSubmissionProtocol: Protocol = Protocol.HTTP
        private set

    fun submitForm(protocol: Protocol = Protocol.HTTP) {
        if (!canSubmit) return
        lastSubmissionProtocol = protocol
        if (isEditingSubmission) {
            updateSubmittedForm()
            return
        }
        _submissionConflict.value = null
        val patient = patientId?.takeIf { it.isNotBlank() } ?: return
        val template = loadedTemplate ?: return
        val draftAnswers = answerState.toFormAnswers()
        val retrying = submissionId != null
        val timeZone = answerTimeZone
        val newAnswers = if (!retrying) validateAnswers(template, draftAnswers, timeZone) ?: return else null

        _submissionState.value = FormV2SubmissionState.Submitting
        submissionJob?.cancel()
        submissionJob = viewModelScope.launch {
            val requestId = try {
                persistSubmissionDraft(
                    patient, template, draftAnswers, if (retrying) submissionTimeZoneId else timeZone.id
                )
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.e(javaClass.simpleName, "Failed to save V2 form before submission", exception)
                _submissionState.value = FormV2SubmissionState.Error(
                    "Unable to save form before submission."
                )
                return@launch
            }
            try {
                val recoveryRequest = CreateFormSubmissionRequestV2(
                    id = requestId,
                    formTemplateId = template.id,
                    patientId = patient,
                    lang = selectedLanguage,
                    answers = draftAnswers
                )
                // A saved submission may use a language that is no longer in the current template.
                if (retrying && verifyExistingSubmission(recoveryRequest, template, timeZone, allowMissing = true)) {
                    return@launch
                }
                val submissionLanguage = if (protocol == Protocol.SMS) {
                    language
                } else {
                    resolveSubmissionLanguage(template) ?: return@launch
                }
                if (selectedLanguage != submissionLanguage) {
                    selectedLanguage = submissionLanguage
                    persistSubmissionDraft(patient, template, draftAnswers)
                }
                val request = recoveryRequest.copy(lang = submissionLanguage)
                val answers = newAnswers ?: validateAnswers(template, draftAnswers, timeZone) ?: return@launch
                // A legacy draft can acquire a time zone once GET proves no submission exists.
                if (submissionTimeZoneId == null) {
                    persistSubmissionDraft(patient, template, draftAnswers, timeZone.id)
                }
                when (val result = restApi.postFormSubmissionV2(request.copy(answers = answers), protocol)) {
                    is NetworkResult.Success -> completeSubmission(
                        result.value, request.copy(answers = answers), template
                    )
                    is NetworkResult.Failure -> {
                        if (result.statusCode == HTTP_CONFLICT) {
                            verifyExistingSubmission(request, template, timeZone)
                        } else {
                            reportHttpSubmissionError(result.statusCode, result.body)
                        }
                    }
                    is NetworkResult.NetworkException -> reportSubmissionError(
                        result.cause.message ?: "Network error", networkErrorType(result.cause)
                    )
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: IOException) {
                reportSubmissionError(exception.message ?: "Network error", networkErrorType(exception))
            } catch (exception: Exception) {
                Log.e(javaClass.simpleName, "Failed to submit V2 form", exception)
                reportSubmissionError(
                    exception.message ?: "Unable to submit form.", FormV2SubmissionErrorType.SERVER_ERROR
                )
            }
        }
    }
    fun cancelSubmission() {
        if (_submissionState.value != FormV2SubmissionState.Submitting || hasSubmitted) return
        submissionJob?.cancel()
        submissionJob = null
        _submissionState.value = FormV2SubmissionState.Idle
    }

    private fun validateAnswers(
        template: FormTemplateV2,
        answers: List<FormAnswerV2>,
        timeZone: TimeZone
    ): List<FormAnswerV2>? =
        when (val validation = FormV2SubmissionValidator.validate(
            template,
            answers,
            timeZone = timeZone,
            existingDateAnswers = existingEditDates(),
            referenceSeconds = editingSubmission?.dateSubmitted
        )) {
            is FormV2SubmissionValidationResult.Success -> validation.answers
            is FormV2SubmissionValidationResult.Error -> {
                _submissionState.value = FormV2SubmissionState.ValidationError(
                    validation.questionId, validation.message
                )
                null
            }
        }

    private fun updateSubmittedForm() {
        if (!canSubmit) return
        val existing = editingSubmission ?: return
        val template = loadedTemplate ?: return
        val originalAnswers = answerState.toFormAnswers()
        val timeZone = TimeZone.getDefault()
        val answers = validateAnswers(template, originalAnswers, timeZone) ?: return
        val expectedRevision = existing.revision ?: return
        _submissionState.value = FormV2SubmissionState.Submitting
        submissionJob = viewModelScope.launch {
            try {
                val request = CreateFormSubmissionRequestV2(
                    id = existing.id,
                    formTemplateId = existing.formTemplateId,
                    patientId = existing.patientId,
                    lang = existing.lang,
                    answers = answers
                )
                val replacement = ReplaceFormRequestBodyV2(
                    expectedRevision = expectedRevision,
                    answers = answers.map { ReplacementFormAnswerV2(it.questionId, it.answer) }
                )
                when (val result = restApi.putFormSubmissionV2(
                    requireNotNull(existing.id), replacement, lastSubmissionProtocol
                )) {
                    is NetworkResult.Success -> {
                        require(result.value.id == existing.id &&
                            result.value.patientId == existing.patientId &&
                            result.value.formTemplateId == existing.formTemplateId &&
                            !result.value.archived &&
                            (result.value.revision ?: 0) > expectedRevision) {
                            "Unexpected form update response"
                        }
                        completeEditSubmission {
                            submissionManager.cacheSubmittedForm(result.value, request, template)
                        }
                    }
                    is NetworkResult.Failure -> {
                        if (result.statusCode == HTTP_CONFLICT) {
                            recoverEditSubmissionUpdate(request, originalAnswers, template, timeZone)
                        } else {
                            reportEditHttpError(result.statusCode, result.body)
                        }
                    }
                    is NetworkResult.NetworkException -> reportSubmissionError(
                        result.cause.message ?: "Network error", networkErrorType(result.cause)
                    )
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: IOException) {
                reportSubmissionError(exception.message ?: "Network error", networkErrorType(exception))
            } catch (exception: Exception) {
                Log.e(javaClass.simpleName, "Failed to update submitted V2 form", exception)
                _submissionState.value = FormV2SubmissionState.Error(
                    "Unable to update form. Your edits were not saved."
                )
            }
        }
    }

    private suspend fun recoverEditSubmissionUpdate(
        request: CreateFormSubmissionRequestV2,
        originalAnswers: List<FormAnswerV2>,
        template: FormTemplateV2,
        timeZone: TimeZone
    ) {
        when (val result = restApi.getFormSubmissionV2(requireNotNull(request.id), lastSubmissionProtocol)) {
            is NetworkResult.Success -> {
                val server = result.value
                when {
                    server.archived -> {
                        _submissionState.value = FormV2SubmissionState.Error(
                            "This form has been archived and can no longer be updated."
                        )
                    }
                    !FormV2SubmissionComparison.matchesIdentity(request, server) ||
                        server.answers == null || (server.revision ?: 0) <= 0 -> {
                        _submissionState.value = FormV2SubmissionState.Error(
                            "This form is no longer available for editing."
                        )
                    }
                    FormV2SubmissionComparison.matches(request, server) ->
                        completeVerifiedEditSubmission(server, request, template)
                    else -> {
                        _editSubmissionConflict.value = FormV2EditSubmissionConflict(
                            originalAnswers, request, server, timeZone.id
                        )
                        _submissionState.value = FormV2SubmissionState.Error(
                            "This form changed on the server. Review the differences before updating it."
                        )
                    }
                }
            }
            is NetworkResult.Failure -> reportEditHttpError(result.statusCode)
            is NetworkResult.NetworkException -> throw result.cause
        }
    }

    fun confirmEditSubmissionUpdate() {
        val conflict = _editSubmissionConflict.value ?: return
        if (!canSubmit) return
        val template = loadedTemplate ?: return
        _editSubmissionConflict.value = null
        if (answerState.toFormAnswers() != conflict.originalAnswers || language != conflict.request.lang) {
            _submissionState.value = FormV2SubmissionState.Error(
                "Answers changed. Update again to review the latest differences."
            )
            return
        }
        _submissionState.value = FormV2SubmissionState.Submitting
        submissionJob = viewModelScope.launch {
            try {
                val replacement = ReplaceFormRequestBodyV2(
                    requireNotNull(conflict.server.revision),
                    conflict.request.answers.map { ReplacementFormAnswerV2(it.questionId, it.answer) }
                )
                when (val result = restApi.putFormSubmissionV2(
                    requireNotNull(conflict.request.id), replacement, lastSubmissionProtocol
                )) {
                    is NetworkResult.Success -> {
                        require(result.value.id == conflict.request.id &&
                            result.value.patientId == conflict.request.patientId &&
                            result.value.formTemplateId == conflict.request.formTemplateId &&
                            !result.value.archived &&
                            (result.value.revision ?: 0) > replacement.expectedRevision) {
                            "Unexpected form update response"
                        }
                        completeEditSubmission {
                            submissionManager.cacheSubmittedForm(result.value, conflict.request, template)
                        }
                    }
                    is NetworkResult.Failure -> {
                        if (result.statusCode == HTTP_CONFLICT) {
                            recoverEditSubmissionUpdate(
                                conflict.request,
                                conflict.originalAnswers,
                                template,
                                TimeZone.getTimeZone(conflict.timeZoneId)
                            )
                        } else {
                            reportEditHttpError(result.statusCode, result.body)
                        }
                    }
                    is NetworkResult.NetworkException -> throw result.cause
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: IOException) {
                reportSubmissionError(exception.message ?: "Network error", networkErrorType(exception))
            } catch (exception: Exception) {
                Log.e(javaClass.simpleName, "Failed to resolve submitted V2 form edit", exception)
                _submissionState.value = FormV2SubmissionState.Error(
                    "Unable to update form. Your edits were not saved."
                )
            }
        }
    }

    fun cancelEditSubmissionUpdate() {
        _editSubmissionConflict.value = null
    }

    private suspend fun completeVerifiedEditSubmission(
        submission: FormSubmissionWithAnswersV2,
        request: CreateFormSubmissionRequestV2,
        template: FormTemplateV2
    ) = completeEditSubmission {
        submissionManager.cacheVerifiedSubmission(submission, request, template)
    }

    private suspend fun completeEditSubmission(cacheSubmission: suspend () -> Unit) {
        // Once the server accepted the edit, a local cache failure must not enable another PUT.
        hasSubmitted = true
        try {
            cacheSubmission()
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            editCacheSaveFailed = true
            Log.e(javaClass.simpleName, "Failed to cache accepted V2 form edit", exception)
        }
        _submissionState.value = FormV2SubmissionState.Submitted
    }

    private suspend fun reportEditHttpError(statusCode: Int, body: ByteArray? = null) {
        val serverMessage = if (statusCode == HTTP_UNPROCESSABLE_ENTITY) serverValidationMessage(body) else null
        if (serverMessage != null) {
            _submissionState.value = FormV2SubmissionState.ValidationError(null, serverMessage)
            return
        }
        _submissionState.value = FormV2SubmissionState.Error(
            when (statusCode) {
                401 -> "Your session has expired. Please log in again."
                403 -> "You no longer have permission to update this form."
                HTTP_NOT_FOUND -> "This form is no longer available for editing."
                else -> "Server error ($statusCode)"
            }
        )
    }

    /** False permits a fresh POST only after a preflight GET explicitly returns 404. */
    private suspend fun verifyExistingSubmission(
        request: CreateFormSubmissionRequestV2,
        template: FormTemplateV2,
        timeZone: TimeZone,
        allowMissing: Boolean = false
    ): Boolean =
        when (val result = restApi.getFormSubmissionV2(requireNotNull(request.id), lastSubmissionProtocol)) {
            is NetworkResult.Success -> {
                val server = result.value
                val serverLanguageRequest = request.copy(lang = server.lang)
                // Recover old language casing without depending on the current template language list.
                val recoveryRequest = if (request.lang.equals(server.lang, ignoreCase = true) &&
                    FormV2SubmissionComparison.matchesIdentity(serverLanguageRequest, server)
                ) serverLanguageRequest else request
                if (selectedLanguage != recoveryRequest.lang) {
                    selectedLanguage = recoveryRequest.lang
                    persistSubmissionDraft(request.patientId, template, request.answers)
                }
                // Normalize stored dates without applying today's restrictions to a historical submission.
                val comparisonTemplate = template.copy(questions = template.questions?.map {
                    it.copy(allowPastDates = null, allowFutureDates = null)
                })
                val answers = validateAnswers(comparisonTemplate, request.answers, timeZone)
                if (answers != null &&
                    FormV2SubmissionComparison.matches(recoveryRequest.copy(answers = answers), server)
                ) {
                    completeVerifiedSubmission(server, recoveryRequest, template)
                } else if (answers != null) {
                    if (FormV2SubmissionComparison.matchesIdentity(recoveryRequest, server) &&
                        server.answers != null && (server.revision ?: 0) > 0
                    ) {
                        _submissionConflict.value = FormV2SubmissionConflict(
                            recoveryRequest, recoveryRequest.copy(answers = answers), server, timeZone.id
                        )
                    }
                    _submissionState.value = FormV2SubmissionState.Error(
                        "The server form differs from this draft. Your draft was kept; no update was sent."
                    )
                }
                true
            }
            is NetworkResult.Failure -> {
                val canCreate = allowMissing && result.statusCode == HTTP_NOT_FOUND
                if (!canCreate) reportHttpSubmissionError(result.statusCode)
                !canCreate
            }
            is NetworkResult.NetworkException -> throw result.cause
        }

    fun cancelSubmissionUpdate() {
        _submissionConflict.value = null
    }

    /** Sends only the answers reviewed against this server revision. */
    fun confirmSubmissionUpdate() {
        val conflict = _submissionConflict.value ?: return
        if (!canSubmit) return
        val template = loadedTemplate ?: return
        _submissionConflict.value = null
        if (answerState.toFormAnswers() != conflict.draftRequest.answers || language != conflict.draftRequest.lang) {
            _submissionState.value = FormV2SubmissionState.Error("Answers changed. Submit again to review the changes.")
            return
        }
        val timeZone = TimeZone.getTimeZone(conflict.timeZoneId)
        val answers = validateAnswers(conflict.validationTemplate(template), conflict.draftRequest.answers, timeZone)
            ?: return
        _submissionState.value = FormV2SubmissionState.Submitting
        submissionJob = viewModelScope.launch {
            try {
                val request = conflict.draftRequest.copy(answers = answers)
                persistSubmissionDraft(request.patientId, template, conflict.draftRequest.answers, timeZone.id)
                val replacement = ReplaceFormRequestBodyV2(
                    requireNotNull(conflict.server.revision),
                    answers.map { ReplacementFormAnswerV2(it.questionId, it.answer) }
                )
                when (val result = restApi.putFormSubmissionV2(
                    requireNotNull(request.id),
                    replacement,
                    lastSubmissionProtocol
                )) {
                    is NetworkResult.Success -> {
                        require(FormV2SubmissionComparison.matchesIdentity(request, conflict.server) &&
                            result.value.id == request.id && result.value.patientId == request.patientId &&
                            result.value.formTemplateId == request.formTemplateId &&
                            result.value.lang == request.lang && !result.value.archived &&
                            (result.value.revision ?: 0) > replacement.expectedRevision)
                        // Keep the draft if the accepted update cannot be cached locally.
                        submissionManager.cacheSubmittedForm(result.value, request, template)
                        deleteSubmittedDraft(request.patientId)
                    }
                    is NetworkResult.Failure -> {
                        if (result.statusCode == HTTP_CONFLICT) {
                            verifyExistingSubmission(conflict.draftRequest, template, timeZone)
                        } else {
                            reportHttpSubmissionError(result.statusCode, result.body)
                        }
                    }
                    is NetworkResult.NetworkException -> throw result.cause
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: IOException) {
                reportSubmissionError(exception.message ?: "Network error", networkErrorType(exception))
            } catch (exception: Exception) {
                Log.e(javaClass.simpleName, "Failed to update V2 form", exception)
                reportSubmissionError("Unable to complete the update. Your draft was kept.",
                    FormV2SubmissionErrorType.SERVER_ERROR)
            }
        }
    }

    private suspend fun completeSubmission(
        submission: FormSubmissionV2,
        request: CreateFormSubmissionRequestV2,
        template: FormTemplateV2
    ) {
        hasSubmitted = true
        try {
            submissionManager.cacheSubmittedForm(submission, request, template)
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            // A local cache failure must not turn an accepted POST into a retry.
            Log.e(javaClass.simpleName, "Failed to cache submitted V2 form", exception)
        }
        deleteSubmittedDraft(request.patientId)
    }

    private suspend fun completeVerifiedSubmission(
        submission: FormSubmissionWithAnswersV2,
        request: CreateFormSubmissionRequestV2,
        template: FormTemplateV2
    ) {
        try {
            submissionManager.cacheVerifiedSubmission(submission, request, template)
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            Log.e(javaClass.simpleName, "Failed to cache verified V2 form", exception)
            _submissionState.value = FormV2SubmissionState.Error(
                "Form was submitted, but could not be saved locally."
            )
            return
        }
        deleteSubmittedDraft(request.patientId)
    }

    private suspend fun resolveSubmissionLanguage(template: FormTemplateV2): String? {
        val languages = when (val result = formTemplateManager.getSubmissionLanguages(template)) {
            is NetworkResult.Success -> result.value
            is NetworkResult.Failure -> {
                reportHttpSubmissionError(result.statusCode)
                return null
            }
            is NetworkResult.NetworkException -> throw result.cause
        }
        return languages.firstOrNull { it == language }
            ?: languages.firstOrNull { it.equals(language, ignoreCase = true) }
            ?: error("The selected language is no longer available for this form.")
    }

    private fun networkErrorType(cause: Exception): FormV2SubmissionErrorType = when (cause) {
        is SmsSetupException -> when (cause.reason) {
            SmsSetupException.Reason.MISSING_RELAY -> FormV2SubmissionErrorType.SMS_RELAY_MISSING
            SmsSetupException.Reason.MISSING_PERMISSION -> FormV2SubmissionErrorType.SMS_PERMISSION_MISSING
        }
        is SMSTimeoutException -> FormV2SubmissionErrorType.SMS_TIMEOUT
        else -> FormV2SubmissionErrorType.NETWORK_ERROR
    }

    private suspend fun reportHttpSubmissionError(statusCode: Int, body: ByteArray? = null) {
        val serverMessage = if (statusCode == HTTP_UNPROCESSABLE_ENTITY) serverValidationMessage(body) else null
        if (serverMessage != null) {
            // A validation failure: show it on the form, not in the server error dialog.
            _submissionState.value = FormV2SubmissionState.ValidationError(null, serverMessage)
            return
        }
        val errorType = when (statusCode) {
            401 -> FormV2SubmissionErrorType.AUTH_ERROR
            403 -> FormV2SubmissionErrorType.PERMISSION_ERROR
            else -> FormV2SubmissionErrorType.SERVER_ERROR
        }
        reportSubmissionError("Server error ($statusCode)", errorType)
    }

    private suspend fun reportSubmissionError(message: String, errorType: FormV2SubmissionErrorType) {
        _submissionState.value = FormV2SubmissionState.Error(message)
        _submissionErrors.send(errorType)
    }

    private suspend fun persistSubmissionDraft(
        patientId: String,
        template: FormTemplateV2,
        answers: List<FormAnswerV2>,
        timeZoneId: String? = submissionTimeZoneId
    ): String = draftSaveMutex.withLock {
        val requestId = submissionId ?: UUID.randomUUID().toString()
        val draft = createDraft(patientId, template, answers, requestId).copy(
            submissionTimeZoneId = timeZoneId
        )
        formV2DraftDao.upsert(draft)
        rememberSavedDraft(draft)
        submissionId = requestId
        submissionTimeZoneId = timeZoneId
        requestId
    }

    private suspend fun deleteSubmittedDraft(patientId: String) {
        // Prevent a queued onStop() save from recreating a draft after a successful POST.
        hasSubmitted = true
        clearSavedDraftStatusJob?.cancel()
        try {
            draftSaveMutex.withLock {
                formV2DraftDao.deleteDraft(patientId, draftId)
                hasSavedDraft = false
            }
            _submissionState.value = FormV2SubmissionState.Submitted
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            Log.e(javaClass.simpleName, "Failed to remove submitted V2 draft", exception)
            _submissionState.value = FormV2SubmissionState.Error(
                "Form submitted, but the local draft could not be removed."
            )
        }
    }

    private fun rememberSavedDraft(draft: FormV2Draft) {
        hasSavedDraft = true
        savedAnswers = draft.answers.associate { it.questionId to it.answer }
        savedLanguage = draft.language
    }

    private fun createDraft(
        patientId: String,
        template: FormTemplateV2,
        answers: List<FormAnswerV2>,
        submissionId: String? = this.submissionId
    ): FormV2Draft {
        val now = System.currentTimeMillis()
        return FormV2Draft(
            draftId = draftId,
            patientId = patientId,
            formTemplateId = template.id,
            formTemplateVersion = template.version,
            formTemplate = template,
            answers = answers,
            language = selectedLanguage,
            createdAt = draftCreatedAt,
            updatedAt = now,
            submissionId = submissionId,
            submissionTimeZoneId = submissionTimeZoneId
        )
    }

    private companion object {
        const val STATE_DRAFT_ID = "form_v2_active_draft_id"
        const val STATE_DRAFT_CREATED_AT = "form_v2_draft_created_at"
        const val DRAFT_SAVE_SUCCESS_VISIBLE_MILLIS = 3_000L
        const val HTTP_CONFLICT = 409
        const val HTTP_NOT_FOUND = 404
        const val HTTP_UNPROCESSABLE_ENTITY = 422
    }
}

private data class ServerErrorBody(val description: String?)

/** The server's 422 message, or null if the body isn't the usual {"description": ...} JSON. */
internal fun serverValidationMessage(body: ByteArray?): String? = try {
    body?.let { Gson().fromJson(String(it, Charsets.UTF_8), ServerErrorBody::class.java) }
        ?.description
        ?.takeIf { it.isNotBlank() }
} catch (exception: JsonParseException) {
    null
}
