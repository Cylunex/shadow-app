package com.shadow.app.life

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import com.shadow.app.BotTheme
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import com.shadow.app.captureUiPage
import java.time.YearMonth

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h760dp-mdpi", application = Application::class)
class LifeFinanceCategoriesTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun summary() = JSONObject("""{
        "totals":[{"currency":"CNY","gross_expense":"1000.00","net_spending":"975","refund":"25","income":"1600","net_cashflow":"625"}],
        "categories":[
            {"currency":"CNY","category":null,"gross_expense":"130"},
            {"currency":"USD","category":"外币分类","gross_expense":"7000"},
            {"currency":"CNY","category":"阅读","gross_expense":"60"},
            {"currency":"CNY","category":"餐饮","gross_expense":"570"},
            {"currency":"CNY","category":"交通","gross_expense":"240"}
        ]
    }""")

    @Test fun currentEstimatesAndExpiryFiltersFitTheNarrowFinanceScreen() {
        val row = JSONObject("""{"currency":"CNY","active_count":3,"monthly_count":1,"yearly_count":1,
            "unknown_amount_count":1,"other_cadence_count":0,"monthly_equivalent":"19.990000","yearly_equivalent":"239.880000"}""")
        var selected = CardView.All
        ui.setContent {
            BotTheme {
                androidx.compose.foundation.layout.Column {
                    RecurringSummary(listOf(row))
                    CardViewFilters(CardView.All) { selected = it }
                }
            }
        }
        ui.onNodeWithText("月均约 19.99 · 年计约 239.88").assertIsDisplayed()
        ui.onNodeWithText("金额未知 1", substring = true).assertIsDisplayed()
        ui.onNodeWithText("30 天内到期").assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals("&view=expiring", selected.parameter) }
    }

    @Test fun sharesUseGrossAndOnlyTheSelectedCurrency() {
        val body = summary()
        val total = body.reviewRows("totals").single()
        val result = ledgerCategories(body, total)
        assertTrue(result.complete)
        assertEquals(listOf("餐饮", "交通", "", "阅读"), result.rows.map { it.key })
        assertEquals("57%", result.share(result.rows.first().amount))
        assertEquals("<0.1%", result.share("0.0001".toBigDecimal()))
        assertEquals(">99.9%", result.share("999.9999".toBigDecimal()))
        val partial = ledgerCategories(body, total.put("gross_expense", "2000"))
        assertFalse(partial.complete)
        assertEquals("28.5%", partial.share(partial.rows.first().amount))
        val inconsistent = ledgerCategories(body, total.put("gross_expense", "900"))
        assertFalse(inconsistent.complete)
        assertNull(inconsistent.share(inconsistent.rows.first().amount))
        val empty = ledgerCategories(JSONObject(), total.put("gross_expense", "0"))
        assertFalse(empty.complete)
        assertNull(empty.share("0".toBigDecimal()))
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun overviewShortcutsOpenTheSelectedMonthsExpensesAtLargeFontSize() {
        val month = YearMonth.of(2026, 11)
        val body = summary()
        var opened: LedgerFilter? = null
        ui.setContent {
            BotTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                    LedgerOverview(body, month, "CNY", {}, false, {}, { opened = it }, {}, {})
                }
            }
        }
        ui.onNodeWithText("全部支出").assertIsDisplayed().performClick()
        assertEquals(LedgerFilter(month, "CNY", expensesOnly = true), opened)
        ui.onAllNodesWithText("未分类").onFirst().assertIsDisplayed().performClick()
        assertEquals(LedgerFilter(month, "CNY", category = ""), opened)
        ui.onAllNodesWithText("餐饮").onFirst().assertIsDisplayed().performClick()
        assertEquals(LedgerFilter(month, "CNY", category = "餐饮"), opened)
        ui.onNodeWithText("其余 6%").assertIsDisplayed()
        ui.onNodeWithText("外币分类").assertDoesNotExist()
        ui.captureUiPage("life-ledger-share")
    }
}
