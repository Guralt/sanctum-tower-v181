plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "rikka.shizuku.provider"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        minSdk = 23
        consumerProguardFiles("proguard-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":shizuku-api"))
    implementation(libs.androidx.annotation)
}
