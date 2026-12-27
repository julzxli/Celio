import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Firma propia si existe `keystore.properties`; si no, la de depuración de cada equipo.
val signing = rootProject.file("keystore.properties").takeIf { it.exists() }
    ?.let { file -> Properties().apply { file.inputStream().use(::load) } }

android {
    namespace = "app.celio"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "app.celio"
        minSdk = 26
        // La API 37 exige un permiso nuevo para la red local; se subirá cuando toque.
        targetSdk = 36
        versionCode = 4
        versionName = "1.2.0"
        ndk.abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
    }

    signingConfigs {
        signing?.let { own ->
            create("celio") {
                storeFile = rootProject.file(own.getProperty("storeFile"))
                storePassword = own.getProperty("storePassword")
                keyAlias = own.getProperty("keyAlias")
                keyPassword = own.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (signing != null) "celio" else "debug")
            vcsInfo.include = false
        }
    }

    buildFeatures {
        compose = true
        aidl = true
    }

    packaging {
        resources.excludes += listOf(
            "DebugProbesKt.bin",
            "kotlin-tooling-metadata.json",
            "kotlin/**",
            "META-INF/*.version",
            "META-INF/**/LICENSE.txt",
        )
        jniLibs.useLegacyPackaging = true
        dex.useLegacyPackaging = true
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    lint {
        // Ver y gestionar todas las apps es justo el propósito de la app.
        disable += "QueryAllPackagesPermission"
    }
}

// El núcleo en Rust se compila con cargo-ndk antes de empaquetar.
val buildCore = tasks.register<Exec>("buildCore") {
    val out = layout.projectDirectory.dir("src/main/jniLibs")
    workingDir = rootProject.file("core")
    inputs.files(fileTree(rootProject.file("core/src")), rootProject.file("core/Cargo.toml"), rootProject.file("core/Cargo.lock"))
    outputs.dir(out)
    commandLine(
        "cargo", "ndk", "--platform", "26",
        "-t", "arm64-v8a", "-t", "armeabi-v7a", "-t", "x86_64",
        "-o", out.asFile.path, "build", "--release", "--lib",
    )
}
tasks.named("preBuild") { dependsOn(buildCore) }

dependencies {
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.backdrop)
    implementation(libs.kyant.shapes)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)

    testImplementation(libs.junit)
    testImplementation(libs.json)
}
