// The coverage rules: one copy, built for the Android app (JVM) and as JavaScript for the
// Drive Test Viewer. See docs/adr/0005-one-copy-of-the-coverage-rules.md.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

kotlin {
    jvm {
        compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
    }
    js {
        nodejs()
        binaries.library()
        // One self-contained script (see gradle.properties: whole-program), loadable by a plain
        // <script> tag in DriveViewer.html as well as by Node.js.
        compilerOptions { moduleKind.set(org.jetbrains.kotlin.gradle.dsl.JsModuleKind.MODULE_UMD) }
    }
    sourceSets {
        commonMain.dependencies {
            api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

// RUN_DIR / RULES_OUT reach the JavaScript tests too (see CrossCheck).
tasks.withType<org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest>().configureEach {
    listOf("RUN_DIR", "RULES_OUT").forEach { k -> System.getenv(k)?.let { environment(k, it) } }
}

// Use the Node.js already installed on the machine (see the root build file).
plugins.withType<org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsPlugin> {
    the<org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec>().download.set(false)
}
