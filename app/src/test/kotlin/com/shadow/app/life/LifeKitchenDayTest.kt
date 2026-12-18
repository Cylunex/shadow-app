package com.shadow.app.life

import android.net.Uri
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class LifeKitchenDayTest {
    @Test fun explicitAmountsKeepBatchRevisionsAndIgnoreUnusedLots() {
        val meal=JSONObject("""{"entry_id":"meal_entry","plan_revision":7,"ingredients":[{"lots":[
            {"lot_id":"lot_a","revision":2,"quantity":"2.000000","suggested":"1"},
            {"lot_id":"lot_b","revision":3,"quantity":"8","suggested":"2"}]}]}""")
        val date=LocalDate.parse("2026-10-12")
        val command=stockTakeCommand(meal,date,mapOf("lot_a" to "","lot_b" to "0.123456"))
        assertEquals("life.recipe_stock",command.capability)
        assertEquals(7,command.input.getInt("expected_plan_revision"))
        val lot=command.input.kRows("lots").single()
        assertEquals("0.123456",lot.getString("quantity"))
        assertEquals(3,lot.getInt("expected_revision"))
        assertThrows(IllegalArgumentException::class.java){stockTakeCommand(meal,date,mapOf("lot_a" to "2.1"))}
        assertThrows(IllegalArgumentException::class.java){stockTakeCommand(meal,date,mapOf("lot_a" to "0","lot_b" to ""))}
    }

    @Test fun estimateUsesExactDecimalsAndDoesNotAssumeAMissingBudget() {
        val row=JSONObject("""{"currency":"CNY","amount":"0.10","budget":"1","spent":"0.95"}""")
        assertTrue(cookingEstimate(row).contains("超出 0.05 CNY"))
        row.remove("spent")
        assertTrue(cookingEstimate(row).contains("未设总预算"))
    }

    @Test fun libraryFiltersAreEncodedOnEveryPageAndMapDoesNotConnectTrackSegments() {
        val options=RecordOptions(tag="住院 & 医保",documentKind="发票",documentFrom="2026-10-01",documentTo="2026-10-31")
        val uri=Uri.parse(LifeCollection.Library.path("原件","new_cursor",options=options))
        assertEquals(options.tag,uri.getQueryParameter("tag"))
        assertEquals("发票",uri.getQueryParameter("document_kind"))
        assertEquals(options.documentTo,uri.getQueryParameter("document_to"))
        assertEquals("new_cursor",uri.getQueryParameter("cursor"))
        val page=JSONObject("""{"tracks":[{"points":[{"latitude":1,"longitude":2},{"latitude":1,"longitude":3},
            {"latitude":9,"longitude":4,"segment_start":true},{"latitude":9,"longitude":5}]}]}""")
        val scene=travelLayer(TravelData(TravelTarget(null),page,null,emptySet()))
        assertEquals(listOf(2,2),scene.tracks.map{it.size})
        assertTrue(scene.pins.isEmpty())
    }
}
