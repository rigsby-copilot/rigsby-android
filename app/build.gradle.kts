plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The Rigsby server the app connects to, fixed at build time: RIGSBY_SERVER_URL from the environment,
// else from this repository's .env (only that key is read), else the production server.
val rigsbyServerUrl: String = System.getenv("RIGSBY_SERVER_URL")?.trim()?.takeIf { it.isNotEmpty() }
    ?: rootDir.resolve(".env").takeIf { it.isFile }?.readLines()
        ?.map { it.trim().removePrefix("export ") }
        ?.firstOrNull { it.substringBefore("=").trim() == "RIGSBY_SERVER_URL" }
        ?.substringAfter("=")?.trim()?.trim('"', '\'')?.takeIf { it.isNotEmpty() }
    ?: "https://server.rigsby.rahulbaradol.in"

android {
    namespace = "com.rigsby.operator"
    compileSdk = 35

    defaultConfig {
        // Rigsby Android: Rigsby Operator and the Atlas ride recorder in one app.
        applicationId = "com.rigsby.android"
        minSdk = 26
        targetSdk = 35
        versionCode = 6
        versionName = "0.3.3"
        buildConfigField("String", "SERVER_URL", "\"$rigsbyServerUrl\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.all {
            // Atlas's end-to-end upload test runs only when these are set (against a real Atlas server).
            it.environment("ATLAS_E2E_URL", System.getenv("ATLAS_E2E_URL") ?: "")
            it.environment("ATLAS_E2E_TOKEN", System.getenv("ATLAS_E2E_TOKEN") ?: "")
        }
    }
}

dependencies {
    // WebSocket client for the connection to the Rigsby server.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Git, for the phone's replica of Rigsby's memory (memory/MemoryReplica.kt). 5.13 is the last line
    // that targets Java 8 APIs, which Android provides.
    implementation("org.eclipse.jgit:org.eclipse.jgit:5.13.3.202401111512-r")
    testImplementation("junit:junit:4.13.2")
    // The real org.json for JVM tests (android.jar only has stubs); the Atlas tests use it.
    testImplementation("org.json:json:20240303")
}
