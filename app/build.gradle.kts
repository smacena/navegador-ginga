plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "br.dev.navegadorginga"
    compileSdk = 36

    defaultConfig {
        applicationId = "br.dev.navegadorginga"
        minSdk = 26
        targetSdk = 36
        versionCode = 6
        versionName = "0.2.3"
        // S22 Ultra e arm64; uma ABI so mantem o APK leve.
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        // Chave debug FIXA do projeto: todo APK (local e CI) sai com a
        // mesma assinatura, para atualizar por cima sem o Android
        // reclamar que e outro app. O keystore fica no repositorio
        // em base64 (app/keystore/debug.keystore.b64); o CI
        // decodifica antes de compilar. ATENCAO: o repositorio e
        // PUBLICO, entao a chave e publica: qualquer pessoa pode
        // assinar um APK que o Android aceita como atualizacao
        // deste app. Decisao do Sandro nao rotacionar por agora;
        // impacto documentado no README. Nao e chave de producao.
        getByName("debug") {
            storeFile = file("keystore/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // APK entregue nao e depuravel e sai com a chave fixa.
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        debug {
            isMinifyEnabled = false
            // Mesmo o assembleDebug do CI nao gera APK depuravel:
            // depuravel expoe dados do perfil via run-as/adb.
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        jniLibs {
            // Biblioteca Rust enxuta, sem empacotar simbolos extras.
            keepDebugSymbols += listOf("**/libginga_core.so")
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }
}

dependencies {
    // Sem AndroidX/Compose de proposito: interface programatica e
    // WebView do sistema. Menos peso, menos superficie.
    testImplementation(libs.junit)
}
