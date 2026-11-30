plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

/**
 * Приложение «только скачать».
 *
 * Отдельный модуль, а не вариант основного: лишнее отсюда убрано не настройкой,
 * а отсутствием зависимости. Чего нет в списке ниже, того нет и в приложении —
 * ни экрана, ни его привязок в графе, ни его кода в apk. Основное приложение при
 * этом не меняется вовсе: у него свой applicationId, и они живут рядом.
 */
android {
    namespace = "su.afk.kemonos.lite"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "su.afk.kemonos.lite"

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
                    "KemonosLite-$versionName-${variant.buildType}.apk"
                }
            )
        }
    }
}

dependencies {
    implementation(libs.bundles.hilt)
    ksp(libs.dagger.hilt.compiler)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.bundles.compose.core)
    debugImplementation(libs.bundles.compose.debug)

    implementation(libs.bundles.navigation3)
    implementation(libs.bundles.coil)
    implementation(libs.bundles.lifecycle)
    implementation(libs.bundles.retrofit)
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

    /** Вход и избранные авторы берутся целиком из фичи профиля. */
    implementation(project(":feature:profile-api"))
    implementation(project(":feature:profile"))

    /** Экран поста: его и открывают, чтобы посмотреть, что скачиваешь. */
    implementation(project(":feature:creatorPost"))

    /** Скачивание и экран загрузок. */
    implementation(project(":feature:download-api"))
    implementation(project(":feature:download"))

    /**
     * Только интерфейсы: реализации этих фич сюда не входят, вместо них —
     * заглушки в LiteStubsModule. Так из приложения уходят и облако, и поиск,
     * и настройки, и чужие экраны, оставаясь лишь парой no-op объектов.
     */
    implementation(project(":feature:pikpak-api"))
    implementation(project(":feature:setting-api"))
    implementation(project(":feature:creatorProfile-api"))
    implementation(project(":feature:creatorPost-api"))
    implementation(project(":feature:commonScreen-api"))
    implementation(project(":feature:commonScreen"))
}
