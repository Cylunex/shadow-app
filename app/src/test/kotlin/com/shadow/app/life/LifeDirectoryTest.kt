package com.shadow.app.life

import com.shadow.app.Destination
import com.shadow.bot.GardenArticle
import com.shadow.bot.GardenPost
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class LifeDirectoryTest {
    @Test fun aConfiguredKnownIdAndLiveGatewayCatalogAreBothRequiredAndTheChatReturnIsPreserved(){
        val data=JSONObject("""{"schema_version":1,"catalog_revision":"v1","items":[
            {"id":"custom-stocks","title":"Foliant","subtitle":"自定义","order":3,"state":"configured","auth_hint":"public","target":{"kind":"browser","url":"https://example.com"}},
            {"id":"shadow-foliant","title":"研究","subtitle":"成交","order":2,"state":"configured","auth_hint":"shadow_identity","target":{"kind":"browser","url":"https://example.org"}}]}""")
        val result=lifeDirectory(data);assertEquals("shadow-foliant",result.first().id)
        assertNull(result.last().hostProject(listOf("foliant")));assertNull(result.first().hostProject(emptyList()))
        assertEquals("foliant",result.first().hostProject(listOf("foliant")))
        assertNull(result.first().copy(state="disabled").hostProject(listOf("foliant")))
        val ticket=LifeReturn("gateway","thread",Destination.Chat,Destination.Chat,null,null,true,project="foliant",projectScope="source")
        assertEquals(ticket,LifeReturn.read(ticket.bundle()))
    }
    @Test fun articleUsesNativeReadableTextAndOnlyOpensLookedUpLinksOnUserAction() {
        val post=GardenPost(32,"a","文章","摘要",emptyList(),"2026-11-30",1)
        val part=gardenParagraphs(GardenArticle(post,"备用","<h2>标题</h2><p>文字 <a href='/blog/related'>相关</a> <a href='file:///private/path'>本地</a></p>","https://example.com/blog/post.html?slug=a")).single()
        assertTrue(part.body.text.contains("标题"));assertFalse(part.body.text.contains("<p>"))
        assertEquals(listOf("相关" to "https://example.com/blog/related"),part.links)
    }
}
