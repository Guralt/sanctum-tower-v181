plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.sanctum.tower.shizuku.server"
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
    api(project(":shizuku-provider"))
    implementation(libs.androidx.annotation)
    implementation(libs.hiddenapibypass)
    compileOnly(libs.hidden.stub)
}
