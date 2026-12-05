package com.sesameware.smartyard_oem

import com.sesameware.domain.model.response.ParkingSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.threeten.bp.LocalDateTime

class ParkingSummaryTest {
    private val summary = ParkingSummary(capacity = 24, free = 5, processedAt = "2026-10-28 14:03:11")
    private val processedAt = LocalDateTime.of(2026, 10, 28, 14, 3, 11)

    @Test fun processingTimeParsed() {
        assertEquals(processedAt, summary.processedAtTime)
    }

    @Test fun summaryWithin30MinutesIsNotOld() {
        assertFalse(summary.isOld(processedAt.plusMinutes(29)))
        assertFalse(summary.isOld(processedAt.plusMinutes(30)))
    }

    @Test fun summaryOlderThan30MinutesIsOld() {
        assertTrue(summary.isOld(processedAt.plusMinutes(31)))
    }
}
