plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
apply(from = rootProject.file("gradle/life-config.gradle"))

android {
    namespace = "com.shadow.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.shadow.app"
        resValue("string", "life_handoff_peer_sha256", providers.gradleProperty("lifeHandoffLifeSigners").orElse("").get())
        @Suppress("UNCHECKED_CAST")
        manifestPlaceholders.putAll(project.extra["lifeManifestConfig"] as Map<String, String>)
        minSdk = 29
        targetSdk = 36
        versionCode = 60
        versionName = "0.29.11"
    }
    buildFeatures { compose = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(17) }
dependencies {
    implementation(project(":life-runtime"))
    implementation("androidx.security:security-crypto:1.1.0")
    implementation("com.google.android.gms:play-services-maps:20.0.0")
    implementation("com.amap.api:3dmap-location-search:11.2.100_loc11.2.100_sea9.8.1")
    implementation("androidx.health.connect:connect-client:1.1.0")
    (project.extra["lifeSamsungAar"] as File?)?.let { implementation(files(it)) }
    implementation("org.unifiedpush.android:connector:3.3.5") {
        exclude(group = "com.google.crypto.tink", module = "tink")
    }
    // Both UnifiedPush and Life's encrypted preferences use the Android Tink distribution.
    implementation("com.google.crypto.tink:tink-android:1.23.0")
    implementation("net.openid:appauth:0.11.1")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    implementation(project(":bot-core")) { exclude(group = "org.json", module = "json") }
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.foundation:foundation")
    implementation("org.commonmark:commonmark:0.32.0")
    implementation("org.commonmark:commonmark-ext-gfm-tables:0.32.0")
    implementation("org.commonmark:commonmark-ext-gfm-strikethrough:0.32.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("org.robolectric:robolectric:4.17")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

tasks.withType<Test>().configureEach {
    inputs.property("botScreenshots", providers.gradleProperty("botScreenshots").orElse(""))
    providers.gradleProperty("botScreenshots").orNull?.let { systemProperty("botScreenshots", it) }
}
