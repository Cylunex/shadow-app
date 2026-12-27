package com.shadow.app.life

import android.app.Application
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.shadow.app.BotTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w420dp-h800dp-mdpi")
class LifeTravelMapInteractionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun inlineVerticalDragScrollsThePageAndOpeningTheMapKeepsPinSelection() {
        val bay = TravelPin("place", "place_bay", "海湾", TravelPoint(29.0, 120.0), null)
        val layer = TravelLayer(listOf(bay), emptyList(), emptyList())
        var page: (() -> Int)? = null
        var opened: TravelPin? = null
        compose.setContent {
            BotTheme {
                val list = rememberLazyListState()
                page = { list.firstVisibleItemIndex * 10_000 + list.firstVisibleItemScrollOffset }
                LazyColumn(Modifier.fillMaxSize(), state = list) {
                    item { LifeTravelMap(layer, { opened = it }, null, online = false) }
                    items(100) { Text("第 $it 条旅行记录") }
                }
            }
        }
        val map = compose.onNodeWithContentDescription("旅行地图，可缩放、移动和选择地点")
        map.performTouchInput { swipeUp() }
        compose.runOnIdle { assertTrue(requireNotNull(page)() > 0) }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        map.performTouchInput { click(center) }
        val selected = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已选中 海湾")
        map.assert(selected)
        compose.onNodeWithText("展开地图").performClick()
        map.assert(selected)
        compose.onNodeWithText("收起地图").performClick()
        map.assert(selected)
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("查看 · 海湾"))
        compose.onNodeWithText("查看 · 海湾").performClick()
        compose.runOnIdle { assertEquals(bay, opened) }
    }

    @Test fun fitAllUsesTheLatestVisiblePinsWithoutResettingTheCurrentCameraOnFilter() {
        val bay = TravelPin("place", "place_bay", "海湾", TravelPoint(29.0, 120.0), null)
        val village = TravelPin("place", "place_village", "山村", TravelPoint(41.0, 100.0), null)
        val layer = mutableStateOf(TravelLayer(listOf(bay), emptyList(), emptyList()))
        lateinit var mapState: TravelOfflineMapState
        compose.setContent {
            BotTheme {
                val visible = layer.value
                mapState = rememberTravelOfflineMap(visible, loadLand = false)
                TravelOfflineMap(mapState, visible, {}, null, height = 290.dp, expanded = false)
            }
        }
        compose.onNodeWithText("放大").performClick()
        val oldCamera = compose.runOnIdle { mapState.camera }
        compose.runOnIdle { layer.value = layer.value.copy(pins = listOf(village)) }
        compose.runOnIdle { assertEquals(oldCamera, mapState.camera) }

        compose.onNodeWithText("全览").performClick()
        compose.runOnIdle { assertEquals(TravelCamera.fit(listOf(village.point)), mapState.camera) }
        val map = compose.onNodeWithContentDescription("旅行地图，可缩放、移动和选择地点")
        map.performTouchInput { click(center) }
        map.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已选中 山村"))
    }

    @Test fun embeddedMapHandsOffVerticalDragsAndRetainsTheNativeViewWhenMoved() {
        compose.runOnIdle {
            val events = mutableListOf<Int>()
            val view = object : View(compose.activity) {
                override fun onTouchEvent(event: MotionEvent): Boolean {
                    events += event.actionMasked
                    return true
                }
            }
            val inline = TravelMapFrame(compose.activity)
            val fullScreen = TravelMapFrame(compose.activity)
            fun layout(host: TravelMapFrame) {
                val size = View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY)
                host.measure(size, size)
                host.layout(0, 0, 300, 300)
            }
            fun send(host: TravelMapFrame, action: Int, y: Float) {
                val event = MotionEvent.obtain(0, 50, action, 50f, y, 0)
                try { host.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            inline.mount(view, fullScreen = false)
            layout(inline)
            send(inline, MotionEvent.ACTION_DOWN, 100f)
            send(inline, MotionEvent.ACTION_MOVE, 40f)
            assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), events)

            fullScreen.mount(view, fullScreen = true)
            inline.removeAllViews()
            assertSame(view, fullScreen.getChildAt(0))
            layout(fullScreen)
            events.clear()
            send(fullScreen, MotionEvent.ACTION_DOWN, 100f)
            send(fullScreen, MotionEvent.ACTION_MOVE, 40f)
            send(fullScreen, MotionEvent.ACTION_UP, 40f)
            assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP), events)
            assertEquals(TravelDrag.Map, travelDrag(false, 2, 0f, 0f, 8f))
        }
    }

    @Test fun savedPinUsesGpsCoordinatesAndRoundTripsThroughTheProviderProjection() {
        val point = TravelPoint(31.2, 121.4)
        val project: (TravelPoint) -> TravelPoint = { TravelPoint(it.lat + .002 + it.lon * .00001, it.lon + .004) }
        val recovered = requireNotNull(travelGpsPoint(project(point), project))
        assertEquals(point.lat, recovered.lat, .000001)
        assertEquals(point.lon, recovered.lon, .000001)
        assertNull(travelGpsPoint(point) { TravelPoint(0.0, 0.0) })
    }
}
