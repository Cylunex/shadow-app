package com.shadow.app

import android.app.Application
import com.shadow.app.life.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ModuleCatalogTest {
    @Test fun allDirectoryRoutesRemainReachableAndPinsResolveToUniqueFeatures() {
        val context = RuntimeEnvironment.getApplication()
        val actions = moduleFeatures(context)
        val groups = context.assets.open("life-personal-records.json").bufferedReader().use { personalGroups(it.readText()) }
        val directoryKeys = lifeFeatures(groups).map { it.key }.toSet()
        assertEquals(directoryKeys, actions.values.mapNotNull { it.life?.key }.toSet())
        assertEquals(ShadowModule.entries.toSet(), moduleLayouts.keys)
        moduleLayouts.forEach { (_, layout) ->
            assertEquals(4, layout.shortcuts.distinct().size)
            assertEquals(4, layout.shortcuts.map { actions.getValue(it).mark }.distinct().size)
            val keys = layout.tabs.flatMap { it.keys }
            assertTrue(keys.containsAll(layout.shortcuts))
            for (key in keys) assertTrue("缺少功能 $key", key in actions)
        }
        assertEquals(emptySet<String>(), actions.values.groupBy { it.title }.filterValues { it.size > 1 }.keys)
        assertEquals("entry/Refund", actions.values.matchingFunctions("记录退款").first().feature.key)
        assertEquals("entry/Refund", actions.values.matchingFunctions("退款").first().feature.key)
        for ((name, key) in mapOf("投资" to "invest/overview", "foliant" to "invest/overview", "Life" to "today", "LOSNA" to "chat"))
            assertEquals(name, key, actions.values.matchingFunctions(name).first().feature.key)
        assertTrue(actions.values.matchingFunctions("退款").map { it.feature.key }.containsAll(listOf("entry/Refund", "after")))
        assertTrue(actions.values.matchingFunctions("健康 睡觉").any { it.feature.key == "insights/sleep" })
        assertTrue(actions.values.matchingFunctions("称重").any { it.feature.key == "weigh" })
        assertTrue(actions.values.matchingFunctions("  ").isEmpty())
        for ((text, id) in mapOf("往日回忆" to "calendar", "复盘对照" to "review/Reviews", "月付识别" to "finance/Recurring",
            "中位价" to "finance/Prices", "七天安排" to "upcoming", "行李清单" to "bags", "模拟组合" to "invest/settlement",
            "选股复盘" to "invest/research", "周度对照" to "invest/weekly", "定时跟进" to "agenda")) {
            assertTrue("未找到 $text", actions.values.matchingFunctions(text).any { it.feature.key == id })
        }
        assertEquals(foliantResearchPages.keys, moduleLayouts.getValue(ShadowModule.Investment).tabs
            .single { it.title == "研究" }.keys.map { it.removePrefix("invest/") }.toSet())
        assertEquals(Destination.Agenda, assistantTools.getValue("agenda").first)
    }

    @Test fun catalogSearchRespectsEachNavigationPathAndDoesNotDuplicatePins() {
        val all = moduleFeatures(RuntimeEnvironment.getApplication()).values
        assertEquals(all.size, all.directoryMatches("").size)
        for ((module, layout) in moduleLayouts) {
            val entries = all.directoryMatches("", module)
            assertEquals(layout.tabs.flatMap { it.keys }.toSet(), entries.map { it.feature.key }.toSet())
            assertEquals(entries.size, entries.map { it.feature.key }.distinct().size)
            for (tab in layout.tabs) {
                assertEquals(tab.keys.toSet(), all.directoryMatches("", module, tab.title).map { it.feature.key }.toSet())
            }
        }
        for (query in listOf("投资研究选股", "投资 · 研究 › 选股", "投资/研究/选股", "投资 研究 选股")) {
            assertEquals("invest/research", all.directoryMatches(query).first().feature.key)
        }
        assertEquals("invest/overview", all.directoryMatches("投资组合").first().feature.key)
        assertEquals("采集 · 来源", all.directoryMatches("采集设备同步").single { it.feature.key == "devices" }.location.label)
        assertEquals("健康 · 今日", all.directoryMatches("设备同步", ShadowModule.Health).single().location.label)
        assertTrue(all.directoryMatches("设备同步", ShadowModule.Capture, "记录").isEmpty())
        val spending = all.directoryMatches("统计支出占比", ShadowModule.Money).single()
        assertEquals("账本 · 统计", spending.location.label)
        assertEquals("finance/Overview", spending.feature.key)
        assertEquals("finance/Overview", all.matchingFunctions("账本规划").first().feature.key)
        assertEquals("饮食 · 营养", all.directoryMatches("营养蛋白质", ShadowModule.Food)
            .single { it.feature.key == "meals" }.location.label)
        assertTrue(all.directoryMatches(" · / ").isEmpty())
        assertTrue(all.directoryMatches("血压", ShadowModule.Health).any { it.feature.key == "insights/body" })
    }

    @Test fun returningFromNativeActivitiesRestoresModuleAndRejectsUnknownRoutes() {
        for (module in ShadowModule.entries) {
            val route = Destination.Module(module)
            val original = LifeReturn.launch(ScreenState(destination = route), null, false)
            val saved = original.bundle()
            assertEquals(original, LifeReturn.read(saved))
            saved.getBundle("from")!!.putString("module", "missing")
            assertNull(LifeReturn.read(saved))
        }
    }
}
