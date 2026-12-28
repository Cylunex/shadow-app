package com.shadow.app

import android.net.Uri
import com.shadow.app.life.readLifeApi
import com.shadow.app.life.readLifeJson
import com.shadow.life.ProductSession
import com.shadow.life.ShadowApp
import com.shadow.life.decodeTakeoutContext

class ShadowApplication : ShadowApp() {
    override suspend fun fetchTakeoutContext(owner: ProductSession, date: String, zone: String) =
        readLifeApi(this, owner, "/api/life/capture/takeout?date=$date&time_zone=" + Uri.encode(zone),
            readTimeoutMillis = 4000) { decodeTakeoutContext(it.readLifeJson(32 * 1024).toString()) }
}
