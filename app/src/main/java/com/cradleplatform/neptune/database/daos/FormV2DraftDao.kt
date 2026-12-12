package com.cradleplatform.neptune.database.daos

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.cradleplatform.neptune.model.FormV2Draft
import kotlinx.coroutines.flow.Flow

@Dao
abstract class FormV2DraftDao {
    /**
     * Inserts or updates one draft without affecting other drafts for the same template.
     *
     * This uses an explicit update instead of REPLACE so the original creation timestamp remains
     * stable while the caller-provided update timestamp and draft contents are replaced.
     */
    @Transaction
    open suspend fun upsert(draft: FormV2Draft) {
        val existing = getDraft(draft.patientId, draft.draftId)
        if (existing == null) {
            insertDraft(draft)
        } else {
            require(existing.formTemplateId == draft.formTemplateId) { "A draft cannot change templates" }
            // A later lifecycle save must not erase the prepared submission context.
            val submissionId = draft.submissionId ?: existing.submissionId
            updateDraft(draft.copy(
                createdAt = existing.createdAt,
                submissionId = submissionId,
                submissionTimeZoneId = if (submissionId == existing.submissionId) {
                    existing.submissionTimeZoneId ?: draft.submissionTimeZoneId
                } else {
                    draft.submissionTimeZoneId
                }
            ))
        }
    }

    @Insert
    protected abstract suspend fun insertDraft(draft: FormV2Draft)

    @Update
    protected abstract suspend fun updateDraft(draft: FormV2Draft)

    @Query("SELECT * FROM FormV2Draft WHERE patientId = :patientId AND draftId = :draftId")
    abstract suspend fun getDraft(patientId: String, draftId: String): FormV2Draft?

    @Query("SELECT * FROM FormV2Draft WHERE patientId = :patientId")
    abstract suspend fun getDraftsByPatientId(patientId: String): List<FormV2Draft>

    @Query("SELECT * FROM FormV2Draft WHERE patientId = :patientId ORDER BY updatedAt DESC, draftId ASC")
    abstract fun observeDraftsByPatientId(patientId: String): Flow<List<FormV2Draft>>

    @Query("SELECT * FROM FormV2Draft ORDER BY updatedAt DESC, draftId ASC")
    abstract fun observeAllDrafts(): Flow<List<FormV2Draft>>

    @Query("DELETE FROM FormV2Draft WHERE patientId = :patientId AND draftId = :draftId")
    abstract suspend fun deleteDraft(patientId: String, draftId: String): Int
}
