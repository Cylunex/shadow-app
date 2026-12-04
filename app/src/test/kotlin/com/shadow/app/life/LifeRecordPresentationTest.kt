package com.shadow.app.life

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.unit.Density
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import com.shadow.life.InvestmentScene
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h760dp-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LifeRecordPresentationTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun projectBoardUsesEligibleActionsAndOpensOriginalProject() {
        val response = JSONObject("""{"items":[{"id":"project_garden","title":"阳台香草园","goal":"把三盆香草移栽到窗边","state":"active","ends_on":"2026-12-12","milestones":[{"state":"planned"}],"actions":[{"state":"completed"},{"state":"cancelled"},{"state":"open"}]},{"id":"project_photos","title":"整理旅行相册","state":"completed","actions":[{"state":"completed"}]}]}""")
        var opened: CollectionRow? = null
        ui.setContent { BotTheme { Surface { CollectionList(LifeCollection.Plans, load = { q, _ -> LifeCollection.Plans.page(response,q) }) { opened = it } } } }
        ui.onNodeWithText("已完成行动  1 / 2").assertIsDisplayed()
        ui.onNodeWithText("已达成里程碑  0 / 1").assertIsDisplayed()
        ui.onNodeWithText("阳台香草园").performClick()
        assertEquals("project_garden", opened?.target?.id)
        screenshot("life-projects-by-progress")
    }

    @Test fun imagesPreserveUploadBoundariesAndHeadersWhenPaging() {
        val photos = listOf("a", "a", "a", "b", null, null).mapIndexed { i, batch ->
            CollectionRow("library_photo$i","照片 $i", "", null, true, batch)
        }
        assertEquals(listOf(2, 1, 1, 2), collectionBands(photos, true).map { it.size })
        assertEquals(photos, collectionBands(photos, true).flatten())
        assertEquals(photos.size, collectionBands(photos, false).size)
    }

    @Test fun itemDeadlineFiltersFollowLifeAttentionAndOpenTheExactItem() {
        val response = JSONObject("""{"items":[
            {"id":"owned_item_camera","name":"相机","ownership_state":"owned","return_by":"2026-12-10"},
            {"id":"owned_item_watch","name":"手表","ownership_state":"owned","warranty_ends_on":"2026-12-04"},
            {"id":"owned_item_lens","name":"镜头","ownership_state":"owned","return_by":"2026-12-09"}],
            "attention":{"items":[
                {"item_id":"owned_item_camera","return_window":{"state":"soon"}},
                {"item_id":"owned_item_watch","warranty":{"state":"today"}},
                {"item_id":"owned_item_lens","return_window":{"state":"unknown"}}]}}""")
        var opened: CollectionRow? = null
        ui.setContent { BotTheme { CollectionList(LifeCollection.Items, load = { q, _ -> LifeCollection.Items.page(response, q) }) { opened = it } } }
        ui.onNodeWithText("退货临期").performClick()
        ui.onNodeWithText("相机").assertIsDisplayed().performClick()
        assertEquals("owned_item_camera", opened?.target?.id)
        ui.onNodeWithText("镜头").assertDoesNotExist()
        ui.onNodeWithText("保修临期").performClick()
        ui.onNodeWithText("手表").assertIsDisplayed()
        ui.onNodeWithText("相机").assertDoesNotExist()
        screenshot("life-item-deadlines")
        ui.onNodeWithText("全部").performClick()
        ui.onNodeWithText("镜头").assertExists()
    }

    @Test fun reflowFromTwoPhotoColumnsReturnsToTheOpenedImage() {
        val restorer = StateRestorationTester(ui)
        val scale = mutableFloatStateOf(1f)
        val photos = (1..40).map { i -> CollectionRow("library_photo$i", "照片 $i", "", null, true) }
        val page = CollectionPage(photos, null, false)
        var opened: String? = null
        restorer.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale.floatValue)) {
                BotTheme { CollectionList(LifeCollection.Library, load = { _,_ -> page },
                    filteredLibrary = { _,_,_ -> page }) { opened = it.id } }
            }
        }
        ui.onNodeWithText("图片").performClick()
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("照片 30"))
        ui.onNodeWithText("照片 30").performClick()
        assertEquals("library_photo30", opened)
        scale.floatValue = 1.6f
        restorer.emulateSavedInstanceStateRestore()
        ui.onNodeWithText("照片 30").assertIsDisplayed()
    }

    @Test fun tradeEvidenceKeepsEverySourceValueAndDistinguishesDirectionPriceAndIdentity() {
        val fields = listOf("证券名称" to "示例证券", "证券代码" to "000001", "买卖方向" to "买入",
            "成交价（元）" to "17.580", "成交数量（股）" to "300", "成交编号" to "000085")
        ui.setContent { BotTheme { Surface(modifier = Modifier.fillMaxSize()) {
            Column(Modifier.padding(16.dp)) { InvestmentEvidenceRow(InvestmentScene.Trades, fields, 0) }
        } } }
        for ((label,value) in fields) {
            ui.onNodeWithText(label).assertIsDisplayed()
            ui.onNodeWithText(value).assertIsDisplayed()
        }
        screenshot("life-captured-trade")
    }

    @Test fun briefCaptureAndMissingMeasurementsKeepOriginalMeaning() {
        assertEquals("42 秒", captureDuration(42))
        assertEquals("1 分 2 秒", captureDuration(62))
        val project = JSONObject("""{"actions":[{"state":"cancelled"}]}""")
        assertNull(project.lifeProgress("milestones"))
        assertEquals(LifeProgress(0,0),project.lifeProgress("actions"))
    }

    @Test fun tripDayAndClockUseTheSameZoneAcrossMidnight() {
        val workspace = JSONObject("""{"visits":[{"id":"visit_timed","place_name":"车站","occurred_on":"2026-01-05","occurred_at":"2026-01-06T01:30:00Z","time_zone":"America/Los_Angeles"},{"id":"visit_date_only","place_name":"公园","occurred_on":"2026-01-05"}]}""")
        val trip = TravelData(TravelTarget("trip_fixture"), workspace, JSONObject("""{"trip":{"time_zone":"Asia/Tokyo"}}"""), emptySet())
        val events = travelItinerary(trip)
        assertEquals("2026-01-05", events[0].day.toString())
        assertNull(events[0].time)
        assertEquals("2026-01-06", events[1].day.toString())
        assertEquals("10:30", events[1].time.toString())
    }

    private fun screenshot(name: String) {
        val directory = System.getProperty("botScreenshots")?.let(::File) ?: return
        val bitmap = ui.runOnIdle {
            val view = ui.activity.window.decorView
            Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        directory.mkdirs()
        File(directory,"$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
        bitmap.recycle()
    }
}
