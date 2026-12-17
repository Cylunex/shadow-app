package com.shadow.app.life

import com.shadow.life.InvestmentEvidence
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CapturedTradeImportTest {
    private val compact = """
        {"version":1,"scene":"Trades","columns":["证券名称","成交时间","成交价","成交量","买卖方向","成交额"],
         "rows":[["测试证券","10:08:02","16.080","700","卖出","11256.000"]]}
    """.trimIndent()

    @Test fun preservesUnknownAndExplicitZeroChargesAcrossDraftAndRetry() {
        val source = JSONObject(compact).put("today_trades", true).toString()
        val evidence = InvestmentEvidence.from(source, "2026-12-04")
        val initial = evidence.capturedTradeImport()
        assertFalse(initial.body.getJSONArray("rows").getJSONObject(0).has("tax"))
        val options = InvestmentImportOptions(charges = mapOf(0 to TradeCharges("1.2300", "0")))
        val restored = InvestmentImportOptions.restore(JSONObject(options.json().toString()))
        assertEquals(options, restored)
        val request = evidence.capturedTradeImport(charges = restored.charges)
        val fill = request.body.getJSONArray("rows").getJSONObject(0)
        assertEquals("1.23", fill.getString("commission"))
        assertEquals("0", fill.getString("tax"))
        assertNotEquals(initial.key, request.key)
        assertEquals(request.key, evidence.capturedTradeImport(charges = mapOf(0 to TradeCharges("1.23", "0.00"))).key)
        assertTrue(request.summary(JSONObject("""{"status":"complete","imported":0,"skipped_existing":1}""")).contains("未修改"))
        for (invalid in listOf("-1", "0.12345", "1E3", "abc", "100000000000000")) {
            assertThrows(IllegalArgumentException::class.java) {
                evidence.capturedTradeImport(charges = mapOf(0 to TradeCharges(invalid)))
            }
        }
    }

    @Test fun copiesTheExecutedSaleWithShanghaiDateAndStableRequestKey() {
        val source = JSONObject(compact).put("today_trades", true).toString()
        val evidence = InvestmentEvidence.from(source, "2026-12-04")
        val request = evidence.capturedTradeImport()
        assertEquals("2026-12-04T10:08:02+08:00", request.body.getJSONArray("rows").getJSONObject(0).getString("trade_time"))
        val fill = request.body.getJSONArray("rows").getJSONObject(0)
        assertEquals("卖出", fill.getString("trade_type"))
        assertEquals("16.08", fill.getString("price"))
        assertEquals(700, fill.getInt("quantity"))
        assertEquals("11256", fill.getString("amount"))
        assertEquals(request.key, InvestmentPages.restore(evidence.originalSource().toString()).evidence.capturedTradeImport().key)
        assertEquals("Foliant 已新增 0 笔，跳过已录入 1 笔。",
            request.summary(JSONObject("""{"status":"complete","imported":0,"skipped_existing":1}""")))
    }

    @Test fun doesNotUseTheCaptureDateForAnUndatedHistoryListOrInventSeconds() {
        assertThrows(IllegalArgumentException::class.java) {
            InvestmentEvidence.from(compact, "2026-12-04").capturedTradeImport()
        }
        val dated = InvestmentEvidence.from(compact, "2026-12-04")
            .capturedTradeImport(LocalDate.parse("2026-11-30"))
        assertEquals("2026-11-30T10:08:02+08:00", dated.body.getJSONArray("rows").getJSONObject(0).getString("trade_time"))
        val missingSeconds = JSONObject(compact.replace("10:08:02", "10:08")).put("today_trades", true)
        assertThrows(IllegalArgumentException::class.java) {
            InvestmentEvidence.from(missingSeconds.toString(), "2026-12-04").capturedTradeImport()
        }
    }

    @Test fun datedHistoryKeepsEachTradeDayWhenCapturedLater() {
        val history = JSONObject(compact)
        history.getJSONArray("columns").put("成交日期")
        val first = history.getJSONArray("rows").getJSONArray(0).put("2026-12-03")
        history.getJSONArray("rows").put(org.json.JSONArray(first.toString()).put(6, "2026-12-01"))
        val evidence = InvestmentEvidence.from(history.toString(), "2026-12-04")
        assertFalse(evidence.needsTradeDate())
        val payload = evidence.capturedTradeImport().body.getJSONArray("rows")
        assertEquals("2026-12-03T10:08:02+08:00", payload.getJSONObject(0).getString("trade_time"))
        assertEquals("2026-12-01T10:08:02+08:00", payload.getJSONObject(1).getString("trade_time"))
        val selected = evidence.capturedTradeImport(excluded = setOf(0),
            charges = mapOf(0 to TradeCharges("7"), 1 to TradeCharges("3")))
        val remaining = selected.body.getJSONArray("rows").getJSONObject(0)
        assertEquals("3", remaining.getString("commission"))
        assertFalse(remaining.has("tax"))
    }

    @Test fun skipsOnlyExplicitlyExcludedSourceRows() {
        val source = JSONObject(compact).put("today_trades", true)
        source.getJSONArray("rows").put(org.json.JSONArray(listOf("逆回购", "10:10:00", "1", "100", "融资", "100")))
        val evidence = InvestmentEvidence.from(source.toString(), "2026-12-04")
        assertThrows(IllegalArgumentException::class.java) { evidence.capturedTradeImport() }
        val selected = evidence.capturedTradeImport(excluded = setOf(1))
        assertEquals(1, selected.count)
        assertEquals(2, evidence.rows.size)
        assertThrows(IllegalArgumentException::class.java) { evidence.capturedTradeImport(excluded = setOf(0, 1)) }
    }
}
