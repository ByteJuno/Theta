plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    `maven-publish`
}

group = "io.github.bytejuno.theta"
version = "0.1.0-SNAPSHOT"

android {
    namespace = "io.github.bytejuno.thetacore.sdk"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    // SDK 要给第三方编译插件用，字节码版本不跟随构建机的 JDK。
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    publishing {
        singleVariant("release") { withSourcesJar() }
    }
}

publishing {
    publications {
        register<MavenPublication>("release") {
            artifactId = "theta-sdk"
            pom {
                name.set("Theta Plugin SDK")
                description.set("Public API for trusted in-process Theta plugins. API level 2.")
                url.set("https://github.com/ByteJuno/Theta")
                licenses {
                    license {
                        name.set("MIT + NO CLAUDE License (MITNC-1.0)")
                        url.set("https://github.com/the-shop/mitnc/blob/main/LICENSE")
                        distribution.set("repo")
                    }
                }
                developers {
                    developer { id.set("ByteJuno"); name.set("ByteJuno"); url.set("https://github.com/ByteJuno") }
                }
                scm {
                    url.set("https://github.com/ByteJuno/Theta")
                    connection.set("scm:git:https://github.com/ByteJuno/Theta.git")
                    developerConnection.set("scm:git:ssh://git@github.com/ByteJuno/Theta.git")
                }
            }
        }
    }
}

afterEvaluate {
    publishing.publications.named<MavenPublication>("release") { from(components["release"]) }
}

dependencies {
    api(platform(libs.androidx.compose.bom))
    api(libs.androidx.compose.runtime)
    api("androidx.compose.foundation:foundation")
    api("androidx.compose.ui:ui")
    api(libs.kotlinx.coroutines.android)
    api(libs.kotlinx.serialization.json)
    testImplementation("junit:junit:4.13.2")
}
