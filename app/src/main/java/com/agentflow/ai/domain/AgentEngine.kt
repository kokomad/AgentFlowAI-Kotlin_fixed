package com.agentflow.ai.domain

data class TaskPlan(val intent: String, val steps: List<String>)

/** Deterministic local planner. A configured provider can replace these components without changing UI. */
class IntentAnalyzer {
    fun analyze(prompt: String): String {
        val search=Regex("search|research|find|ابحث|بحث|اكتشف",RegexOption.IGNORE_CASE).containsMatchIn(prompt)
        if(search)return "web_research"
        val create=Regex("create|generate|draw|make|render|أنشئ|انشئ|اصنع|ارسم|ولّد|ولد|صمم",RegexOption.IGNORE_CASE).containsMatchIn(prompt)
        if(create && Regex("image|picture|صورة|صور",RegexOption.IGNORE_CASE).containsMatchIn(prompt))return "image_creation"
        if(Regex("video|فيديو",RegexOption.IGNORE_CASE).containsMatchIn(prompt))return "video_creation"
        return "general_task"
    }
}
class TaskPlanner(private val analyzer: IntentAnalyzer = IntentAnalyzer()) {
    fun plan(prompt: String): TaskPlan {
        val intent = analyzer.analyze(prompt)
        val steps = listOf("Analyze request and constraints", "Select a configured provider or tool", "Review the target and execute with user control", "Collect and summarize the result")
        return TaskPlan(intent, steps)
    }
}
