plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
apply(from = rootProject.file("gradle/life-config.gradle"))

android {
    namespace = "com.shadow.app"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig {
        applicationId = "com.shadow.app"
        @Suppress("UNCHECKED_CAST")
        manifestPlaceholders.putAll(project.extra["lifeManifestConfig"] as Map<String, String>)
        minSdk = 29
        targetSdk = 37
        versionCode = 74
        versionName = "0.29.25"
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
    implementation(libs.core.ktx)
    implementation(libs.exifinterface)
    implementation(libs.google.maps)
    implementation(libs.amap)
    implementation(libs.health.connect)
    (project.extra["lifeSamsungAar"] as File?)?.let { implementation(files(it)) }
    implementation(libs.unifiedpush) {
        exclude(group = "com.google.crypto.tink", module = "tink")
    }
    implementation(libs.appauth)
    implementation(libs.work.runtime)
    implementation(project(":bot-core")) { exclude(group = "org.json", module = "json") }
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.compose.foundation)
    implementation(libs.commonmark)
    implementation(libs.commonmark.tables)
    implementation(libs.commonmark.strikethrough)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)
    implementation(libs.okhttp)
    // Only the compatibility tests load the original JetSec reader/writer.
    testImplementation(libs.legacy.jetsec)
    testImplementation(libs.junit)
    testImplementation(libs.compose.test.junit)
    testImplementation(libs.robolectric)
    debugImplementation(libs.compose.test.manifest)
}

tasks.withType<Test>().configureEach {
    // Robolectric's Android 17 runtime requires Java 21. App bytecode still targets Java 17.
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    inputs.property("botScreenshots", providers.gradleProperty("botScreenshots").orElse(""))
    providers.gradleProperty("botScreenshots").orNull?.let { systemProperty("botScreenshots", it) }
}
