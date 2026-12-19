package com.shadow.app.life

import android.content.Context
import android.content.Intent
import com.shadow.life.ProductSession
import java.time.LocalDate

internal data class LifeFeature(val group:String,val title:String,val words:String,val key:String,
    val route:(Context,ProductSession,LocalDate)->Intent) {
    val searchText = "$group $title $words"
}

private val termSeparator = Regex("\\s+")

internal fun List<LifeFeature>.matchingLifeFeatures(query: String): List<LifeFeature> {
    if (query.isBlank()) return this
    val terms = query.trim().split(termSeparator)
    return filter { feature -> terms.all { feature.searchText.contains(it, ignoreCase = true) } }
}

internal fun lifeFeatures(groups:List<PersonalGroup>):List<LifeFeature> = buildList {
    fun addPage(group:String,title:String,words:String,key:String,route:(Context,ProductSession,LocalDate)->Intent){
        add(LifeFeature(group,title,words,key,route))
    }
    addPage("饮食","记录一餐","餐食 餐照 早饭 午饭 午餐 晚餐 菜品 营养","meal"){c,s,d->LifeMealItemsActivity.intent(c,s.accountId,s.subjectId,s.generation,d)}
    addPage("饮食","餐食模板","常吃 复用 早餐 午餐 晚餐 食物 归档 恢复","meal-templates"){c,s,d->LifeMealTemplatesActivity.intent(c,s,d)}
    for((key,label) in insightTabs) addPage("健康与饮食",label,when(key){
        "body"->"参考范围 体成分 骨骼肌 心率 血氧 温度 血糖 指标 曲线"
        "sleep"->"小睡 效率 深睡 入睡时间 阶段";"activity"->"步数 时长 能量 活动趋势"
        "diet"->"营养 食物组 热量 蛋白质 早晚称重 午餐";else->"检验 化验 报告单 指标 历史"
    },"insights/$key"){c,s,d->LifeHealthInsightsActivity.intent(c,s,key,d)}
    addPage("健康","设置显示指标与参考范围","隐藏指标 参考值 目标 体重区间","metric-settings"){c,s,_->LifeHomeHealthSettingsActivity.intent(c,s)}
    addPage("健康","体重趋势","体脂 体成分 曲线 体重秤","weight"){c,s,d->LifeWorkspaceActivity.weightIntent(c,s,d)}
    addPage("健康","训练计划与实际组次","力量 运动 器械 哑铃 动作 身体训练","training"){c,s,d->LifeTrainingActivity.intent(c,s,date=d)}
    addPage("财务","记收支","支出 收入 记账 金额","cash"){c,s,d->LifeMoneyEntryActivity.intent(c,s,d)}
    addPage("财务","账单导入","账单 月账单 CSV PDF 候选 去重 文件","import"){c,s,d->LifeImportActivity.intent(c,s).putExtra("month",java.time.YearMonth.from(d).toString())}
    addPage("财务","账单导入规则","商户 分类 支付方式 别名 匹配","import-rules"){c,s,_->LifeImportRulesActivity.intent(c,s)}
    addPage("财务","购买售后","退换货 退款 退货 保价 售后单","after"){c,s,_->LifeAfterSaleActivity.intent(c,s)}
    addPage("旅行","行李清单","行前准备 复用 批量 打包","bags"){c,s,_->LifeTravelActivity.intent(c,s).putExtra("bagsTab",true)}
    addPage("旅行","旅行地图与行程","地点 交通 预订 行李 日程 旅记 GPX 住宿 机票 离线 地图","travel"){c,s,_->LifeTravelActivity.intent(c,s)}
    addPage("项目","关联项目","股票 Foliant 博客 Garden 生态 项目目录","directory"){c,s,_->LifeProjectDirectoryActivity.intent(c,s)}
    addPage("设备","小米体脂秤测量详情","称重 测量 蓝牙 体重 体脂 S400 体脂秤 2","scale"){c,s,_->DeviceSettingsActivity.measurementIntent(c,s,startScan=false)}
    addPage("设备","设备与同步","体脂秤 健康连接 Health Connect 三星 权限 同步 重试","devices"){c,_,_->Intent(c,DeviceSettingsActivity::class.java)}
    addPage("日常","记录月历","生活日历 时间线 往年今日 往日回忆","calendar"){c,_,d->
        LifeWorkspaceActivity.intent(c,LifeWorkspacePage.Today).setAction(LifeWorkspaceActivity.TIMELINE)
            .putExtra(LifeWorkspaceActivity.DATE,d.toString()).putExtra(LifeWorkspaceActivity.CALENDAR,true)
    }
    addPage("日常","七天安排","七日安排 未来7天 过去7天 未完成 项目行动 习惯 周期事项","upcoming"){c,_,d->
        LifeWorkspaceActivity.intent(c,LifeWorkspacePage.Today).setAction(LifeWorkspaceActivity.UPCOMING)
            .putExtra(LifeWorkspaceActivity.DATE,d.toString())
    }
    addPage("通知","生活收件箱","提醒 未读 待办 推送","inbox"){c,s,_->Intent(c,LifeInboxActivity::class.java).putExtra(LifeInboxActivity.OWNER,s.accountId).putExtra("com.shadow.life.NOTIFICATION_SUBJECT",s.subjectId)}
    for (section in LifeReviewSection.entries) addPage("健康与复盘",section.title,when(section){
        LifeReviewSection.Reviews->"复盘对照 上一期 历史修订"
        LifeReviewSection.Labs->"检验 化验 报告 PDF 指标"
        LifeReviewSection.Episodes->"发作 症状 不舒服 程度 进展"
        LifeReviewSection.Weekly->"目标 日程 计划 周报"
        LifeReviewSection.Recovery->"晨检 晨起 睡眠感受"
        LifeReviewSection.Private->"私密 经期 月经 性健康"
        else->"健康 记录 趋势 对照"
    },"review/${section.name}"){c,s,d->LifeReviewActivity.intent(c,s,section,date=d)}
    for(section in LifeFinanceSection.entries) addPage("财务",section.title,when(section){
        LifeFinanceSection.Overview->"账本规划 月度收支 账单 分类支出 支出占比 支出构成 支出明细"
        LifeFinanceSection.Wishes->"愿望清单 想买 种草 已购 消费计划 未定日期"
        LifeFinanceSection.Cards->"会员 卡券 兑付 核销";LifeFinanceSection.Foreign->"原币 汇率 外币 分摊 结算"
        LifeFinanceSection.Stats->"消费统计 排名 商户 分类 订单";LifeFinanceSection.Recurring,LifeFinanceSection.Occurrences->"订阅 续费 周期 到期 待办"
        LifeFinanceSection.Prices->"历史 单价 规格 同款 价格 原单 中位价 常购价";else->"账本 消费 规划"
    },"finance/${section.name}"){c,s,d->LifeFinanceActivity.intent(c,s,section,date=d)}
    for((tab,label) in kitchenFeatureTabs)
        addPage("厨房",label,"食品 做饭 菜谱 人份 库存 食材","kitchen/$tab"){c,s,d->LifeKitchenActivity.intent(c,s,day=d).putExtra("tab",tab)}
    for((page,label) in mapOf("menu" to "食堂菜单","stats" to "菜品统计","prefs" to "饮食偏好"))
        addPage("饮食",label,"门店 外卖 菜品 商户 常吃","dining/$page"){c,s,d->LifeDiningActivity.intent(c,s,date=d,page=page)}
    for((page,label) in assistantSections)addPage("生活助手",label,"助手 对话 AI","assistant/$page"){c,s,_->LifeAssistantActivity.intent(c,s,page)}
    for((tab,label) in captureFeatureTabs)addPage("采集",label,if(tab=="sources")"采集来源 摇一摇 同花顺 支付宝 投资 设备 权限" else "采集 录音 原件 订单 规则","capture/$tab"){c,s,d->LifeCaptureActivity.intent(c,s,date=d).putExtra("featureTab",tab)}
    for(section in LifeCollection.entries)addPage("浏览",section.title,section.description,"browse/${section.name}"){c,s,d->LifeCollectionsActivity.intent(c,s.accountId,s.subjectId,section,date=d)}
    for(type in DailyEntry.entries.filter{it !in setOf(DailyEntry.RecipeMeal, DailyEntry.TemplateMeal)})addPage("快速记录",type.label,type.capability,"entry/${type.name}"){c,s,d->
        if(type==DailyEntry.Refund)LifeCollectionsActivity.intent(c,s.accountId,s.subjectId,LifeCollection.Money,true,d)
        else LifeDailyEntryActivity.intent(c,s,type,date=d)
    }
    for(section in listOf(LifeCollection.Items,LifeCollection.Plans))addPage("快速记录",if(section==LifeCollection.Items)"新建物品" else "新建生活项目",
        "新增 保存 管理 行动 里程碑 保修","new/${section.name}"){c,s,_->LifeManagedActivity.intent(c,s,section)}
    groups.forEachIndexed{groupIndex,group->group.actions.forEachIndexed{index,action->
        addPage(group.title,action.title,action.fields.joinToString(" "){it.title}+" "+action.capability,"personal/$groupIndex/$index"){c,s,d->
            LifePersonalActivity.intent(c,s,d).putExtra("group",groupIndex).putExtra("action",index)
        }
    }}
}
internal val kitchenFeatureTabs = mapOf("plans" to "餐单计划", "lists" to "购物清单", "lots" to "库存与保质期", "recipes" to "食谱与配料")

internal val captureFeatureTabs=linkedMapOf("recordings" to "原音与录音片段","activities" to "活动记录","orders" to "采集订单与规则",
    "sources" to "采集来源与设备","originals" to "采集资料与餐食","reviews" to "采集回顾","search" to "搜索采集","archive" to "采集归档与出入")
