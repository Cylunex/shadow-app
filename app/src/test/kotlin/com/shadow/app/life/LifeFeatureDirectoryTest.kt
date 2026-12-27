package com.shadow.app.life

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
        assertSame(index, index.matchingLifeFeatures("  "))
        assertTrue(index.matchingLifeFeatures("  汇率  分摊 ").any { it.key == "finance/Foreign" })
        assertTrue(index.matchingLifeFeatures("账单\tcSv").any { it.key == "import" })
        assertTrue(index.matchingLifeFeatures("汇率 睡觉").isEmpty())
        val day = LocalDate.parse("2026-01-13")
        val recipes = index.single { it.key == "kitchen/recipes" }.route(app, owner, day)
        assertEquals("recipes", recipes.getStringExtra("tab"))
        assertEquals(day.toString(), recipes.getStringExtra("day"))
        val meal = LifeDailyEntryActivity.recipeIntent(app,owner,"recipe_fixture",2,"番茄汤",day)
        assertEquals(day.toString(), meal.getStringExtra("date"))
    }
    @Test fun oneSearchCanOpenTheRealRecordAndTheMatchedService(){
        val owner=owner("features_search")
        val groups=app.assets.open("life-personal-records.json").bufferedReader().use{personalGroups(it.readText())}
        val selectedDay = LocalDate.parse("2026-01-13")
        var opened: Intent?=null
        ui.setContent{ MaterialTheme { FeatureSearch(lifeFeatures(groups),owner,{},selectedDay,load={q,_->
            assertEquals("体检",q)
            CollectionPage(listOf(CollectionRow("library_checkup","体检原报告","2026-11-30",null,true)),null,false)
        },open={opened=it}) } }
        ui.onNodeWithContentDescription("搜索功能或记录").performTextInput("体检")
        ui.waitUntil(6_000){ui.onAllNodesWithText("体检原报告").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("体检原报告").performScrollTo().performClick()
        assertEquals("shadow://life/library/library_checkup",opened?.dataString)
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("体检指标"))
        ui.onNodeWithText("体检指标").performClick()
        assertEquals(LifeReviewActivity::class.java.name,opened?.component?.className)
        assertEquals(LifeReviewSection.Labs.name,opened?.getStringExtra("section"))
        assertEquals(selectedDay.toString(), opened?.getStringExtra("date"))
        val weight = lifeFeatures(groups).single { it.key == "weight" }.route(app, owner, selectedDay)
        assertEquals(selectedDay.toString(), weight.getStringExtra(LifeWorkspaceActivity.DATE))
    }

    @Test fun emptySearchCombinesBothGroupsOnlyAfterACompleteRead() {
        val services = lifeFeatures(emptyList())
        val session = owner("features_empty")
        var failFirstRead = true
        val finishRead = kotlinx.coroutines.CompletableDeferred<Unit>()
        val empty = CollectionPage(emptyList(), null, false)
        ui.setContent { MaterialTheme {
            FeatureSearch(services, session, {}, load = { query, _ ->
                when (query) {
                    "全无匹配" -> {
                        finishRead.await()
                        if (failFirstRead) {
                            failFirstRead = false
                            error("读取失败")
                        }
                        empty
                    }
                    "仅在记录" -> CollectionPage(listOf(CollectionRow("record_fixture", "仅在记录中的条目", "", null, false)), null, false)
                    else -> empty
                }
            }, open = {})
        } }
        val input = ui.onNodeWithContentDescription("搜索功能或记录")
        fun awaitText(value: String) = ui.waitUntil(6_000) { ui.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
        input.performTextInput("全无匹配")
        awaitText("没有匹配的功能。")
        ui.onNodeWithText("没有匹配的功能或记录。").assertDoesNotExist()
        finishRead.complete(Unit)
        awaitText("读取失败")
        ui.onNodeWithText("没有匹配的功能或记录。").assertDoesNotExist()
        ui.onNodeWithText("重新读取").performClick()
        awaitText("没有匹配的功能或记录。")
        ui.onAllNodesWithText("没有匹配的功能或记录。").assertCountEquals(1)
        ui.onNodeWithText("没有匹配的记录。").assertDoesNotExist()
        ui.onNodeWithText("没有匹配的功能。").assertDoesNotExist()

        input.performTextReplacement("体检")
        awaitText("没有匹配的记录。")
        ui.onNodeWithText("体检指标").assertExists()
        ui.onNodeWithText("没有匹配的功能或记录。").assertDoesNotExist()
        input.performTextReplacement("仅在记录")
        awaitText("仅在记录中的条目")
        ui.onNodeWithText("没有匹配的功能。").assertExists()
        ui.onNodeWithText("没有匹配的功能或记录。").assertDoesNotExist()
    }

    @Test fun temporaryPageFailureKeepsResultsAndRetriesOnlyThatCursorWhileDenialRestarts() {
        val session = owner("features_retry")
        val reads = mutableListOf<String?>()
        val first = CollectionRow("record_1", "首条记录", "", null, false)
        val second = CollectionRow("record_2", "次条记录", "", null, false)
        ui.setContent { MaterialTheme {
            FeatureSearch(emptyList(), session, {}, load = { _, cursor ->
                reads.add(cursor)
                when {
                    cursor == null -> CollectionPage(listOf(first), "next", false)
                    reads.size == 2 -> throw LifeHttpFailure(503, "暂时不可用")
                    cursor == "next" -> CollectionPage(listOf(first.copy(title = "重复记录"), second), "last", false)
                    else -> throw LifeHttpFailure(403, "无权读取")
                }
            }, open = {})
        } }
        ui.onNodeWithContentDescription("搜索功能或记录").performTextInput("记录")
        fun awaitText(value: String) = ui.waitUntil(6_000) { ui.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
        awaitText("更多业务记录")
        ui.onNodeWithText("更多业务记录").performClick()
        awaitText("暂时不可用")
        ui.onNodeWithText("首条记录").assertExists()
        ui.onNodeWithText("重新读取").performClick()
        awaitText("次条记录")
        ui.onNodeWithText("重复记录").assertDoesNotExist()
        ui.onNodeWithText("首条记录").assertExists()
        ui.onNodeWithText("更多业务记录").performScrollTo().performClick()
        awaitText("无权读取")
        ui.onNodeWithText("首条记录").assertDoesNotExist()
        ui.onNodeWithText("次条记录").assertDoesNotExist()
        ui.onNodeWithText("重新读取").performClick()
        awaitText("次条记录")
        assertEquals(listOf(null, "next", "next", "last", null, "next"), reads)
    }

    @Test fun restoringASecondPageRereadsRecordsForTheActiveAccount() {
        val session = owner("features_paging")
        val restoration = StateRestorationTester(ui)
        val reads = mutableListOf<String?>()
        restoration.setContent { MaterialTheme {
            FeatureSearch(emptyList(), session, {}, load = { _, cursor ->
                reads.add(cursor)
                val name = if (cursor == null) "第一条" else "第二条"
                CollectionPage(listOf(CollectionRow(name, name, "", null, false)), if (cursor == null) "next" else null, false)
            }, open = {})
        } }
        ui.onNodeWithContentDescription("搜索功能或记录").performTextInput("记录")
        ui.waitUntil(6_000) { ui.onAllNodesWithText("更多业务记录").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("更多业务记录").performClick()
        ui.onNodeWithText("第二条").assertExists()
        restoration.emulateSavedInstanceStateRestore()
        ui.waitUntil(6_000) { ui.onAllNodesWithText("第二条").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf(null, "next", null, "next"), reads)
        ui.onNodeWithContentDescription("清除搜索").performClick()
        ui.onNodeWithText("第二条").assertDoesNotExist()
    }
}
