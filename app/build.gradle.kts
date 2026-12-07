import java.net.URI
import java.util.Properties
import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

val localEnvFile = rootProject.file(".env")
val geminiApiKeyFromEnv: String =
  (if (localEnvFile.exists()) {
    localEnvFile.readLines()
      .firstOrNull { line -> line.trim().startsWith("GEMINI_API_KEY=") }
      ?.substringAfter("=")
      ?.trim()
      ?.trim('"', '\'')
      .orEmpty()
  } else {
    ""
  }).ifBlank { System.getenv("GEMINI_API_KEY").orEmpty().trim().trim('"', '\'') }
val escapedGeminiApiKey: String = geminiApiKeyFromEnv.replace("\\", "\\\\").replace("\"", "\\\"")

// Personal build values (own package name, own bank redirect address) live in the untracked local.properties:
//   fintrack.applicationId=…        (default: io.github.thepluffy.fintrack)
//   fintrack.bankRedirectUrl=https://…/bank
val localProperties = Properties().apply {
  val file = rootProject.file("local.properties")
  if (file.exists()) file.inputStream().use { load(it) }
}
fun localProperty(key: String): String? = localProperties.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() }
val fintrackApplicationId: String = localProperty("fintrack.applicationId") ?: "io.github.thepluffy.fintrack"
val bankRedirectUrl: String = localProperty("fintrack.bankRedirectUrl") ?: "https://thepluffy.github.io/fintrack-app/bank"
val bankRedirectUri: URI = URI(bankRedirectUrl)
require(bankRedirectUri.scheme == "https" && !bankRedirectUri.host.isNullOrBlank() && !bankRedirectUri.path.isNullOrBlank()) {
  "fintrack.bankRedirectUrl must be an https address with a path, e.g. https://example.github.io/fintrack-app/bank"
}

// Static app shortcuts need the literal package name, so shortcuts.xml is generated for the configured id.
abstract class GenerateShortcutsTask : DefaultTask() {
  @get:Input abstract val packageName: Property<String>
  @get:OutputDirectory abstract val outputDir: DirectoryProperty

  @TaskAction
  fun generate() {
    val shortcuts = listOf(
      Triple("quick_add_tx", "QUICK_ADD_TX", "add_tx"),
      Triple("quick_scan_receipt", "QUICK_SCAN_RECEIPT", "scan"),
      Triple("quick_import_csv", "QUICK_IMPORT_CSV", "csv")
    ).joinToString("\n") { (id, action, label) ->
      """    <shortcut
        android:enabled="true"
        android:icon="@drawable/ic_compass_logo"
        android:shortcutId="$id"
        android:shortcutLongLabel="@string/shortcut_${label}_long"
        android:shortcutShortLabel="@string/shortcut_${label}_short">
        <intent
            android:action="com.example.action.$action"
            android:targetClass="com.example.MainActivity"
            android:targetPackage="${packageName.get()}" />
    </shortcut>"""
    }
    val file = outputDir.get().file("xml/shortcuts.xml").asFile
    file.parentFile.mkdirs()
    file.writeText(
      "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
        "<shortcuts xmlns:android=\"http://schemas.android.com/apk/res/android\">\n$shortcuts\n</shortcuts>\n"
    )
  }
}

val generateShortcuts = tasks.register<GenerateShortcutsTask>("generateShortcuts") {
  packageName.set(fintrackApplicationId)
}

android {
  namespace = "com.example"
  compileSdk { version = release(37) { minorApiLevel = 2 } }

  defaultConfig {
    applicationId = fintrackApplicationId
    minSdk = 24
    targetSdk = 37
    versionCode = 2
    versionName = "1.1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    // Return address after the consent at the bank; must be registered in the Enable Banking Control Panel
    manifestPlaceholders["bankRedirectHost"] = bankRedirectUri.host
    manifestPlaceholders["bankRedirectPath"] = bankRedirectUri.path
    buildConfigField("String", "BANK_REDIRECT_URL", "\"$bankRedirectUrl\"")
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Never embed a local .env Gemini API key into a distributable release APK
      buildConfigField("String", "GEMINI_API_KEY", "\"\"")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      buildConfigField("String", "GEMINI_API_KEY", "\"$escapedGeminiApiKey\"")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
  ignoreList.add("GEMINI_API_KEY")
}

// google-services.json is optional and untracked: Firebase is only used for AI Studio preview sessions,
// regular builds use the user's own Gemini API key.
googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

androidComponents {
  onVariants { variant ->
    variant.sources.res?.addGeneratedSourceDirectory(generateShortcuts, GenerateShortcutsTask::outputDir)
  }
}

// Export the Room schema (app/schemas/<version>.json) so every DB version is versioned in the repo
// and future migrations can be written and tested against it.
ksp { arg("room.schemaLocation", "$projectDir/schemas") }

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  // implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  // implementation(libs.coil.compose)
  // implementation(libs.converter.moshi)
  implementation(libs.firebase.ai)
  // Uncomment to use Firestore:
  // implementation(libs.firebase.firestore)

  // Uncomment ALL FOUR of the following dependencies together to use Firebase Auth and Google
  // Sign-In via Credential Manager:
  // implementation(libs.firebase.auth)
  // implementation(libs.androidx.credentials)
  // implementation(libs.androidx.credentials.play.services)
  // implementation(libs.googleid)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  // implementation(libs.logging.interceptor)
  // implementation(libs.moshi.kotlin)
  // implementation(libs.okhttp)
  // implementation(libs.play.services.location)
  // implementation(libs.retrofit)
  testImplementation(libs.androidx.core)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  // App Check is only used by AI Studio preview sessions of debug builds (see src/debug/.../AppCheckHelper.kt)
  debugImplementation(libs.firebase.appcheck.debug)
  "ksp"(libs.androidx.room.compiler)
  // "ksp"(libs.moshi.kotlin.codegen)
}
