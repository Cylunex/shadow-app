package com.shadow.app

import com.shadow.life.ShadowApp

class ShadowApplication : ShadowApp() {
    override fun onCreate() {
        super.onCreate()
        appearance(this)
    }
}
