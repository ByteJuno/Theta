buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        // AGP 的内置 Kotlin 要和 Compose 编译器插件用同一个版本。
        classpath(libs.kotlin.gradle.plugin)
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// Data-only sample: no Android module or host runtime dependency. The second
// independently written archive lets the existing app unit-test entry verify bytes.
fun officialThemeArchive(name: String, output: String) = tasks.register<Zip>(name) {
    group = "distribution"
    description = "Package the official declarative themes without executable code."
    from(layout.projectDirectory.dir("samples/official-themes")) {
        include("theta-plugin.json", "themes/*.json")
    }
    archiveFileName.set("official-themes.zip")
    destinationDirectory.set(layout.buildDirectory.dir(output))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    includeEmptyDirs = false
    entryCompression = ZipEntryCompression.STORED
    setMetadataCharset("UTF-8")
    filePermissions { unix("0644") }
    dirPermissions { unix("0755") }
}
officialThemeArchive("packageOfficialThemes", "distributions")
officialThemeArchive("repackageOfficialThemesForTest", "official-themes-repeat")
