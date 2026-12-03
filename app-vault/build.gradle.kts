plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

/**
 * Pawchive Vault: Pawchive Folder's menus (browse, unpack, edit, download,
 * wallpaper) with Google Drive as the only storage.
 *
 * Downloads never stay on the phone: they wait in the app's private folder,
 * are encrypted (AES-256-GCM, names included) and uploaded to the
 * "Pawchive Vault" folder of the person's Drive, then deleted here. Every
 * menu reads the vault back, decrypting only what it shows.
 *
 * Its own applicationId: it installs beside Pawchive Folder and Kemonos
 * Pawchive and keeps its own session, queue, settings and Drive grant.
 */
android {
    namespace = "su.afk.kemonos.vault"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "su.afk.kemonos.vault"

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
                    "PawchiveVault-$versionName-${variant.buildType}.apk"
                }
            )
        }
    }
}

dependencies {
    implementation(project(":pawchive-core"))

    /** Google account: Drive links that open only after a sign-in, and the vault on Drive. */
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
