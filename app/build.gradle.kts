import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Release signing config, read from a GITIGNORED keystore.properties (never committed). When it is absent the
// release build falls back to the debug key so local builds/publishes keep working — but a build for DISTRIBUTION
// MUST have keystore.properties present, else anyone can re-sign a trojanized APK with the public debug key.
// Create the keystore + keystore.properties (see keystore.properties.example) before shipping to users.
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply { if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) } }
val hasReleaseKeystore = keystorePropsFile.exists()

android {
    namespace = "com.pycher"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.pycher"
        minSdk = 26
        targetSdk = 35
        versionCode = 118
        versionName = "0.1.117"
        vectorDrawables { useSupportLibrary = true }
        // Build timestamp for the About screen (e.g. "7/2/26 2:14 AM"), stamped at configure time.
        buildConfigField("String", "BUILD_TIME", "\"${SimpleDateFormat("M/d/yy h:mm a", Locale.US).format(Date())}\"")
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Use the real release key when keystore.properties is present; else fall back to the (public) debug
            // key so local builds still work — NEVER distribute a debug-signed build (see keystore.properties.example).
            signingConfig = if (hasReleaseKeystore) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        // Generates BuildConfig (VERSION_NAME) shown on the Settings → About card.
        buildConfig = true
    }

    // web3j + BouncyCastle ship duplicate META-INF entries that fail the resource merge otherwise.
    packaging {
        resources {
            excludes += setOf(
                "META-INF/DISCLAIMER",
                "META-INF/INDEX.LIST",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            )
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    // OkHttp — used directly by PriceService (CoinGecko), OpenSeaService, updater, and RPC clients.
    // No Retrofit: the wallet talks to plain public JSON endpoints, not a typed backend.
    implementation(libs.okhttp)
    implementation(libs.okhttp.dnsoverhttps)
    // Image loading: Coil renders remote collection/token art in Compose, with a graceful fallback.
    implementation(libs.coil.compose)

    // Ethereum wallet: web3j (Android build) — BIP-39/44 key generation, EIP-155 transaction signing,
    // and JSON-RPC over HTTP. All signing is local; private keys never leave the device. jnr (unix-
    // socket IPC transport) is excluded — we only use HttpService, and its native lib breaks on Android.
    implementation(libs.web3j.core) {
        exclude(group = "com.github.jnr")
    }

    // QR code generation for the wallet Receive screen (offline, no transitive deps).
    implementation(libs.zxing.core)

    // Fingerprint / device-credential gate for key export + Send (pulls androidx.fragment, so MainActivity
    // extends FragmentActivity). App-level gate only — NOT bound to the Keystore key, so a biometric re-enroll
    // can never orphan the encrypted seed.
    implementation(libs.androidx.biometric)

    // Installs the baseline profiles bundled in the Compose/library AARs on first run, so hot paths
    // (scroll, layout) start AOT-compiled instead of interpreted — smoother first-scroll.
    implementation("androidx.profileinstaller:profileinstaller:1.3.1")

    debugImplementation(libs.androidx.ui.tooling)

    // JVM unit tests for the money-critical mint logic (pure functions — no device needed).
    testImplementation(libs.junit)
}
