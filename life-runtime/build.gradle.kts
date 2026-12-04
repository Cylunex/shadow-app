plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

apply(from = rootProject.file("gradle/life-config.gradle"))
val samsungSdk = extra["lifeSamsungAar"] as File?

android {
    namespace = "com.shadow.life"
    compileSdk = 36
    defaultConfig {
        minSdk = 29
        manifestPlaceholders["appAuthRedirectScheme"] = "com.shadow.app"
        @Suppress("UNCHECKED_CAST")
        val config = project.extra["lifeClientConfig"] as Map<String, String>
        config.forEach { (name, value) ->
            val escaped = value.replace("\\","\\\\").replace("\"","\\\"")
            buildConfigField("String", name, "\"$escaped\"")
        }
        buildConfigField("boolean", "HEALTH_CONNECT_ENABLED", project.extra["lifeHealthEnabled"] as String)
        buildConfigField("boolean", "SAMSUNG_HEALTH_DATA_AVAILABLE", (samsungSdk != null).toString())
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
    if (samsungSdk != null) sourceSets.named("main") { kotlin.srcDir("src/samsung/kotlin") }
}

dependencies {
    api(project(":life:data"))
    implementation(project(":life:devices"))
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
    testImplementation("junit:junit:4.13.2")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("org.json:json:20240303")
    samsungSdk?.let {
        compileOnly(files(it))
        implementation("com.google.code.gson:gson:2.13.2")
        // Samsung's local AAR has no dependency metadata for its Parcelable classes.
        runtimeOnly("org.jetbrains.kotlin:kotlin-parcelize-runtime:2.2.21")
    }
}
