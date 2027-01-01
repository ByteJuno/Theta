import io.github.bytejuno.thetacore.gradle.StageS1PublicationAssets

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    id("io.github.bytejuno.theta-plugin") apply false
}

// 只有发版工作流会传这四个变量。签名材料不进仓库，CI 用的那份放在 GitHub 的 release environment 里。
val releaseStoreFile = providers.environmentVariable("THETA_RELEASE_STORE_FILE").orNull
val releaseStorePassword = providers.environmentVariable("THETA_RELEASE_STORE_PASSWORD").orNull
val releaseKeyAlias = providers.environmentVariable("THETA_RELEASE_KEY_ALIAS").orNull
val releaseKeyPassword = providers.environmentVariable("THETA_RELEASE_KEY_PASSWORD").orNull

// Read the actual checkout (manual tag builds need not match GITHUB_SHA).
val thetaRevision = if (rootProject.file(".git").exists()) {
    runCatching {
        providers.exec {
            workingDir(rootProject.projectDir)
            commandLine("git", "rev-parse", "HEAD")
        }.standardOutput.asText.get().trim().takeIf { it.matches(Regex("[0-9a-f]{40,64}")) }
    }.getOrNull()
} else null
// Signed builds use seconds since 2024 UTC, shared across the tag and main workflows.
// Keep unsigned CI and local builds deterministic for cache reuse and size comparisons.
val thetaBuildEpoch = if (releaseStoreFile != null) System.currentTimeMillis() / 1000L else 0L
val thetaVersionCode = if (thetaBuildEpoch == 0L) 1 else (thetaBuildEpoch - 1704067200L).also {
    require(it in 2L..2100000000L)
}.toInt()

android {
    namespace = "io.github.bytejuno.thetacore"
    ndkVersion = "27.2.12479018"
    externalNativeBuild.cmake {
        path = file("src/main/cpp/CMakeLists.txt")
        version = "3.22.1"
    }
    compileSdk {
        version = release(libs.versions.android.compileSdk.get().toInt()) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "io.github.bytejuno.thetacore"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = thetaVersionCode
        versionName = "0.1.0"
        buildConfigField("String", "THETA_REVISION", "\"${thetaRevision.orEmpty()}\"")
        buildConfigField("long", "THETA_BUILD_EPOCH", "${thetaBuildEpoch}L")
        testInstrumentationRunner = "io.github.bytejuno.thetacore.S1PublicationInstrumentation"
    }

    signingConfigs {
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // 没有发版密钥时退回 debug 签名，这样 R8 版本也能装到测试设备上。
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions.unitTests.isIncludeAndroidResources = true

    buildFeatures {
        buildConfig = true
        compose = true
    }
}

// Robolectric native assets share a JVM zipfs with other sandboxes. A cold Linux run
// can close that filesystem while Bitmap initializes; keep every test and assertion,
// giving each test class its own process while using available CPU cores in parallel
// (Windows native graphics is unsupported).
tasks.withType<Test>().configureEach {
    if (!System.getProperty("os.name").startsWith("Windows")) {
        forkEvery = 1
        maxParallelForks = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 4)
    }
    // Verify the actual distribution ZIP, including an independent second build,
    // through existing PR/preflight tests. None of these files enter the main APK.
    dependsOn(":packageOfficialThemes", ":repackageOfficialThemesForTest")
    val themeSource = rootProject.layout.projectDirectory.dir("samples/official-themes")
    val themeArchive = rootProject.layout.buildDirectory.file("distributions/official-themes.zip")
    val themeRepeat = rootProject.layout.buildDirectory.file("official-themes-repeat/official-themes.zip")
    inputs.files(fileTree(themeSource) { include("theta-plugin.json", "themes/*.json") })
    inputs.files(themeArchive, themeRepeat)
    systemProperty("theta.officialThemes.source", themeSource.asFile.absolutePath)
    systemProperty("theta.officialThemes.archive", themeArchive.get().asFile.absolutePath)
    systemProperty("theta.officialThemes.repeat", themeRepeat.get().asFile.absolutePath)
}

// Both lintDebug (PR CI) and preBuild enforce host-owned text in all three built-in languages.
val uiResourceParser by configurations.creating
 dependencies { uiResourceParser("org.jetbrains.kotlin:kotlin-compiler-embeddable:2.2.21") }
val verifyUiResources = tasks.register<io.github.bytejuno.thetacore.gradle.VerifyUiResources>("verifyUiResources") {
    sourceDirectory.set(layout.projectDirectory.dir("src/main"))
    parserClasspath.from(uiResourceParser)
}
tasks.matching { it.name == "lintDebug" || it.name == "preBuild" }.configureEach {
    dependsOn(verifyUiResources)
}

// Test APK only. Signed payloads exercise the actual host UI and platform verifier.
val s1PublicationAssets = layout.buildDirectory.dir("generated/s1-publication-test-assets")
val stageS1PublicationAssets = tasks.register<StageS1PublicationAssets>("stageS1PublicationTestAssets") {
    dependsOn(":samples:fixtures:assembleNormalV1Debug", ":samples:fixtures:assembleNormalV2Debug")
    outputDir.set(s1PublicationAssets)
    versionOne.set(project(":samples:fixtures").layout.buildDirectory.file("outputs/apk/normalV1/debug/fixtures-normalV1-debug.apk"))
    versionTwo.set(project(":samples:fixtures").layout.buildDirectory.file("outputs/apk/normalV2/debug/fixtures-normalV2-debug.apk"))
}
androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        variant.deviceTests.values.forEach { test ->
            test.sources.assets?.addGeneratedSourceDirectory(stageS1PublicationAssets, StageS1PublicationAssets::outputDir)
        }
    }
}

// Compile the sample's actual platform-independent ZIP generator only into JVM tests.
// Do not depend on its Android application or copy the generator into host fixtures.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    if (name.endsWith("UnitTestKotlin")) {
        listOf("FixtureData.kt", "PrefixArchive.kt").forEach { generator ->
            source(rootProject.file(
                "samples/blocked-provider/src/main/kotlin/io/github/bytejuno/thetacore/sample/blockedprovider/$generator",
            ))
        }
    }
}

dependencies {
    // Decode pairing codes locally, including on devices without Play Services.
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0") { isTransitive = false }
    // Bundled Chinese and Latin recognition. No Play Services download or remote OCR.
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    implementation(libs.shizuku.api) // MIT; explicit permission and non-daemon UserService.
    implementation(libs.shizuku.provider)
    implementation(project(":sdk"))
    implementation(project(":agent-core"))
    implementation(libs.androidx.sqlite.framework)
    implementation("org.tukaani:xz:1.10") // XZ for Java, 0BSD. Stream Debian archives with bounded decoder memory.
    // Local JVM tests need the desktop JNI loader, not the Android AAR selected by AGP.
    testImplementation(libs.androidx.sqlite.bundled.jvm)
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("io.github.libxposed:service:102.0.0")
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    // BOM 2026.09.00 selects 1.4.0, where MotionScheme is internal.
    // 1.5.0 exposes the supported expressive API; retain the BOM for other Compose modules.
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation(libs.miuix.ui.android) // Apache-2.0; authentic HyperOS/Miuix UI style.
    implementation(libs.miuix.blur.android) // Apache-2.0; progressive texture blur backdrop.
    implementation(libs.miuix.glass.android) // Apache-2.0; liquid glass panels, bars, dialogs & sheets.
    implementation(libs.miuix.material.android) // Apache-2.0; liquid glass material presets & edge strokes.
    implementation(libs.miuix.icons.symbol.android) // Apache-2.0; HyperOS variable symbol icons.
    implementation(libs.material.color.utilities) // Match the color engine used by Miuix 0.9.5-rc08.
    implementation(libs.miuix.preference.android) // Apache-2.0; Miuix preference components.
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") // Apache-2.0; document text extraction.
    implementation("org.commonmark:commonmark:0.33.0")
    implementation("org.commonmark:commonmark-ext-gfm-strikethrough:0.33.0")
    implementation("org.commonmark:commonmark-ext-gfm-tables:0.33.0")
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation("org.jsoup:jsoup:1.21.2") // MIT; bounded HTML parsing for built-in web tools.
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.5.1")
    testImplementation("com.squareup.okhttp3:okhttp-tls:5.5.1")
    implementation("org.yaml:snakeyaml:2.4")
    implementation("androidx.datastore:datastore-core:1.1.7")
    implementation("androidx.datastore:datastore-core-okio:1.1.7")
    implementation("androidx.work:work-runtime-ktx:2.12.0") // Apache-2.0; persistent local scheduling.
    testImplementation("androidx.work:work-testing:2.12.0")
    // 4.18 fixes native font JAR filesystem reuse across Robolectric sandboxes (#10116).
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("junit:junit:4.13.2")
    // Real JSON parser for JVM policy tests, not Android's throwing stub.
    testImplementation("org.json:json:20240303")
}
