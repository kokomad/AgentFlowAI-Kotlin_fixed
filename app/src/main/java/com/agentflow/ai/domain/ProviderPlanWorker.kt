package com.agentflow.ai.domain

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.agentflow.ai.data.AgentDatabase
import com.agentflow.ai.data.TaskRepository
import com.agentflow.ai.security.KeyVault
import kotlinx.coroutines.CancellationException
import java.io.IOException

class ProviderPlanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY_TASK_ID) ?: return Result.failure()
        val repo = TaskRepository(AgentDatabase.get(applicationContext).tasks())
        val task = repo.find(id) ?: return Result.failure()
        val vault = KeyVault(applicationContext)
        val endpoint = vault.get("endpoint") ?: return fail(repo,task,"Configure an AI provider before retrying")
        val key = vault.get("api_key") ?: return fail(repo,task,"Add an API key before retrying")
        val model = vault.get("model") ?: return fail(repo,task,"Choose a model before retrying")
        repo.add(task.copy(status = "Running"))
        return try {
            val plan = OpenAiCompatibleProvider().plan(endpoint, model, key, task.prompt)
            repo.add(task.copy(status = "Completed", plan = plan))
            Result.success()
        } catch(e:CancellationException) { throw e
        } catch (e: Exception) {
            val retryable=if(e is ProviderRequestException)e.retryable else e is IOException
            if (retryable && runAttemptCount < 2) Result.retry()
            else { repo.add(task.copy(status = "Failed", plan = task.plan + "\n\n" + (e.message ?: "Provider request failed"))); Result.failure() }
        }
    }
    private suspend fun fail(repo:TaskRepository,task:com.agentflow.ai.data.TaskEntity,message:String):Result { repo.add(task.copy(status="Waiting",plan=message));return Result.failure() }
    companion object { const val KEY_TASK_ID = "task_id" }
}
