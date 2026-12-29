plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    id("io.github.bytejuno.theta-plugin")
}

android {
    namespace = "io.github.bytejuno.theta.plugin.hyperos"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "io.github.bytejuno.theta.plugin.hyperos"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 1
        versionName = "1.0.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

theta {
    id = "io.github.bytejuno.theta.plugin.hyperos"
    name = "HyperOS 深度集成套件"
    apiLevel = 2
    entry = "io.github.bytejuno.theta.plugin.hyperos.HyperOsSuitePlugin"
    provides = listOf("settings")
    declares = listOf("root")
    requiresRoot = true
    requiresLsposed = true
}

dependencies {
    // 这些都由宿主提供，不打进插件包。
    compileOnly(project(":sdk"))
    compileOnly(platform(libs.androidx.compose.bom))
    compileOnly(libs.androidx.compose.material3)
    compileOnly(libs.kotlinx.coroutines.android)
    testImplementation(project(":sdk"))
    testImplementation("junit:junit:4.13.2")
}
