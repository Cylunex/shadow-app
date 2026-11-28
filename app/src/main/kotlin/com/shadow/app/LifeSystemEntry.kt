package com.shadow.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.shadow.app.life.LifeWorkspaceActivity

/** System links open the workspace with the current Life account. */
class LifeSystemEntry : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent.action == Intent.ACTION_VIEW) {
            startActivity(Intent(this, LifeWorkspaceActivity::class.java))
        }
        finish()
    }
}
