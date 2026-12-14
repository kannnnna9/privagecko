import java.io.File
import java.io.FileInputStream
import java.util.Properties
import org.gradle.api.GradleException

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystoreProperties = Properties()
val keystorePropertiesFile = rootProject.file("keystore.properties")
if (keystorePropertiesFile.isFile) {
    FileInputStream(keystorePropertiesFile).use { keystoreProperties.load(it) }
}

fun resolveSigningValue(envKey: String, vararg propertyKeys: String): String? {
    val envValue = System.getenv(envKey)?.trim()?.takeIf { it.isNotEmpty() }
    if (envValue != null) {
        return envValue
    }
    for (propertyKey in propertyKeys) {
        val propValue = keystoreProperties.getProperty(propertyKey)?.trim()?.takeIf { it.isNotEmpty() }
        if (propValue != null) {
            return propValue
        }
    }
    return null
}

val releaseKeystorePath = resolveSigningValue(
    "PRIVAGECKO_KEYSTORE_PATH",
    "storeFile",
    "PRIVAGECKO_KEYSTORE_PATH"
)
val releaseStorePassword = resolveSigningValue(
    "PRIVAGECKO_STORE_PASSWORD",
    "storePassword",
    "PRIVAGECKO_STORE_PASSWORD"
)
val releaseKeyAlias = resolveSigningValue(
    "PRIVAGECKO_KEY_ALIAS",
    "keyAlias",
    "PRIVAGECKO_KEY_ALIAS"
)
val releaseKeyPassword = resolveSigningValue(
    "PRIVAGECKO_KEY_PASSWORD",
    "keyPassword",
    "PRIVAGECKO_KEY_PASSWORD"
)

val releaseKeystoreFile: File? = releaseKeystorePath?.let { path ->
    val direct = File(path)
    if (direct.isAbsolute) direct else rootProject.file(path)
}

val anySigningInputProvided = listOf(
    releaseKeystorePath,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword
).any { it != null }

val hasValidReleaseSigning = releaseKeystoreFile != null &&
    releaseKeystoreFile.isFile &&
    releaseStorePassword != null &&
    releaseKeyAlias != null &&
    releaseKeyPassword != null

if (anySigningInputProvided && !hasValidReleaseSigning) {
    throw GradleException(
        "Incomplete or invalid release signing configuration. " +
            "Provide PRIVAGECKO_KEYSTORE_PATH, PRIVAGECKO_STORE_PASSWORD, PRIVAGECKO_KEY_ALIAS, " +
            "and PRIVAGECKO_KEY_PASSWORD (or keystore.properties) and verify the keystore file exists."
    )
}

android {
    namespace = "id.privagecko.browser"
    compileSdk = 36

    defaultConfig {
        applicationId = "id.privagecko.browser"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        if (hasValidReleaseSigning) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = false
            if (hasValidReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("org.mozilla.geckoview:geckoview-arm64-v8a:153.0.20260810162159")
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("com.google.android.material:material:1.13.0")
    implementation("androidx.activity:activity-ktx:1.12.4")
    implementation("androidx.constraintlayout:constraintlayout:2.2.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20251224")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}
