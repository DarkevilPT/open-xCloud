import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val requestedAbis = (project.findProperty("abi") as String?)
    ?.split(",")
    ?.map { it.trim() }
    ?.filter { it.isNotEmpty() }
    ?: listOf("armeabi-v7a", "arm64-v8a")

/**
 * One key for every release build, so an update installs over the previous one instead of
 * demanding an uninstall. Set OPENXCLOUD_KEYSTORE (or drop keystore/open-xcloud.jks in the
 * project) to sign with it; debug builds may still use the local debug key.
 */
val sharedKeystore: File? = sequenceOf(
    System.getenv("OPENXCLOUD_KEYSTORE"),
    "${System.getProperty("user.home")}/.android/open-xcloud.jks",
    rootProject.file("keystore/open-xcloud.jks").absolutePath,
)
    .filterNotNull()
    .map { File(it) }
    .firstOrNull { it.isFile }

android {
    namespace = "com.openxcloud"
    compileSdk = 34
    ndkVersion = "28.2.13676358"

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    defaultConfig {
        applicationId = "com.openxcloud"
        minSdk = 30
        targetSdk = 34
        versionCode = 135
        versionName = "0.15.11-beta.4"

        ndk {
            abiFilters += requestedAbis
        }

        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_shared"
                cppFlags += "-std=c++17"
            }
        }
    }

    signingConfigs {
        if (sharedKeystore != null) {
            create("shared") {
                storeFile = sharedKeystore
                storePassword = System.getenv("OPENXCLOUD_STORE_PASSWORD") ?: "openxcloud"
                keyAlias = System.getenv("OPENXCLOUD_KEY_ALIAS") ?: "openxcloud"
                keyPassword = System.getenv("OPENXCLOUD_KEY_PASSWORD") ?: "openxcloud"
            }
        }
    }

    buildTypes {
        debug {
            if (sharedKeystore != null) signingConfig = signingConfigs.getByName("shared")
        }
    release {
        isMinifyEnabled = false
        if (sharedKeystore != null) signingConfig = signingConfigs.getByName("shared")
    }
}

tasks.configureEach {
    if (name.contains("Release", ignoreCase = true)) {
        doFirst {
            check(sharedKeystore != null) {
                "Release APKs must be signed with OPENXCLOUD_KEYSTORE; refusing an unstable debug signature"
            }
        }
    }
}

compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("io.github.webrtc-sdk:android:150.7871.10")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
