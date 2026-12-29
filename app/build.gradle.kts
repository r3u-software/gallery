plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// CI sets these for tagged releases (see .github/workflows/release.yml).
val appVersionName = System.getenv("GALLERY_VERSION_NAME") ?: "0.1.0-dev"
val appVersionCode = System.getenv("GALLERY_VERSION_CODE")?.toIntOrNull() ?: 1

// Signing material comes from the environment only; it is never committed.
val keystorePath = System.getenv("GALLERY_KEYSTORE_PATH")
// Optional: the Drive-backup script address and secret baked into the app so nothing has to be typed in.
// CI passes them from repository secrets; they are never committed.
fun quoted(v: String?) = "\"" + (v ?: "").replace("\\", "\\\\").replace("\"", "\\\"") + "\""

val hasReleaseSigning = !keystorePath.isNullOrBlank() && file(keystorePath).exists()

android {
    // PLACEHOLDER PACKAGE ID: change namespace + applicationId here (and move the
    // source folders). `tools/rename-package.sh com.yourcompany.gallery` does it for you.
    namespace = "com.example.gallery"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.gallery"
        minSdk = 30
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("String", "BACKUP_URL", quoted(System.getenv("GALLERY_BACKUP_URL")))
        buildConfigField("String", "BACKUP_SECRET", quoted(System.getenv("GALLERY_BACKUP_SECRET")))
        buildConfigField("String", "PAIRING_URL", quoted(System.getenv("GALLERY_PAIRING_URL")))
        buildConfigField("String", "PAIRING_SECRET", quoted(System.getenv("GALLERY_PAIRING_SECRET")))
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = System.getenv("GALLERY_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("GALLERY_KEY_ALIAS")
                keyPassword = System.getenv("GALLERY_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // ML Kit's bundled models carry native code for every CPU type (about 10 MB each). Real phones are ARM,
            // so the release APK leaves out the x86 ones (emulators and Chromebooks). Debug builds keep all four.
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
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
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.fragment:fragment:1.8.5")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    implementation("androidx.work:work-runtime:2.9.1")

    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")

    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("com.google.zxing:core:3.5.3")

    // Ask AI photo search: ML Kit's BUNDLED models (shipped inside the APK, nothing is downloaded at run time).
    implementation("com.google.mlkit:image-labeling:17.0.9")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.android.gms:play-services-tasks:18.2.0")

    testImplementation("junit:junit:4.13.2")
}
