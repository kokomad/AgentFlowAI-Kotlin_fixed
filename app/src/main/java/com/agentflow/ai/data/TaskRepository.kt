package com.agentflow.ai.data

import kotlinx.coroutines.flow.Flow

class TaskRepository(private val dao: TaskDao) {
    val tasks: Flow<List<TaskEntity>> = dao.observeAll()
    suspend fun add(task: TaskEntity) = dao.insert(task)
    suspend fun find(id: String) = dao.find(id)
    suspend fun delete(id: String) = dao.delete(id)
    suspend fun clear() = dao.clear()
}
