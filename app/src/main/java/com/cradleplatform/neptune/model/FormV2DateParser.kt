package com.cradleplatform.neptune.model

import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

internal object FormV2DateParser {
    fun dateToSeconds(value: String, type: QuestionTypeEnum, timeZone: TimeZone): Long? {
        val pattern = if (type == QuestionTypeEnum.DATE) "yyyy-MM-dd" else "yyyy-MM-dd HH:mm"
        val format = SimpleDateFormat(pattern, Locale.ROOT).apply {
            isLenient = false
            this.timeZone = timeZone
        }
        val position = ParsePosition(0)
        val date = format.parse(value, position) ?: return null
        // Reject partial input, normalized dates, and nonexistent local DST times
        if (position.index != value.length || format.format(date) != value) return null
        return date.time / 1000
    }
}
