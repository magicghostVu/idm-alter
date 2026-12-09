plugins {
    kotlin("jvm") version "2.3.21" apply false
    kotlin("plugin.serialization") version "2.3.21" apply false
    kotlin("plugin.compose") version "2.3.21" apply false
    id("org.graalvm.buildtools.native") version "1.1.20" apply false
    id("com.google.osdetector") version "1.7.3" apply false
}
