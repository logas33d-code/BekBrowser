plugins {
    id("com.android.application")
}

val geckoviewVersion: String = (findProperty("geckoviewVersion") as String?) ?: "+"
val ciVersionCode: Int = (findProperty("versionCode") as String?)?.toIntOrNull() ?: 1

// Ключ подписи берётся из CI (секрет SIGNING_KEYSTORE_B64). Без него релиз подписывается debug-ключом.
val keystorePath: String? = System.getenv("BEK_KEYSTORE")?.takeIf { file(it).exists() }

android {
    namespace = "uz.bek.browser"
    // Свежий GeckoView (162+) требует компилировать против Android API 37.2
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "uz.bek.browser"
        minSdk = 26
        // 34, а не 36: на 36 система перестаёт отдавать приложению кнопку «Назад» как обычную клавишу.
        targetSdk = 34
        versionCode = ciVersionCode
        versionName = "0.1.$ciVersionCode"
    }

    // Отдельный APK под 64- и 32-битные системы: универсальный весил ~350 МБ
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            // Только для проверки на эмуляторе (.github/workflows/vpn-test.yml)
            (findProperty("testAbi") as String?)?.let { include(it) }
            isUniversalApk = false
        }
    }

    // Сжимаем нативные библиотеки Gecko внутри APK (иначе они лежат несжатыми и APK в 2–3 раза больше)
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // libsingbox.so — это исполняемый файл ядра VPN (sing-box), не библиотека: не трогать стрипом
            keepDebugSymbols += "**/libsingbox.so"
            // libusque.so — тоже исполняемый файл: запасной путь VPN через порт 443
            keepDebugSymbols += "**/libusque.so"
        }
    }

    signingConfigs {
        if (keystorePath != null) {
            create("bek") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("BEK_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("BEK_KEY_ALIAS")
                keyPassword = System.getenv("BEK_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (keystorePath != null) {
                signingConfigs.getByName("bek")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation("org.mozilla.geckoview:geckoview:$geckoviewVersion")
    // QR-код для «Ввода с телефона» (только генерация, ~500 КБ)
    implementation("com.google.zxing:core:3.5.3")
    // Только ради типа WindowInsetsCompat в слушателе GeckoView (KeyboardMotion); сама библиотека и так едет с движком
    implementation("androidx.core:core:1.13.1")
}
