plugins {
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.compose) apply false
    alias(libs.plugins.dokka) apply false
}

subprojects {
    group = providers.gradleProperty("group").orElse(providers.gradleProperty("GROUP")).get()
    version = providers.gradleProperty("version").orElse(providers.gradleProperty("VERSION_NAME")).get()
}
