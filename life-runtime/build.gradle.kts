plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

val lifeAndroid = gradle.includedBuild("shadow-life-native").projectDir
extra["lifeEmbeddedHost"] = true
apply(from = lifeAndroid.resolve("gradle/life-config.gradle"))
val samsungSdk = extra["lifeSamsungAar"] as File?

android {
    namespace = "com.shadow.life"
    compileSdk = 36
    defaultConfig {
        minSdk = 29
        @Suppress("UNCHECKED_CAST")
        val config = project.extra["lifeClientConfig"] as Map<String, String>
        config.forEach { (name, value) ->
            val escaped = value.replace("\\","\\\\").replace("\"","\\\"")
            buildConfigField("String", name, "\"$escaped\"")
        }
        buildConfigField("boolean", "HEALTH_CONNECT_ENABLED", project.extra["lifeHealthEnabled"] as String)
        buildConfigField("boolean", "SAMSUNG_HEALTH_DATA_AVAILABLE", (samsungSdk != null).toString())
    }
    sourceSets.getByName("main").res.srcDir(lifeAndroid.resolve("platform-res"))
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
    sourceSets.named("main") {
        kotlin.srcDir(lifeAndroid.resolve("app/src/main/java"))
        // Only platform services, queue/authentication and device protocols belong to this runtime.
        val files = listOf(
            "ShadowApp", "LifeRuntime", "SyncWorker", "OfflineReads", "OidcSessions", "JsonFields",
            "DeviceSyncStatusStore", "NotificationSyncWorker", "ActivityCaptureWorker", "UsageCapture", "CaptureLocalSettings",
            "HealthConnectSync", "SamsungHealthBridge", "SamsungExerciseMapping", "SamsungReadProgress",
            "SamsungSyncFingerprint", "ScalePreferences", "ScaleReadingWindow", "ScaleScanService",
            "LifeRecordingService", "LifeLocationService", "LifeScreenCaptureService", "QuickScreenshot",
            "BillShake", "BillShakeMonitor", "OrderCaptureControl", "OrderCaptureImages", "OrderImageAlignment",
            "OrderImageProgress", "OrderNativeTextReader", "OrderCaptureSettings", "PaymentAutoCapture",
            "TakeoutLayout", "TakeoutNativeText", "TakeoutScroll",
        )
        files.forEach { kotlin.include("com/shadow/life/$it.kt") }
        if (samsungSdk != null) {
            kotlin.srcDir(lifeAndroid.resolve("app/src/samsung/kotlin"))
            kotlin.include("com/shadow/life/SamsungSync.kt", "com/shadow/life/SamsungHealthArchive.kt")
        }
    }
}

dependencies {
    api("com.shadow.life:data")
    implementation("com.shadow.life:devices")
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.runtime:runtime")
    implementation("androidx.savedstate:savedstate:1.3.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    implementation("net.openid:appauth:0.11.1")
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.security:security-crypto:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    samsungSdk?.let {
        compileOnly(files(it))
        implementation("com.google.code.gson:gson:2.13.2")
    }
}
