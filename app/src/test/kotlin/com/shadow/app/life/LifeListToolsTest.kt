package com.shadow.app.life

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class LifeListToolsTest {
    @Test fun unitPriceIsRoundedAfterMultiplyingThePackageSizes() {
        assertEquals("9.9",offerPrice("9.9","500","2","L")?.toPlainString())
        assertEquals("3.333333",offerPrice("1","300","1","kg")?.toPlainString())
        assertEquals("0.166667",offerPrice("1","6","1","件")?.toPlainString())
        assertNull(offerPrice("1","0.5","2","件"))
        assertNull(offerPrice("1","200","0","kg"))
        assertNull(offerPrice("1e6","1","1","kg"))
    }

    @Test fun copyingUsesTheShortfallOnceAndDoesNotHideUnknownStock() {
        val list = JSONObject().put("required_on", "2026-12-12")
        val item = JSONObject("""{"name":"豆腐","quantity":"3","unit":"份","state":"needed","stock_check":{"missing":"0.5"}}""")
        assertEquals("豆腐 · 0.5 份", shoppingNeed(list,item))
        item.getJSONObject("stock_check").put("missing","0.000")
        assertNull(shoppingNeed(list,item))
        item.remove("stock_check")
        assertEquals("豆腐 · 计划 3 份，待核对库存", shoppingNeed(list,item))
        assertEquals("豆腐 · 3 份", shoppingNeed(list.put("shortfall_on","2026-12-12"),item))
        assertNull(shoppingNeed(list,item.put("state","bought")))
    }
    @Test fun checklistNormalizesMarkdownAndFullwidthDuplicatesBeforeSaving() {
        val result = bagAdditions(emptyList(), "- [x] USB 线\n• ＵＳＢ 线\n* [ ] 外套\n-10°C 睡袋")
        assertEquals(listOf("USB 线","外套","-10°C 睡袋"), result.titles)
        assertEquals(1,result.duplicates)
    }
    @Test fun literalSearchRetainsUtf16OffsetsAndHighlightsBothSidesOfASplit() {
        val text = "🎒" + "z".repeat(897) + "[a] [A]"
        val hits = readingMatches(text,"[a]")
        assertEquals(listOf(899,903),hits)
        val parts = libraryParts(text)
        assertEquals(2,parts.size)
        val styled = parts.map { highlightedPart(it,hits.first(),3) }
        assertEquals(text,styled.joinToString("") { it.text })
        assertEquals(listOf(1,2),styled.map { it.spanStyles.single().run { end-start } })
    }
}
