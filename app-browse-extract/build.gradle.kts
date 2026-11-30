plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

/**
 * Pawchive Folder (formerly 閲覧・解凍(仮)): browse and unpack what Pawchive downloads, and download it too.
 *
 * Three menus in one apk. Browse and Unpack only look inside the download
 * root, so the rest of the phone's storage never gets in the way. Download
 * is the Pawchive build itself (:pawchive-core), so files get the same names
 * and folders as there.
 *
 * Its own applicationId: it installs beside Kemonos Pawchive and keeps its own
 * session, queue and settings.
 */
android {
    namespace = "su.afk.kemonos.browseextract"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "su.afk.kemonos.browseextract"

        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.compileSdk.get().toInt()

        versionName = "0.1.0"
        versionCode = 1
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            ndk { abiFilters += "arm64-v8a" }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.fromTarget(libs.versions.jvmVersion.get()))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(libs.versions.jvmVersion.get())
        targetCompatibility = JavaVersion.toVersion(libs.versions.jvmVersion.get())
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

androidComponents {
    onVariants(selector().all()) { variant ->
        variant.outputs.forEach { output ->
            output.outputFileName.set(
                output.versionName.orElse("0").map { versionName ->
                    "PawchiveFolder-$versionName-${variant.buildType}.apk"
                }
            )
        }
    }
}

dependencies {
    implementation(project(":pawchive-core"))

    /** Google account for Drive links that open only after a sign-in. */
    implementation(libs.play.services.auth)

    implementation(libs.bundles.hilt)
    ksp(libs.dagger.hilt.compiler)
    ksp(libs.androidx.hilt.compiler)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.bundles.compose.core)
    debugImplementation(libs.bundles.compose.debug)

    implementation(libs.bundles.navigation3)
    implementation(libs.bundles.coil)
    implementation(libs.bundles.lifecycle)
    implementation(libs.bundles.retrofit)
    implementation(libs.bundles.serialization.json)
    implementation(libs.zip4j)
    implementation(libs.junrar)
    implementation(libs.slf4j.nop)
    implementation(libs.commons.compress)
    implementation(libs.xz)
    implementation(libs.gson)
    implementation(libs.bundles.work)
    implementation(libs.bundles.datastore)

    implementation(project(":core:navigation"))
    implementation(project(":core:model"))
    implementation(project(":core:auth"))
    implementation(project(":core:network"))
    implementation(project(":core:preferences"))
    implementation(project(":core:ui"))
    implementation(project(":core:utils"))
    implementation(project(":core:error"))
    implementation(project(":storage-api"))
    implementation(project(":storage"))

    implementation(project(":feature:profile-api"))
    implementation(project(":feature:profile"))
    implementation(project(":feature:creatorPost"))
    implementation(project(":feature:download-api"))
    implementation(project(":feature:download"))
    implementation(project(":feature:pikpak-api"))
    implementation(project(":feature:setting-api"))
    implementation(project(":feature:creatorProfile-api"))
    implementation(project(":feature:creatorPost-api"))
    implementation(project(":feature:commonScreen-api"))
    implementation(project(":feature:commonScreen"))

    testImplementation(libs.junit)
}
