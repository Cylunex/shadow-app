plugins {
    id("com.android.library")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.shadow.life.core.data"
    compileSdk = 37
    buildFeatures { resValues = true }
    defaultConfig {
        minSdk = 26
        resValue("string", "life_handoff_peer_sha256", providers.gradleProperty("lifeHandoffLifeSigners").orElse("").get())
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

ksp { arg("room.schemaLocation", "${project.projectDir}/schemas") }

dependencies {
    api(project(":life:model"))
    api(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(libs.encryptedprefs.core)
    // Use a single Android Tink runtime for storage and UnifiedPush.
    implementation(libs.tink.android)
    implementation(libs.coroutines.core)
    testImplementation(libs.junit)
}
