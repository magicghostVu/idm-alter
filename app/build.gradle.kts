import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    kotlin("jvm")
    kotlin("plugin.compose")
    application
    id("org.graalvm.buildtools.native")
    id("com.google.osdetector")
}

//By default on Windows, disable the terminal pop-up window when running exe
val disableWindowsTerminal by extra(true)

//Name of output image file
val executableName by extra("downloader")

val isWindows: Boolean by extra { osdetector.os == "windows" }

repositories {
    google()
    mavenCentral()
    maven("https://maven.pkg.jetbrains.space/public/p/compose/dev")
    gradlePluginPortal()
}

// Bytecode targets Java 25, the JDK Gradle, the tests and native-image run on. Kotlin's jvmTarget must equal the Java targetCompatibility (needs Kotlin >= 2.3 for JVM_25).
tasks.withType<KotlinCompile>().configureEach {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_25) }
}

tasks.withType<JavaCompile> {
    sourceCompatibility = "25"
    targetCompatibility = "25"
}

dependencies {
    implementation(project(":engine"))
    implementation("io.github.humbleui:jwm:0.4.13")
    // Compose Desktop 1.13.0 libraries, declared directly (no JetBrains Compose Gradle plugin).
    // The Compose compiler is the one bundled with Kotlin (plugin.compose). Windows only, like the native exe.
    implementation("org.jetbrains.compose.desktop:desktop-jvm-windows-x64:1.13.0")

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.9.3")
}

tasks.test {
    useJUnitPlatform()
}

application {
    mainClass.set("MainKt")
}

graalvmNative {
    toolchainDetection.set(false)
    binaries {
        named("main") {
            mainClass.set("MainKt")
            imageName.set(executableName)
            buildArgs("-Djava.awt.headless=false")
            // Exe icon: build-native.bat compiles script/app.rc to build/app.res; a JVM-only build has no such file and skips this.
            val iconRes = layout.buildDirectory.file("app.res").get().asFile
            if (iconRes.isFile) buildArgs("-H:NativeLinkerOption=${iconRes.absolutePath.replace('\\', '/')}")
        }
    }

    agent {
        defaultMode.set("standard")

        metadataCopy {
            inputTaskNames.add("run") // Tasks previously executed with the agent attached.
            outputDirectories.add("src/main/resources/META-INF/native-image")
            mergeWithExisting.set(true)
        }
    }
}

if (isWindows && disableWindowsTerminal) {
    tasks.getByName("nativeCompile").doLast {
        if (this.state.failure == null) {
            val p = ProcessBuilder("cmd", "/c", "script\\disableTerminal.bat", "$executableName.exe")
                .directory(project.projectDir).inheritIO().start()
            check(p.waitFor() == 0) { "disableTerminal.bat failed" }
            println("\n[disableTerminal.bat] Disabled Windows terminal window on generated executable $executableName.exe")
        }
    }
}
