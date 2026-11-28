plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.rigsby.operator"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.rigsby.operator"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"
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
}

dependencies {
    // WebSocket client for the connection to the Rigsby server.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Git, for the phone's replica of Rigsby's memory (memory/MemoryReplica.kt). 5.13 is the last line
    // that targets Java 8 APIs, which Android provides.
    implementation("org.eclipse.jgit:org.eclipse.jgit:5.13.3.202401111512-r")
    testImplementation("junit:junit:4.13.2")
}
