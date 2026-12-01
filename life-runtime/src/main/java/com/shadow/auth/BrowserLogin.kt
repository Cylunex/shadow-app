package com.shadow.auth

import android.content.Context

/** AppAuth has a single Android redirect receiver. Persist ownership across Activity recreation. */
object BrowserLogin {
    private fun prefs(context: Context) = context.getSharedPreferences("shadow_browser_login", Context.MODE_PRIVATE)
    @Synchronized fun begin(context: Context, domain: String, id: String): Boolean {
        val storage = prefs(context)
        if (storage.contains("id") && System.currentTimeMillis() - storage.getLong("created", 0) in 0..600_000) return false
        return storage.edit().putString("domain", domain).putString("id", id)
            .putLong("created", System.currentTimeMillis()).commit()
    }
    @Synchronized fun owns(context: Context, domain: String, id: String): Boolean {
        val storage = prefs(context)
        return id.isNotEmpty() && storage.getString("domain", null) == domain && storage.getString("id", null) == id &&
            System.currentTimeMillis() - storage.getLong("created", 0) in 0..600_000
    }
    @Synchronized fun finish(context: Context, domain: String, id: String) {
        if (owns(context, domain, id)) prefs(context).edit().clear().commit()
    }
    @Synchronized fun invalidate(context: Context) { prefs(context).edit().clear().commit() }
}
