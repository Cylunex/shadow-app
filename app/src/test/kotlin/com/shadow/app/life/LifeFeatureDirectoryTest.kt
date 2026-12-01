package com.shadow.app.life

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import android.content.Intent
import com.shadow.life.ShadowApp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=ShadowApp::class)
class LifeFeatureDirectoryTest {
    @get:Rule val ui=createComposeRule()
    private val app get()=RuntimeEnvironment.getApplication() as ShadowApp
    private fun owner(name:String)=com.shadow.life.ProductSession(name,name,"http://127.0.0.1:1","{}",generation=3L)
    @Test fun indexesEverySharedActionAndItsIntentOpensTheCorrectFormAndOwner(){
        val groups=app.assets.open("life-personal-records.json").bufferedReader().use{personalGroups(it.readText())}
        val index=lifeFeatures(groups)
        assertEquals(index.size,index.map{it.key}.distinct().size)
        val personal=index.filter{it.key.startsWith("personal/")}
        assertEquals(37,personal.size)
        val owner=owner("directory_owner")
        for(item in personal){
            val target=item.route(app,owner,LocalDate.now());val group=target.getIntExtra("group",-1);val action=target.getIntExtra("action",-1)
            assertEquals(item.title,groups[group].actions[action].title)
            assertEquals(owner.accountId,target.getStringExtra("owner"));assertEquals(owner.generation,target.getLongExtra("generation",-1))
        }
        assertTrue(index.any{it.key=="finance/Foreign" && it.matches("汇率 分摊")})
        assertEquals("recipes",index.single{it.key=="kitchen/recipes"}.route(app,owner,LocalDate.now()).getStringExtra("tab"))
    }
    @Test fun oneSearchCanOpenTheRealRecordAndTheMatchedService(){
        val owner=owner("features_search")
        val groups=app.assets.open("life-personal-records.json").bufferedReader().use{personalGroups(it.readText())}
        var opened: Intent?=null
        ui.setContent{ MaterialTheme { FeatureSearch(lifeFeatures(groups),owner,{},load={q,_->
            assertEquals("体检",q)
            CollectionPage(listOf(CollectionRow("library_checkup","体检原报告","2026-11-30",null,true)),null,false)
        },open={opened=it}) } }
        ui.onNodeWithText("搜索功能或记录").performTextInput("体检")
        ui.waitUntil(6_000){ui.onAllNodesWithText("体检原报告").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("体检原报告").performScrollTo().performClick()
        assertEquals("shadow://life/library/library_checkup",opened?.dataString)
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("体检指标"))
        ui.onNodeWithText("体检指标").performClick()
        assertEquals(LifeReviewActivity::class.java.name,opened?.component?.className)
        assertEquals(LifeReviewSection.Labs.name,opened?.getStringExtra("section"))
    }
}
