import java.util.Properties

// Release signing: local.properties (storeFile, storePassword, keyAlias, keyPassword) or, in CI, the same
// names as WARPVAULT_* env vars. Without either, release builds are left unsigned.
val signing = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.reader()?.use(::load) }
fun signingValue(key: String): String? = signing.getProperty(key) ?: System.getenv("WARPVAULT_" + key.uppercase())

// The repository's VERSION file (the release tag is v<VERSION>). versionCode is derived (2.1.0 -> 20100).
val (major, minor, patch) = rootProject.file("../../VERSION").readText().trim().split(".").map { it.toInt() }

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.aboutlibraries) // generates R.raw.aboutlibraries (open-source licenses) during the build
}

android {
  namespace = "info.warplabs.warpvault"
  compileSdk { version = release(37) { minorApiLevel = 2 } }
  defaultConfig {
    applicationId = "com.biohazard786.warpvault" // namespace stays info.warplabs.warpvault: it only names the Kotlin packages
    minSdk = 29
    targetSdk = 37
    versionCode = major * 10_000 + minor * 100 + patch
    versionName = "$major.$minor.$patch"
  }

  val releaseSigning = signingValue("storeFile")?.let { path ->
    signingConfigs.create("release") {
      storeFile = file(path) // relative to app/, so ../keystore.jks is apps/android/keystore.jks
      storePassword = signingValue("storePassword")
      keyAlias = signingValue("keyAlias")
      keyPassword = signingValue("keyPassword")
    }
  }

  buildTypes {
    release {
      signingConfig = releaseSigning
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
    resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
  }
}

kotlin {
  jvmToolchain(21)
}

dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.fragment)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.qrose)
  implementation(libs.aboutlibraries.compose.m3)
  implementation(libs.play.services.code.scanner)

  testImplementation(libs.kotlin.test)
  testImplementation(libs.json)
}
