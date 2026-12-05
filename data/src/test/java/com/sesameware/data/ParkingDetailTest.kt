package com.sesameware.data

import com.sesameware.data.remote.TeledomApi
import com.sesameware.data.repository.CCTVRepositoryImpl
import com.sesameware.domain.model.CommonErrorThrowable
import com.sesameware.domain.model.response.ApiResult
import com.sesameware.domain.model.response.CCTVParkingResponse
import com.sesameware.domain.model.response.ParkingDetail
import com.sesameware.domain.model.response.ParkingPoint
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

class ParkingDetailTest {
    private val moshi: Moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()

    // Example of server spec P2, wrapped like every mobile response
    private val parkingJson = """
        {"code":200,"name":"OK","message":"","data":{
          "processedAt":"2026-10-28 14:03:11","frameWidth":1920,"frameHeight":1080,
          "frameUrl":"https://api.example/mobile/cctv/parkingFrame/abc","capacity":24,"free":5,
          "areas":[
            {"name":"Вдоль дома","capacity":12,
             "points":[{"x":102.4,"y":640.0},{"x":1210.0,"y":610.5},{"x":1300.2,"y":900.1},{"x":40.0,"y":960.3}],
             "freeSpaces":[[{"x":0,"y":0},{"x":10,"y":0},{"x":10,"y":5},{"x":0,"y":5}]]},
            {"name":"У забора","capacity":12,"points":[{"x":1,"y":2},{"x":3,"y":4},{"x":5,"y":6},{"x":7,"y":8}],"freeSpaces":[]}
          ]}}
    """.trimIndent()

    @Test fun parkingResponseParsed() {
        val type = Types.newParameterizedType(ApiResult::class.java, ParkingDetail::class.java)
        val detail = moshi.adapter<CCTVParkingResponse>(type).fromJson(parkingJson)!!.data

        assertEquals("2026-10-28 14:03:11", detail.processedAt)
        assertEquals(1920, detail.frameWidth)
        assertEquals(1080, detail.frameHeight)
        assertEquals("https://api.example/mobile/cctv/parkingFrame/abc", detail.frameUrl)
        assertEquals(24, detail.summary.capacity)
        assertEquals(5, detail.summary.free)
        assertEquals(listOf("Вдоль дома", "У забора"), detail.areas.map { it.name })

        val area = detail.areas[0]
        assertEquals(12, area.capacity)
        assertEquals(ParkingPoint(102.4f, 640.0f), area.points[0])
        assertEquals(4, area.points.size)
        assertEquals(1, area.free)
        assertEquals(ParkingPoint(10f, 5f), area.freeSpaces[0][2])
        assertEquals(0, detail.areas[1].free)
    }

    @Test fun parkingRequestedWithCameraId() = runBlocking {
        var body = ""
        val repository = repository { request ->
            body = okio.Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            respond(request, 200, parkingJson, "application/json")
        }
        val detail = repository.getCCTVParking(12)!!.data
        assertEquals("""{"cameraId":12}""", body)
        assertEquals(2, detail.areas.size)
    }

    @Test fun parking404ReachesCaller() = runBlocking {
        val repository = repository { respond(it, 404, "", "application/json") }
        assertHttpCode(404) { repository.getCCTVParking(12) }
    }

    @Test fun frameBytesReturned() = runBlocking {
        val repository = repository { respond(it, 200, "JPEG", "image/jpeg") }
        val bytes = repository.getParkingFrame("https://api.example/mobile/cctv/parkingFrame/abc")
        assertArrayEquals("JPEG".toByteArray(), bytes)
    }

    @Test fun frame404ReachesCaller() = runBlocking {
        val repository = repository { respond(it, 404, "", "application/json") }
        assertHttpCode(404) { repository.getParkingFrame("https://api.example/mobile/cctv/parkingFrame/abc") }
    }

    private fun repository(handler: (Request) -> Response): CCTVRepositoryImpl {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain -> handler(chain.request()) }
            .build()
        val api = Retrofit.Builder()
            .baseUrl("https://api.example/mobile/")
            .client(client)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(TeledomApi::class.java)
        return CCTVRepositoryImpl(api, moshi)
    }

    private fun respond(request: Request, code: Int, body: String, contentType: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("")
            .body(body.toResponseBody(contentType.toMediaType()))
            .build()

    private suspend fun assertHttpCode(code: Int, call: suspend () -> Unit) {
        try {
            call()
            fail("Expected HTTP $code")
        } catch (error: CommonErrorThrowable) {
            assertEquals(code, error.data.httpCode)
        }
    }
}
