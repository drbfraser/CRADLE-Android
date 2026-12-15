package com.cradleplatform.neptune.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.TimeZone

internal class FormV2SubmissionValidatorTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val nowSeconds = 1791288000L // 2026-10-06 12:00 UTC

    @Test
    fun `valid answers preserve V2 question IDs and option indices`() {
        val questions = listOf(
            question("q1", QuestionTypeEnum.INTEGER).copy(numMin = 0.0, numMax = 10.0),
            question("q2", QuestionTypeEnum.MULTIPLE_SELECT),
            question("heading", QuestionTypeEnum.CATEGORY).copy(required = false),
        )
        val answers = listOf(
            FormAnswerV2(questionId = "q1", answer = AnswerV2.createNumericAnswer(10L)),
            FormAnswerV2(questionId = "q2", answer = AnswerV2.createMcAnswer(listOf(0, 1))),
        )

        assertEquals(answers, success(validate(questions, answers)).answers)
    }

    @Test
    fun `required empty answers fail but optional empty answers are omitted`() {
        val text = question("q1", QuestionTypeEnum.STRING)
        val blank = FormAnswerV2(questionId = "q1", answer = AnswerV2.createTextAnswer("  "))

        assertError(validate(listOf(text), emptyList()), "q1", "An answer is required.")
        assertError(validate(listOf(text), listOf(blank)), "q1", "An answer is required.")
        assertTrue(success(validate(listOf(text.copy(required = false)), listOf(blank))).answers.isEmpty())
        assertError(
            validate(listOf(question("q1", QuestionTypeEnum.MULTIPLE_SELECT)), listOf(
                FormAnswerV2(questionId = "q1", answer = AnswerV2.createMcAnswer(emptyList()))
            )),
            "q1", "An answer is required."
        )
    }

    @Test
    fun `numbers must match integer type and inclusive bounds`() {
        val integer = question("q1", QuestionTypeEnum.INTEGER).copy(numMin = 0.0, numMax = 10.0)
        for (number in listOf(-1L, 11L, 1.5, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertTrue(validate(listOf(integer), listOf(answer(AnswerV2.createNumericAnswer(number))))
                is FormV2SubmissionValidationResult.Error)
        }
        for (number in listOf(0L, 10L)) {
            success(validate(listOf(integer), listOf(answer(AnswerV2.createNumericAnswer(number)))))
        }
        success(validate(
            listOf(integer.copy(questionType = QuestionTypeEnum.DECIMAL)),
            listOf(answer(AnswerV2.createNumericAnswer(1.5)))
        ))
    }

    @Test
    fun `text respects character and line limits without trimming answers`() {
        val text = question("q1", QuestionTypeEnum.STRING).copy(stringMaxLength = 4, stringMaxLines = 1)
        assertError(validate(listOf(text), listOf(answer(AnswerV2.createTextAnswer("hello")))),
            "q1", "Text exceeds the maximum of 4 characters.")
        assertError(validate(listOf(text), listOf(answer(AnswerV2.createTextAnswer("a\nb")))),
            "q1", "Text exceeds the maximum of 1 lines.")
        val original = answer(AnswerV2.createTextAnswer(" ok "))
        assertEquals(listOf(original), success(validate(listOf(text), listOf(original))).answers)
        // Platform's Python len() counts this supplementary character as one character.
        success(validate(listOf(text.copy(stringMaxLength = 1)), listOf(
            answer(AnswerV2.createTextAnswer("\uD83D\uDE00"))
        )))
    }

    @Test
    fun `multiple choice and select enforce valid unique option indices`() {
        val multipleChoice = question("q1", QuestionTypeEnum.MULTIPLE_CHOICE)
        for (indices in listOf(listOf(-1), listOf(2), listOf(0, 1))) {
            assertTrue(validate(listOf(multipleChoice), listOf(answer(AnswerV2.createMcAnswer(indices))))
                is FormV2SubmissionValidationResult.Error)
        }
        assertError(validate(listOf(multipleChoice.copy(questionType = QuestionTypeEnum.MULTIPLE_SELECT)), listOf(
            answer(AnswerV2.createMcAnswer(listOf(0, 0)))
        )), "q1", "Selected options must be unique.")
    }

    @Test
    fun `answers cannot refer to unknown questions or duplicate question IDs`() {
        val text = question("q1", QuestionTypeEnum.STRING)
        val unknown = FormAnswerV2(questionId = "other", answer = AnswerV2.createTextAnswer("ok"))
        assertError(validate(listOf(text), listOf(unknown)), "other", "Question does not belong to this template.")
        val original = answer(AnswerV2.createTextAnswer("ok"))
        assertError(validate(listOf(text), listOf(original, original)), null, "A question has duplicate answers.")
    }

    @Test
    fun `answer type must match the question and contain only one value`() {
        val integer = question("q1", QuestionTypeEnum.INTEGER)
        assertError(validate(listOf(integer), listOf(answer(AnswerV2.createTextAnswer("1")))),
            "q1", "A numeric answer is required.")
        val mixed = AnswerV2.createNumericAnswer(1).copy(textAnswer = "1")
        assertError(validate(listOf(integer), listOf(answer(mixed))),
            "q1", "Answer must contain exactly one value.")
    }

    @Test
    fun `date conversion creates a new Unix seconds answer and preserves the draft and comment`() {
        val original = answer(AnswerV2.createDateAnswer("2026-10-06", "Patient reported date"))
        val result = success(validate(listOf(question("q1", QuestionTypeEnum.DATE)), listOf(original)))

        assertEquals("1791244800", result.answers.single().answer.dateAnswer)
        assertEquals("Patient reported date", result.answers.single().answer.comment)
        assertEquals("2026-10-06", original.answer.dateAnswer)
    }

    @Test
    fun `datetime conversion uses the device time zone`() {
        val result = success(validate(
            listOf(question("q1", QuestionTypeEnum.DATETIME)),
            listOf(answer(AnswerV2.createDateAnswer("2026-10-06 05:00"))),
            TimeZone.getTimeZone("America/Vancouver"),
        ))
        assertEquals(nowSeconds.toString(), result.answers.single().answer.dateAnswer)
    }

    @Test
    fun `invalid dates and incomplete datetimes fail strict parsing`() {
        val numericValues = listOf(
            "20261013", "202601013", "-1", "0", "1", "+1", "0001",
            "1791244800", nowSeconds.toString(), "1791244800000",
            Long.MIN_VALUE.toString(), Long.MAX_VALUE.toString(),
            "9223372036854775808", "-9223372036854775809",
        )
        for (date in listOf("2026-02-30", "2026-2-01", "2026-10-06 trailing") + numericValues) {
            assertError(validate(listOf(question("q1", QuestionTypeEnum.DATE)), listOf(
                answer(AnswerV2.createDateAnswer(date))
            )), "q1", "Date or time is invalid.")
        }
        assertError(validate(listOf(question("q1", QuestionTypeEnum.DATETIME)), listOf(
            answer(AnswerV2.createDateAnswer("2026-10-06"))
        )), "q1", "Date or time is invalid.")
        assertError(validate(listOf(question("q1", QuestionTypeEnum.DATETIME)), listOf(
            answer(AnswerV2.createDateAnswer("2026-03-08 02:30"))
        ), TimeZone.getTimeZone("America/Vancouver")), "q1", "Date or time is invalid.")
        for (value in numericValues) {
            assertError(validate(listOf(question("q1", QuestionTypeEnum.DATETIME)), listOf(
                answer(AnswerV2.createDateAnswer(value))
            )), "q1", "Date or time is invalid.")
        }
    }

    @Test
    fun `date constraints allow today and reject disallowed past and future days`() {
        val date = question("q1", QuestionTypeEnum.DATE).copy(allowPastDates = false)
        success(validate(listOf(date.copy(allowFutureDates = false)), listOf(
            answer(AnswerV2.createDateAnswer("2026-10-06"))
        )))
        assertError(validate(listOf(date), listOf(answer(AnswerV2.createDateAnswer("2026-10-05")))),
            "q1", "Past dates are not allowed.")
        assertError(validate(listOf(date.copy(allowFutureDates = false)), listOf(
            answer(AnswerV2.createDateAnswer("2026-10-07"))
        )), "q1", "Future dates are not allowed.")
    }

    @Test
    fun `date constraints use the local day when it differs from UTC`() {
        // At noon UTC it is already October 7 in UTC+14.
        val zone = TimeZone.getTimeZone("GMT+14:00")
        val date = question("q1", QuestionTypeEnum.DATE).copy(allowPastDates = false, allowFutureDates = false)
        success(validate(listOf(date), listOf(answer(AnswerV2.createDateAnswer("2026-10-07"))), zone))
        assertError(validate(listOf(date), listOf(answer(AnswerV2.createDateAnswer("2026-10-06"))), zone),
            "q1", "Past dates are not allowed.")
        assertError(validate(listOf(date), listOf(answer(AnswerV2.createDateAnswer("2026-10-08"))), zone),
            "q1", "Future dates are not allowed.")
    }

    @Test
    fun `datetime constraints still compare the exact instant`() {
        val datetime = question("q1", QuestionTypeEnum.DATETIME).copy(allowFutureDates = false)
        assertError(validate(listOf(datetime), listOf(answer(AnswerV2.createDateAnswer("2026-10-06 12:01")))),
            "q1", "Future dates are not allowed.")
        assertError(validate(listOf(datetime.copy(allowPastDates = false)), listOf(
            answer(AnswerV2.createDateAnswer("2026-10-06 11:59"))
        )), "q1", "Past dates are not allowed.")
        success(validate(listOf(datetime.copy(allowPastDates = false)), listOf(
            answer(AnswerV2.createDateAnswer("2026-10-06 12:00"))
        )))
    }

    @Test
    fun `required TIME reports unsupported template even without an answer`() {
        assertError(validate(listOf(question("q1", QuestionTypeEnum.TIME)), emptyList()),
            "q1", "TIME questions are not supported yet.")
    }

    @Test
    fun `optional TIME can be omitted but submitted TIME fails before submission`() {
        success(validate(listOf(question("q1", QuestionTypeEnum.TIME).copy(required = false)), emptyList()))
        assertError(
            validate(
                listOf(question("q1", QuestionTypeEnum.TIME).copy(required = false)),
                listOf(answer(AnswerV2.createDateAnswer("09:30")))
            ),
            "q1",
            "TIME questions are not supported by the V2 submission API yet."
        )
    }

    @Test
    fun `hidden questions are skipped and visible conditional questions are validated`() {
        val parent = question("parent", QuestionTypeEnum.MULTIPLE_CHOICE)
        val child = question("child", QuestionTypeEnum.INTEGER).copy(
            order = 1,
            numMax = 42.0,
            visibleCondition = listOf(
                VisibleConditionV2(0, QRelationalEnum.EQUAL_TO, AnswerV2.createMcAnswer(listOf(0)))
            )
        )
        val parentNo = FormAnswerV2(questionId = "parent", answer = AnswerV2.createMcAnswer(listOf(1)))
        val parentYes = FormAnswerV2(questionId = "parent", answer = AnswerV2.createMcAnswer(listOf(0)))
        val invalidChild = FormAnswerV2(questionId = "child", answer = AnswerV2.createNumericAnswer(500L))

        assertEquals(
            listOf(parentNo),
            success(validate(listOf(parent, child), listOf(parentNo, invalidChild))).answers
        )
        assertError(validate(listOf(parent, child), listOf(parentYes)), "child", "An answer is required.")
    }

    @Test
    fun `missing question IDs and required category headings cannot produce a valid submission`() {
        assertError(validate(listOf(question("q1", QuestionTypeEnum.STRING).copy(id = null)), emptyList()),
            null, "Template question has no ID.")
        assertError(validate(listOf(question("heading", QuestionTypeEnum.CATEGORY)), emptyList()),
            "heading", "Category headings cannot require an answer.")
    }

    @Test
    fun `duplicate template question IDs cannot make answer routing ambiguous`() {
        assertError(
            validate(
                listOf(
                    question("q1", QuestionTypeEnum.STRING),
                    question("q1", QuestionTypeEnum.INTEGER),
                ),
                emptyList(),
            ),
            "q1",
            "Template contains duplicate question IDs.",
        )
    }

    private fun answer(value: AnswerV2) = FormAnswerV2(questionId = "q1", answer = value)

    @Test
    fun `only unchanged server dates bypass parsing and historical date restrictions`() {
        for (type in listOf(QuestionTypeEnum.DATE, QuestionTypeEnum.DATETIME)) {
            val questions = listOf(question("q1", type).copy(allowPastDates = false))
            val stored = listOf(answer(AnswerV2.createDateAnswer("1700000001", "Keep comment")))
            val dates = mapOf("q1" to "1700000001")
            for (zone in listOf("America/Vancouver", "Asia/Tokyo")) {
                assertEquals(stored, success(validate(questions, stored, TimeZone.getTimeZone(zone), dates)).answers)
            }
            assertTrue(validate(questions, stored) is FormV2SubmissionValidationResult.Error)
            val past = if (type == QuestionTypeEnum.DATE) "2020-01-01" else "2020-01-01 12:00"
            assertError(validate(questions, listOf(answer(AnswerV2.createDateAnswer(past))), utc, dates),
                "q1", "Past dates are not allowed.")
            assertTrue(validate(questions, listOf(answer(AnswerV2.createDateAnswer("1700000002"))), utc, dates)
                is FormV2SubmissionValidationResult.Error)
        }
    }

    private fun validate(
        questions: List<FormTemplateQuestionV2>,
        answers: List<FormAnswerV2>,
        timeZone: TimeZone = utc,
        existingDateAnswers: Map<String, String> = emptyMap(),
    ) = FormV2SubmissionValidator.validate(
        FormTemplateV2(
            id = "template-1",
            version = 1,
            classification = FormClassificationV2("class-1", mapOf("english" to "Antenatal"), null),
            dateCreated = 1700000000L,
            questions = questions,
        ),
        answers, nowSeconds, timeZone, existingDateAnswers,
    )

    private fun question(id: String, type: QuestionTypeEnum) = FormTemplateQuestionV2(
        id = id,
        formTemplateId = "template-1",
        questionType = type,
        order = 0,
        questionText = mapOf("english" to "Select symptoms"),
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
        mcOptions = listOf(
            MCOptionV2("opt-headache", mapOf("english" to "Headache")),
            MCOptionV2("opt-fever", mapOf("english" to "Fever")),
        ),
    )

    private fun success(result: FormV2SubmissionValidationResult): FormV2SubmissionValidationResult.Success {
        assertTrue(result is FormV2SubmissionValidationResult.Success, result.toString())
        return result as FormV2SubmissionValidationResult.Success
    }

    private fun assertError(result: FormV2SubmissionValidationResult, questionId: String?, message: String) {
        assertEquals(FormV2SubmissionValidationResult.Error(questionId, message), result)
    }

    private val ageRule = ValidationRuleV2(
        type = "AGE_MATCHES_DATE",
        otherUserQuestionId = "patient_dob",
        tolerance = 0,
        message = "Age does not match date of birth",
    )

    private fun validateIntake(
        age: Number?,
        dob: String?,
        rules: List<ValidationRuleV2>? = listOf(ageRule),
        referenceSeconds: Long? = null,
        onlyQuestionId: String? = null,
        required: Boolean = true,
        existingDateAnswers: Map<String, String> = emptyMap(),
    ) = FormV2SubmissionValidator.validate(
        FormTemplateV2(
            id = "template-1",
            version = 1,
            classification = FormClassificationV2("class-1", mapOf("english" to "Patient Intake"), null),
            dateCreated = 1700000000L,
            questions = listOf(
                question("age", QuestionTypeEnum.INTEGER).copy(
                    userQuestionId = "patient_age", validationRules = rules, required = required, order = 0
                ),
                question("dob", QuestionTypeEnum.DATE).copy(
                    userQuestionId = "patient_dob", required = required, order = 1
                ),
            ),
        ),
        listOfNotNull(
            age?.let { FormAnswerV2(questionId = "age", answer = AnswerV2.createNumericAnswer(it)) },
            dob?.let { FormAnswerV2(questionId = "dob", answer = AnswerV2.createDateAnswer(it)) },
        ),
        nowSeconds = nowSeconds,
        timeZone = utc,
        existingDateAnswers = existingDateAnswers,
        onlyQuestionId = onlyQuestionId,
        referenceSeconds = referenceSeconds,
    )

    private fun assertAgeMismatch(result: FormV2SubmissionValidationResult) =
        assertError(result, "age", "Age does not match date of birth")

    @Test
    fun `age must equal whole years since date of birth around the birthday`() {
        // The 20th birthday is tomorrow: still 19.
        success(validateIntake(19, "2006-10-07"))
        assertAgeMismatch(validateIntake(20, "2006-10-07"))
        // The 20th birthday is today.
        success(validateIntake(20, "2006-10-06"))
        assertAgeMismatch(validateIntake(19, "2006-10-06"))
        // The 20th birthday was yesterday.
        success(validateIntake(20, "2006-10-05"))
        assertAgeMismatch(validateIntake(21, "2006-10-05"))
    }

    @Test
    fun `age 20 with a date of birth of yesterday is rejected`() {
        assertAgeMismatch(validateIntake(20, "2026-10-05"))
        success(validateIntake(0, "2026-10-05"))
    }

    @Test
    fun `without a rule message the default message matches the server`() {
        assertError(
            validateIntake(20, "2026-10-05", rules = listOf(ageRule.copy(message = null))),
            "age", "Age 20 does not match date of birth (expected 0)."
        )
    }

    @Test
    fun `a 29 February birthday is reached on 1 March in non-leap years`() {
        val feb28 = 1740744000L // 2025-02-28 12:00 UTC
        val mar1 = 1740830400L // 2025-03-01 12:00 UTC
        success(validateIntake(20, "2004-02-29", referenceSeconds = feb28))
        assertAgeMismatch(validateIntake(21, "2004-02-29", referenceSeconds = feb28))
        success(validateIntake(21, "2004-02-29", referenceSeconds = mar1))
    }

    @Test
    fun `the rule is skipped when either answer is missing`() {
        success(validateIntake(20, null, required = false))
        success(validateIntake(null, "2026-10-05", required = false))
    }

    @Test
    fun `tolerance allows a difference of that many years`() {
        val lenient = listOf(ageRule.copy(tolerance = 1))
        // Expected age is 19.
        success(validateIntake(18, "2006-10-07", rules = lenient))
        success(validateIntake(20, "2006-10-07", rules = lenient))
        assertAgeMismatch(validateIntake(21, "2006-10-07", rules = lenient))
    }

    @Test
    fun `edits compare against the original submission time instead of now`() {
        val submittedSeconds = 1759752000L // 2025-10-06 12:00 UTC, a year before now
        success(validateIntake(19, "2006-10-06", referenceSeconds = submittedSeconds))
        assertAgeMismatch(validateIntake(19, "2006-10-06"))
    }

    @Test
    fun `unchanged server dates in Unix seconds are checked by the rule`() {
        val dob = "1160092800" // 2006-10-06 00:00 UTC
        val existing = mapOf("dob" to dob)
        success(validateIntake(20, dob, existingDateAnswers = existing))
        assertAgeMismatch(validateIntake(21, dob, existingDateAnswers = existing))
    }

    @Test
    fun `rechecking only the age question still compares it with the date of birth`() {
        assertAgeMismatch(validateIntake(20, "2026-10-05", onlyQuestionId = "age"))
        success(validateIntake(0, "2026-10-05", onlyQuestionId = "age"))
    }

    @Test
    fun `templates without rules and unknown rule types do not block submission`() {
        success(validateIntake(20, "2026-10-05", rules = null))
        success(validateIntake(20, "2026-10-05", rules = emptyList()))
        success(validateIntake(20, "2026-10-05", rules = listOf(ageRule.copy(type = "SOME_FUTURE_RULE"))))
    }
}
