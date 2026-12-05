package com.sesameware.data.repository.media

import com.google.gson.JsonParser
import com.sesameware.domain.model.response.*
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.TimeZone

internal class ForpostMediaResolver(private val client: OkHttpClient = mediaHttpClient) : MediaResolver {
    override val policy = CCTVPlaybackPolicy.FRESH_HLS_PER_ATTEMPT

    override suspend fun playback(camera: CCTVData, timestampMs: Long?, durationSec: Long, timeZone: String) =
        CCTVReadySources(hlsUrl = resolve(endpoint(camera), "HLS", timestampMs, timeZone))

    override suspend fun preview(camera: CCTVData, timestampMs: Long?, timeZone: String): String =
        resolve(endpoint(camera), "JPG", timestampMs, timeZone)

    internal fun request(source: String, format: String, timestampMs: Long?, timeZone: String, nowMs: Long = System.currentTimeMillis()): Request {
        val url = source.toHttpUrlOrNull() ?: throw CCTVMediaFailure(true, "parameters")
        val body = FormBody.Builder()
        for (i in 0 until url.querySize) {
            val name = url.queryParameterName(i)
            if (name.equals("Format", true) || (timestampMs != null &&
                    (name.equals("TS", true) || name.equals("TZ", true)))) continue
            body.add(name, url.queryParameterValue(i).orEmpty())
        }
        body.add("Format", format)
        timestampMs?.let {
            body.add("TS", Math.floorDiv(it, 1000).toString())
            // This API expects the CURRENT offset, matching develop even across archive DST.
            body.add("TZ", (TimeZone.getTimeZone(timeZone).getOffset(nowMs) / 1000).toString())
        }
        return Request.Builder().url(url.newBuilder().query(null).build()).post(body.build()).build()
    }

    private suspend fun resolve(source: String, format: String, timestampMs: Long?, timeZone: String): String {
        val text = client.readMedia(request(source, format, timestampMs, timeZone)) { response ->
            if (!response.isSuccessful) throw mediaHttpFailure("allocation", response.code)
            response.body?.string() ?: throw CCTVMediaFailure(false, "JSON")
        }
        return parse(text)
    }

    internal fun parse(text: String): String {
        try {
            @Suppress("DEPRECATION")
            val json = JsonParser().parse(text).asJsonObject
            val error = json.get("Error")
            if (error != null && !error.isJsonNull && error.toString() !in listOf("\"\"", "0", "false")) {
                val permanent = Regex("auth|password|login|credential|denied|forbidden|unauthor|parameter|invalid.?camera|camera.?id|invalid.?format", RegexOption.IGNORE_CASE)
                    .containsMatchIn(error.toString())
                throw CCTVMediaFailure(permanent, "allocation")
            }
            return json.get("URL")?.asString?.takeIf { it.isNotBlank() }?.toHttpUrlOrNull()?.toString()
                ?: throw CCTVMediaFailure(false, "session URL")
        } catch (e: CCTVMediaFailure) {
            throw e
        } catch (_: Exception) {
            throw CCTVMediaFailure(false, "JSON")
        }
    }
}
