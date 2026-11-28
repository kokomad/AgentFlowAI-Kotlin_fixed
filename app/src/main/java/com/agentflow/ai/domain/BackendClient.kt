package com.agentflow.ai.domain

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONObject
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import java.net.URI
import java.util.concurrent.TimeUnit

interface AgentFlowService {
    @GET("api/health") suspend fun health():Response<ResponseBody>
    @POST("api/tasks") suspend fun createTask(@Body body:okhttp3.RequestBody):Response<ResponseBody>
    @GET("api/tasks/{id}") suspend fun task(@Path("id") id:String):Response<ResponseBody>
    @POST("api/tasks/{id}/cancel") suspend fun cancel(@Path("id") id:String):Response<ResponseBody>
    @POST("api/tasks/{id}/retry") suspend fun retry(@Path("id") id:String):Response<ResponseBody>
    @GET("api/tools") suspend fun tools():Response<ResponseBody>
    @POST("api/tools") suspend fun addTool(@Body body:okhttp3.RequestBody):Response<ResponseBody>
    @PATCH("api/tools/{id}") suspend fun setTool(@Path("id") id:String,@Body body:okhttp3.RequestBody):Response<ResponseBody>
    @DELETE("api/tools/{id}") suspend fun deleteTool(@Path("id") id:String):Response<ResponseBody>
    @POST("api/tools/{id}/inspect") suspend fun inspect(@Path("id") id:String):Response<ResponseBody>
    @GET("api/creations") suspend fun creations():Response<ResponseBody>
}

class BackendClient(baseUrl:String,token:String,userId:String) {
    private val service:AgentFlowService
    init {
        val uri=URI(baseUrl.trim().trimEnd('/')+"/")
        require(uri.scheme=="https" && uri.host!=null && uri.userInfo==null && uri.query==null && uri.fragment==null) { "Backend must be a clean HTTPS URL" }
        val client=OkHttpClient.Builder().connectTimeout(15,TimeUnit.SECONDS).readTimeout(45,TimeUnit.SECONDS)
            .addInterceptor(Interceptor { chain -> chain.proceed(chain.request().newBuilder().header("Authorization","Bearer $token").header("X-User-Id",userId).header("Accept","application/json").build()) }).build()
        service=Retrofit.Builder().baseUrl(uri.toString()).client(client).build().create(AgentFlowService::class.java)
    }
    private suspend fun parse(response:Response<ResponseBody>):JSONObject {
        val payload=(if(response.isSuccessful)response.body() else response.errorBody())?.string().orEmpty()
        if(!response.isSuccessful)error(JSONObject(payload.ifBlank{"{}"}).optString("error","Backend request failed (${response.code()})"))
        return if(payload.isBlank())JSONObject() else JSONObject(payload)
    }
    private fun json(value:JSONObject)=value.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
    suspend fun createTask(prompt:String)=parse(service.createTask(json(JSONObject().put("prompt",prompt))))
    suspend fun health()=parse(service.health())
    suspend fun task(id:String)=parse(service.task(id))
    suspend fun cancel(id:String)=parse(service.cancel(id))
    suspend fun retry(id:String)=parse(service.retry(id))
    suspend fun tools()=parse(service.tools())
    suspend fun addTool(name:String,type:String,url:String)=parse(service.addTool(json(JSONObject().put("name",name).put("type",type).put("websiteUrl",url).put("capabilities",JSONArray().put("read_public_page")))))
    suspend fun deleteTool(id:String)=parse(service.deleteTool(id))
    suspend fun setToolEnabled(id:String,enabled:Boolean)=parse(service.setTool(id,json(JSONObject().put("enabled",enabled))))
    suspend fun inspectTool(id:String)=parse(service.inspect(id))
    suspend fun creations()=parse(service.creations())
}
