import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Releases are signed with a key that is not in this repository. Without it, builds use the
// usual debug key, and cannot update an installed release.
val signing = file(System.getenv("POCKETBOLT_SIGNING") ?: "${System.getProperty("user.home")}/.android/pocketbolt-release.properties")
    .takeIf { it.exists() }?.let { f -> Properties().apply { f.inputStream().use(::load) } }

val version = providers.gradleProperty("appVersion").orNull ?: "0.7.1"

android {
    namespace = "app.pocketbolt"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.pocketbolt"
        minSdk = 30
        targetSdk = 35
        versionCode = version.split('.').fold(0) { n, part -> n * 100 + part.toInt() }
        versionName = version
        buildConfigField("String", "REPO", "\"skulitom/Pocketbolt\"")
    }

    if (signing != null) signingConfigs.create("ours") {
        storeFile = file(signing.getProperty("storeFile"))
        storePassword = signing.getProperty("storePassword")
        keyAlias = signing.getProperty("keyAlias")
        keyPassword = signing.getProperty("storePassword")
    }
    val key = signingConfigs.findByName("ours") ?: signingConfigs.getByName("debug")

    buildTypes {
        debug {
            // x86_64 only so that it runs on an emulator.
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
            signingConfig = key
        }
        release {
            // -Pabi=x86_64: to look at the shrunk build on an emulator.
            ndk { abiFilters += providers.gradleProperty("abi").orNull ?: "arm64-v8a" }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = key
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

    packaging {
        // proot and its loader are executables dressed as lib*.so: they must be
        // unpacked to nativeLibraryDir, the one place an app may exec from.
        jniLibs.useLegacyPackaging = true
        jniLibs.keepDebugSymbols += "**/*.so"
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.03.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.12.0")
    testImplementation("junit:junit:4.13.2")
}

tasks.withType<Test>().configureEach {
    providers.gradleProperty("ubuntuTar").orNull?.let { systemProperty("ubuntuTar", it) }
}
