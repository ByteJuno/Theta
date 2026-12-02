plugins {
    application
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}
tasks.withType<JavaCompile>().configureEach { options.release.set(17) }

application { mainClass.set("io.github.bytejuno.theta.scanner.ScanMain") }

dependencies {
    implementation("org.apache.commons:commons-compress:1.27.1") // Apache-2.0
    implementation("com.fasterxml.jackson.core:jackson-databind:2.18.1") // Apache-2.0
    implementation("org.smali:dexlib2:2.5.2") // BSD-3-Clause
    implementation("com.android.tools.build:apksig:9.4.1") // Apache-2.0
    testImplementation("org.testng:testng:7.10.2") // Apache-2.0
    testImplementation("com.google.guava:guava:27.1-android") // Apache-2.0; dexlib2 fixture construction
}

tasks.test {
    useTestNG()
    dependsOn(":packageOfficialThemes", ":samples:hello:assembleDebug", ":samples:hook-fixture:assembleDebug")
    inputs.files(rootProject.layout.buildDirectory.file("distributions/official-themes.zip"),
        rootProject.layout.projectDirectory.file("samples/hello/build/outputs/apk/debug/hello-debug.apk"),
        rootProject.layout.projectDirectory.file("samples/hook-fixture/build/outputs/apk/debug/hook-fixture-debug.apk"))
    systemProperty("theta.root", rootProject.layout.projectDirectory.asFile.absolutePath)
}
