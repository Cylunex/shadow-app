package com.shadow.app.life

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import com.shadow.app.BotTheme
import com.shadow.bot.ResourceRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LifeWorkspaceScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val day = LocalDate.of(2026, 1, 7)
    private fun signedIn() = LifeJournalState(date = day, accountId = "account-a", loading = false)

    @Composable private fun Screen(
        state: MutableState<LifeJournalState>,
        page: LifeWorkspacePage = LifeWorkspacePage.Today,
        onLogin: () -> Unit = {},
        onLogout: () -> Unit = {},
        onRefresh: () -> Unit = {},
        onSaveMeal: (String, List<String>, String, String) -> Unit = { _, _, _, _ -> },
        onSaveWeight: (String, String, String) -> Unit = { _, _, _ -> },
        onRetry: (String) -> Unit = {},
        onDiscuss: ((ResourceRef, String) -> Unit)? = null,
        onQuick: ((LifeQuickAction) -> Unit)? = null,
        onOpenHome: ((HomeSection, DayRecordTarget?) -> Unit)? = null,
        onFeatures: (() -> Unit)? = null,
        targetDate: LocalDate? = null,
        targetId: String? = null,
        targetOwner: String? = null,
        datedTrend: Boolean = false,
        photoPreview: (suspend (String, String, Int) -> Bitmap)? = null,
    ) {
        BotTheme {
            LifeWorkspaceContent(page, state.value, {}, onLogin, onLogout, { date ->
                if (date != state.value.date) state.value = state.value.copy(date = date, meals = emptyList(), weights = emptyList())
            }, onRefresh, onSaveMeal, onSaveWeight, onRetry, onDiscuss, initialDate = targetDate, initialMealId = targetId,
                initialAccountId = targetOwner, onQuick = onQuick, onOpenHome = onOpenHome, onFeatures = onFeatures,
                datedWeightTrend = datedTrend, photoPreview = photoPreview,
                onWeightDays = { date, n -> state.value = state.value.copy(date = date, weightDays = n) })
        }
    }

    @Test fun followTodayWaitsForDraftAndForegroundAndRespectsExplicitDates() {
        val today = mutableStateOf(day)
        val editing = mutableStateOf(false)
        val visible = mutableStateOf(true)
        val current = mutableStateOf(signedIn())
        val dated = mutableStateOf(signedIn())
        lateinit var choose: (LocalDate) -> Unit
        compose.setContent {
            choose = rememberJournalDateSelection(current.value, today.value, visible.value, false, editing.value) {
                current.value = current.value.copy(date = it)
            }
            rememberJournalDateSelection(dated.value, today.value, visible.value, true, false) {
                dated.value = dated.value.copy(date = it)
            }
        }
        compose.runOnIdle { visible.value = false; today.value = day.plusDays(1) }
        compose.runOnIdle { assertEquals(day, current.value.date); editing.value = true; visible.value = true }
        compose.runOnIdle { assertEquals(day, current.value.date); editing.value = false }
        compose.runOnIdle { assertEquals(day.plusDays(1), current.value.date); choose(day.minusDays(1)) }
        compose.runOnIdle { today.value = day.plusDays(2) }
        compose.runOnIdle {
            assertEquals(day.minusDays(1), current.value.date)
            assertEquals(day, dated.value.date)
        }
    }

    private fun scrollTo(label: String): SemanticsNodeInteraction {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
        return compose.onNodeWithText(label)
    }

    private fun screenshot(name: String) {
        System.getProperty("botScreenshots")?.let { directory ->
            val bitmap = compose.runOnIdle {
                val view = compose.activity.window.decorView
                Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
            }
            File(directory).mkdirs()
            File(directory, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    @Test @Config(qualifiers = "w393dp-h852dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun commonServicesOpenTheCorrectAreaAndMealsShowMeasuredCoverage() {
        val foods = listOf(JournalFood("面包", null, null, listOf(nutrientFields.getValue("energy_kcal") to "390",
            nutrientFields.getValue("consumed_fraction") to "0.5")), JournalFood("青菜", null, null))
        val state = mutableStateOf(signedIn().copy(meals = listOf(JournalMeal("meal_breakfast", "breakfast", foods, null))))
        val opened = mutableListOf<HomeSection>()
        var directory = false
        compose.setContent {
            Screen(state, onQuick = {}, onOpenHome = { section, _ -> opened.add(section) }, onFeatures = { directory = true })
        }
        compose.onNodeWithText("账本").assertIsDisplayed().performClick()
        compose.onNodeWithText("健康").assertIsDisplayed().performClick()
        assertEquals(listOf(HomeSection.Money, HomeSection.Health), opened)
        compose.runOnIdle { com.shadow.app.appearancePreferences(compose.activity).edit().putString("theme", "Dark").apply() }
        screenshot("life-workspace-dark.png")
        compose.runOnIdle { com.shadow.app.appearancePreferences(compose.activity).edit().putString("theme", "Light").apply() }
        compose.onNodeWithText("全部功能").assertIsDisplayed().performClick()
        assertTrue(directory)
        compose.onNodeWithText("饮食").assertIsDisplayed().performClick()
        compose.onNodeWithText("195 千卡").assertIsDisplayed()
        compose.onNodeWithText("按食用比例 · 1/2 项有能量记录").assertIsDisplayed()
        screenshot("life-meals.png")
        scrollTo("面包、青菜").performClick()
        scrollTo("菜品 · 2 项").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun selectOriginalMealAndChangeDayAtLargeTextSize() {
        val meal = JournalMeal("meal_12345", "lunch", listOf(JournalFood("乌冬面", "1", "碗")),
            note = "辣椒另放")
        val state = mutableStateOf(signedIn().copy(meals = listOf(meal)))
        var ref: ResourceRef? = null
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                Screen(state, onDiscuss = { target, _ -> ref = target })
            }
        }
        screenshot("life-workspace-large-text.png")
        scrollTo("当日饮食").performClick()
        scrollTo("乌冬面").performClick()
        scrollTo("1 碗").assertIsDisplayed()
        scrollTo("辣椒另放").assertIsDisplayed()
        assertNull(ref)
        scrollTo("问助手").performClick()
        assertEquals(ResourceRef("life.meal", meal.id), ref)
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("前一天"))
        compose.onNodeWithContentDescription("前一天").performClick()
        assertEquals(day.minusDays(1), state.value.date)
        scrollTo("这一天还没有餐食记录。").assertIsDisplayed()
        compose.onNodeWithText("乌冬面").assertDoesNotExist()
    }

    @Test fun fullAndQuickRecordsHaveDistinctEntries() {
        val actions = mutableListOf<LifeQuickAction>()
        val state = mutableStateOf(signedIn())
        compose.setContent { Screen(state, LifeWorkspacePage.QuickRecord, onQuick = { actions.add(it) }) }
        scrollTo("记一餐").performClick()
        scrollTo("记体重").performClick()
        assertEquals(listOf(LifeQuickAction.Meal, LifeQuickAction.Weight), actions)
        scrollTo("快速记体重").assertIsDisplayed()
        scrollTo("快速记餐").performClick()
        scrollTo("食物").assertIsDisplayed()
        assertEquals(2, actions.size)
    }

    @Test fun openTrainingReturnsAndKitchenFromTheLivingWorkspaceWithoutAnAssistant() {
        val chosen = mutableListOf<LifeQuickAction>()
        val state = mutableStateOf(signedIn())
        val layout = LifeHomeLayout(compose.activity, "account-a", "")
        layout.save(layout.read().map { if (it.section == HomeSection.Tools) it.copy(visible = true) else it })
        compose.setContent { Screen(state, onQuick = { chosen.add(it) }) }
        listOf("训练计划","购买售后","厨房").forEach { scrollTo(it).performClick() }
        assertEquals(listOf(LifeQuickAction.Training,LifeQuickAction.AfterSale,LifeQuickAction.Kitchen),chosen)
    }

    @Test fun homeMenuOpensLayoutAndRequiresConfirmationBeforeLogout() {
        val state = mutableStateOf(signedIn())
        var logoutCount = 0
        compose.setContent {
            Screen(state, onOpenHome = { _, _ -> }, onLogout = { logoutCount++ })
        }
        compose.onNodeWithContentDescription("生活账号").performClick()
        compose.onNodeWithText("自定义首页布局").performClick()
        compose.onNodeWithText("自定义生活首页").assertIsDisplayed()
        compose.onNodeWithText("完成").performClick()
        compose.onNodeWithContentDescription("生活账号").performClick()
        compose.onNodeWithText("退出 Life 账号").performClick()
        compose.onNodeWithText("取消").performClick()
        assertEquals(0, logoutCount)
        compose.onNodeWithContentDescription("生活账号").performClick()
        compose.onNodeWithText("退出 Life 账号").performClick()
        compose.onNodeWithText("确认退出").performClick()
        assertEquals(1, logoutCount)
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun mealListAndDetailShowLinkedPhotosAndWithdrawPreviewsOffline() {
        val meal = JournalMeal("meal_with_photos", "lunch", listOf(JournalFood("番茄炒蛋", null, null)), null,
            photos = listOf(MealSource("餐照", "assetv_food", isMealPhoto = true), MealSource("订单截图", "assetv_receipt")))
        val state = mutableStateOf(signedIn().copy(meals = listOf(meal), sessionGeneration = 1L))
        val reads = mutableListOf<Pair<String, Int>>()
        val receiptFailures = mutableSetOf<Int>()
        compose.setContent {
            Screen(state, LifeWorkspacePage.Meals, photoPreview = { mealId, asset, size ->
                assertEquals(meal.id, mealId)
                reads.add(asset to size)
                if (asset == "assetv_receipt" && receiptFailures.add(size)) error("模拟图片读取失败")
                Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(if (asset == "assetv_food") 0xffba6635.toInt() else 0xffd8d0b8.toInt())
                }
            })
        }
        scrollTo("番茄炒蛋").assertIsDisplayed()
        compose.onNodeWithText("2 张图片", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("查看餐照").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("assetv_food" to 320), reads) }
        screenshot("meal-list-thumbnail-320.png")
        compose.onNodeWithContentDescription("查看餐照").performClick()
        compose.onNodeWithContentDescription("餐照预览").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue("assetv_food" to 2048 in reads)
            state.value = state.value.copy(mealsCachedAt = 1L)
        }
        compose.onNodeWithContentDescription("餐照预览").assertDoesNotExist()
        compose.onNodeWithContentDescription("查看餐照").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(mealsCachedAt = null) }
        scrollTo("番茄炒蛋").performClick()
        compose.onNodeWithText("关联图片 · 2 张").assertIsDisplayed()
        compose.onNodeWithContentDescription("餐照缩略图").assertIsDisplayed()
        compose.onNodeWithText("图片未能加载\n点按重试").assertIsDisplayed()
        screenshot("meal-linked-photos-320.png")
        compose.onNodeWithContentDescription("餐照缩略图").performClick()
        compose.onNodeWithContentDescription("餐照预览").assertIsDisplayed()
        compose.onNodeWithText("下一张").performClick()
        compose.onNodeWithText("暂时无法读取这张图片。").assertIsDisplayed()
        compose.onNodeWithText("重试").performClick()
        compose.onNodeWithContentDescription("订单截图预览").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue("assetv_food" to 512 in reads)
            assertTrue("assetv_food" to 2048 in reads)
            assertEquals(2, reads.count { it == "assetv_receipt" to 512 })
            state.value = state.value.copy(mealsCachedAt = 1L)
        }
        compose.onNodeWithContentDescription("订单截图预览").assertDoesNotExist()
        compose.onNodeWithText("2 张关联图片，联网后可查看。").assertIsDisplayed()
    }

    @Test fun pendingMealClosesOnlyForItsOwnCommandAndRetryKeepsTheId() {
        val state = mutableStateOf(signedIn())
        val restoration = StateRestorationTester(compose)
        val saves = mutableListOf<String>()
        val foods = mutableListOf<List<String>>()
        var retried: String? = null
        restoration.setContent {
            Screen(state, LifeWorkspacePage.QuickRecord,
                onSaveMeal = { _, names, _, id -> foods += names; saves += id },
                onRetry = { retried = it })
        }
        scrollTo("记一餐").performClick()
        scrollTo("食物").performTextInput("鸡蛋\n  馒头 ")
        scrollTo("保存记录").performClick()
        assertEquals(listOf("鸡蛋", "馒头"), foods.single())
        compose.runOnIdle {
            state.value = state.value.copy(submissions = listOf(JournalSubmission("unrelated",
                JournalStatus.COMMITTED, "先前记录已同步")))
        }
        restoration.emulateSavedInstanceStateRestore()
        scrollTo("保存记录").performClick()
        assertEquals(2, saves.size)
        assertEquals(saves.first(), saves.last())
        val command = journalCommandId(saves.first())
        compose.runOnIdle {
            state.value = state.value.copy(submissions = listOf(JournalSubmission(command,
                JournalStatus.QUEUED, "这餐已进入本机队列")))
        }
        scrollTo("提交记录 · 这餐已进入本机队列").performClick()
        scrollTo("重新同步").performClick()
        assertEquals(command, retried)
        compose.runOnIdle {
            state.value = state.value.copy(submissions = listOf(JournalSubmission(command,
                JournalStatus.COMMITTED, "这餐已由 Life 保存")))
        }
        scrollTo("这餐已由 Life 保存").assertIsDisplayed()
        compose.onNodeWithText("重新同步").assertDoesNotExist()
    }

    @Test fun rejectedWeightCanBeCorrectedWithoutReusingTheRejectedCommand() {
        val state = mutableStateOf(signedIn())
        val ids = mutableListOf<String>()
        compose.setContent { Screen(state, LifeWorkspacePage.QuickRecord, onSaveWeight = { _, id, _ ->
            ids += id
            state.value = state.value.copy(submissions = listOf(JournalSubmission(journalCommandId(id),
                JournalStatus.FAILED, "来源拒绝了这次写入", canCorrect = true)))
        }) }
        scrollTo("记体重").performClick()
        scrollTo("体重（kg）").performTextInput("50")
        scrollTo("保存记录").performClick()
        scrollTo("来源拒绝了这次写入").assertIsDisplayed()
        scrollTo("保存记录").assertIsNotEnabled()
        scrollTo("体重（kg）").performTextReplacement("51.5")
        scrollTo("保存记录").performClick()
        assertEquals(2, ids.size)
        assertNotEquals(ids[0], ids[1])
    }

    @Test fun unverifiedWeightReconcilesTheOriginalCommandWithoutSubmittingAnother() {
        val state = mutableStateOf(signedIn())
        val ids = mutableListOf<String>()
        var retry: String? = null
        compose.setContent { Screen(state, LifeWorkspacePage.QuickRecord, onSaveWeight = { _, draft, _ ->
            val id = journalCommandId(draft)
            ids += id
            state.value = state.value.copy(submissions = listOf(journalSubmission(id, "health.record_measurement", "failed", 0, "unverified")))
        }, onRetry = { retry = it }) }
        scrollTo("记体重").performClick()
        scrollTo("体重（kg）").performTextInput("70")
        scrollTo("保存记录").performClick()
        scrollTo("体重（kg）").assertIsNotEnabled()
        scrollTo("保存记录").assertIsNotEnabled()
        scrollTo("按原记录重试").performClick()
        assertEquals(ids.single(), retry)
    }

    @Test fun mealDetailOpensNativeCorrectionWithTheAccountAndOriginalRevision() {
        val before = MealSnapshot("meal_example01", 3, day, null, "Asia/Shanghai", "lunch", "原备注")
        val meal = JournalMeal(before.id, before.type, listOf(JournalFood("测试青菜", null, null)), before.note, before)
        val state = mutableStateOf(signedIn().copy(subjectId = "owner", sessionGeneration = 8, meals = listOf(meal)))
        compose.setContent { Screen(state, LifeWorkspacePage.Meals) }
        scrollTo("测试青菜").performClick()
        scrollTo("更正餐别或备注").performClick()
        val intent = org.robolectric.Shadows.shadowOf(compose.activity).nextStartedActivity
        assertEquals(LifeMealEditActivity::class.java.name, intent.component?.className)
        assertEquals("owner", intent.getStringExtra("subject"))
        assertEquals(before, MealSnapshot.from(org.json.JSONObject(intent.getStringExtra("meal")!!)))
    }

    @Test fun weightPageListsAllReadingsAndSharesOnlyTheCurrentWindow() {
        val morning = JournalWeight("one", day, 65.5)
        val evening = JournalWeight("two", day, 65.0)
        val state = mutableStateOf(signedIn().copy(weights = listOf(evening), measurements = listOf(morning, evening),
            weightsTruncated = true, weightOtherUnits = 1))
        var ref: ResourceRef? = null
        compose.setContent { Screen(state, LifeWorkspacePage.Weight, onDiscuss = { target, _ -> ref = target }) }
        scrollTo("另有 1 条测量使用了其他单位。").assertIsDisplayed()
        scrollTo("来源仅返回了部分测量。").assertIsDisplayed()
        scrollTo("测量明细").assertIsDisplayed()
        scrollTo("65.5 kg").assertIsDisplayed()
        compose.onNodeWithText("问助手").assertDoesNotExist()
        compose.runOnIdle {
            val now = LocalDate.now()
            state.value = state.value.copy(date = now, weights = listOf(evening.copy(date = now)),
                measurements = listOf(evening.copy(date = now)))
        }
        scrollTo("问助手").performClick()
        assertEquals(ResourceRef.weightTrend, ref)
    }

    @Test fun datedTrendSharesTheSelectedWindowEvenAfterChangingTheDay() {
        val sample=JournalWeight("sample_fixture",day,62.0)
        val state=mutableStateOf(signedIn().copy(weights=listOf(sample),measurements=listOf(sample)))
        var shared:ResourceRef?=null
        compose.setContent { Screen(state,LifeWorkspacePage.Weight,onDiscuss={ref,_->shared=ref},datedTrend=true) }
        scrollTo("问助手").performClick()
        assertEquals(day,shared?.weightThrough)
        scrollTo("90 天").performClick()
        scrollTo("90 天").assertIsSelected()
        compose.onNodeWithText("问助手").assertDoesNotExist()
        scrollTo("30 天").performClick()
        val today=LocalDate.now()
        compose.runOnIdle { state.value=state.value.copy(date=today,weights=listOf(sample.copy(date=today))) }
        scrollTo("问助手").performClick()
        assertEquals(today,shared?.weightThrough)
    }

    @Test fun incomingMealNeverSubstitutesAnotherMealOnTheSameDayOrAnIdenticalIdFromAnotherAccount() {
        val other = JournalMeal("meal_other", "lunch", listOf(JournalFood("另一份午餐", null, null)), null)
        val state = mutableStateOf(signedIn().copy(meals = listOf(other)))
        val expectedOwner = mutableStateOf("account-a")
        compose.setContent { Screen(state, LifeWorkspacePage.Meals, targetDate = day, targetId = "meal_target",
            targetOwner = expectedOwner.value) }
        scrollTo("此记录已不在所选日期，返回即可查看当前列表。").assertIsDisplayed()
        compose.onNodeWithText("另一份午餐").assertDoesNotExist()
        compose.runOnIdle {
            state.value = signedIn().copy(meals = listOf(other.copy(id = "meal_target")))
            expectedOwner.value = "account-b"
        }
        compose.onNodeWithText("这条记录来自不同的 Life 账号。").assertIsDisplayed()
        compose.onNodeWithText("另一份午餐").assertDoesNotExist()
    }

    @Test fun weightCardAlwaysChecksItsSourceEvenAfterOpeningUnderTheCorrectAccount() {
        val today = LocalDate.now()
        val states = mutableStateOf(signedIn().copy(date = today))
        compose.setContent { Screen(states, LifeWorkspacePage.Weight, targetOwner = "account-a", onDiscuss = { _, _ -> }) }
        scrollTo("记体重").assertIsDisplayed()
        compose.runOnIdle {
            val reading = JournalWeight("same", today, 61.4)
            states.value = signedIn().copy(date = today, accountId = "account-b",
                weights = listOf(reading), measurements = listOf(reading))
        }
        compose.onNodeWithText("这条记录来自不同的 Life 账号。").assertIsDisplayed()
        compose.onNodeWithText("问助手").assertDoesNotExist()
        compose.onNodeWithText("记体重").assertDoesNotExist()
        compose.runOnIdle { states.value = signedIn().copy(date = today) }
        scrollTo("记体重").assertIsDisplayed()
    }

    @Test fun foregroundAccountCheckHidesDraftThenRestoresItOnlyForTheSameOwner() {
        val state = mutableStateOf(signedIn())
        compose.setContent { Screen(state, LifeWorkspacePage.QuickRecord) }
        scrollTo("记一餐").performClick()
        scrollTo("食物").performTextInput("自己的未发草稿")
        compose.runOnIdle { state.value = state.value.copy(verifyingOwner = true) }
        compose.onNodeWithText("自己的未发草稿").assertDoesNotExist()
        compose.onNodeWithText("保存记录").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(verifyingOwner = false) }
        scrollTo("自己的未发草稿").assertIsDisplayed()
        compose.runOnIdle { state.value = signedIn().copy(accountId = "account-b") }
        scrollTo("记一餐").performClick()
        compose.onNodeWithText("自己的未发草稿").assertDoesNotExist()
        scrollTo("保存记录").assertIsNotEnabled()
    }

    @Test fun accountChangeWithdrawsMealDetailsAndUnsignedAccessOpensLifeLogin() {
        val state = mutableStateOf(signedIn().copy(meals = listOf(JournalMeal("meal_01234", "dinner",
            listOf(JournalFood("烤玉米", null, null)), "A 的晚餐"))))
        var loginAttempts = 0
        compose.setContent { Screen(state, LifeWorkspacePage.Meals, onLogin = { loginAttempts++ }) }
        scrollTo("烤玉米").performClick()
        scrollTo("A 的晚餐").assertIsDisplayed()
        compose.runOnIdle { state.value = signedIn().copy(accountId = "account-b") }
        scrollTo("这一天还没有餐食记录。").assertIsDisplayed()
        compose.onNodeWithText("A 的晚餐").assertDoesNotExist()
        compose.runOnIdle { state.value = LifeJournalState(date = day, loading = false) }
        compose.onNodeWithText("登录 Life 账号").performClick()
        assertEquals(1, loginAttempts)
    }
}
