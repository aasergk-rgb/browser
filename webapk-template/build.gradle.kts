plugins {
    id("com.android.application")
}

// Template for the tiny "launcher app" that Kumo Browser generates on the device for each
// installed website. Kumo rewrites the package name, label and icon, then signs it on-device.
android {
    namespace = "com.kumo.webapk.template"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.kumo.webapk.placeholder"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = null
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    androidResources {
        noCompress += listOf("png")
    }
    packaging {
        resources.excludes += listOf("**/*.kotlin_*", "META-INF/**")
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}
