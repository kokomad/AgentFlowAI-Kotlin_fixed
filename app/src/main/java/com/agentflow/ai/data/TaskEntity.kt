package com.agentflow.ai.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey val id: String,
    val title: String,
    val prompt: String,
    val status: String,
    val plan: String,
    val createdAt: Long = System.currentTimeMillis(),
    val remoteId: String? = null,
    val resultUri: String? = null,
)
