package com.shadow.app.life

import android.os.Bundle
import com.shadow.life.LIFE_SOURCE_PACKAGE
import com.shadow.life.ProductSession
import com.shadow.life.ScalePreferences
import com.shadow.life.ShadowApp
import com.shadow.life.handoffOwner
import com.shadow.life.handoffTrusted

internal fun importLifeScaleKey(app: ShadowApp, owner: ProductSession): String {
    app.checkLifeAccount(owner)
    val authority = "com.shadow.life.scale-handoff"
    val provider = app.packageManager.resolveContentProvider(authority, 0)
    if (provider?.packageName != LIFE_SOURCE_PACKAGE || !handoffTrusted(app, LIFE_SOURCE_PACKAGE)) {
        return "请先安装支持体脂秤密钥交接的受信 Life 版本。"
    }
    val args = Bundle().apply { putString("owner", handoffOwner(owner).toString()) }
    val reply = app.contentResolver.call(authority, "copy_s400", null, args)
    return when (reply?.getString("status")) {
        "account" -> "请在两边登录同一个 Life 账号后重试。"
        "empty" -> "Life 尚未配置 S400 配对密钥。"
        "invalid" -> "Life 保存的 S400 配对密钥格式无效。"
        "ok" -> {
            val bytes = requireNotNull(reply.getByteArray("s400"))
            try {
                require(bytes.size == 16)
                val key = bytes.joinToString("") { "%02x".format(it) }
                val prefs = ScalePreferences(app)
                app.checkLifeAccount(owner)
                if (key.equals(prefs.s400Bindkey(), ignoreCase = true)) {
                    "已核对，两边的体脂秤密钥一致。"
                } else {
                    prefs.saveS400Bindkey(key)
                    check(prefs.s400Bindkey() == key)
                    "已从 Life 导入体脂秤密钥。"
                }
            } finally {
                bytes.fill(0)
            }
        }
        else -> error("Life 无法提供体脂秤密钥。")
    }
}
