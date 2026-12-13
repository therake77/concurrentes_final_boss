plugins {
    id("com.android.application")
}

android {
    namespace = "vigia.app"
    compileSdk {
        version = release(36)
    }

    defaultConfig {
        applicationId = "cc4p1.vigia"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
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

    // El núcleo en Java puro (protocolo, sesión, modelo) se compila dentro de la app; sus pruebas van aparte
    // (build.sh test) y no entran al APK.
    sourceSets {
        getByName("main") {
            java.directories.add("../nucleo/src/main/java")
        }
    }
}
