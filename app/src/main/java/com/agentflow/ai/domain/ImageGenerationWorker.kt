package com.agentflow.ai.domain

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.agentflow.ai.data.AgentDatabase
import com.agentflow.ai.data.TaskRepository
import com.agentflow.ai.security.KeyVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

class ImageGenerationWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    private val repository=TaskRepository(AgentDatabase.get(context).tasks())
    private val vault=KeyVault(context)
    override suspend fun doWork():Result {
        val id=inputData.getString(KEY_TASK_ID) ?: return Result.failure()
        val task=repository.find(id) ?: return Result.failure()
        val key=vault.get("api_key") ?: return fail(task,"Add an image API key in AI Models")
        val endpoint=vault.get("endpoint") ?: return fail(task,"Configure a provider endpoint first")
        val model=vault.get("image_model") ?: "gpt-image-2.6-flare"
        repository.add(task.copy(status="Running",plan="Sending a single image-generation request to the configured provider."))
        return try {
            val image=generate(endpoint,model,key,task.prompt)
            val uri=saveImage(applicationContext,image)
            repository.add(task.copy(status="Completed",plan="Image generated and saved to Pictures/AgentFlow AI.",resultUri=uri.toString()))
            Result.success()
        } catch(e:CancellationException) { throw e
        } catch(e:Exception) {
            val message=(e.message ?: "Image generation failed").take(300)
            if((e is IOException || e is RetryableProviderError) && runAttemptCount<2){repository.add(task.copy(status="Waiting",plan="Temporary provider error; retrying."));Result.retry()}
            else fail(task,message)
        }
    }
    private suspend fun generate(endpoint:String,model:String,key:String,prompt:String):ByteArray {
        val uri=URI(endpoint)
        require(uri.scheme=="https" && uri.host!=null && uri.userInfo==null && uri.query==null && uri.fragment==null) { "Provider endpoint must be a clean HTTPS URL" }
        val path=uri.path.trimEnd('/')
        val imagePath=when {
            path.endsWith("/chat/completions")->path.removeSuffix("/chat/completions")+"/images/generations"
            path.endsWith("/responses")->path.removeSuffix("/responses")+"/images/generations"
            path.endsWith("/images/generations")->path
            else->path+"/images/generations"
        }
        val imageUrl=URI(uri.scheme,null,uri.host,uri.port,imagePath,null,null).toString()
        val body=JSONObject().put("model",model).put("prompt",prompt).put("n",1).put("size","1024x1024")
        val client=OkHttpClient.Builder().connectTimeout(20,TimeUnit.SECONDS).readTimeout(180,TimeUnit.SECONDS).callTimeout(210,TimeUnit.SECONDS).build()
        val request=Request.Builder().url(imageUrl).header("Authorization","Bearer $key").post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        val (code,payload)=client.executeCancellable(request)
        val json=JSONObject(payload.ifBlank { error("Empty image provider response") })
        if(code !in 200..299) {
            val message=json.optJSONObject("error")?.optString("message") ?: "Provider returned HTTP $code"
            if(code==429 || code>=500) throw RetryableProviderError(message)
            error(message)
        }
        val b64=json.optJSONArray("data")?.optJSONObject(0)?.optString("b64_json")
        require(!b64.isNullOrBlank()) { "Provider response did not contain a base64 image" }
        return android.util.Base64.decode(b64,android.util.Base64.DEFAULT)
    }
    private suspend fun saveImage(context:Context,data:ByteArray):Uri=withContext(Dispatchers.IO) {
        require(data.size<=30*1024*1024) { "Generated image exceeds the 30 MB limit" }
        if(Build.VERSION.SDK_INT>=29) {
            val values=ContentValues().apply { put(MediaStore.Images.Media.DISPLAY_NAME,"AgentFlow-${System.currentTimeMillis()}.png");put(MediaStore.Images.Media.MIME_TYPE,"image/png");put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/AgentFlow AI");put(MediaStore.Images.Media.IS_PENDING,1) }
            val resolver=context.contentResolver;val uri=resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values) ?: error("Could not create gallery file")
            try { resolver.openOutputStream(uri)?.use{it.write(data)} ?: error("Could not open image file");values.clear();values.put(MediaStore.Images.Media.IS_PENDING,0);resolver.update(uri,values,null,null);uri }
            catch(e:Exception){resolver.delete(uri,null,null);throw e}
        } else {
            val dir=File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES),"AgentFlow AI").apply{mkdirs()}
            val file=File(dir,"AgentFlow-${System.currentTimeMillis()}.png");file.writeBytes(data)
            FileProvider.getUriForFile(context,"${context.packageName}.fileprovider",file)
        }
    }
    private suspend fun fail(task:com.agentflow.ai.data.TaskEntity,message:String):Result { repository.add(task.copy(status="Failed",plan=message));return Result.failure() }
    private class RetryableProviderError(message:String):Exception(message)
    companion object { const val KEY_TASK_ID="image_task_id" }
}
