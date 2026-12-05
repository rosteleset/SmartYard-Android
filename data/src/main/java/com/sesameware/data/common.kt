package com.sesameware.data

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resumeWithException

suspend fun Call.executeSuspend(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation {
        this.cancel()
    }

    this.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isCancelled) return
            continuation.resumeWithException(e)
        }
        override fun onResponse(call: Call, response: Response) {
            // Close a response delivered concurrently with cancellation, before use{} can own it.
            continuation.resume(response) { _, unclaimedResponse, _ -> unclaimedResponse.close() }
        }
    })
}