plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// Every build has its own number, as in Sheaf: how many commits led to it. Android then refuses to put an older
// build over a newer one, whose Room database it could not open. Null outside a git checkout (a source zip);
// a shallow clone would count only what it has, so CI checks out the full history.
val commitCount: Int? =
    if (!rootProject.file(".git").exists()) null
    else runCatching {
        providers.exec { commandLine("git", "-C", rootDir.path, "rev-list", "--count", "HEAD") }.standardOutput.asText.get().trim().toInt()
    }.getOrNull()

android {
    namespace = "dev.chenwuyi.leaf"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.chenwuyi.leaf"
        minSdk = 26
        targetSdk = 36
        versionCode = commitCount ?: 1
        versionName = if (commitCount == null) "0.1.0" else "0.1.0 ($commitCount)"
        // The commit the APK was built from, shown in 设置 › 关于 so a bug report can name the exact build.
        buildConfigField("String", "GIT_HASH", "\"${gitHash()}\"")
    }

    buildTypes {
        release {
            // R8, as in Sheaf: a quarter of the size. The rules the libraries ship cover them, proguard-rules.pro the
            // little they leave out.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Self-use for now: release builds carry the debug key so CI can hand out an installable APK.
            signingConfig = signingConfigs.getByName("debug")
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
        unitTests.isIncludeAndroidResources = true
    }
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

// The Android system the unit tests run on (sdk = [35]). Robolectric would download it from Maven while the tests
// run, and one bad answer there failed 26 test classes in CI. Gradle gets it before they start instead, like
// every other dependency, and keeps it in the cache CI already restores.
// The version belongs to the Robolectric release (DefaultSdkProvider) and changes with it.
val robolectricAndroid: Configuration by configurations.creating

tasks.withType<Test>().configureEach {
    jvmArgumentProviders += RobolectricOffline(robolectricAndroid)
}

class RobolectricOffline(@get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) val jar: FileCollection) : CommandLineArgumentProvider {
    override fun asArguments() = listOf("-Drobolectric.offline=true", "-Drobolectric.dependency.dir=${jar.singleFile.parent}")
}

dependencies {
    robolectricAndroid(libs.robolectric.android) { isTransitive = false }
    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.foundation)
    implementation(libs.compose.animation)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    implementation(libs.material3.expressive)
    implementation(libs.graphics.shapes)

    implementation(libs.core.ktx)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.okhttp)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.work.runtime)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.okhttp.mockwebserver)
    // Finds popup windows (menus) the way the probe cannot.
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.work.testing)
}

fun gitHash(): String =
    runCatching {
        providers.exec { commandLine("git", "rev-parse", "--short", "HEAD") }.standardOutput.asText.get().trim()
    }.getOrDefault("").ifEmpty { "unknown" }
