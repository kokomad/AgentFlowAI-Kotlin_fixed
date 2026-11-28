package com.agentflow.ai.domain

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal suspend fun OkHttpClient.executeCancellable(request:Request):Pair<Int,String> = suspendCancellableCoroutine { continuation ->
    val call:Call=newCall(request)
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(object:Callback {
        override fun onFailure(call:Call,e:IOException) {
            if(continuation.isActive) continuation.resumeWithException(e)
        }
        override fun onResponse(call:Call,response:Response) {
            try {
                val value=response.use { it.code to (it.body?.string() ?: "") }
                if(continuation.isActive) continuation.resume(value)
            } catch(e:Exception) {
                if(continuation.isActive) continuation.resumeWithException(e)
            }
        }
    })
}
