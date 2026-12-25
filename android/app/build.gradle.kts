import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.android)
  alias(libs.plugins.compose.compiler)
}

val localProperties =
    Properties().apply {
      val file = rootDir.resolve("local.properties")
      if (file.exists()) file.inputStream().use { load(it) }
    }

android {
  namespace = "io.github.bluebricks7.clairvoyant"
  compileSdk = 36

  defaultConfig {
    applicationId = "io.github.bluebricks7.clairvoyant"
    minSdk = 26
    targetSdk = 36
    versionCode = 7
    versionName = "1.4.0-heyclaude"
    ndk { abiFilters += "arm64-v8a" }
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // Two builds of the same app:
  //  - standard: phone camera only, runs on Android 8+, no Meta SDK
  //  - glasses:  adds Meta Ray-Ban support through Meta's Wearables Device Access Toolkit (Android 12+)
  flavorDimensions += "hardware"
  productFlavors {
    create("standard") {
      dimension = "hardware"
    }
    create("glasses") {
      dimension = "hardware"
      minSdk = 31
      versionNameSuffix = "-glasses"
      // Developer Mode in the Meta AI app accepts "0" for both. For a published app, put the
      // values from the Wearables Developer Center in android/local.properties.
      manifestPlaceholders["mwdat_application_id"] = localProperties.getProperty("mwdat_application_id", "0")
      manifestPlaceholders["mwdat_client_token"] = localProperties.getProperty("mwdat_client_token", "0")
    }
  }

  signingConfigs {
    // A shared debug key so APKs built on different machines (or CI) can update each other.
    getByName("debug") {
      storeFile = rootProject.file("keystore/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    debug {
      signingConfig = signingConfigs.getByName("debug")
    }
    release {
      isMinifyEnabled = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Signed with the debug key so `assembleRelease` works out of the box; use your own key to publish.
      signingConfig = signingConfigs.getByName("debug")
    }
  }

  buildFeatures {
    compose = true
    buildConfig = true
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }

  testOptions { unitTests.isReturnDefaultValues = true }

  lint {
    // Release builds run "lint vital"; report problems without blocking a personal build.
    checkReleaseBuilds = false
    abortOnError = false
  }
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }

dependencies {
  implementation(libs.androidx.activity.compose)
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.process)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.camerax.core)
  implementation(libs.camerax.camera2)
  implementation(libs.camerax.lifecycle)
  implementation(libs.camerax.view)
  implementation(libs.okhttp)
  implementation(libs.mlkit.barcode)
  implementation(libs.vosk.android) // offline "Hey Claude"

  "glassesImplementation"(libs.mwdat.core)
  "glassesImplementation"(libs.mwdat.camera)

  testImplementation(libs.junit)
}
