package com.sesameware.data

import com.sesameware.data.remote.TeledomApi
import com.sesameware.data.repository.AuthRepositoryImpl
import com.sesameware.domain.interactors.AuthInteractor
import com.sesameware.domain.model.request.RequestCodeRequest
import com.sesameware.domain.model.response.ApiResult
import com.sesameware.domain.model.response.RequestCode
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.lang.reflect.Proxy

class RequestCodeSerializationTest {
    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val adapter = moshi.adapter(RequestCodeRequest::class.java)

    @Test fun defaultAndExplicitNullOmitMethod() {
        val expected = """{"userPhone":"123","deviceToken":"device"}"""
        assertEquals(expected, adapter.toJson(RequestCodeRequest("123", "device")))
        assertEquals(expected, adapter.toJson(RequestCodeRequest("123", "device", null)))
    }

    @Test fun smsIncludesMethod() {
        assertTrue(adapter.toJson(RequestCodeRequest("123", "device", "sms")).contains("\"method\":\"sms\""))
    }

    @Test fun sharedChainForwardsSmsButCheckPhoneKeepsOriginalBody() = runBlocking {
        val bodies = mutableListOf<Pair<String, RequestCodeRequest>>()
        val api = Proxy.newProxyInstance(
            TeledomApi::class.java.classLoader, arrayOf(TeledomApi::class.java)
        ) { _, method, args ->
            bodies += method.name to (args[1] as RequestCodeRequest)
            when (method.name) {
                "requestCode" -> Response.success<ApiResult<RequestCode>?>(null)
                "checkPhone" -> null
                else -> error("Unexpected API call: ${method.name}")
            }
        } as TeledomApi
        val interactor = AuthInteractor(AuthRepositoryImpl(api, moshi))
        interactor.requestCode("123", "device", "sms")
        interactor.requestCode("123", "device")
        // The fake deliberately returns no checkPhone body; only the outbound request matters.
        runCatching { interactor.checkPhone("123", "device") }
        assertEquals(listOf("requestCode", "requestCode", "checkPhone"), bodies.map { it.first })
        assertEquals("sms", bodies[0].second.method)
        assertFalse(adapter.toJson(bodies[1].second).contains("method"))
        assertEquals("""{"userPhone":"123","deviceToken":"device"}""", adapter.toJson(bodies[2].second))
    }
}
