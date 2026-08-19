import org.jetbrains.kotlin.gradle.dsl.JvmTarget

val versionProps: Map<String, String> = file("../version.properties").readLines()
    .filter { it.contains("=") && !it.trimStart().startsWith("#") }
    .associate { it.substringBefore("=").trim() to it.substringAfter("=").trim() }

val fallbackVersionCode = versionProps.getValue("VERSION_CODE").toInt()
val appVersionName = versionProps.getValue("VERSION_NAME")

// Per-build versionCode allocation.
//
// Reading the allocated code is not optional for K4y Code: every build of this app is
// distributed through Firebase App Distribution, and FAD rejects an upload whose versionCode
// collides with one it already holds. Worse, a build that falls back to the committed
// VERSION_CODE=1 uploads fine but will not INSTALL over an earlier, higher-coded build
// already on the device - Android refuses the downgrade, and the only way out is an
// uninstall, which destroys both accounts' logins.
//
// claude-cloud-bootstrap has TWO dispatchers and they hand the allocation over differently,
// so both forms must be honored (measured 2026-08-17: the app read only the file, the
// dispatcher that day sent only the property, and the APK shipped versionCode 1 over an
// installed 5):
//
//   - scripts/cloud_android_build.py writes apps/<app>/version-code.txt into the extracted
//     workspace, AFTER the source tarball is unpacked, so the file is never part of the
//     content-addressed source and never exists in a local/IDE checkout.
//   - scripts/gcp_ephemeral_build.py passes -PprojectVersionCode=<n> instead.
//
// The property wins when both are present; they are the same allocation either way.
// Fallback is the committed version.properties value, which is what a local build gets.
val allocatedVersionCodeFile = file("../version-code.txt")
val allocatedVersionCode: Int? =
    (providers.gradleProperty("projectVersionCode").orNull?.trim()?.toIntOrNull())
        ?: allocatedVersionCodeFile.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()
val appVersionCode: Int = allocatedVersionCode ?: fallbackVersionCode

// The same dispatcher injects COMMIT_SHA / COMMIT_SHA_SHORT into the build container so a
// build artifact can name the commit it came from without a .git dir (the container gets
// git-archive'd source only). "local" is the honest answer when neither is set.
val commitShaShort: String =
    System.getenv("COMMIT_SHA_SHORT")?.takeIf { it.isNotBlank() }
        ?: System.getenv("COMMIT_SHA")?.takeIf { it.isNotBlank() }?.take(12)
        ?: "local"

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "com.k4y.code"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.k4y.code"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Signing key resolution.
    //
    // Both variants sign with the SAME key, deliberately: an update that changes the signature
    // fails with INSTALL_FAILED_UPDATE_INCOMPATIBLE, and the only way out of that is an
    // uninstall - which deletes every account's WebView profile, i.e. every claude.ai login.
    // Debug and release signing identically is what makes `adb install -r` work in both
    // directions.
    //
    // The key itself is resolved at configuration time and is OPTIONAL. The published source
    // tree carries no keystore, because a committed private key with a known password lets
    // anyone build an artifact that installs over this app on someone's device. So:
    //
    //   - keystore present  -> use it (this is how the distributed builds are signed, and the
    //                          signature of an official release stays stable across versions)
    //   - keystore absent   -> fall back to AGP's auto-generated debug key, so a fresh clone
    //                          builds and runs with no setup at all
    //
    // A locally built APK therefore does NOT install over an official release, and vice versa.
    // That is the intended trade and it is documented in the README.
    //
    // Override the location with -Pk4yCodeKeystore=/path/to/keystore (plus the matching
    // -Pk4yCodeKeystorePassword / -Pk4yCodeKeyAlias / -Pk4yCodeKeyPassword) to sign a build
    // with a key kept outside the tree.
    val keystoreFile = (providers.gradleProperty("k4yCodeKeystore").orNull?.let { file(it) }
        ?: file("../debug.keystore"))
        .takeIf { it.isFile }
    val keystorePassword = providers.gradleProperty("k4yCodeKeystorePassword").orNull ?: "android"
    val keystoreAlias = providers.gradleProperty("k4yCodeKeyAlias").orNull ?: "androiddebugkey"
    val keystoreKeyPassword = providers.gradleProperty("k4yCodeKeyPassword").orNull ?: "android"

    signingConfigs {
        if (keystoreFile != null) {
            getByName("debug") {
                storeFile = keystoreFile
                storePassword = keystorePassword
                keyAlias = keystoreAlias
                keyPassword = keystoreKeyPassword
            }
            create("release") {
                storeFile = keystoreFile
                storePassword = keystorePassword
                keyAlias = keystoreAlias
                keyPassword = keystoreKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            if (keystoreFile != null) {
                signingConfig = signingConfigs.getByName("debug")
            }
            versionNameSuffix = "-debug+$commitShaShort"
        }
        release {
            // Deliberately NOT minified. This is a small tool with no size pressure, and AGP
            // 8.9.1's R8 has a documented lambda-merging bug that produced launch-crashing
            // release artifacts elsewhere in this portfolio. Turning R8 off removes that
            // entire failure class rather than only its aggressive half.
            isMinifyEnabled = false
            isShrinkResources = false
            // With no keystore this falls through to the debug signing config AGP creates from
            // ~/.android/debug.keystore, which is what makes `assembleRelease` work on a fresh
            // clone. An unsigned release APK would not install at all.
            signingConfig =
                if (keystoreFile != null) {
                    signingConfigs.getByName("release")
                } else {
                    signingConfigs.getByName("debug")
                }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
        warningsAsErrors = false
        disable += setOf(
            "ObsoleteLintCustomCheck",
            "GradleDependency",
            "NewerVersionAvailable",
        )
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)

    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.core.ktx)

    // The two libraries this app exists for: Profile / document-start-script / save-state
    // come from androidx.webkit, and Custom Tabs (for every off-claude.ai link) from
    // androidx.browser.
    implementation(libs.webkit)
    implementation(libs.browser)

    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)

    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.webkit)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// Unit-test fork tuning. Inlined rather than applied from the monorepo's shared
// gradle/k4y-test-config.gradle.kts, because this project has to build standalone from its
// own published repo, where no such parent directory exists.
//
// Forked test JVMs do NOT inherit org.gradle.jvmargs (that is the daemon's heap). Half the
// cores, not all of them: the build machine also runs the Gradle daemon and the Kotlin compile
// daemon. Floor of 1 keeps a single-core machine working. Override for a bisect or a
// memory-constrained host with -Pk4yTestMaxParallelForks=1.
tasks.withType<Test> {
    maxParallelForks = (project.findProperty("k4yTestMaxParallelForks") as String?)?.toInt()
        ?: (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
    maxHeapSize = "1g"
}
