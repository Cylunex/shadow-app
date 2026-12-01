package com.shadow.bot

import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class GardenPost(val id: Long, val slug: String, val title: String, val summary: String, val tags: List<String>, val date: String, val revision: Int)
data class GardenArticle(val header: GardenPost, val markdown: String, val html: String, val source: String)

/** Anonymous, origin-bound access to Garden's two public reading endpoints. */
class GardenPublic private constructor(private val site: HttpUrl) {
    companion object {
        private val client = OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(30,TimeUnit.SECONDS).build()

        fun fromDirectory(target: String): GardenPublic {
            val link = requireNotNull(target.toHttpUrlOrNull()) { "Garden 站点地址无效。" }
            require(link.isHttps && link.username.isEmpty() && link.password.isEmpty()) { "Garden 需要已配置的 HTTPS 站点。" }
            return GardenPublic(link.newBuilder().encodedPath("/").query(null).fragment(null).build())
        }
    }

    val origin: String get() = site.toString()
    private fun get(url: HttpUrl): JSONObject {
        client.newCall(Request.Builder().url(url).header("Accept","application/json").get().build()).execute().use { response ->
            check(response.isSuccessful) {
                if (response.code == 404) "文章已撤回或不存在。" else "公开文章暂时无法读取（HTTP ${response.code}）。"
            }
            val body = requireNotNull(response.body)
            val limit = 12L * 1024 * 1024
            val source = body.source()
            check(body.contentLength() <= limit && !source.request(limit + 1)) { "文章数据超过本次读取范围。" }
            return JSONObject(source.readUtf8())
        }
    }

    private fun header(row: JSONObject): GardenPost {
        check(row.getString("status") == "published") { "这篇文章尚未公开。" }
        val slug = row.getString("slug")
        require(slug.length in 1..100 && slug !in setOf(".","..") && slug.none { it.isISOControl() || it == '/' || it == '\\' })
        val tags = row.getJSONArray("tags")
        return GardenPost(row.getLong("id").also { require(it > 0) },slug,row.getString("title"),row.getString("summary"),
            List(tags.length(),tags::getString),row.getString("published_at"),row.getInt("revision"))
    }

    internal fun parseList(json: JSONObject): List<GardenPost> {
        val rows=json.getJSONArray("items")
        val selected=List(rows.length(),rows::getJSONObject).filter { it.optString("status")=="published" }.map(::header)
        check(selected.distinctBy { it.slug }.size == selected.size && selected.distinctBy { it.id }.size == selected.size) { "文章目录含有重复记录。" }
        return selected
    }
    fun list(): List<GardenPost> = parseList(get(requireNotNull(site.resolve("/api/posts"))))

    internal fun parseDetail(chosen: GardenPost, json: JSONObject): GardenArticle {
        val current=header(json)
        check(current.id==chosen.id && current.slug==chosen.slug) { "原文章已变更，请重新打开目录。" }
        val origin = requireNotNull(site.resolve("/blog/post.html")).newBuilder().addQueryParameter("slug",current.slug).build()
        return GardenArticle(current,json.getString("content_md"),json.optString("content_html"),origin.toString())
    }
    fun read(chosen: GardenPost): GardenArticle {
        val url=requireNotNull(site.resolve("/api/posts/")).newBuilder().addPathSegment(chosen.slug).build()
        return parseDetail(chosen,get(url))
    }
}
