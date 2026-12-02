package com.cradleplatform.neptune.model

import java.util.TimeZone

object FormV2Visibility {
    fun getVisibleQuestionIds(
        questions: List<FormTemplateQuestionV2>,
        answers: List<FormAnswerV2>,
        timeZone: TimeZone,
    ): Set<String> {
        val evaluator = VisibilityEvaluator(questions, answers, timeZone)
        return questions.filter(evaluator::isVisible).mapNotNull { it.id }.toSet()
    }
}

/** A hidden question counts as unanswered because its answer is not submitted. */
private class VisibilityEvaluator(
    questions: List<FormTemplateQuestionV2>,
    answers: List<FormAnswerV2>,
    private val timeZone: TimeZone,
) {
    private val questionsByOrder = questions.associateBy { it.order }
    private val answersById = answers.associate { it.questionId to it.answer }
    private val results = mutableMapOf<FormTemplateQuestionV2, Boolean>()
    private val inProgress = mutableSetOf<FormTemplateQuestionV2>()

    fun isVisible(question: FormTemplateQuestionV2): Boolean {
        results[question]?.let { return it }
        // Questions that depend on each other can never be shown.
        if (!inProgress.add(question)) return false
        val visible = question.visibleCondition.orEmpty().all(::isConditionMet)
        inProgress.remove(question)
        results[question] = visible
        return visible
    }

    private fun isConditionMet(condition: VisibleConditionV2): Boolean {
        val parent = questionsByOrder[condition.questionIndex] ?: return false
        if (!isVisible(parent)) return false
        val actual = answersById[parent.id] ?: return false
        val expected = condition.answers

        return when (parent.questionType) {
            QuestionTypeEnum.MULTIPLE_CHOICE, QuestionTypeEnum.MULTIPLE_SELECT ->
                actual.mcIdArrayAnswer.orEmpty().any { it in expected.mcIdArrayAnswer.orEmpty() }
            QuestionTypeEnum.STRING ->
                textMatches(condition.relation, actual.textAnswer, expected.textAnswer)
            QuestionTypeEnum.INTEGER, QuestionTypeEnum.DECIMAL, QuestionTypeEnum.DATE, QuestionTypeEnum.DATETIME ->
                numberMatches(
                    condition.relation,
                    readNumber(actual, parent.questionType),
                    readNumber(expected, parent.questionType),
                )
            else -> false
        }
    }

    private fun readNumber(value: AnswerV2, type: QuestionTypeEnum): Double? {
        if (value.numericAnswer != null) return value.numericAnswer.toDouble().takeIf { it.isFinite() }
        val date = value.dateAnswer ?: return null
        val isDateQuestion = type == QuestionTypeEnum.DATE || type == QuestionTypeEnum.DATETIME
        return date.toLongOrNull()?.toDouble()
            ?: if (isDateQuestion) FormV2DateParser.dateToSeconds(date, type, timeZone)?.toDouble() else null
    }

    private fun textMatches(relation: QRelationalEnum, actual: String?, expected: String?): Boolean {
        if (actual.isNullOrBlank() || expected == null) return false
        return when (relation) {
            QRelationalEnum.EQUAL_TO -> actual == expected
            QRelationalEnum.LARGER_THAN -> expected.isNotEmpty() && actual > expected
            QRelationalEnum.SMALLER_THAN -> expected.isNotEmpty() && actual < expected
            QRelationalEnum.CONTAINS -> expected in actual
        }
    }

    private fun numberMatches(relation: QRelationalEnum, actual: Double?, expected: Double?): Boolean {
        if (actual == null || expected == null) return false
        return when (relation) {
            QRelationalEnum.EQUAL_TO -> actual == expected
            QRelationalEnum.LARGER_THAN -> actual > expected
            QRelationalEnum.SMALLER_THAN -> actual < expected
            QRelationalEnum.CONTAINS -> formatNumber(expected) in formatNumber(actual)
        }
    }

    private fun formatNumber(number: Double): String =
        number.toBigDecimal().stripTrailingZeros().toPlainString()
}
