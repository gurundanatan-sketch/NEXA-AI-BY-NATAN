plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.natan.nexa"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.natan.nexa"
        minSdk = 26          // Android 8.0
        targetSdk = 35
        // Nomor versi naik otomatis di setiap build GitHub Actions →
        // APK baru selalu bisa menimpa versi lama (dengan tanda tangan yang sama).
        val run = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0
        versionCode = 100 + run
        versionName = "9.0.$run"
        // HP Android (ARM) saja → ukuran APK lebih kecil (ONNX Runtime, TFLite, ML Kit membawa pustaka native)
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }

        // Alamat server NEXA dari GitHub Secrets (tools/setup_server.sh).
        fun secret(name: String) = "\"" + (System.getenv(name) ?: "").trim()
            .replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        // Hanya alamat server & token aplikasi yang masuk APK — kunci API tetap di server.
        buildConfigField("String", "SERVER_URL", secret("NEXA_SERVER_URL"))
        buildConfigField("String", "APP_TOKEN", secret("NEXA_APP_TOKEN"))
        // Rahasia kode Premium (Premium sementara dinonaktifkan — lihat Premium.kt)
        // APK diterbitkan publik (pembaruan otomatis) → rahasia Premium TIDAK ditanam di aplikasi.
        buildConfigField("String", "PREMIUM_SECRET", "\"\"")
        // Firebase (login email/Google, kunci TikTok & katalog sound effect) — diisi tools/setup_firebase.sh
        buildConfigField("String", "FB_API_KEY", secret("NEXA_FB_API_KEY"))
        buildConfigField("String", "FB_PROJECT_ID", secret("NEXA_FB_PROJECT_ID"))
        buildConfigField("String", "FB_WEB_CLIENT_ID", secret("NEXA_FB_WEB_CLIENT_ID"))
        // Kunci Gemini TIDAK ditanam: setiap pengguna memakai kunci Gemini miliknya sendiri.
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        // Kunci rilis opsional dari GitHub Secrets (lihat .github/workflows/build-apk.yml)
        create("release") {
            val ks = System.getenv("NEXA_KEYSTORE_FILE")
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storePassword = System.getenv("NEXA_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("NEXA_KEY_ALIAS")
                keyPassword = System.getenv("NEXA_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Tanda tangan pribadi dari GitHub Secrets. Tanpa itu dipakai kunci debug
            // (APK tidak bisa menimpa versi bertanda tangan pribadi).
            val ks = System.getenv("NEXA_KEYSTORE_FILE")
            signingConfig = if (ks != null && file(ks).exists()) signingConfigs.getByName("release")
            else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    androidResources {
        noCompress += listOf("tflite", "onnx")   // model dibaca langsung dari assets
    }
    packaging {
        jniLibs { pickFirsts += "**/libtensorflowlite_jni.so" }
        resources { excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*") }
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")   // WebSocket: Gemini Live & TikTok
    // Login Google (Credential Manager) → Firebase Auth
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    // Pustaka pribadi: membaca teks PDF milik pengguna di HP
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // Sutradara AI: deteksi wajah di HP (offline, tanpa kuota)
    implementation("com.google.mlkit:face-detection:16.1.7")
    // Pendengar kata panggilan "Halo Nona" di HP (openWakeWord: melspectrogram + speech embedding)
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
    // Mesin utama pendengar: ONNX Runtime — model fitur yang SAMA dengan pelatihan di GitHub
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
}
