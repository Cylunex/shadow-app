package com.shadow.bot

import org.json.JSONArray
import org.json.JSONObject

private val projectIdPattern = Regex("[a-z][a-z0-9_-]{0,39}")

data class EcosystemProject(
    val id: String,
    val name: String,
    val title: String,
    val description: String,
    val category: String,
    val preview: String?,
) {
    init { require(projectIdPattern.matches(id)) }
}

data class ProjectDirectory(val generation: String, val epoch: Long, val projects: List<EcosystemProject>, val connectionId: String = "")
data class ProjectRecord(val title: String, val detail: String)
data class ProjectPreview(val projectId: String, val title: String, val items: List<ProjectRecord>)

private fun JSONObject.label(key: String, max: Int = 240): String? =
    (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() && it.length <= max }

internal fun parseProjects(rows: JSONArray?): List<EcosystemProject>? {
    if (rows == null) return null
    val seen = mutableSetOf<String>()
    return buildList {
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val id = row.label("id")?.takeIf(projectIdPattern::matches) ?: continue
            val name = row.label("name") ?: continue
            if (seen.add(id)) add(EcosystemProject(id, name, row.label("title").orEmpty(), row.label("description").orEmpty(),
                row.label("category").orEmpty(), row.label("preview")))
        }
    }
}

internal fun parseProjectPreview(project: EcosystemProject, response: JSONObject): ProjectPreview {
    val title = requireNotNull(project.preview)
    require(response.label("projectId") == project.id && response.label("title") == title) { "项目已变更，请重新读取。" }
    val rows = response.getJSONArray("items")
    require(rows.length() <= 6) { "项目记录数量超出预览范围。" }
    return ProjectPreview(project.id, title, rows.objects().map { row ->
        val itemTitle = requireNotNull(row.label("title")) { "项目记录缺少标题。" }
        val detail = when (val value = row.opt("detail")) {
            null, JSONObject.NULL -> ""
            is String -> value.trim().also { require(it.length <= 240) { "项目记录超出预览范围。" } }
            else -> throw IllegalArgumentException("项目记录格式无效。")
        }
        ProjectRecord(itemTitle, detail)
    })
}
