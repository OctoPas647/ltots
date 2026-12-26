import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework

// What LToTS is on every platform, in plain Kotlin: the EQ's maths, the saved queue and sound
// settings, and the Rooms protocol. The Android app uses the JVM build; for iOS it becomes the
// framework LToTSShared. Nothing in commonMain may know about Android or Java.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

kotlin {
    compilerOptions {
        // The two small expect/actual classes in platform/.
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    jvm {
        compilerOptions { jvmTarget = JvmTarget.JVM_17 }
    }

    // Kotlin code for these compiles on any computer; making the framework itself needs a Mac:
    // ./gradlew :shared:assembleLToTSSharedReleaseXCFramework
    val xcframework = XCFramework("LToTSShared")
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "LToTSShared"
            isStatic = true
            binaryOption("bundleId", "com.ltots.shared")
            xcframework.add(this)
        }
    }

    sourceSets {
        commonMain.dependencies {
            // JSON as plain Kotlin (only its JsonObject trees: no compiler plugin, no reflection).
            // Part of SoundJson's interface.
            api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
