plugins {
    id("kemonos.android.feature")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "su.afk.kemonos.download"
}
dependencies {
    implementation(libs.bundles.serialization.json)
    /** Свои загрузки очередей (inapp): системный загрузчик в фоне держит квота заданий. */
    implementation(libs.okhttp)

    implementation(project(":core:navigation"))
    implementation(project(":core:model"))
    implementation(project(":core:preferences"))
    implementation(project(":core:ui"))
    implementation(project(":core:error"))
    implementation(project(":core:utils"))

    implementation(project(":storage-api"))
    implementation(project(":feature:download-api"))

    testImplementation(libs.junit)
}
