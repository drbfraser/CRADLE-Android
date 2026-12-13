package com.cradleplatform.neptune.adapters.forms

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.cradleplatform.neptune.R
import com.cradleplatform.neptune.model.FormV2Draft
import com.cradleplatform.neptune.model.getTranslation
import com.cradleplatform.neptune.utilities.DateUtil
import java.text.DateFormat
import java.util.Date

class DraftFormsV2Adapter(
    private val drafts: List<FormV2Draft>,
    private val patientNames: Map<String, String>?,
    private val patientNumbers: Map<String, String>?,
    private val onDraftClick: (FormV2Draft) -> Unit
) : RecyclerView.Adapter<DraftFormsV2Adapter.DraftViewHolder>() {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DraftViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.list_item_form_v2_draft, parent, false)
        return DraftViewHolder(view)
    }

    override fun onBindViewHolder(holder: DraftViewHolder, position: Int) {
        val draft = drafts[position]
        val context = holder.itemView.context
        val formName = draft.formTemplate.classification.name.getTranslation(draft.language)
            ?.takeIf { it.isNotBlank() } ?: context.getString(R.string.form_v2_unnamed)
        holder.formName.text = context.getString(
            R.string.form_v2_draft_name_with_version, formName, draft.formTemplateVersion
        )
        holder.patientInfo.visibility = if (patientNames != null) View.VISIBLE else View.GONE
        holder.patientInfo.text = listOfNotNull(
            patientNames?.get(draft.patientId)?.takeIf { it.isNotBlank() },
            patientNumbers?.get(draft.patientId)?.takeIf { it.isNotBlank() }
                ?.let { context.getString(R.string.reading_patient_id, it) }
        ).joinToString(" ")
        holder.updatedAt.text = context.getString(
            R.string.form_v2_draft_last_edited,
            DateUtil.getConciseDateString(draft.updatedAt / 1000, false)
        )
        holder.details.text = context.getString(
            R.string.form_v2_draft_details,
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM).format(Date(draft.createdAt)),
            draft.language,
            draft.formTemplateVersion
        )
        holder.itemView.setOnClickListener { onDraftClick(draft) }
    }

    override fun getItemCount(): Int = drafts.size

    fun getDraftAtPosition(position: Int): FormV2Draft? = drafts.getOrNull(position)

    class DraftViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val formName: TextView = view.findViewById(R.id.form_name)
        val patientInfo: TextView = view.findViewById(R.id.form_draft_patient_info)
        val updatedAt: TextView = view.findViewById(R.id.form_updated_at)
        val details: TextView = view.findViewById(R.id.form_draft_details)
    }
}
