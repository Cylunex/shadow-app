pluginManagement {
    repositories {
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/central")
        maven("https://maven.aliyun.com/repository/gradle-plugin")
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/central")
    }
}

rootProject.name = "shadow-app"
include(":app")
include(":bot-core", ":life-runtime")

val lifeSource = providers.gradleProperty("shadowLifeSource").orNull?.let { file(it) } ?: file("integrations/shadow-life")
val lifeAndroid = lifeSource.resolve("client/android")
require(lifeAndroid.resolve("app/src/main/java/com/shadow/life/LifeRuntime.kt").isFile) {
    "缺少 Life 原生源码。请运行 git submodule update --init integrations/shadow-life，或使用 -PshadowLifeSource=/path/to/shadow-life 联调。"
}
includeBuild(lifeAndroid) {
    name = "shadow-life-native"
    dependencySubstitution {
        substitute(module("com.shadow.life:data")).using(project(":core:data"))
        substitute(module("com.shadow.life:devices")).using(project(":devices"))
    }
}
