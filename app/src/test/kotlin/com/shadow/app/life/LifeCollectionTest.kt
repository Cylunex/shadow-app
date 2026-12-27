package com.shadow.app.life

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LifeCollectionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun searchPreviewFindsALateMatchAndCollapsesMultilineText() {
        val source = "较早的内容\n".repeat(40) + "匹配 ABC-00\n" + "后续材料\n".repeat(50)
        val preview = searchExcerpt(source, "abc-00")
        assertTrue(preview.contains("ABC-00"))
        assertTrue(preview.startsWith("…") && preview.endsWith("…"))
        assertFalse(preview.contains('\n'))
        assertTrue(preview.length <= 162)
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun librarySearchAndTypeRemainReachableAfterScrolling() {
        val restore = StateRestorationTester(compose)
        val types = mutableListOf<String?>()
        restore.setContent { MaterialTheme {
            CollectionList(LifeCollection.Library, load = { _, _ -> error("使用资料类型查询") },
                filtered = { _, _, options ->
                    val type = options.libraryType
                    types += type
                    val rows = if (type == "document") listOf(CollectionRow("library_file", "资料文件", "", null, true))
                    else List(30) { index -> CollectionRow("library_$index", "资料 $index", "", null, true) }
                    CollectionPage(rows, null, false)
                }) {}
        } }
        compose.onNodeWithText("图片").performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("资料 29"))
        compose.onNodeWithText("资料 29").performClick()
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("资料 29").assertIsDisplayed()
        compose.onNodeWithContentDescription("搜索生活资料").assertIsDisplayed()
        compose.onNodeWithText("文件").assertIsDisplayed().performClick()
        compose.onNodeWithText("资料文件").assertIsDisplayed()
        assertEquals(listOf(null, "image", "image", "document"), types)
    }

    @Test fun overviewSearchOpensTheSameQueryAndFactResultsWithoutSubmittingAgain() {
        var request: Pair<Boolean, String>? = null
        compose.setContent { MaterialTheme {
            CollectionList(LifeCollection.Search, initialQuery = "书店",
                browse = { options, term, _ ->
                    request = options.facts to term
                    CollectionPage(listOf(CollectionRow("library_book", "书店游记", "", null, true)), null, false)
                },
                load = { _, _ -> error("使用跨分类查询") }) {}
        } }
        compose.onNodeWithContentDescription("搜索生活记录").assertTextContains("书店")
        compose.onNodeWithText("书店游记").assertIsDisplayed()
        assertEquals(true to "书店", request)
    }

    @Test fun libraryFiltersIncludeHistoricalItemAliasesOnEveryPageAndKeepTheBatchAndThumbnail() {
        val uri=android.net.Uri.parse(LifeCollection.Library.path("海边","cursor/2",libraryType="image"))
        assertEquals("image,photo,screenshot",uri.getQueryParameter("item_types"))
        assertEquals("海边",uri.getQueryParameter("q"));assertEquals("cursor/2",uri.getQueryParameter("cursor"))
        val page=LifeCollection.Library.page(JSONObject("""{"items":[{"id":"library_image1","kind":"library_item","title":"相片","batch_id":"upload_1","library_preview":{"source":"album","image_version_id":"asset_image1"}}]}"""),"")
        val row=page.rows.single();assertEquals("upload_1",row.batch);assertEquals("asset_image1",row.thumbnail);assertTrue(row.library)
    }

    @Test fun searchAndPagingKeepAuthorityInDeclaredDomain() {
        val path = LifeCollection.Money.path("票 & 茶", "next/?")
        val uri = android.net.Uri.parse(path)
        assertEquals("/api/money", uri.path)
        assertEquals("票 & 茶", uri.getQueryParameter("q"))
        assertEquals("next/?", uri.getQueryParameter("cursor"))
        val refundPicker = android.net.Uri.parse(LifeCollection.Money.path("", null, expensesOnly = true))
        assertEquals(setOf("limit", "entry_type"), refundPicker.queryParameterNames)
        assertEquals("expense", refundPicker.getQueryParameter("entry_type"))
        val month = java.time.YearMonth.of(2026, 11)
        val ledger = LedgerFilter(month, "KWD", category = "")
        val uncategorized = android.net.Uri.parse(LifeCollection.Money.path("饭", "next", ledger = ledger))
        assertEquals("", uncategorized.getQueryParameter("category"))
        assertEquals("expense", uncategorized.getQueryParameter("entry_type"))
        assertEquals("2026-11", uncategorized.getQueryParameter("period"))
        assertEquals("KWD", uncategorized.getQueryParameter("currency"))
        assertEquals("next", uncategorized.getQueryParameter("cursor"))
        val daily = android.net.Uri.parse(LifeCollection.Money.path("", null, ledger = LedgerFilter(month, day = month.atDay(16))))
        assertEquals("2026-11-16", daily.getQueryParameter("on"))
        assertNull(daily.getQueryParameter("entry_type"))
        assertNull(daily.getQueryParameter("currency"))
        assertEquals("计划", android.net.Uri.parse(LifeCollection.Plans.path("计划", null)).getQueryParameter("q"))
        val plan = JSONObject("""{"items":[{"id":"project_fixture","title":"出游","goal":"买火车票"}]}""")
        assertEquals("project_fixture", LifeCollection.Plans.page(plan, "火车").rows.single().target?.id)
        plan.getJSONArray("items").getJSONObject(0).put("actions", org.json.JSONArray("""[{"title":"预约游泳"}]"""))
        val hit = LifeCollection.Plans.page(plan, "游泳").rows.single()
        assertEquals("预约游泳", (hit.previewData as CollectionPreview.Project).match)
    }

    @Test fun opensOriginalFromSecondPageAndKeepsForeignCurrency() {
        val first = JSONObject("""{"items":[{"id":"money_initial","kind":"money_entry","title":"早餐","amount":"12.10","currency":"CNY","happened_on":"2026-04-05"}],"next_cursor":"another"}""")
        val second = JSONObject("""{"items":[{"id":"money_transit","kind":"money_entry","record_id":"record_transit","title":"车票","amount":"8.99","currency":"EUR"}],"next_cursor":null}""")
        var chosen: CollectionRow? = null
        compose.setContent { MaterialTheme {
            CollectionList(LifeCollection.Money, load = { _, cursor -> LifeCollection.Money.page(if (cursor == null) first else second, "") }) { chosen = it }
        } }
        compose.onNodeWithText("早餐").assertExists()
        compose.onNodeWithText("更多记录").performClick()
        compose.onNodeWithText("8.99 EUR").assertExists()
        compose.onNodeWithText("车票").performClick()
        assertEquals("/api/life/records/money_transit?sections=money", chosen?.target?.path)
        compose.onNodeWithText("更多记录").assertDoesNotExist()
    }

    @Test fun interruptedNextPageRetainsVisibleRecordsAndRetriesTheSameCursor() {
        val requests = mutableListOf<String?>()
        var fail = true
        compose.setContent { MaterialTheme {
            CollectionList(LifeCollection.Money, load = { _, cursor ->
                requests += cursor
                if (cursor != null && fail) {
                    fail = false
                    throw LifeConnectionUnavailable("网络暂时中断")
                }
                val title = if (cursor == null) "原有账目" else "后续账目"
                CollectionPage(listOf(CollectionRow(title, title, "", null, false)), if (cursor == null) "next" else null, false)
            }) {}
        } }
        compose.onNodeWithText("更多记录").performClick()
        compose.onNodeWithText("网络暂时中断").assertExists()
        compose.onNodeWithText("原有账目").assertExists()
        compose.onNodeWithText("重新读取").performClick()
        compose.onNodeWithText("后续账目").assertExists()
        assertEquals(listOf(null, "next", "next"), requests)
    }

    @Test fun denialOnNextPageRetractsEarlierDataAndRestartsTheRead() {
        val requests = mutableListOf<String?>()
        var deny = true
        compose.setContent { MaterialTheme {
            CollectionList(LifeCollection.Money, load = { _, cursor ->
                requests += cursor
                if (cursor != null && deny) {
                    deny = false
                    throw LifeHttpFailure(403, "读取权限已变化")
                }
                val title = if (cursor == null) "账本首页" else "账本次页"
                CollectionPage(listOf(CollectionRow(title, title, "", null, false)), if (cursor == null) "next" else null, false)
            }) {}
        } }
        compose.onNodeWithText("更多记录").performClick()
        compose.onNodeWithText("读取权限已变化").assertExists()
        compose.onNodeWithText("账本首页").assertDoesNotExist()
        compose.onNodeWithText("重新读取").performClick()
        compose.onNodeWithText("账本次页").assertExists()
        assertEquals(listOf(null, "next", null, "next"), requests)
    }

    @Test fun refreshingASavedPageRestoresLiveActionsAndReplacesItsRows() {
        var offline = true
        compose.setContent { MaterialTheme {
            CollectionList(LifeCollection.Money, actions = { androidx.compose.material3.Text("记收支") }, load = { _, _ ->
                val title = if (offline) "上次读取的账目" else "最新账目"
                CollectionPage(listOf(CollectionRow(title, title, "", null, false)), null, false, if (offline) 1000L else null)
            }) {}
        } }
        compose.onNodeWithText("离线副本", substring = true).assertExists()
        compose.onNodeWithText("上次读取的账目").assertExists()
        compose.onNodeWithText("记收支").assertDoesNotExist()
        compose.runOnIdle { offline = false }
        compose.onNodeWithText("重新联网读取").performClick()
        compose.onNodeWithText("离线副本", substring = true).assertDoesNotExist()
        compose.onNodeWithText("上次读取的账目").assertDoesNotExist()
        compose.onNodeWithText("最新账目").assertExists()
        compose.onNodeWithText("记收支").assertExists()
    }

    @Test fun savedMealShowsTheOriginalDayFoodsAndNotesWithoutRequiringADayList() {
        val row = JSONObject("""{"meal_type":"lunch","items":[{"name":"面条","quantity":"2","unit":"碗","energy_kcal":"450"}],"note":"少油"}""")
        val date = java.time.LocalDate.parse("2026-11-24")
        val detail = cachedMealDetail(row, date)
        assertEquals(mealLabels.getValue("lunch"), detail.title)
        assertTrue("日期" to "2026-11-24" in detail.fields)
        assertTrue("菜品" to "面条 · 2 碗" in detail.fields)
        assertTrue("备注" to "少油" in detail.fields)
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun restoringSubmittedSearchReturnsToTheChosenResultOnPageTwo() {
        val restore = StateRestorationTester(compose)
        val cursors = mutableListOf<String?>()
        restore.setContent { MaterialTheme {
            CollectionList(LifeCollection.Money, load = { query, cursor ->
                if (query.isNotEmpty()) cursors += cursor
                val start = if (cursor == null) 0 else 15
                val rows = (start until start + 15).map { index ->
                    val id = "money_item_$index"
                    CollectionRow(id, "出行账目 $index", "合成记录", DayRecordTarget("money", "money_entry", id, null), false)
                }
                CollectionPage(rows, if (cursor == null) "page2" else null, false)
            }) {}
        } }
        compose.onNodeWithContentDescription("搜索账本与购买").performTextInput("出行")
        compose.onNodeWithContentDescription("搜索").performClick()
        val list = compose.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("更多记录"))
        compose.onNodeWithText("更多记录").performClick()
        list.performScrollToNode(hasText("出行账目 25"))
        compose.onNodeWithText("出行账目 25").performClick()
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("出行账目 25").assertIsDisplayed()
        assertEquals(listOf(null, "page2", null, "page2"), cursors)
    }
}
