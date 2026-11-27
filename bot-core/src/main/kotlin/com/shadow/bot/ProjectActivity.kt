package com.shadow.bot

import org.json.JSONObject

data class ProjectMessage(val id: String, val role: String, val entryId: String, val entryName: String, val text: String, val at: Long)
data class ProjectWork(val id: String, val entryId: String, val entryName: String, val goal: String, val state: String, val result: String)
data class ProjectActivity(val projectId: String, val generation: String, val epoch: Long,
    val messages: List<ProjectMessage>, val works: List<ProjectWork>)

internal fun parseProjectActivity(directory: ProjectDirectory, project: EcosystemProject, row: JSONObject): ProjectActivity {
    require(row.opt("projectId") == project.id && row.opt("generation") == directory.generation &&
        row.integer("epoch") == directory.epoch) { "项目或来源版本已变化，请重新读取。" }

    fun rows(key: String): List<JSONObject> {
        val array = row.getJSONArray(key)
        require(array.length() <= 20) { "项目活动条目超出上限。" }
        return array.objects()
    }
    val messages = rows("messages").map {
        val role = it.required("role", 16)
        require(role == "user" || role == "assistant") { "项目活动的消息角色无效。" }
        ProjectMessage(it.required("id", 256), role, it.required("entryId", 256), it.required("entryName", 100),
            it.required("text", 600), it.integer("at"))
    }
    val works = rows("works").map {
        ProjectWork(it.required("id", 256), it.required("entryId", 256), it.required("entryName", 100),
            it.required("goal", 600, allowEmpty = true), it.required("state", 64, allowEmpty = true), it.required("result", 600, allowEmpty = true))
    }
    return ProjectActivity(project.id, directory.generation, directory.epoch, messages, works)
}

private fun JSONObject.required(key: String, limit: Int, allowEmpty: Boolean = false): String {
    val value = opt(key) as? String
    require(value != null && value.length <= limit && (allowEmpty || value.isNotBlank())) { "项目活动字段无效。" }
    return value
}

private fun JSONObject.integer(key: String): Long {
    val number = opt(key)
    require(number is Long || number is Int) { "项目活动的时间或版本无效。" }
    return (number as Number).toLong().also { require(it >= 0) { "项目活动的时间或版本无效。" } }
}
