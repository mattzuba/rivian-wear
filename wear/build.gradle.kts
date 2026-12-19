import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Release signing. The key and its passwords never enter the repository: keystore.properties,
// which git ignores, says where the key is (keystore.properties.example shows the four lines).
// Without that file a release build still works and comes out unsigned.
val keystoreProperties: Properties? = rootProject.file("keystore.properties").takeIf { it.isFile }?.let { file ->
    Properties().apply { file.inputStream().use { load(it) } }
}

// Names the missing line, never a value.
fun Properties.required(name: String): String =
    getProperty(name)?.trim()?.takeIf { it.isNotEmpty() } ?: error("keystore.properties has no value for '$name'")

// The version is the release tag: the release workflow passes -PrivianVersion=1.2.3 for the
// tag v1.2.3, and nothing in this file is raised by hand. The version code is worked out
// from the same three numbers (1.2.3 gives 10203), so a later release always installs over
// an earlier one. That is why minor and patch stop at 99. Without the property this is a
// development build: code 1, which Android will not install over a published release.
val releaseVersion: String? = providers.gradleProperty("rivianVersion").orNull?.trim()?.takeIf { it.isNotEmpty() }
val releaseVersionCode: Int? = releaseVersion?.let { text ->
    val numbers = Regex("""(0|[1-9]\d{0,3})\.(0|[1-9]\d?)\.(0|[1-9]\d?)""").matchEntire(text)
        ?: error("rivianVersion must be three numbers such as 1.2.3, minor and patch at most 99. Got '$text'.")
    val (major, minor, patch) = numbers.destructured.toList().map(String::toInt)
    (major * 10_000 + minor * 100 + patch).also { check(it > 0) { "rivianVersion must be above 0.0.0." } }
}

android {
    namespace = "dev.zuba.rivian"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "dev.zuba.rivian"
        minSdk = 33
        targetSdk = 37
        versionCode = releaseVersionCode ?: 1
        versionName = releaseVersion ?: "0.0.0-dev"
        // Used only by the on-device Keystore check (docs/development.md). Never run it with `connected…` tasks.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // "demo" never touches the network: its manifest has no INTERNET permission.
    // "live" talks to the user's own Home Assistant and to nothing else.
    flavorDimensions += "backend"
    productFlavors {
        create("demo") {
            dimension = "backend"
            applicationIdSuffix = ".demo"
            versionNameSuffix = "-demo"
        }
        create("live") {
            dimension = "backend"
            // Public app metadata, not a server setting. By the owner's decision the default is
            // this app's own Wear OS callback address, which Home Assistant accepts without any
            // hosted page. -PrivianOauthClientId=<url> overrides it.
            val clientId = providers.gradleProperty("rivianOauthClientId").orNull?.trim()?.takeIf { it.isNotEmpty() }
                ?: "https://wear.googleapis.com/3p_auth/dev.zuba.rivian"
            buildConfigField("String", "OAUTH_CLIENT_ID", "\"$clientId\"")
            // Whether this build can send vehicle commands at all. Off unless the builder asks
            // for it with -PrivianCommands=true. Even then each watch has its own switch, off
            // by default, and Home Assistant must allow each action.
            val commands = providers.gradleProperty("rivianCommands").orNull?.trim() == "true"
            buildConfigField("boolean", "COMMANDS_AVAILABLE", commands.toString())
        }
    }

    signingConfigs {
        keystoreProperties?.let { properties ->
            create("release") {
                // A relative path is taken from the project root, where keystore.properties is.
                storeFile = rootProject.file(properties.required("storeFile"))
                storePassword = properties.required("storePassword")
                keyAlias = properties.required("keyAlias")
                keyPassword = properties.required("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // Null without keystore.properties, which leaves the APK unsigned.
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // The build to put on your own watch. A debug build runs Compose unoptimized, which
        // shows as stuttering lists. This one is built like a release (shrunk, optimized, not
        // debuggable) but signed with this machine's debug key, so it installs over a debug
        // build without losing the sign-in. It is not for publishing: that needs `release`
        // and a real key.
        create("sideload") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            versionNameSuffix = "-sideload"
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

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

// Rendered tile previews from the unit tests land here for layout review.
tasks.withType<Test>().configureEach {
    val previewDir = layout.buildDirectory.dir("outputs/tile-previews")
    outputs.dir(previewDir)
    systemProperty("tilePreviewDir", previewDir.get().asFile.absolutePath)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.wear.compose.material3)
    implementation(libs.wear.compose.foundation)
    implementation(libs.wear.compose.navigation)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.wear.compose.ui.tooling)

    implementation(libs.wear.tiles)
    implementation(libs.wear.protolayout)
    implementation(libs.wear.protolayout.material3)
    implementation(libs.wear.protolayout.expression)
    implementation(libs.wear.tiles.tooling.preview)
    debugImplementation(libs.wear.tiles.tooling)
    debugImplementation(libs.wear.tiles.renderer)

    "liveImplementation"(libs.okhttp)
    "liveImplementation"(libs.androidx.work.runtime)
    "liveImplementation"(libs.wear.phone.interactions)

    "testLiveImplementation"(libs.okhttp.mockwebserver)
    "testLiveImplementation"(libs.okhttp.tls)
    "testLiveImplementation"(libs.androidx.work.testing)

    "androidTestLiveImplementation"(libs.androidx.test.runner)
    "androidTestLiveImplementation"(libs.junit)

    // Android's org.json is only a stub on the plain JVM; this is the real one for unit tests.
    testImplementation(libs.org.json)
    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.turbine)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.wear.tiles.testing)
    testImplementation(libs.wear.tiles.renderer)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
}
