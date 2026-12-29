plugins {
    id("com.android.library")
}

apply(from = rootProject.file("gradle/life-config.gradle"))
val samsungSdk = extra["lifeSamsungAar"] as File?

android {
    namespace = "com.shadow.life"
    compileSdk = 37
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

kotlin { jvmToolchain(17) }
if (samsungSdk != null) android.sourceSets.named("main") {
    kotlin.directories.add("src/samsung/kotlin")
}

dependencies {
    api(project(":life:data"))
    implementation(project(":life:devices"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.runtime)
    implementation(libs.savedstate)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.runtime)
    implementation(libs.work.runtime)
    implementation(libs.appauth)
    implementation(libs.browser)
    implementation(libs.serialization.json)
    implementation(libs.health.connect)
    implementation(libs.coroutines.android)
    implementation(libs.onnxruntime.android)
    testImplementation(libs.junit)
    testImplementation(libs.androidx.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.json)
    samsungSdk?.let {
        compileOnly(files(it))
        implementation(libs.gson)
        // Samsung's local AAR has no dependency metadata for its Parcelable classes.
        runtimeOnly(libs.parcelize.runtime)
    }
}
