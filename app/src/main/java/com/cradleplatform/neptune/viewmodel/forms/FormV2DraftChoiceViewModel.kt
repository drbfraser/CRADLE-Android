package com.cradleplatform.neptune.viewmodel.forms

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cradleplatform.neptune.database.daos.FormV2DraftDao
import com.cradleplatform.neptune.model.FormV2Draft
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed class FormV2DraftChoiceState {
    object Loading : FormV2DraftChoiceState()
    data class Choices(val drafts: List<FormV2Draft>, val missingDraft: Boolean = false) : FormV2DraftChoiceState()
    object Error : FormV2DraftChoiceState()
    data class Open(val draft: FormV2Draft?) : FormV2DraftChoiceState()
    object Finished : FormV2DraftChoiceState()
}

@HiltViewModel
class FormV2DraftChoiceViewModel @Inject constructor(
    private val draftDao: FormV2DraftDao,
    savedStateHandle: SavedStateHandle
) : ViewModel() {
    private val patientId: String = requireNotNull(savedStateHandle[PATIENT_ID])
    private val templateId: String = requireNotNull(savedStateHandle[TEMPLATE_ID])
    private val classificationId: String? = savedStateHandle[CLASSIFICATION_ID]
    private var autoOpenWhenEmpty = true
    private val _state = MutableStateFlow<FormV2DraftChoiceState>(FormV2DraftChoiceState.Loading)
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch { loadDrafts() }
    }

    fun retry() {
        if (_state.value != FormV2DraftChoiceState.Error) return
        _state.value = FormV2DraftChoiceState.Loading
        viewModelScope.launch { loadDrafts() }
    }

    fun startNew() {
        if (_state.value is FormV2DraftChoiceState.Choices) {
            _state.value = FormV2DraftChoiceState.Open(null)
        }
    }

    fun continueDraft(draftId: String) {
        val choices = _state.value as? FormV2DraftChoiceState.Choices ?: return
        if (choices.drafts.none { it.draftId == draftId }) return
        autoOpenWhenEmpty = false
        _state.value = FormV2DraftChoiceState.Loading
        viewModelScope.launch {
            try {
                val draft = draftDao.getDraft(patientId, draftId)
                if (draft != null && matches(draft)) {
                    _state.value = FormV2DraftChoiceState.Open(draft)
                } else {
                    loadDrafts(missingDraft = true)
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                _state.value = FormV2DraftChoiceState.Error
            }
        }
    }

    fun consumeOpen() {
        _state.value = FormV2DraftChoiceState.Finished
    }

    private suspend fun loadDrafts(missingDraft: Boolean = false) {
        try {
            val drafts = draftDao.getDraftsByPatientId(patientId).filter(::matches)
                .sortedWith(compareByDescending<FormV2Draft> { it.updatedAt }.thenBy { it.draftId })
            _state.value = if (drafts.isEmpty() && autoOpenWhenEmpty) {
                FormV2DraftChoiceState.Open(null)
            } else {
                FormV2DraftChoiceState.Choices(drafts, missingDraft = missingDraft)
            }
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            _state.value = FormV2DraftChoiceState.Error
        }
    }

    private fun matches(draft: FormV2Draft): Boolean = draft.patientId == patientId &&
        if (classificationId.isNullOrBlank()) {
            draft.formTemplateId == templateId
        } else {
            draft.formTemplateId == templateId || draft.formTemplate.classification.id == classificationId
        }

    companion object {
        const val PATIENT_ID = "draft_choice_patient_id"
        const val TEMPLATE_ID = "draft_choice_template_id"
        const val CLASSIFICATION_ID = "draft_choice_classification_id"
    }
}
