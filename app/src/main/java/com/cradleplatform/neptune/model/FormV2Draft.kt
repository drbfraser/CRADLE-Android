package com.cradleplatform.neptune.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverters
import com.cradleplatform.neptune.database.FormV2DraftTypeConverters

/**
 * A locally persisted, unfinished V2 form.
 *
 * Each draft has its own identity, including drafts for the same patient and template.
 * The full template snapshot keeps the questions used by the saved answers
 * available even if the server template changes later. Timestamps are epoch milliseconds.
 */
@Entity(
    indices = [Index(value = ["patientId", "updatedAt"])],
    foreignKeys = [
        ForeignKey(
            entity = Patient::class,
            parentColumns = ["id"],
            childColumns = ["patientId"],
            onUpdate = ForeignKey.CASCADE,
            onDelete = ForeignKey.CASCADE
        )
    ]
)
@TypeConverters(FormV2DraftTypeConverters::class)
data class FormV2Draft(
    @PrimaryKey val draftId: String,
    val patientId: String,
    val formTemplateId: String,
    val formTemplateVersion: Int,
    val formTemplate: FormTemplateV2,
    val answers: List<FormAnswerV2>,
    val language: String = "English",
    val createdAt: Long,
    val updatedAt: Long,
    /** Stable client-generated ID reused if a POST response is lost and the user retries */
    val submissionId: String? = null,
    /** Time zone used to normalize dates for this submission attempt; absent on older drafts. */
    val submissionTimeZoneId: String? = null
) {
    init {
        require(draftId.isNotBlank()) { "A draft requires its own ID" }
        require(patientId.isNotBlank()) { "A draft requires a patient ID" }
        require(formTemplateId.isNotBlank() && formTemplateId == formTemplate.id) {
            "Draft template ID must match its snapshot"
        }
        require(formTemplateVersion == formTemplate.version) {
            "Draft template version must match its snapshot"
        }
        require(updatedAt >= createdAt) { "A draft cannot be updated before it was created" }
    }
}
