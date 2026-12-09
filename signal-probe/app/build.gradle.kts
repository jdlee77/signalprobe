plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "gov.oregon.odem.signalprobe"
    compileSdk = 37      // Android 17 SDK: carrier-satellite listener

    defaultConfig {
        applicationId = "gov.oregon.odem.signalprobe"
        minSdk = 31          // Android 12; TelephonyCallback needs 31
        targetSdk = 36
        versionCode = 19
        versionName = "0.14.1"
    }

    // h3-java ships its Android native libraries inside the jar, where Android can't load them.
    // We copy them into the APK's native-library folders (see extractH3Natives below) and drop the
    // desktop copies the jar also carries.
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("h3jni"))
    packaging {
        resources.excludes += listOf("darwin-*/**", "windows-*/**", "linux-*/**", "android-*/**")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    // Uber H3 hexagons. Bundles native libraries for android-arm and android-arm64.
    // The probe checks whether they load on real phones.
    implementation("com.uber:h3:4.5.1")
    // The coverage rules, shared with the Drive Test Viewer (docs/adr/0005).
    implementation(project(":rules"))
    // Google's QR code scanner (Google Play services): draws its own camera screen, so the app
    // needs no camera permission. Used to set up TAK from a QR code.
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
}

val h3Native: Configuration by configurations.creating { isTransitive = false }
dependencies { h3Native("com.uber:h3:4.5.1") }

val extractH3Natives by tasks.registering(Copy::class) {
    from(zipTree(h3Native.singleFile)) {
        include("android-arm64/libh3-java.so", "android-arm/libh3-java.so")
        eachFile {
            path = when {
                path.startsWith("android-arm64/") -> "arm64-v8a/$name"
                else -> "armeabi-v7a/$name"
            }
        }
        includeEmptyDirs = false
    }
    into(layout.buildDirectory.dir("h3jni"))
}
tasks.named("preBuild") { dependsOn(extractH3Natives) }

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517") // real org.json for tests (Android's is a stub off-device)
}
