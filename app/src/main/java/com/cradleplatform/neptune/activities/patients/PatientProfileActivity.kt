package com.cradleplatform.neptune.activities.patients

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.cradleplatform.neptune.R
import com.cradleplatform.neptune.manager.AssessmentManager
import com.cradleplatform.neptune.manager.FormResponseManager
import com.cradleplatform.neptune.manager.PatientManager
import com.cradleplatform.neptune.manager.ReadingManager
import com.cradleplatform.neptune.manager.ReferralManager
import com.cradleplatform.neptune.model.Assessment
import com.cradleplatform.neptune.model.FormResponse
import com.cradleplatform.neptune.model.Patient
import com.cradleplatform.neptune.model.Reading
import com.cradleplatform.neptune.model.Referral
import com.cradleplatform.neptune.model.Sex
import com.cradleplatform.neptune.model.WorkflowRow
import com.cradleplatform.neptune.model.WorkflowTemplate
import com.cradleplatform.neptune.utilities.SnackbarHelper
import com.cradleplatform.neptune.utilities.Util
import com.cradleplatform.neptune.activities.forms.FormSelectionActivity
import com.cradleplatform.neptune.activities.forms.FormTemplateListV2Activity
import com.cradleplatform.neptune.activities.newPatient.ReadingActivity
import com.cradleplatform.neptune.activities.dashboard.DashBoardActivity.Companion.READING_ACTIVITY_DONE
import com.cradleplatform.neptune.activities.newPatient.ReadingActivity.Companion.makeIntentForEditReading
import com.cradleplatform.neptune.activities.newPatient.ReadingActivity.Companion.makeIntentForNewReadingExistingPatient
import com.cradleplatform.neptune.activities.newPatient.ReadingActivity.Companion.makeIntentForRecheck
import com.cradleplatform.neptune.activities.forms.SavedFormsActivity
import com.cradleplatform.neptune.activities.forms.DraftFormsV2Activity
import com.cradleplatform.neptune.activities.forms.SubmittedFormsV2Activity
import com.cradleplatform.neptune.adapters.patients.ReadingRecyclerViewAdapter
import com.cradleplatform.neptune.viewmodel.patients.PatientProfileViewModel
import com.cradleplatform.neptune.utilities.makeSuccessSnackbar
import com.cradleplatform.neptune.utilities.makeWarningSnackbar
import com.cradleplatform.neptune.model.FormSubmissionV2
import com.cradleplatform.neptune.activities.forms.FormSubmissionDetailV2Activity
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.data.Entry
import com.github.mikephil.charting.data.LineData
import com.github.mikephil.charting.data.LineDataSet
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.text.ParseException
import javax.inject.Inject

/**
 * Note:
 * This class was translated from Java to Kotlin which may account for any stylistic
 * differences between it and other Kotlin-native classes.
 *
 * The usage of runBlocking is not ideal for performance.
 */

@Suppress("DEPRECATION")
@AndroidEntryPoint
open class PatientProfileActivity : AppCompatActivity() {

    private val viewModel: PatientProfileViewModel by viewModels()

    private lateinit var patientID: TextView
    private lateinit var patientName: TextView
    private lateinit var patientAge: TextView
    private lateinit var patientSex: TextView
    private lateinit var villageNo: TextView
    private lateinit var householdNo: TextView
    private lateinit var patientZone: TextView
    private lateinit var pregnant: TextView
    private lateinit var gestationalAge: TextView
    private lateinit var pregnancyInfoLayout: LinearLayout
    private lateinit var btnPregnancy: Button

    lateinit var readingRecyclerview: RecyclerView
    protected var currPatient: Patient? = null
    protected var patientReadings: List<Reading> = emptyList()
    private var patientReferrals: List<Referral>? = null
    private var patientAssessments: List<Assessment>? = null
    private var patientSubmittedForms: List<FormResponse> = emptyList()
    private var availableWorkflowTemplates: List<WorkflowTemplate> = emptyList()

    private var patientSubmittedFormsV2: List<FormSubmissionV2> = emptyList()


    // Data Model
    @Inject
    lateinit var readingManager: ReadingManager

    @Inject
    lateinit var referralManager: ReferralManager

    @Inject
    lateinit var patientManager: PatientManager

    @Inject
    lateinit var sharedPreferences: SharedPreferences

    @Inject
    lateinit var assessmentManager: AssessmentManager

    @Inject
    lateinit var formResponseManager: FormResponseManager

    companion object {
        private const val EXTRA_PATIENT = "patient"
        private const val EXTRA_PATIENT_ID = "patientId"
        private const val WORKFLOW_CELL_PADDING = 8

        fun makeIntentForPatientId(context: Context, patientId: String): Intent {
            val intent = Intent(context, PatientProfileActivity::class.java)
            intent.putExtra(EXTRA_PATIENT_ID, patientId)
            return intent
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_patient_profile)
        initAllFields()
        setupToolBar()
        setupUpdateRecord()
        setupViewModelObservers()
        setupStartWorkflowButton()

        if (!getLocalPatient()) {
            // Not a local patient, might be a child class so we let the child do the init stuff
            return
        }

        // Data will be loaded asynchronously and observers will handle UI updates
    }

    private fun setupViewModelObservers() {
        viewModel.patient.observe(this) { patient ->
            patient?.let {
                currPatient = it
                populatePatientInfo(it)
                setupEditPatient(it)
                setupBtnPregnancy(it)
                setupSeeSubmittedFormsV2Button()
                setupSeeDraftFormsV2Button()

                // Setup form buttons when patient is loaded
                lifecycleScope.launch {
                    setupSeeSavedFormsButton()
                    setupSeeSubmittedFormsButton()
                }
            }
        }

        viewModel.readings.observe(this) { readings ->
            patientReadings = readings
            setupReadingsRecyclerView()
            setupLineChart()
            setupCreatePatientReadingButton()
        }

        viewModel.referrals.observe(this) { referrals ->
            patientReferrals = referrals
            // Update RecyclerView when referrals change
            if (patientReadings.isNotEmpty()) {
                setupReadingsRecyclerView()
            }
        }

        viewModel.assessments.observe(this) { assessments ->
            patientAssessments = assessments
            // Update RecyclerView when assessments change
            if (patientReadings.isNotEmpty()) {
                setupReadingsRecyclerView()
            }
        }

        viewModel.submittedForms.observe(this) { forms ->
            patientSubmittedForms = forms
            setupReadingsRecyclerView()
        }

        viewModel.submittedFormsV2.observe(this) { forms ->
            patientSubmittedFormsV2 = forms ?: emptyList()
            setupReadingsRecyclerView()
        }

        viewModel.workflows.observe(this) { workflows ->
            populateWorkflowTable(workflows)
        }

        viewModel.workflowTemplates.observe(this) { templates ->
            availableWorkflowTemplates = templates ?: emptyList()
        }
    }

    private fun setupStartWorkflowButton() {
        findViewById<Button>(R.id.startWorkflowButton).setOnClickListener {
            val templates = availableWorkflowTemplates
            if (templates.isEmpty()) {
                Toast.makeText(this, R.string.workflows_start_no_templates, Toast.LENGTH_SHORT)
                    .show()
                return@setOnClickListener
            }
            val names = templates
                .map { it.name ?: getString(R.string.workflows_unnamed) }
                .toTypedArray()
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.workflows_start_dialog_title)
                .setItems(names) { _, index ->
                    viewModel.startWorkflow(templates[index])
                    Toast.makeText(this, R.string.workflows_start_success, Toast.LENGTH_SHORT)
                        .show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun populateWorkflowTable(workflows: List<WorkflowRow>) {
        val table = findViewById<TableLayout>(R.id.workflowTable)
        table.removeAllViews()

        val headerRow = TableRow(this)
        headerRow.addView(makeWorkflowCell(getString(R.string.workflows_column_template), true))
        headerRow.addView(makeWorkflowCell(getString(R.string.workflows_column_status), true))
        headerRow.addView(makeWorkflowCell(getString(R.string.workflows_column_last_edited), true))
        headerRow.addView(makeWorkflowCell(getString(R.string.workflows_column_steps), true))
        headerRow.addView(makeWorkflowCell(getString(R.string.workflows_column_current_step), true))
        table.addView(headerRow)

        if (workflows.isEmpty()) {
            val emptyRow = TableRow(this)
            emptyRow.addView(makeWorkflowCell(getString(R.string.workflows_empty), false))
            table.addView(emptyRow)
            return
        }

        for (workflow in workflows) {
            val row = TableRow(this)
            row.addView(makeWorkflowCell(workflow.templateName, false))
            row.addView(makeWorkflowCell(workflow.status, false))
            row.addView(makeWorkflowCell(workflow.lastEdited, false))
            row.addView(makeWorkflowCell(workflow.stepCount.toString(), false))
            row.addView(makeWorkflowCell(workflow.currentStep, false))
            row.isClickable = true
            row.setOnClickListener {
                startActivity(WorkflowInstanceDetailsActivity.makeIntent(this, workflow))
            }
            table.addView(row)
        }
    }

    private fun makeWorkflowCell(text: String, isHeader: Boolean): TextView {
        val cell = TextView(this)
        cell.text = text
        cell.setPadding(WORKFLOW_CELL_PADDING, WORKFLOW_CELL_PADDING, WORKFLOW_CELL_PADDING, WORKFLOW_CELL_PADDING)
        if (isHeader) {
            cell.setTypeface(cell.typeface, Typeface.BOLD)
        }
        return cell
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_patient_activity, menu)
        return super.onCreateOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.create_referral -> {
                Toast.makeText(this, "Creating a new Referral", Toast.LENGTH_SHORT).show()
                createNewReferral()
                true
            }

            R.id.create_reading -> {
                Toast.makeText(this, "Creating a new Reading", Toast.LENGTH_SHORT).show()
                createNewReading()
                true
            }

            R.id.create_form -> {
                Toast.makeText(this, "Creating a new Form", Toast.LENGTH_SHORT).show()
                createNewForm()
                true
            }

            R.id.create_form_v2 -> {
                Toast.makeText(this, "Creating a new Form", Toast.LENGTH_SHORT).show()
                createNewFormV2()
                true
            }

            else -> {
                super.onOptionsItemSelected(item)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Only refresh if we have a patient loaded
        currPatient?.let {
            viewModel.refreshPatientData()
        }
    }

    private fun changeAddReadingButtonColorIfNeeded(): Boolean {
        val button: Button = findViewById(R.id.newPatientReadingButton)
        return if (patientReadings.isNotEmpty()
            && Util.isRecheckNeededNow(patientReadings[0].dateRetestNeeded)
        ) {
            button.backgroundTintList = ContextCompat.getColorStateList(this, R.color.redDown)
            button.text = getString(R.string.new_reading_is_required_now)
            true
        } else {
            button.backgroundTintList =
                ContextCompat.getColorStateList(this, R.color.colorPrimaryLight)
            button.text = getString(R.string.create_new_reading)
            false
        }
    }

    fun setupToolBar() {
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setTitle(R.string.patient_summary)
    }

    private fun initAllFields() {
        patientID = findViewById(R.id.patientId)
        patientName = findViewById(R.id.patientName)
        patientAge = findViewById(R.id.patientAge)
        patientSex = findViewById(R.id.patientSex)
        villageNo = findViewById(R.id.patientVillage)
        householdNo = findViewById(R.id.patientHouseholdNumber)
        patientZone = findViewById(R.id.patientZone)
        pregnant = findViewById(R.id.textView20)
        gestationalAge = findViewById(R.id.gestationalAge)
        pregnancyInfoLayout = findViewById(R.id.pregnancyLayout)
        readingRecyclerview = findViewById(R.id.readingRecyclerview)
        btnPregnancy = findViewById(R.id.btn_pregnancy)
    }

    open fun getLocalPatient(): Boolean {
        if (intent.hasExtra(EXTRA_PATIENT_ID)) {
            // Load patient from database using ViewModel
            val patientId: String = intent.getStringExtra(EXTRA_PATIENT_ID)!!
            viewModel.loadPatient(patientId)
            // Return true immediately, data will be loaded asynchronously
            // and observers will update UI
            return true
        } else {
            // Patient passed directly as intent extra
            val tmpPatient = intent.getSerializableExtra(EXTRA_PATIENT) as Patient?
            if (tmpPatient != null) {
                currPatient = tmpPatient
                viewModel.setPatient(tmpPatient)
                populatePatientInfo(tmpPatient)
                return true
            }
        }
        return false
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressed()
        return true
    }

    fun populatePatientInfo(patient: Patient) {
        patientID.text = patient.patientNumber
        patientName.text = patient.name
        if (!Util.stringNullOrEmpty(patient.dateOfBirth)) {
            try {
                val ageFromDob = Patient.calculateAgeFromDateString(patient.dateOfBirth!!)
                val ageDisplayString = if (patient.isExactDateOfBirth == true) {
                    getString(
                        R.string.patient_profile_age_n_years_old,
                        ageFromDob
                    )
                } else {
                    getString(
                        R.string.patient_profile_age_about_n_years_old,
                        ageFromDob
                    )
                }
                patientAge.text = ageDisplayString
            } catch (ignored: ParseException) {
            }
        }
        patientSex.text = patient.sex.toString()
        if (patient.sex == Sex.MALE) {
            btnPregnancy.visibility = View.GONE
        }
        if (!Util.stringNullOrEmpty(patient.villageNumber)) {
            villageNo.text = patient.villageNumber
        }
        if (!Util.stringNullOrEmpty(patient.householdNumber)) {
            householdNo.text = patient.householdNumber
        }
        if (!Util.stringNullOrEmpty(patient.zone)) {
            patientZone.text = patient.zone
        }
        if (patient.isPregnant) {
            pregnant.setText(R.string.yes)
            setupGestationalInfo(patient)
            btnPregnancy.text = getString(R.string.close_pregnancy)
            pregnancyInfoLayout.visibility = View.VISIBLE
        } else {
            pregnant.setText(R.string.no)
            pregnancyInfoLayout.visibility = View.GONE
            btnPregnancy.text = getString(R.string.add_pregnancy)
        }
        if (patient.drugHistory.isNotEmpty()) {
            val drugHistory = findViewById<TextView>(R.id.drugHistroyTxt)
            drugHistory.text = patient.drugHistory
        }
        if (patient.medicalHistory.isNotEmpty()) {
            val medHistory = findViewById<TextView>(R.id.medHistoryText)
            medHistory.text = patient.medicalHistory
        }
        if (patient.allergy.isNotEmpty()) {
            val allergies = findViewById<TextView>(R.id.allergies)
            allergies.text = patient.allergy
        }
    }

    private fun setupBtnPregnancy(patient: Patient) {
        btnPregnancy.setOnClickListener {

            // Don't allow users to end a pregnancy when they haven't synced the start date
            if (patient.pregnancyId == null && patient.gestationalAge != null) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.unable_to_edit_pregnancy)
                    .setMessage(R.string.error_please_sync)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()

                return@setOnClickListener
            }

            val intent =
                EditPregnancyActivity.makeIntentWithPatientId(this, patient.id, patient.isPregnant)
            startActivity(intent)
        }
    }

    private fun setupEditPatient(patient: Patient) {
        val editIcon = findViewById<ImageView>(R.id.im_edit_personal_info)
        editIcon.setOnClickListener {
            val intent = EditPatientInfoActivity.makeIntentWithPatientId(this, patient.id)
            startActivity(intent)
        }
    }

    /**
     * This function converts either weeks or months into months and weeks
     * example: gestational age = 6 weeks ,converts to 1 month and 1.5 weeks(roughly)
     *
     * @param patient current patient
     */
    private fun setupGestationalInfo(patient: Patient) {
        val radioGroup = findViewById<RadioGroup>(R.id.gestationradioGroup)
        radioGroup.setOnCheckedChangeListener { _: RadioGroup?, index: Int ->
            val ageVal: Double? = if (index == R.id.monthradiobutton) {
                patient.gestationalAge?.ageFromNow?.asMonths()
            } else {
                patient.gestationalAge?.ageFromNow?.asWeeks()
            }

            gestationalAge.text = if (ageVal == null || ageVal < 0) {
                getText(R.string.not_available_n_slash_a)
            } else {
                "%.2f".format(ageVal)
            }
        }
        radioGroup.check(R.id.monthradiobutton)
    }

    fun setupLineChart() {
        val lineChart = findViewById<LineChart>(R.id.patientLineChart)
        val lineChartCard = findViewById<CardView>(R.id.patientLineChartCard)
        lineChartCard.visibility = View.VISIBLE
        val sBPs: ArrayList<Entry> = ArrayList()
        val dBPs: ArrayList<Entry> = ArrayList()
        val bPMs: ArrayList<Entry> = ArrayList()

        // put data sets in chronological order
        var index = patientReadings.size
        for (reading in patientReadings) {
            sBPs.add(0, Entry(index.toFloat(), reading.bloodPressure.systolic.toFloat()))
            dBPs.add(0, Entry(index.toFloat(), reading.bloodPressure.diastolic.toFloat()))
            bPMs.add(0, Entry(index.toFloat(), reading.bloodPressure.heartRate.toFloat()))
            index--
        }
        val sBPDataSet = LineDataSet(
            sBPs,
            getString(R.string.activity_patient_profile_chart_systolic_label)
        )
        val dBPDataSet = LineDataSet(
            dBPs,
            getString(R.string.activity_patient_profile_chart_diastolic_label)
        )
        val bPMDataSet = LineDataSet(
            bPMs,
            getString(R.string.activity_patient_profile_chart_heart_rate_label)
        )

        sBPDataSet.color = R.color.purple
        sBPDataSet.valueTextSize = 9.0f
        sBPDataSet.setCircleColor(R.color.purple)

        dBPDataSet.color = R.color.colorAccent
        dBPDataSet.valueTextSize = 9.0f
        dBPDataSet.setCircleColor(R.color.colorAccent)

        bPMDataSet.color = R.color.orange
        bPMDataSet.valueTextSize = 9.0f
        bPMDataSet.setCircleColor(R.color.orange)

        bPMDataSet.mode = LineDataSet.Mode.CUBIC_BEZIER
        dBPDataSet.mode = LineDataSet.Mode.CUBIC_BEZIER
        sBPDataSet.mode = LineDataSet.Mode.CUBIC_BEZIER

        val lineData = LineData(sBPDataSet, dBPDataSet, bPMDataSet)
        lineData.isHighlightEnabled = false

        lineChart.apply {
            setDrawBorders(false)
            setDrawGridBackground(false)
            axisRight.setDrawLabels(false)
            axisRight.setDrawGridLines(false)
            xAxis.setDrawGridLines(true)
            axisLeft.setDrawGridLines(true)
            xAxis.setDrawAxisLine(true)
            data = lineData
            xAxis.isEnabled = false
            description.text = getString(
                R.string.activity_patient_profile_line_chart_description,
                patientReadings.size
            )
            invalidate()
        }
    }

    private val newReferralLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                val isNetworkError = result.data?.getBooleanExtra("NETWORK_ERROR", false) ?: false
                if (isNetworkError) {
                    makeWarningSnackbar(
                        findViewById(android.R.id.content),
                        "Referral saved locally, but could not reach the server. Please check your connection."
                    ).show()
                } else {
                    makeSuccessSnackbar(
                        findViewById(android.R.id.content),
                        "Referral submitted!"
                    ).show()
                }
            }
        }

    private fun createNewReferral() {
        currPatient?.let { patient ->
            val intent = PatientReferralActivity.makeIntentForPatient(
                this@PatientProfileActivity,
                patient
            )
            newReferralLauncher.launch(intent)
        }
    }

    private fun createNewReading() {
        currPatient?.let { patient ->
            val intent = makeIntentForNewReadingExistingPatient(
                this@PatientProfileActivity,
                patient.id
            )
            startActivityForResult(intent, READING_ACTIVITY_DONE)
        }
    }

    private fun createNewForm() {
        currPatient?.let { patient ->
            val intent = FormSelectionActivity.makeIntentForPatientId(
                this@PatientProfileActivity,
                patient.id,
                patient
            )
            startActivity(intent)
        }
    }

    private fun createNewFormV2() {
        currPatient?.let { patient ->
            startActivity(FormTemplateListV2Activity.makeIntent(this, patient.id))
        }
    }

    private fun setupCreatePatientReadingButton() {
        // TODO: this function has unclear dependency on setupReadingsRecyclerView,
        //  patientsReadings won't be loaded until it's called (refer to issue #50)

        if (patientReadings.isNotEmpty() && Util.isRecheckNeededNow(patientReadings[0].dateRetestNeeded)) {
            val createButton =
                findViewById<Button>(R.id.newPatientReadingButton)
            createButton.isVisible = false
            if (changeAddReadingButtonColorIfNeeded()) {
                createButton.visibility = View.VISIBLE
                createButton.setOnClickListener { _: View? ->
                    val readingId = patientReadings[0].id
                    val intent =
                        makeIntentForRecheck(this@PatientProfileActivity, readingId)
                    startActivityForResult(intent, READING_ACTIVITY_DONE)
                }
            } else {
                createButton.isVisible = false
            }
        }
    }

    private suspend fun setupSeeSavedFormsButton() {
        currPatient?.let { patient ->
            val createFormButton = findViewById<Button>(R.id.seeSavedFormsButton)
            val responsesForPatient = formResponseManager.searchForDraftFormsByPatientId(patient.id)
            createFormButton.visibility =
                if (!responsesForPatient.isNullOrEmpty()) View.VISIBLE else View.GONE
            createFormButton.setOnClickListener {
                val intent = SavedFormsActivity.makeIntent(
                    this@PatientProfileActivity,
                    patient.id,
                    patient,
                    true,
                )
                startActivity(intent)
            }
        }
    }

    private suspend fun setupSeeSubmittedFormsButton() {
        currPatient?.let { patient ->
            val createFormButton = findViewById<Button>(R.id.seeSubmittedFormsButton)
            val responsesForPatient =
                formResponseManager.searchForSubmittedFormsByPatientId(patient.id)
            createFormButton.visibility =
                if (!responsesForPatient.isNullOrEmpty()) View.VISIBLE else View.GONE
            createFormButton.setOnClickListener {
                val intent = SavedFormsActivity.makeIntent(
                    this@PatientProfileActivity,
                    patient.id,
                    patient,
                    false,
                )
                startActivity(intent)
            }
        }
    }

    private fun setupSeeSubmittedFormsV2Button() {
        currPatient?.let { patient ->
            val button = findViewById<Button>(R.id.seeSubmittedFormsV2Button)
            button.visibility = View.VISIBLE
            button.setOnClickListener {
                val intent = SubmittedFormsV2Activity.makeIntent(this@PatientProfileActivity, patient.id)
                startActivity(intent)
            }
        }
    }

    private fun setupSeeDraftFormsV2Button() {
        currPatient?.let { patient ->
            val button = findViewById<Button>(R.id.seeDraftFormsV2Button)
            button.visibility = View.VISIBLE
            button.setOnClickListener {
                val intent = DraftFormsV2Activity.makeIntent(this@PatientProfileActivity, patient.id)
                startActivity(intent)
            }
        }
    }

    private fun onUpdateButtonClicked(isDrugRecord: Boolean) {
        currPatient?.let { patient ->
            val intent = PatientUpdateDrugMedicalActivity.makeIntent(this, isDrugRecord, patient)
            startActivity(intent)
        }
    }

    private fun setupUpdateRecord() {
        findViewById<Button>(R.id.medicalHistoryUpdateButton).setOnClickListener {
            onUpdateButtonClicked(false)
        }
        findViewById<Button>(R.id.drugHistoryUpdateButton).setOnClickListener {
            onUpdateButtonClicked(true)
        }
    }

    open fun setupReadingsRecyclerView() {
        // Data now comes from ViewModel observers
        val combinedList: MutableList<Any> = patientReadings.map { i -> i }.toMutableList()
        if (patientReferrals != null)
            combinedList.addAll(patientReferrals!!.map { i -> i })
        if (patientAssessments != null)
            combinedList.addAll(patientAssessments!!.map { i -> i })
        combinedList.addAll(patientSubmittedForms)
        combinedList.addAll(patientSubmittedFormsV2)

        combinedList.sortWith(
            compareByDescending {
                when (it) {
                    is Reading -> it.dateTaken
                    is Referral -> it.dateReferred
                    is Assessment -> it.dateAssessed
                    is FormResponse -> it.dateEdited / 1000
                    is FormSubmissionV2 -> it.lastEdited
                    else -> Integer.MAX_VALUE.toLong()
                }
            }
        )
        // use linear layout
        val layoutManager: RecyclerView.LayoutManager = LinearLayoutManager(this)
        readingRecyclerview.layoutManager = layoutManager
        readingRecyclerview.isNestedScrollingEnabled = false

        val listAdapter =
            ReadingRecyclerViewAdapter(
                combinedList
            )
        listAdapter.setOnClickElementListener(
            object : ReadingRecyclerViewAdapter.OnClickElement {
                override fun onClick(readingId: String?) {
                    val intent =
                        makeIntentForEditReading(this@PatientProfileActivity, readingId)
                    startActivityForResult(intent, READING_ACTIVITY_DONE)
                }

                override fun onLongClick(readingId: String?): Boolean {
                    lifecycleScope.launch { askToDeleteReading(readingId) }
                    return true
                }

                override fun onClickRecheckReading(readingId: String?) {
                    val intent =
                        makeIntentForRecheck(this@PatientProfileActivity, readingId)
                    startActivityForResult(intent, READING_ACTIVITY_DONE)
                }
            }
        )
        listAdapter.setOnClickFormV2Listener { form ->
            startActivity(FormSubmissionDetailV2Activity.makeIntent(this, form.id, form.patientId))
        }
        readingRecyclerview.adapter = listAdapter
    }

    /**
     * shows a dialog to confirm deleting a reading
     *
     * @param readingId id of the reading to delete
     */
    private fun askToDeleteReading(readingId: String?) {
        val dialog: AlertDialog.Builder = AlertDialog.Builder(this)
            .setMessage(R.string.activity_patient_profile_delete_reading_dialog_title)
            .setIcon(android.R.drawable.ic_dialog_alert)
            .setPositiveButton(
                R.string.activity_patient_profile_delete_reading_dialog_delete_button
            ) { _, _ ->
                lifecycleScope.launch {
                    readingManager.deleteReadingById(readingId!!)
                    updateUi()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
        dialog.show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        if (requestCode == READING_ACTIVITY_DONE) {
            updateUi()

            if (resultCode == RESULT_OK) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    data?.getStringExtra(ReadingActivity.EXTRA_SNACKBAR_MSG)?.let {
                        SnackbarHelper.showSnackbarWithOK(
                            this,
                            it
                        )
                    }
                }
            }
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    private fun updateUi() {
        // Refresh data from ViewModel which will trigger observers
        viewModel.refreshPatientData()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        super.onBackPressed()
    }
}
