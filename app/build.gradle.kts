import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    kotlin("jvm")
    id("org.jetbrains.compose")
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

// NOTE: no `java { toolchain { languageVersion } }` block: fails with Gradle 8.x + Kotlin 1.8.10.
tasks.withType<KotlinCompile> {
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(project(":engine"))
    implementation("io.github.humbleui:jwm:0.4.13")
    implementation(compose.desktop.currentOs)

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.9.3")
}

tasks.test {
    useJUnitPlatform()
}

compose.desktop {
    application {
        mainClass = "MainKt"
    }
}

graalvmNative {
    toolchainDetection.set(false)
    binaries {
        named("main") {
            mainClass.set("MainKt")
            imageName.set(executableName)
            buildArgs("-Djava.awt.headless=false")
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
