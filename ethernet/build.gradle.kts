plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.firetvoslight.ethernet"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.firetvoslight.ethernet"
        // Fire OS 7 = Android 9 (API 28). Mirar 28 mantém o comportamento de serviço/boot desse sistema.
        minSdk = 26
        targetSdk = 28
        versionCode = 5
        versionName = "0.4.0"
    }

    // Mesma chave do TV Light (scripts/signing-env.sh). Sem ela, o release fica sem assinatura.
    val releaseStore = providers.environmentVariable("TVLIGHT_KEYSTORE").orNull
    if (releaseStore != null) {
        signingConfigs.create("ownerRelease") {
            storeFile = file(releaseStore)
            storePassword = providers.environmentVariable("TVLIGHT_STORE_PASSWORD").get()
            keyAlias = providers.environmentVariable("TVLIGHT_KEY_ALIAS").get()
            keyPassword = providers.environmentVariable("TVLIGHT_KEY_PASSWORD").get()
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseStore != null) signingConfig = signingConfigs.getByName("ownerRelease")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint {
        abortOnError = true
        // targetSdk 28 é intencional (Fire OS 7); não é app de loja.
        disable += setOf("ExpiredTargetSdkVersion", "OldTargetApi", "MissingLeanbackLauncher")
        // MissingLeanbackLauncher: sem ícone na home de propósito (serviço invisível; status nos Ajustes do TV Light).
        xmlReport = true
        htmlReport = false
    }

    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
