plugins {
    id("com.android.library")
}

android {
    namespace = "com.shadow.life.devices"
    compileSdk = 37
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":life:model"))
    implementation(libs.coroutines.core)
    implementation(libs.bouncycastle)
    testImplementation(libs.junit)
}
