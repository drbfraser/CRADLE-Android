package com.cradleplatform.neptune.activities.forms

import android.app.Dialog
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.cradleplatform.neptune.R
import com.cradleplatform.neptune.model.FormTemplateV2
import com.cradleplatform.neptune.model.getTranslation
import com.cradleplatform.neptune.viewmodel.forms.FormV2DraftChoiceState
import com.cradleplatform.neptune.viewmodel.forms.FormV2DraftChoiceViewModel
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@AndroidEntryPoint
class FormV2DraftChoiceDialog : DialogFragment() {
    private val viewModel: FormV2DraftChoiceViewModel by viewModels()
    private lateinit var message: TextView
    private lateinit var list: ListView

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        val padding = (24 * resources.displayMetrics.density).toInt()
        message = TextView(context).apply { setPadding(padding, padding, padding, padding) }
        list = ListView(context)
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(message)
            addView(list, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (240 * resources.displayMetrics.density).toInt()
            ))
        }
        return MaterialAlertDialogBuilder(context)
            .setTitle(getString(R.string.form_v2_draft_choice_title, requireArguments().getString(FORM_NAME)))
            .setView(content)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(getString(R.string.form_v2_older_draft_start_new,
                requireArguments().getInt(VERSION)), null)
            .create()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { render(it) }
            }
        }
    }

    private fun render(state: FormV2DraftChoiceState) {
        val alert = dialog as? AlertDialog ?: return
        alert.setTitle(getString(R.string.form_v2_draft_choice_title, requireArguments().getString(FORM_NAME)))
        val button = alert.getButton(AlertDialog.BUTTON_POSITIVE)
        button.isEnabled = state is FormV2DraftChoiceState.Choices || state == FormV2DraftChoiceState.Error
        button.text = if (state == FormV2DraftChoiceState.Error) {
            getString(R.string.form_submission_retry)
        } else {
            getString(R.string.form_v2_older_draft_start_new, requireArguments().getInt(VERSION))
        }
        button.setOnClickListener {
            if (viewModel.state.value == FormV2DraftChoiceState.Error) viewModel.retry() else viewModel.startNew()
        }
        list.visibility = if (state is FormV2DraftChoiceState.Choices && state.drafts.isNotEmpty()) {
            View.VISIBLE
        } else {
            View.GONE
        }
        when (state) {
            FormV2DraftChoiceState.Loading -> message.setText(R.string.form_v2_draft_choice_loading)
            FormV2DraftChoiceState.Error -> message.setText(R.string.form_v2_draft_choice_error)
            is FormV2DraftChoiceState.Choices -> showChoices(state)
            is FormV2DraftChoiceState.Open -> {
                val args = requireArguments()
                val intent = state.draft?.let { FormV2RenderingActivity.makeDraftIntent(requireContext(), it) }
                    ?: FormV2RenderingActivity.makeNewIntent(requireContext(),
                        requireNotNull(args.getString(FormV2DraftChoiceViewModel.TEMPLATE_ID)),
                        args.getString(FormV2DraftChoiceViewModel.PATIENT_ID), args.getString(LANGUAGE))
                viewModel.consumeOpen()
                startActivity(intent)
                dismiss()
            }
            FormV2DraftChoiceState.Finished -> dismiss()
        }
    }

    private fun showChoices(state: FormV2DraftChoiceState.Choices) {
        val version = requireArguments().getInt(VERSION)
        message.text = if (state.drafts.any { it.formTemplateVersion < version }) {
            (dialog as? AlertDialog)?.setTitle(R.string.form_v2_older_draft_title)
            getString(R.string.form_v2_older_draft_message, requireArguments().getString(FORM_NAME), version)
        } else {
            getString(R.string.form_v2_draft_choice_message)
        }
        if (state.missingDraft) {
            val missingMessage = getString(R.string.form_v2_draft_choice_missing)
            message.text = if (state.drafts.isEmpty()) missingMessage else "$missingMessage\n\n${message.text}"
        }
        val dates = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM)
        val rows = state.drafts.map { draft ->
            getString(R.string.form_v2_draft_choice_row,
                getString(R.string.form_v2_older_draft_continue, draft.formTemplateVersion), draft.language,
                dates.format(Date(draft.updatedAt)), dates.format(Date(draft.createdAt)))
        }
        list.adapter = ArrayAdapter(requireContext(), android.R.layout.simple_list_item_1, rows)
        list.setOnItemClickListener { _, _, position, _ ->
            viewModel.continueDraft(state.drafts[position].draftId)
        }
    }

    companion object {
        private const val TAG = "form_v2_draft_choice"
        private const val VERSION = "version"
        private const val LANGUAGE = "language"
        private const val FORM_NAME = "form_name"

        fun show(activity: AppCompatActivity, template: FormTemplateV2, patientId: String?, language: String?) {
            if (patientId == null) {
                activity.startActivity(FormV2RenderingActivity.makeNewIntent(activity, template.id, null, language))
                return
            }
            val manager = activity.supportFragmentManager
            if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
            FormV2DraftChoiceDialog().apply {
                arguments = Bundle().apply {
                    putString(FormV2DraftChoiceViewModel.PATIENT_ID, patientId)
                    putString(FormV2DraftChoiceViewModel.TEMPLATE_ID, template.id)
                    putString(FormV2DraftChoiceViewModel.CLASSIFICATION_ID, template.classification.id)
                    putInt(VERSION, template.version)
                    putString(LANGUAGE, language)
                    putString(FORM_NAME, template.classification.name.getTranslation(language ?: "English")
                        ?: activity.getString(R.string.form_v2_unnamed))
                }
            }.showNow(manager, TAG)
        }
    }
}
