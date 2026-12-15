package com.cradleplatform.neptune.model

import com.cradleplatform.neptune.utilities.jackson.JacksonMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class ReadingTests {
    @Test
    fun `jackson serialize And Deserialize for Dataclass Reading`() {
        val reading = createTestReading()

        val writer = JacksonMapper.writerForReading
        val serialized = writer.writeValueAsString(reading)

        assertFalse(serialized.contains("\"userId\""))

        val serverResponse = serialized.dropLast(1) + ",\"userId\":${reading.userId}}"
        val deserializedReading = JacksonMapper.readerForReading.readValue<Reading>(serverResponse)

        assertEquals(reading.userId, deserializedReading.userId)
    }

    @Test
    fun `base is sent only for readings the server has seen`() {
        val writer = JacksonMapper.writerForReading

        val newReading = createTestReading()
        assertFalse(writer.writeValueAsString(newReading).contains("\"base\""))

        val editedReading = createTestReading().apply { lastServerUpdate = 1595640000L }
        assertTrue(writer.writeValueAsString(editedReading).contains("\"base\":1595640000"))
    }

    @Test
    fun `base is not read from the server response`() {
        val reading = createTestReading().apply { lastServerUpdate = 1595640000L }
        val serialized = JacksonMapper.writerForReading.writeValueAsString(reading)

        val downloaded = JacksonMapper.readerForReading.readValue<Reading>(serialized)

        assertNull(downloaded.lastServerUpdate)
    }

    private fun createTestReading(): Reading {
        val unixTime: Long = 1595645893
        val patientId = "5414842504"
        val readingId = UUID.randomUUID().toString()
        val referralForReading = Referral(
            comment = "This is a comment",
            healthFacilityName = "H2230",
            dateReferred = 1595645675L,
            patientId = patientId,
            id = "345",
            userId = 2,
            isAssessed = false,
            actionTaken = null,
            cancelReason = null,
            isCancelled = false,
            lastEdited = 0L,
            notAttendReason = null,
            notAttended = false
        )

        val assessmentForReading = Assessment(
            id = "4535",
            dateAssessed = 1595745946L,
            healthcareWorkerId = 2,
            diagnosis = "This is a detailed diagnosis.",
            treatment = "This is a treatment",
            medicationPrescribed = "These are medications prescripted.",
            specialInvestigations = "This is a special investiation",
            followUpNeeded = true, followUpInstructions = "These are things to do",
            patientId = patientId
        )

        return Reading(
            id = readingId,
            patientId = patientId,
            dateTaken = unixTime,
            lastEdited = unixTime,
            bloodPressure = BloodPressure(110, 70, 65),
            urineTest = UrineTest("+", "++", "-", "NAD", "NAD"),
            symptoms = listOf("headache", "blurred vision", "pain"),
            referral = referralForReading,
            followUp = assessmentForReading,
            dateRetestNeeded = unixTime,
            isFlaggedForFollowUp = true,
            previousReadingIds = listOf("1", "2", "3"),
            isUploadedToServer = false,
            userId = 3
        )
    }
}
