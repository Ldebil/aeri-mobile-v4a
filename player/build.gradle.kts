plugins {
    alias(libs.plugins.android.library)
}

val viperAbi = providers.gradleProperty("aeriAbi").orElse("arm64-v8a").get()
require(viperAbi in setOf("arm64-v8a", "armeabi-v7a")) {
    "aeriAbi must be arm64-v8a or armeabi-v7a"
}

android {
    namespace = "io.github.grapedjuice.ytmrs.player"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
        ndk { abiFilters += viperAbi }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            // The service's test shows its notification, with the module's own icon.
            isIncludeAndroidResources = true
            // Robolectric reaches into these on Java 17 and later.
            all {
                it.jvmArgs(
                    "--add-opens=java.base/java.lang=ALL-UNNAMED",
                    "--add-opens=java.base/java.util=ALL-UNNAMED",
                    "--add-opens=java.base/java.io=ALL-UNNAMED",
                    "--add-opens=java.base/java.net=ALL-UNNAMED",
                    "--add-opens=java.base/java.security=ALL-UNNAMED",
                    "--add-opens=java.base/java.text=ALL-UNNAMED",
                    "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
                )
            }
        }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
}

dependencies {
    api(project(":innertube"))
    api(project(":jam"))
    api(project(":link"))
    api(project(":cast"))
    implementation(project(":solver"))
    api(libs.media3.session)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.okhttp)
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.core)

    // Only raises the version Media3 brings in; see the version catalog.
    constraints {
        api(libs.guava)
    }

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test.junit)
    // The players, sessions and the service run without a phone.
    testImplementation(libs.robolectric)
}
