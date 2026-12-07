// Wi-Fi provisioning for factory-reset plugs, kept in its own module: it touches
// Wi-Fi network APIs that the rest of the app never needs.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.plughub.provisioning"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = true
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
}
