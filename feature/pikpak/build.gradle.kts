plugins {
    id("kemonos.android.feature")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "su.afk.kemonos.pikpak"

    /** Уровень логирования сетевого клиента выбирается по BuildConfig.DEBUG. */
    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    implementation(libs.bundles.serialization.json)
    implementation(libs.bundles.retrofit)
    implementation(libs.bundles.datastore)
    implementation(libs.androidx.security.crypto)

    implementation(libs.bundles.work)
    ksp(libs.androidx.hilt.compiler)

    implementation(project(":core:navigation"))
    implementation(project(":core:preferences"))
    implementation(project(":core:ui"))
    implementation(project(":core:error"))
    implementation(libs.zip4j)

    implementation(project(":core:utils"))
    implementation(project(":core:model"))

    implementation(project(":storage-api"))
    implementation(project(":feature:pikpak-api"))

    testImplementation(libs.junit)
}
