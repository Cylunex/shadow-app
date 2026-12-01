package com.shadow.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.net.Uri
import androidx.core.net.toUri
import com.shadow.app.life.LifeLibraryLink
import com.shadow.app.life.LifeReferenceActivity
import com.shadow.life.BuildConfig
import com.shadow.app.life.LifeWorkspaceActivity

/** System links open the workspace with the current Life account. */
class LifeSystemEntry : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent.action == Intent.ACTION_VIEW) {
            destination(intent.data)?.let(::startActivity)
        }
        finish()
    }

    private fun destination(uri: Uri?): Intent? {
        if (uri == null || uri.scheme != "https" || uri.encodedAuthority != BuildConfig.SHADOW_APP_LINK_HOST || uri.fragment != null) return null
        val path = uri.encodedPath ?: return null
        if (path in setOf("/app", "/app/") && uri.query == null) return Intent(this, LifeWorkspaceActivity::class.java)
        if (path.startsWith("/app/library/")) {
            val reference = ("shadow://life" + path.removePrefix("/app") + uri.encodedQuery?.let { "?$it" }.orEmpty()).toUri()
            if (LifeLibraryLink.parse(reference) != null) return Intent(this, LifeReferenceActivity::class.java).setAction(Intent.ACTION_VIEW).setData(reference)
        }
        if (path.startsWith("/app/day/") && uri.query == null) {
            val day = runCatching { java.time.LocalDate.parse(path.removePrefix("/app/day/")) }.getOrNull() ?: return null
            return Intent(this, LifeWorkspaceActivity::class.java).setAction(LifeWorkspaceActivity.TIMELINE)
                .putExtra(LifeWorkspaceActivity.DATE, day.toString())
        }
        return null
    }
}
