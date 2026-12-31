plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose)
    alias(libs.plugins.dokka)
    `maven-publish`
    signing
}

android {
    namespace = "com.kairowan.flowdownload.compose"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
    buildFeatures { compose = true }
    publishing { singleVariant("release") { withSourcesJar() } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

@OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
kotlin {
    jvmToolchain(17)
    abiValidation { enabled.set(true) }
}

dependencies {
    api(project(":flowdownload"))
    api(platform(libs.compose.bom))
    api(libs.compose.runtime)
    implementation(libs.lifecycle.compose)
}

apply(from = rootProject.file("gradle/publish.gradle.kts"))
