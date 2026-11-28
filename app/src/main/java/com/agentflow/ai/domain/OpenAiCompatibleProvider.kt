package com.agentflow.ai.domain

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

/** Calls an explicitly configured OpenAI-compatible HTTPS chat-completions endpoint. */
class OpenAiCompatibleProvider {
    private val client = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).build()
    suspend fun plan(endpoint: String, model: String, apiKey: String, prompt: String): String {
        val endpointUri=URI(endpoint)
        require(endpointUri.scheme=="https" && endpointUri.host!=null && endpointUri.userInfo==null && endpointUri.query==null && endpointUri.fragment==null) { "Provider endpoint must be a clean HTTPS URL" }
        val payload = JSONObject().put("model", model).put("messages", org.json.JSONArray().put(JSONObject().put("role", "system").put("content", "Create a concise safe task plan. Do not claim you executed actions. Return a short summary and numbered steps.")).put(JSONObject().put("role", "user").put("content", prompt)))
        val request = Request.Builder().url(endpoint).header("Authorization", "Bearer $apiKey").header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        val (code,payload)=client.executeCancellable(request)
        if(code !in 200..299) {
            val message="Provider returned HTTP $code"
            throw ProviderRequestException(code==429 || code>=500,message)
        }
        val root=JSONObject(payload.ifBlank { error("Empty provider response") })
        return root.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content")
            ?.takeIf { it.isNotBlank() } ?: error("Unsupported provider response format")
    }
}

class ProviderRequestException(val retryable:Boolean,message:String):IOException(message)
