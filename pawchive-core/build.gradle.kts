plugins {
    id("kemonos.android.feature")
    alias(libs.plugins.kotlin.serialization)
}

/**
 * Всё, что умеет сборка Pawchive: вход, избранные авторы, посты, загрузка
 * и распаковка.
 *
 * Библиотекой, а не приложением, чтобы те же экраны и тот же загрузчик
 * встраивались в несколько apk: :app-pawchive и :app-browse-extract.
 * Пространство имён прежнее, поэтому R и пакеты кода не менялись.
 */
android {
    namespace = "su.afk.kemonos.pawchive"

    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
    }
}

dependencies {
    ksp(libs.androidx.hilt.compiler)

    implementation(libs.bundles.coil)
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
