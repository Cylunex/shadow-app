plugins { id("org.jetbrains.kotlin.jvm") }
kotlin { jvmToolchain(17) }
dependencies {
    implementation(libs.okhttp)
    implementation(libs.json)
    implementation(libs.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
}
tasks.test {
    providers.gradleProperty("lifeRepo").orNull?.let { systemProperty("lifeRepo", it) }
    val losnaRepo = providers.gradleProperty("losnaRepo")
    if (losnaRepo.isPresent) {
        systemProperty("losnaRepo", losnaRepo.get())
        systemProperty("fixtureScript", rootProject.file("scripts/losna-contract-fixture.mjs").absolutePath)
    } else exclude("**/LosnaIntegrationTest*")
}
