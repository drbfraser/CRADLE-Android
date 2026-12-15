package com.cradleplatform.neptune.model

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs

sealed class FormV2SubmissionValidationResult {
    data class Success(val answers: List<FormAnswerV2>) : FormV2SubmissionValidationResult()
    data class Error(val questionId: String?, val message: String) : FormV2SubmissionValidationResult()
}

object FormV2SubmissionValidator {
    private const val AGE_MATCHES_DATE = "AGE_MATCHES_DATE"
    fun validate(
        template: FormTemplateV2,
        answers: List<FormAnswerV2>,
        nowSeconds: Long = System.currentTimeMillis() / 1000,
        timeZone: TimeZone = TimeZone.getDefault(),
        existingDateAnswers: Map<String, String> = emptyMap(),
        onlyQuestionId: String? = null,
        referenceSeconds: Long? = null,
    ): FormV2SubmissionValidationResult {
        val questions = template.questions.orEmpty()
        val duplicateQuestionId = questions.mapNotNull { it.id }
            .groupingBy { it }
            .eachCount()
            .entries
            .firstOrNull { it.value > 1 }
            ?.key
        val questionsById = questions.associateBy { it.id }
        val answersById = answers.associateBy { it.questionId }
        val duplicateError = when {
            duplicateQuestionId != null -> FormV2SubmissionValidationResult.Error(
                duplicateQuestionId,
                "Template contains duplicate question IDs."
            )
            answersById.size != answers.size ->
                FormV2SubmissionValidationResult.Error(null, "A question has duplicate answers.")
            else -> null
        }
        val structuralError = duplicateError ?: answers
            .firstOrNull { it.questionId !in questionsById }
            ?.let {
                FormV2SubmissionValidationResult.Error(
                    it.questionId,
                    "Question does not belong to this template."
                )
            }
        if (structuralError != null) return structuralError

        val visibleQuestionIds = FormV2Visibility.getVisibleQuestionIds(questions, answers, timeZone)
        val questionsToValidate = questions.sortedBy { it.order }
            .filter { it.id == null || it.id in visibleQuestionIds }
            .filter { onlyQuestionId == null || it.id == onlyQuestionId }
        val submissionAnswers = mutableListOf<FormAnswerV2>()
        for (question in questionsToValidate) {
            val templateError = validateQuestion(question)
            if (templateError != null) {
                return FormV2SubmissionValidationResult.Error(question.id, templateError)
            }
            if (question.questionType == QuestionTypeEnum.CATEGORY) continue

            val formAnswer = answersById[question.id]
            if (formAnswer == null || isEmptyAnswer(formAnswer.answer)) {
                if (question.required) {
                    return FormV2SubmissionValidationResult.Error(question.id, "An answer is required.")
                }
                continue
            }

            if (question.questionType == QuestionTypeEnum.TIME) {
                return FormV2SubmissionValidationResult.Error(
                    question.id,
                    "TIME questions are not supported by the V2 submission API yet."
                )
            }

            val answer = formAnswer.answer
            val error = validateAnswer(question, answer)
            if (error != null) {
                return FormV2SubmissionValidationResult.Error(question.id, error)
            }
            if (question.questionType == QuestionTypeEnum.DATE || question.questionType == QuestionTypeEnum.DATETIME) {
                // Only an unchanged server date may bypass local parsing and today's date restrictions.
                val unchangedDate = answer.dateAnswer?.takeIf {
                    it == existingDateAnswers[question.id] && it.toLongOrNull() != null
                }
                val seconds = unchangedDate?.toLongOrNull()
                    ?: FormV2DateParser.dateToSeconds(answer.dateAnswer.orEmpty(), question.questionType, timeZone)
                    ?: return FormV2SubmissionValidationResult.Error(question.id, "Date or time is invalid.")

                val comparisonSeconds = if (question.questionType == QuestionTypeEnum.DATE) {
                    Calendar.getInstance(timeZone).apply {
                        timeInMillis = nowSeconds * 1000
                        set(Calendar.HOUR_OF_DAY, 0)
                        set(Calendar.MINUTE, 0)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }.timeInMillis / 1000
                } else {
                    nowSeconds
                }
                val dateError = when {
                    unchangedDate != null -> null
                    question.allowPastDates == false && seconds < comparisonSeconds -> "Past dates are not allowed."
                    question.allowFutureDates == false && seconds > comparisonSeconds -> "Future dates are not allowed."
                    else -> null
                }
                if (dateError != null) {
                    return FormV2SubmissionValidationResult.Error(question.id, dateError)
                }
                submissionAnswers.add(formAnswer.copy(
                    answer = AnswerV2.createDateAnswer(unchangedDate ?: seconds.toString(), answer.comment)
                ))
            } else {
                submissionAnswers.add(formAnswer)
            }
        }

        // Only visible questions are checked
        return validateRules(
            questions.filter { it.id in visibleQuestionIds },
            answersById,
            referenceSeconds ?: nowSeconds,
            onlyQuestionId,
        ) { question, answer -> dateSeconds(question, answer, existingDateAnswers, timeZone) }
            ?: FormV2SubmissionValidationResult.Success(submissionAnswers)
    }

    private fun validateQuestion(question: FormTemplateQuestionV2): String? = when {
        question.id.isNullOrBlank() -> "Template question has no ID."
        question.questionType == QuestionTypeEnum.CATEGORY && question.required ->
            "Category headings cannot require an answer."
        question.questionType == QuestionTypeEnum.TIME && question.required ->
            "TIME questions are not supported yet."
        else -> null
    }

    private fun isEmptyAnswer(answer: AnswerV2): Boolean =
        answer.numericAnswer == null && answer.textAnswer.isNullOrBlank() &&
            answer.mcIdArrayAnswer.isNullOrEmpty() && answer.dateAnswer.isNullOrBlank()

    private fun validateAnswer(question: FormTemplateQuestionV2, answer: AnswerV2): String? {
        val valueCount = listOf(
            answer.numericAnswer, answer.textAnswer, answer.mcIdArrayAnswer, answer.dateAnswer
        ).count { it != null }
        if (valueCount != 1) return "Answer must contain exactly one value."

        return when (question.questionType) {
            QuestionTypeEnum.INTEGER, QuestionTypeEnum.DECIMAL -> validateNumber(question, answer.numericAnswer)
            QuestionTypeEnum.STRING -> validateText(question, answer.textAnswer)
            QuestionTypeEnum.MULTIPLE_CHOICE, QuestionTypeEnum.MULTIPLE_SELECT ->
                validateChoices(question, answer.mcIdArrayAnswer)
            QuestionTypeEnum.DATE, QuestionTypeEnum.DATETIME ->
                if (answer.dateAnswer == null) "A date answer is required." else null
            else -> "Question type is not supported for submission."
        }
    }

    private fun validateNumber(question: FormTemplateQuestionV2, number: Number?): String? {
        val value = number?.toDouble() ?: return "A numeric answer is required."
        return when {
            !value.isFinite() -> "Number must be finite."
            question.questionType == QuestionTypeEnum.INTEGER && value % 1.0 != 0.0 -> "An integer answer is required."
            question.numMin != null && value < question.numMin -> "Number is below the minimum of ${question.numMin}."
            question.numMax != null && value > question.numMax -> "Number exceeds the maximum of ${question.numMax}."
            else -> null
        }
    }

    private fun validateText(question: FormTemplateQuestionV2, text: String?): String? {
        if (text == null) return "A text answer is required."
        return when {
            // Match the server's Unicode character count
            question.stringMaxLength != null && text.codePointCount(0, text.length) > question.stringMaxLength ->
                "Text exceeds the maximum of ${question.stringMaxLength} characters."
            question.stringMaxLines != null && text.lines().size > question.stringMaxLines ->
                "Text exceeds the maximum of ${question.stringMaxLines} lines."
            else -> null
        }
    }

    private fun validateChoices(question: FormTemplateQuestionV2, selectedIndices: List<Int>?): String? {
        if (selectedIndices == null) return "A choice answer is required."
        return when {
            question.questionType == QuestionTypeEnum.MULTIPLE_CHOICE && selectedIndices.size != 1 ->
                "Select exactly one option."
            selectedIndices.distinct().size != selectedIndices.size -> "Selected options must be unique."
            selectedIndices.any { it !in question.mcOptions.orEmpty().indices } -> "Selected option does not exist."
            else -> null
        }
    }

    private fun wholeYearsBetweenUtc(startSeconds: Long, endSeconds: Long): Int {
        val utc = TimeZone.getTimeZone("UTC")
        val start = Calendar.getInstance(utc).apply { timeInMillis = startSeconds * 1000 }
        val end = Calendar.getInstance(utc).apply { timeInMillis = endSeconds * 1000 }
        var years = end.get(Calendar.YEAR) - start.get(Calendar.YEAR)
        val endMd = end.get(Calendar.MONTH) * 100 + end.get(Calendar.DAY_OF_MONTH)
        val startMd = start.get(Calendar.MONTH) * 100 + start.get(Calendar.DAY_OF_MONTH)
        if (endMd < startMd) years-- // handles 29 Feb → 1 Mar in non-leap years
        return years
    }

    private fun validateRules(
        visibleQuestions: List<FormTemplateQuestionV2>,
        answersById: Map<String, FormAnswerV2>,
        referenceSeconds: Long,
        onlyQuestionId: String?,
        dateSecondsOf: (FormTemplateQuestionV2, AnswerV2) -> Long?,
    ): FormV2SubmissionValidationResult.Error? {
        val questionsByUserId = visibleQuestions.filter { it.userQuestionId != null }.associateBy { it.userQuestionId }
        for (question in visibleQuestions.sortedBy { it.order }) {
            if (onlyQuestionId != null && question.id != onlyQuestionId) continue
            for (rule in question.validationRules.orEmpty()) {
                if (rule.type != AGE_MATCHES_DATE) continue
                val age = answersById[question.id]?.answer?.numericAnswer?.toDouble() ?: continue
                val dateQuestion = questionsByUserId[rule.otherUserQuestionId] ?: continue
                val dateAnswer = answersById[dateQuestion.id]?.answer ?: continue
                val birthSeconds = dateSecondsOf(dateQuestion, dateAnswer) ?: continue
                val expected = wholeYearsBetweenUtc(birthSeconds, referenceSeconds)
                if (abs(age - expected) > (rule.tolerance ?: 0)) {
                    val message = rule.message?.takeIf { it.isNotBlank() }
                        ?: "Age ${formatNumber(age)} does not match date of birth (expected $expected)."
                    return FormV2SubmissionValidationResult.Error(question.id, message)
                }
            }
        }
        return null
    }

    private fun dateSeconds(
        question: FormTemplateQuestionV2,
        answer: AnswerV2,
        existingDateAnswers: Map<String, String>,
        timeZone: TimeZone,
    ): Long? {
        val raw = answer.dateAnswer?.takeIf { it.isNotBlank() } ?: return null
        return raw.takeIf { it == existingDateAnswers[question.id] }?.toLongOrNull()
            ?: FormV2DateParser.dateToSeconds(raw, question.questionType, timeZone)
    }

    private fun formatNumber(value: Double): String =
        if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()
}
