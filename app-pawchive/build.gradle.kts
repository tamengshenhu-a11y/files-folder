plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

/**
 * Отдельное приложение только для Pawchive.
 *
 * Свой applicationId, поэтому ставится рядом с полной сборкой и со сборкой
 * «только скачать» и не делит с ними ни базу, ни сессию. Чего нет в списке
 * зависимостей, того нет и в apk.
 */
android {
    /** Код лежит в :pawchive-core под su.afk.kemonos.pawchive; у оболочки своё имя, иначе R совпадёт. */
    namespace = "su.afk.kemonos.pawchive.app"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "su.afk.kemonos.pawchive"

        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.compileSdk.get().toInt()

        versionName = libs.versions.appVersionName.get()
        versionCode = libs.versions.appVersionCode.get().toInt()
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
}

androidComponents {
    onVariants(selector().all()) { variant ->
        variant.outputs.forEach { output ->
            output.outputFileName.set(
                output.versionName.orElse(libs.versions.appVersionName.get()).map { versionName ->
                    "KemonosPawchive-$versionName-${variant.buildType}.apk"
                }
            )
        }
    }
}

dependencies {
    implementation(project(":pawchive-core"))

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

    /** Избранные авторы и их кэш. Экраны профиля сюда не выводятся. */
    implementation(project(":feature:profile-api"))
    implementation(project(":feature:profile"))

    /** Полный пост: текст, картинки, видео, вложения. */
    implementation(project(":feature:creatorPost"))

    /** Очередь системного загрузчика и экран прогресса. */
    implementation(project(":feature:download-api"))
    implementation(project(":feature:download"))

    /**
     * Только интерфейсы. Реализаций облака, настроек и чужого профиля здесь нет:
     * их закрывают заглушки, иначе граф не соберётся.
     */
    implementation(project(":feature:pikpak-api"))
    implementation(project(":feature:setting-api"))
    implementation(project(":feature:creatorProfile-api"))
    implementation(project(":feature:creatorPost-api"))
    implementation(project(":feature:commonScreen-api"))
    implementation(project(":feature:commonScreen"))

    testImplementation(libs.junit)
}
