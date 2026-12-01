package com.shadow.app.life

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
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
        assertNull(android.net.Uri.parse(LifeCollection.Plans.path("计划", null)).getQueryParameter("q"))
        val plan = JSONObject("""{"items":[{"id":"project_fixture","title":"出游","goal":"买火车票"}]}""")
        assertEquals("project_fixture", LifeCollection.Plans.page(plan, "火车").rows.single().target?.id)
        assertTrue(LifeCollection.Plans.page(plan, "游泳").rows.isEmpty())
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
}
