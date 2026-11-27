package com.shadow.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.shadow.life.LifeEntry

/** System links open the workspace with the current Life account. */
class LifeSystemEntry : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent.action == Intent.ACTION_VIEW) {
            startActivity(LifeEntry.Home.intent(this))
        }
        finish()
    }
}
