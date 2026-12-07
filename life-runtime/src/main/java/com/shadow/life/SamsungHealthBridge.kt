package com.shadow.life

import android.app.Activity
import android.content.Context

object SamsungHealthBridge {
  private val sdk by lazy { if(BuildConfig.SAMSUNG_HEALTH_DATA_AVAILABLE)runCatching{Class.forName("com.shadow.life.SamsungSync")}.getOrNull() else null }
  fun available()=sdk!=null
  fun enable(activity:Activity,accountId:String):Result<Unit> = runCatching{
    val bridge=checkNotNull(sdk){ "当前安装包未包含 Samsung Health Data SDK" }
    bridge.getMethod("enable",Activity::class.java,String::class.java).invoke(null,activity,accountId)
  }
  fun startIfAuthorized(context:Context,accountId:String):Result<Unit> = runCatching{
    val bridge=checkNotNull(sdk){ "当前安装包未包含 Samsung Health Data SDK" }
    bridge.getMethod("startIfAuthorized",Context::class.java,String::class.java).invoke(null,context,accountId)
  }
}
