package com.cradleplatform.neptune.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.TimeZone

internal class FormV2VisibilityTest {
    private val fixedTimeZone = TimeZone.getTimeZone("GMT-08:00")

    @Test
    fun `questions are visible only when their conditions and parents allow it`() {
        val textChain = listOf(
            question(0, QuestionTypeEnum.MULTIPLE_CHOICE),
            question(1, QuestionTypeEnum.STRING, condition(0, QRelationalEnum.EQUAL_TO, choice(0))),
            question(2, QuestionTypeEnum.STRING, condition(1, QRelationalEnum.CONTAINS, text("fever"))),
        )
        val cases = listOf(
            VisibilityCase(
                "integer contains",
                listOf(
                    question(0, QuestionTypeEnum.INTEGER),
                    question(1, QuestionTypeEnum.STRING, condition(0, QRelationalEnum.CONTAINS, number(5.0))),
                ),
                listOf(answer(0, number(51L))),
                setOf("q0", "q1"),
            ),
            VisibilityCase(
                "local date equals Unix seconds",
                listOf(
                    question(0, QuestionTypeEnum.DATE),
                    question(1, QuestionTypeEnum.STRING, condition(0, QRelationalEnum.EQUAL_TO, number(1796025600L))),
                ),
                listOf(answer(0, AnswerV2.createDateAnswer("2026-11-30"))),
                setOf("q0", "q1"),
            ),
            VisibilityCase(
                "visible parent has matching text",
                textChain,
                listOf(answer(0, choice(0)), answer(1, text("high fever"))),
                setOf("q0", "q1", "q2"),
            ),
            VisibilityCase(
                "hidden parent has matching text",
                textChain,
                listOf(answer(0, choice(1)), answer(1, text("high fever"))),
                setOf("q0"),
            ),
            VisibilityCase(
                "questions depend on each other",
                listOf(
                    question(0, QuestionTypeEnum.STRING, condition(1, QRelationalEnum.EQUAL_TO, text("yes"))),
                    question(1, QuestionTypeEnum.STRING, condition(0, QRelationalEnum.EQUAL_TO, text("yes"))),
                ),
                listOf(answer(0, text("yes")), answer(1, text("yes"))),
                emptySet(),
            ),
        )

        cases.forEach { case ->
            assertEquals(
                case.expectedIds,
                FormV2Visibility.getVisibleQuestionIds(case.questions, case.answers, fixedTimeZone),
                case.name,
            )
        }
    }

    private data class VisibilityCase(
        val name: String,
        val questions: List<FormTemplateQuestionV2>,
        val answers: List<FormAnswerV2>,
        val expectedIds: Set<String>,
    )

    private fun number(value: Number) = AnswerV2.createNumericAnswer(value)

    private fun text(value: String) = AnswerV2.createTextAnswer(value)

    private fun choice(index: Int) = AnswerV2.createMcAnswer(listOf(index))

    private fun answer(order: Int, value: AnswerV2) = FormAnswerV2(questionId = "q$order", answer = value)

    private fun condition(parentOrder: Int, relation: QRelationalEnum, value: AnswerV2) =
        VisibleConditionV2(parentOrder, relation, value)

    private fun question(order: Int, type: QuestionTypeEnum, vararg conditions: VisibleConditionV2) =
        FormTemplateQuestionV2(
            id = "q$order",
            formTemplateId = "template-1",
            questionType = type,
            order = order,
            questionText = mapOf("english" to "Question"),
            questionStringId = null,
            categoryIndex = null,
            required = false,
            allowFutureDates = null,
            allowPastDates = null,
            visibleCondition = conditions.toList(),
            stringMaxLength = null,
            stringMaxLines = null,
            numMin = null,
            numMax = null,
            units = null,
            userQuestionId = null,
            mcOptions = null,
        )
}
