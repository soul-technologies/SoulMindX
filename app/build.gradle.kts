plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// The wireless debugging pairing is JNI. AGP resolves a pinned NDK only from
// <sdk>/ndk/<version>, so a machine without that exact version configures without
// native code instead of failing; every published build installs it first.
val pinnedNdk = "27.2.12479018"
val hasNdk: Boolean = run {
    val sdk = System.getenv("ANDROID_HOME")?.takeIf { it.isNotBlank() }?.let { File(it) }
        ?: rootProject.file("local.properties").takeIf { it.exists() }
            ?.readLines()?.firstOrNull { it.trim().startsWith("sdk.dir=") }
            ?.substringAfter("=")?.trim()?.let { File(it) }
        ?: return@run false
    sdk.resolve("ndk/$pinnedNdk").isDirectory
}

android {
    namespace = "com.soultechnologies.soulmindx"
    compileSdk = 36
    if (hasNdk) {
        ndkVersion = pinnedNdk
    } else {
        logger.warn("app: NDK $pinnedNdk not found, configuring without the wireless pairing library")
    }

    defaultConfig {
        applicationId = "com.aistudio.soulmindx.krvztp"
        minSdk = 26
        targetSdk = 36
        versionCode = 16
        versionName = "1.3.12"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        if (hasNdk) {
            ndk {
                // Every ABI BoringSSL is packaged for; the pairing client reports
                // itself unavailable on any ABI that ships without it. A release build
                // ships the two phone ABIs only: x86_64 exists for the emulator that
                // runs the proofs, and compiling the engine for it triples the native
                // work in a build nobody installs on a phone.
                val forDebug = gradle.startParameter.taskNames.any { it.contains("Debug", ignoreCase = true) }
                // A build can narrow the ABIs with -PsmxAbis=arm64-v8a, which is how a lean
                // single-ABI build for a phone that refuses the fat one is produced. With no
                // property the ABIs are exactly what they always were.
                val requested = (project.findProperty("smxAbis") as String?)
                    ?.split(",")
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                abiFilters += when {
                    !requested.isNullOrEmpty() -> requested
                    forDebug -> listOf("arm64-v8a", "armeabi-v7a", "x86_64")
                    else -> listOf("arm64-v8a", "armeabi-v7a")
                }
            }
        }
    }

    if (hasNdk) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.22.1"
            }
        }
    }

    signingConfigs {
        create("debugConfig") {
            storeFile = file("${rootDir}/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debugConfig")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            signingConfig = signingConfigs.getByName("debugConfig")
            isDebuggable = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
        // BoringSSL ships as a prefab package for the pairing crypto.
        prefab = true
    }

    packaging {
        // -PsmxLegacyPackaging=true makes the installer extract the native libraries instead of
        // loading them straight from the APK, for a phone whose installer refuses the latter.
        jniLibs {
            useLegacyPackaging = (project.findProperty("smxLegacyPackaging") as String?)?.toBoolean() ?: false
        }
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/LICENSE.md",
                "META-INF/NOTICE.md",
                "META-INF/*.version",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            )
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.security.crypto)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.webkit)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.jsch)
    implementation("org.bouncycastle:bcprov-jdk18on:1.85")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.85")
    implementation("org.conscrypt:conscrypt-android:2.8.0")
    implementation("io.github.vvb2060.ndk:boringssl:20250114")
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
