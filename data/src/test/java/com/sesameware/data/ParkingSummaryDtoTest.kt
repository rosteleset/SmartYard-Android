package com.sesameware.data

import com.sesameware.domain.model.response.CCTVData
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ParkingSummaryDtoTest {
    private val moshi: Moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val adapter = moshi.adapter(CCTVData::class.java)

    private val cameraFields = """
        "id":12,"name":"Camera","lat":"55.1","lon":"37.2","url":"https://media/12","token":"t",
        "serverType":"flussonic","hasSound":false
    """.trimIndent()

    @Test fun cameraWithoutParkingHasNoSummary() {
        val camera = adapter.fromJson("{$cameraFields}")!!
        assertEquals(12, camera.id)
        assertNull(camera.parking)
    }

    @Test fun cameraWithParkingHasSummary() {
        val json = """{$cameraFields,"parking":{"capacity":24,"free":5,"processedAt":"2026-10-28 14:03:11"}}"""
        val parking = adapter.fromJson(json)!!.parking
        assertNotNull(parking)
        assertEquals(24, parking!!.capacity)
        assertEquals(5, parking.free)
        assertEquals("2026-10-28 14:03:11", parking.processedAt)
    }
}
