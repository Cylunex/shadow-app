package com.shadow.app

import android.app.Application
import androidx.lifecycle.SavedStateHandle

internal fun testBotViewModel(application: Application) = BotViewModel(application, SavedStateHandle())
