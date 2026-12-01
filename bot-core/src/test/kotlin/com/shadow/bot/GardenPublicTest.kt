package com.shadow.bot

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GardenPublicTest {
    private val site=GardenPublic.fromDirectory("https://example.com/blog/index.html?from=hub")
    private fun row(id:Int=32,slug:String="第一篇",state:String="published")=JSONObject().put("id",id).put("slug",slug)
        .put("title","原文").put("summary","摘要").put("revision",3).put("status",state).put("published_at","2026-11-30T10:30:00Z")
        .put("tags",JSONArray().put("测试")).put("content_md","## 小标题\n正文").put("content_html","<h2>小标题</h2><p>正文</p>")
    @Test fun onlyPublishedRowsCanBecomeNativePagesAndTheSourceIsTheConfiguredSite() {
        val rows=JSONObject().put("items",JSONArray().put(row()).put(row(40,"私人草稿","draft")))
        val chosen=site.parseList(rows).single()
        assertEquals(32L,chosen.id)
        val opened=site.parseDetail(chosen,row())
        assertTrue(opened.source.startsWith("https://example.com/blog/post.html?slug="))
        assertTrue(opened.markdown.contains("正文"));assertTrue(opened.html.contains("<h2>"))
        assertThrows(IllegalStateException::class.java){site.parseDetail(chosen,row(91))}
        assertThrows(IllegalStateException::class.java){site.parseDetail(chosen,row(state="withdrawn"))}
        assertThrows(IllegalArgumentException::class.java){site.parseDetail(chosen,row(slug=".."))}
        assertThrows(IllegalArgumentException::class.java){GardenPublic.fromDirectory("https://user:pass@example.com")}
        assertThrows(IllegalArgumentException::class.java){GardenPublic.fromDirectory("http://example.com")}
        assertEquals("https://example.com/",site.origin)
    }
}
