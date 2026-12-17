plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.detekt)
}

// A chave de assinatura vem dos "secrets" do GitHub (nunca do repositório).
// Sem ela (forks, pull requests), o APK sai assinado com a chave de debug.
val signingStoreFile: String? = System.getenv("SIGNING_STORE_FILE")

android {
    namespace = "io.github.jonjonesbr.jangada"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.jonjonesbr.jangada"
        minSdk = 26
        // 28 de propósito, a mesma escolha do Termux: permite executar os programas
        // do ambiente Linux (Etapa 2) a partir da pasta do app. Ver README.
        targetSdk = 28
        versionCode = 172
        versionName = "1.52.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        testProguardFiles("proguard-testapk.pro")
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    signingConfigs {
        create("release") {
            if (signingStoreFile != null) {
                storeFile = file(signingStoreFile)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // R8 remove código e recursos não usados (APK menor). Não ofusca: o repositório é
            // público e o last_crash.txt precisa continuar legível (ver proguard-rules.pro).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (signingStoreFile != null) "release" else "debug")
        }
        // Igual ao release (mesmo R8, mesmo corte de recursos), mas assinado com a chave de debug e com
        // regras extras que mantêm só o que os testes do emulador chamam direto. Serve para rodar a suíte
        // do emulador no APK minificado (ui-tests.yml, variante "minificado"). Não é publicado.
        create("minified") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            proguardFiles("proguard-androidtest.pro")
        }
        // Versão paralela para testes no aparelho sem conflitar com o Jangada oficial instalado.
        create("dev") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev"
            matchingFallbacks += "debug"
        }
    }

    // Com -PtestarMinificado os testes do emulador rodam contra o build type "minified".
    if (project.hasProperty("testarMinificado")) testBuildType = "minified"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    testOptions {
        // Testes rodam na JVM do CI; chamadas ao Android (Log etc.) devolvem o padrão.
        unitTests.isReturnDefaultValues = true
    }
    lint {
        abortOnError = true
        checkReleaseBuilds = false
        disable += "ExpiredTargetSdkVersion"
    }
}

dependencies {
    implementation(project(":terminal-view"))
    implementation(project(":terminal-emulator"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.ktx)

    testImplementation(libs.junit)
    // O org.json do Android não funciona fora do celular; nos testes, usa a biblioteca original.
    testImplementation(libs.json)

    // Testes de interface (app/src/androidTest), rodados no emulador do CI (ver .github/workflows/ui-tests.yml).
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.core.ktx)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestImplementation(libs.androidx.test.espresso.intents)
}

// Mostra no log do CI o motivo de cada teste que falhar.
tasks.withType<Test>().configureEach {
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

detekt {
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
    buildUponDefaultConfig = false
    allRules = false
    parallel = true
}

tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
    reports {
        html.required.set(true)
        xml.required.set(false)
        txt.required.set(false)
        sarif.required.set(false)
    }
}
