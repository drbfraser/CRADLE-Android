package com.cradleplatform.neptune.activities.forms

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.cradleplatform.neptune.R
import com.cradleplatform.neptune.adapters.forms.DraftFormsV2Adapter
import com.cradleplatform.neptune.model.FormV2Draft
import com.cradleplatform.neptune.viewmodel.forms.DraftFormsV2State
import com.cradleplatform.neptune.viewmodel.forms.DraftFormsV2ViewModel
import dagger.hilt.android.AndroidEntryPoint
import it.xabaras.android.recyclerview.swipedecorator.RecyclerViewSwipeDecorator
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@AndroidEntryPoint
class DraftFormsV2Activity : AppCompatActivity() {
    private val viewModel: DraftFormsV2ViewModel by viewModels()
    private var deleteConfirmationDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_draft_forms_v2)
        supportActionBar?.title = getString(R.string.see_draft_forms_v2)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        findViewById<RecyclerView>(R.id.recycler_view).layoutManager = LinearLayoutManager(this)
        setUpDraftFormsRecyclerView()
        findViewById<View>(R.id.retry_button).setOnClickListener { viewModel.loadDrafts() }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collectLatest { state -> updateUIFromState(state) }
            }
        }
    }

    private fun setUpDraftFormsRecyclerView() {
        val recyclerView = findViewById<RecyclerView>(R.id.recycler_view)
        val itemTouchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT) {
            override fun onMove(
                recyclerView: RecyclerView,
                source: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = false

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val adapter = viewHolder.bindingAdapter as? DraftFormsV2Adapter ?: return
                val position = viewHolder.bindingAdapterPosition
                val draft = adapter.getDraftAtPosition(position) ?: return
                // Keep the row until Room confirms deletion, including cancellation or failure.
                adapter.notifyItemChanged(position)
                showDeleteConfirmationDialog(draft)
            }

            override fun onChildDraw(
                c: Canvas,
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                RecyclerViewSwipeDecorator.Builder(
                    c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive
                )
                    .addBackgroundColor(ContextCompat.getColor(this@DraftFormsV2Activity, R.color.redDown))
                    .addActionIcon(R.drawable.baseline_delete)
                    .create()
                    .decorate()
                super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
            }
        })
        itemTouchHelper.attachToRecyclerView(recyclerView)
    }

    private fun showDeleteConfirmationDialog(draft: FormV2Draft) {
        if (deleteConfirmationDialog?.isShowing == true) return
        deleteConfirmationDialog = AlertDialog.Builder(this)
            .setTitle(R.string.form_v2_delete_title)
            .setMessage(R.string.form_v2_delete_message)
            .setPositiveButton(R.string.yes) { _, _ ->
                lifecycleScope.launch {
                    if (!viewModel.deleteDraft(draft)) {
                        Toast.makeText(
                            this@DraftFormsV2Activity, R.string.form_v2_delete_error, Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            .setNegativeButton(R.string.no, null)
            .show()
    }

    override fun onDestroy() {
        deleteConfirmationDialog?.dismiss()
        super.onDestroy()
    }

    private fun updateUIFromState(state: DraftFormsV2State) {
        val recyclerView = findViewById<RecyclerView>(R.id.recycler_view)
        val loadingIndicator = findViewById<View>(R.id.loading_indicator)
        val status = findViewById<TextView>(R.id.status_text)
        val retryButton = findViewById<View>(R.id.retry_button)
        recyclerView.visibility = View.GONE
        loadingIndicator.visibility = View.GONE
        status.visibility = View.GONE
        retryButton.visibility = View.GONE

        when (state) {
            DraftFormsV2State.Loading -> loadingIndicator.visibility = View.VISIBLE
            is DraftFormsV2State.Success -> {
                if (state.drafts.isEmpty()) {
                    status.text = getString(
                        if (viewModel.isAllPatients) R.string.draft_forms_v2_empty_all
                        else R.string.draft_forms_v2_empty
                    )
                    status.visibility = View.VISIBLE
                } else {
                    recyclerView.adapter = DraftFormsV2Adapter(
                        state.drafts, state.patientNames, state.patientNumbers
                    ) { draft ->
                        startActivity(
                            FormV2RenderingActivity.makeIntent(
                                this,
                                draft.formTemplateId,
                                draft.patientId,
                                draft.language
                            )
                        )
                    }
                    recyclerView.visibility = View.VISIBLE
                }
            }
            DraftFormsV2State.Error -> {
                status.text = getString(R.string.draft_forms_v2_load_error)
                status.visibility = View.VISIBLE
                retryButton.visibility = View.VISIBLE
            }
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    companion object {
        fun makeIntent(context: Context, patientId: String? = null): Intent =
            Intent(context, DraftFormsV2Activity::class.java).apply {
                patientId?.let { putExtra(DraftFormsV2ViewModel.EXTRA_PATIENT_ID, it) }
            }
    }
}
