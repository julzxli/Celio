import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Firma propia si existe `keystore.properties`; si no, la de desarrollo del repositorio,
// que es siempre la misma para que cada versión se instale encima de la anterior.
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
        versionCode = 1
        versionName = "1.0.0"
        ndk.abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
    }

    signingConfigs {
        create("celio") {
            storeFile = signing?.let { rootProject.file(it.getProperty("storeFile")) } ?: file("dev.jks")
            storePassword = signing?.getProperty("storePassword") ?: "celio-dev"
            keyAlias = signing?.getProperty("keyAlias") ?: "celio"
            keyPassword = signing?.getProperty("keyPassword") ?: "celio-dev"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("celio")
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
}
