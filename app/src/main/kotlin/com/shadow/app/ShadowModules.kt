package com.shadow.app

import android.content.Context
import com.shadow.app.life.*

/** Stable names are used for restoring navigation. Tab contents reference the native directory keys. */
enum class ShadowModule(val title: String, val subtitle: String) {
    Money("账本", "流水 · 预算"), Health("健康", "睡眠 · 训练"), Food("饮食", "餐食 · 厨房"),
    Investment("投资", "持仓 · 研究"), Travel("出行", "行程 · 地图"), Library("资料", "笔记 · 站点"),
    Daily("日常", "计划 · 物品"), Capture("采集", "录音 · 订单"), Assistant("助手", "事项 · 记忆");

    internal val mark get() = when (this) {
        Money -> Mark.Money
        Health -> Mark.Health
        Food -> Mark.Meal
        Investment -> Mark.Investment
        Travel -> Mark.Travel
        Library -> Mark.Library
        Daily -> Mark.Calendar
        Capture -> Mark.Microphone
        Assistant -> Mark.Assistant
    }
}

internal data class ModuleTab(val title: String, val mark: Mark, val keys: List<String>)
internal data class ModuleLayout(val shortcuts: List<String>, val tabs: List<ModuleTab>) {
    val primary get() = tabs.first().keys.first()
}
private fun tab(title: String, mark: Mark, keys: String) = ModuleTab(title, mark, keys.split(" "))
private fun layout(shortcuts: String, vararg tabs: ModuleTab) = ModuleLayout(shortcuts.split(" "), tabs.toList())

internal val moduleLayouts = mapOf(
    ShadowModule.Money to layout("import after finance/Prices finance/Foreign",
        tab("概况", Mark.Overview, "cash import import-rules personal/3/4"),
        tab("流水", Mark.List, "browse/Money entry/Purchase entry/Refund after finance/Foreign personal/3/0 personal/3/1 personal/3/2"),
        tab("规划", Mark.Calendar, "finance/Overview finance/Budgets finance/Recurring finance/Occurrences finance/Wishes finance/Cards finance/Consumables"),
        tab("统计", Mark.Investment, "finance/Stats finance/Overview finance/Prices personal/3/3")),
    ShadowModule.Health to layout("insights/sleep weight training devices",
        tab("今日", Mark.Health, "weigh entry/Measurement insights/activity devices scale metric-settings"),
        tab("趋势", Mark.Investment, "weight insights/body insights/sleep review/Wellness browse/Health"),
        tab("训练", Mark.Life, "training entry/Workout review/Evening personal/0/0 personal/0/1 personal/0/2 personal/0/3 personal/0/4 personal/0/5"),
        tab("档案", Mark.Document, "insights/labs review/Labs review/Episodes review/Recovery review/Private personal/5/0 personal/5/1 personal/5/2 personal/5/3 personal/6/0 personal/6/1")),
    ShadowModule.Food to layout("meal-templates kitchen/plans kitchen/lists dining/menu",
        tab("餐食", Mark.Meal, "meal meals meal-templates"),
        tab("营养", Mark.Health, "insights/diet meals dining/prefs review/Wellness"),
        tab("厨房", Mark.List, "kitchen/plans kitchen/lists kitchen/lots kitchen/recipes"),
        tab("菜品", Mark.Life, "dining/menu dining/stats personal/9/0 personal/9/1 personal/9/2")),
    ShadowModule.Investment to layout("invest/stocks invest/funds invest/plans invest/trades",
        tab("组合", Mark.Investment, "invest/overview invest/snapshots invest/cash invest/market"),
        tab("持仓", Mark.List, "invest/stocks invest/intraday invest/market"),
        tab("基金", Mark.Money, "invest/funds invest/plans"),
        tab("成交", Mark.Exchange, "invest/trades invest/cash"),
        tab("研究", Mark.Document, "invest/settlement invest/research invest/weekly")),
    ShadowModule.Travel to layout("travel map entry/Visit personal/2/2",
        tab("行程", Mark.Calendar, "entry/Trip travel bags browse/Travel personal/2/0"),
        tab("地图", Mark.Travel, "map entry/Visit"),
        tab("票据", Mark.Document, "personal/2/3 personal/2/4"),
        tab("旅记", Mark.Quick, "personal/2/1 personal/2/2")),
    ShadowModule.Library to layout("notes sites entry/Library personal/1/0",
        tab("资料库", Mark.Library, "note/new notes browse/Library entry/Library"),
        tab("筛选", Mark.List, "personal/1/0 personal/1/1 personal/1/2"),
        tab("站点", Mark.More, "sites")),
    ShadowModule.Daily to layout("calendar inbox new/Plans new/Items",
        tab("今天", Mark.Overview, "today calendar upcoming timeline inbox browse/Search directory features"),
        tab("计划", Mark.Calendar, "browse/Plans new/Plans upcoming review/Weekly review/Intervals"),
        tab("物品", Mark.Archive, "browse/Items new/Items personal/4/0 personal/4/1 personal/4/2 personal/4/3"),
        tab("复盘", Mark.Clock, "review/Reviews review/Weekly review/Wellness")),
    ShadowModule.Capture to layout("capture/activities capture/orders capture/search capture/sources",
        tab("记录", Mark.Microphone, "capture/recordings capture/activities capture/search personal/7/0 personal/7/1 personal/7/2"),
        tab("订单", Mark.List, "capture/orders capture/originals"),
        tab("回顾", Mark.Clock, "capture/reviews capture/archive personal/8/0 personal/8/1"),
        tab("来源", Mark.Settings, "capture/sources devices")),
    ShadowModule.Assistant to layout("agenda work memory roles",
        tab("对话", Mark.Assistant, "chat roles assistant/threads"),
        tab("事项", Mark.List, "agenda work commitments browser assistant/tasks"),
        tab("记忆", Mark.Library, "memory growth assistant/intentions assistant/learning"),
        tab("伙伴", Mark.Profile, "roles persona settings")),
)

internal data class FeatureLocation(val module: ShadowModule, val tab: String) {
    fun matches(scope: ShadowModule?, page: String?) =
        (scope == null || module == scope) && (page == null || tab == page)
    val label = if (tab == module.title) tab else "${module.title} · $tab"
}

private val locationsByKey = buildMap<String, MutableList<FeatureLocation>> {
    for ((module, layout) in moduleLayouts) for (tab in layout.tabs) {
        val location = FeatureLocation(module, tab.title)
        for (key in tab.keys) getOrPut(key) { mutableListOf() }.add(location)
    }
}

internal data class ModuleFeature(
    val key: String, val title: String, val mark: Mark, val words: String = "", val life: LifeFeature? = null,
) {
    val locations: List<FeatureLocation> = locationsByKey[key].orEmpty()
    val location get() = locations.first().label
    val shortTitle get() = when (key) {
        "finance/Foreign" -> "外币分摊"
        "personal/2/2" -> "写旅记"
        "personal/1/0" -> "已存筛选"
        "capture/orders" -> "采集订单"
        "capture/sources" -> "采集来源"
        "new/Plans" -> "新建项目"
        "work" -> "助手事项"
        "capture/recordings" -> "查看录音"
        else -> title
    }

    private val names = listOfNotNull(title, shortTitle, life?.title).distinct()
    private val keywords by lazy {
        listOfNotNull(words, life?.group, life?.words)
            .flatMap { it.split(' ') }.filter(String::isNotBlank).distinct()
    }

    private fun rank(term: String, path: FeatureLocation): Int? = when {
        term.isEmpty() -> null
        names.any { it.equals(term, true) } -> 0
        names.any { it.contains(term, true) } -> 1
        term == path.module.title || term == path.tab -> 2
        keywords.any { it.equals(term, true) } -> 3
        keywords.any { it.contains(term, true) } || path.label.contains(term) -> 4
        else -> null
    }

    fun pathScore(term: String, path: FeatureLocation): Int? {
        // Try an intact name such as 投资组合 before stripping the module and tab in 投资研究选股.
        rank(term, path)?.let { return it }
        val rest = term.removePrefix(path.module.title)
        if (rest != term) rank(rest, path)?.let { return it + 1 }
        val leaf = rest.removePrefix(path.tab)
        return if (leaf != rest) rank(leaf, path)?.plus(1) else null
    }
}

private val featureNames = mapOf(
    "meal" to "记一餐", "training" to "训练计划", "devices" to "设备同步",
    "travel" to "旅行行程", "entry/Refund" to "记录退款", "finance/Budgets" to "月度预算",
    "finance/Recurring" to "订阅续费", "browse/Money" to "收支明细", "scale" to "称重详情",
    "assistant/threads" to "生活助手会话", "assistant/tasks" to "生活助手任务",
    "assistant/intentions" to "目标与偏好", "assistant/learning" to "生活助手经验",
)
private val aliases = mapOf(
    "entry/Refund" to "退钱 退费 退款入账", "import" to "导入账单 支付宝 微信", "training" to "健身 锻炼",
    "insights/body" to "身体指标 血压 心率 血糖 血氧 体温",
    "kitchen/recipes" to "菜谱 配方", "meal" to "记饮食 早餐 加餐",
    "insights/sleep" to "睡觉", "devices" to "健康同步", "travel" to "出行", "after" to "换货",
    "finance/Recurring" to "月付识别 订阅 周期费用", "review/Intervals" to "间隔提醒 天数",
    "review/Reviews" to "复盘对照 历史修订 上一期 历史版本",
    "finance/Prices" to "我的常购价 比价 原单 同款 历史中位价",
    "browse/Items" to "位置 保修 退货临期 过期", "browse/Plans" to "项目行动 逾期 今天到期 里程碑",
    "browse/Library" to "阅读进度 未读 在读 已读完",
    "finance/Stats" to "消费分析 商户排行", "finance/Foreign" to "AA", "cash" to "记一笔",
)

internal val assistantTools = mapOf(
    "agenda" to (Destination.Agenda to "agenda"),
    "work" to (Destination.Progress to "work"), "browser" to (Destination.Browser to "browserHandoff"),
    "memory" to (Destination.Memories to "memories"), "commitments" to (Destination.Commitments to "commitments"),
    "growth" to (Destination.Growth to "growth"), "persona" to (Destination.Persona to "personas"),
)

internal fun moduleFeatures(context: Context): Map<String, ModuleFeature> {
    val groups = context.assets.open("life-personal-records.json").bufferedReader().use { personalGroups(it.readText()) }
    val pages = lifeFeatures(groups).associateBy { it.key }
    val extra = listOf(
        ModuleFeature("today", "生活首页", Mark.Life, "今天 生活概览 Life"),
        ModuleFeature("features", "生活功能目录", Mark.More, "所有功能"),
        ModuleFeature("timeline", "生活时间线", Mark.Book, "日记 历史"),
        ModuleFeature("weigh", "记体重", Mark.Scale, "称重 体脂 手动输入"),
        ModuleFeature("meals", "饮食记录", Mark.Meal, "当天餐食 当日营养 蛋白质 碳水 脂肪"),
        ModuleFeature("map", "旅行地图", Mark.Map, "足迹 到访"),
        ModuleFeature("notes", "本机笔记", Mark.Library, "资料库 本地笔记 收藏"),
        ModuleFeature("note/new", "记笔记", Mark.Quick, "新建笔记 随手记"),
        ModuleFeature("sites", "站点收藏", Mark.Travel, "网址 网站 书签"),
        ModuleFeature("invest/overview", "投资组合", Mark.Investment, "总资产 股票 资产构成 收益 盈亏 Foliant"),
        ModuleFeature("invest/stocks", "股票持仓", Mark.Investment, "证券"),
        ModuleFeature("invest/funds", "基金持仓", Mark.Stack, "净值"),
        ModuleFeature("invest/plans", "基金定投", Mark.Calendar, "定投计划 定投回执 确认份额"),
        ModuleFeature("invest/trades", "成交记录", Mark.Exchange, "交易 买卖"),
        ModuleFeature("invest/snapshots", "估值历史", Mark.Investment, "收益 曲线"),
        ModuleFeature("invest/intraday", "盘中观察", Mark.Clock, "股票"),
        ModuleFeature("invest/market", "市场晨报", Mark.Document, "行情"),
        ModuleFeature("invest/cash", "现金余额", Mark.Money),
        ModuleFeature("invest/settlement", "模拟组合", Mark.Exchange, "研究 交易日 回放 结算 模拟盘"),
        ModuleFeature("invest/research", "选股复盘", Mark.Investment, "研究 股票 回测 TOP5 TOP15 沪深300 超额收益"),
        ModuleFeature("invest/weekly", "周度对照", Mark.Calendar, "研究 周报 贡献 归因"),
        ModuleFeature("agenda", "今日安排", Mark.Calendar, "日程 提醒 定时跟进 工作台"),
        ModuleFeature("chat", "打开对话", Mark.Assistant, "聊天 Losna"),
        ModuleFeature("roles", "我的伙伴", Mark.Profile, "助手列表"),
        ModuleFeature("work", "事项与成果", Mark.CheckList, "任务"),
        ModuleFeature("memory", "共享记忆", Mark.Library),
        ModuleFeature("growth", "成长手记", Mark.Document),
        ModuleFeature("commitments", "持续事项", Mark.Calendar, "提醒"),
        ModuleFeature("browser", "浏览器接手", Mark.More),
        ModuleFeature("persona", "角色与人设", Mark.Profile),
        ModuleFeature("settings", "助手设置", Mark.Settings, "连接"),
    ).associateBy { it.key }
    return buildMap {
        for ((module, layout) in moduleLayouts) for (tab in layout.tabs) for (key in tab.keys) {
            if (containsKey(key)) continue
            val native = pages[key]
            if (native == null) extra[key]?.let { put(key, it) }
            else {
                val mark = when (key) {
                    "calendar" -> Mark.Calendar
                    "upcoming" -> Mark.Clock
                    "weight", "scale" -> Mark.Scale
                    "import", "entry/Library" -> Mark.Upload
                    "new/Items", "browse/Items", "after" -> Mark.Parcel
                    "personal/2/2" -> Mark.Quick
                    "personal/2/1" -> Mark.Book
                    "personal/2/0", "browse/Travel" -> Mark.List
                    "bags" -> Mark.CheckList
                    "travel", "entry/Trip" -> Mark.Trip
                    "capture/activities" -> Mark.Health
                    "capture/search", "browse/Search" -> Mark.Find
                    "capture/reviews", "review/Reviews" -> Mark.Book
                    "capture/archive" -> Mark.Archive
                    "meal-templates" -> Mark.Stack
                    "kitchen/lists", "capture/orders", "entry/Purchase" -> Mark.Cart
                    "inbox" -> Mark.Inbox
                    "new/Plans" -> Mark.CheckList
                    "finance/Prices" -> Mark.Tag
                    "devices" -> Mark.Sync
                    "personal/1/0" -> Mark.Document
                    "metric-settings", "capture/sources" -> Mark.Settings
                    "insights/sleep" -> Mark.Sleep
                    "entry/Refund", "finance/Foreign" -> Mark.Exchange
                    "insights/diet", "insights/body" -> Mark.Investment
                    "kitchen/plans" -> Mark.Calendar
                    "training", "entry/Workout" -> Mark.Workout
                    "dining/menu" -> Mark.Life
                    else -> module.mark
                }
                put(key, ModuleFeature(key, featureNames[key] ?: native.title, mark, aliases[key].orEmpty(), native))
            }
        }
    }
}

private val featureSeparators = Regex("[\\s·/／>›]+")

internal data class FeatureHit(val feature: ModuleFeature, val location: FeatureLocation, val score: Int)

// Match a complete path, so a shortcut shared by two modules can never borrow a tab from the other.
internal fun Collection<ModuleFeature>.directoryMatches(
    query: String, module: ShadowModule? = null, tab: String? = null,
): List<FeatureHit> {
    val parts = query.split(featureSeparators).filter(String::isNotBlank)
    if (parts.isEmpty()) {
        if (query.isNotBlank()) return emptyList()
        return mapNotNull { feature ->
            val location = feature.locations.firstOrNull { it.matches(module, tab) } ?: return@mapNotNull null
            FeatureHit(feature, location, 0)
        }
    }
    return mapNotNull { feature ->
        var best: FeatureHit? = null
        paths@ for (path in feature.locations) {
            if (!path.matches(module, tab)) continue
            var score = 0
            for (term in parts) score += feature.pathScore(term, path) ?: continue@paths
            if (best == null || score < best.score) best = FeatureHit(feature, path, score)
        }
        best
    }.sortedBy { it.score }
}

internal fun Collection<ModuleFeature>.matchingFunctions(query: String): List<FeatureHit> =
    if (query.isBlank()) emptyList() else directoryMatches(query)
