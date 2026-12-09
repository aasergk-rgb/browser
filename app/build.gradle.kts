import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 署名設定: keystore.properties があればそれを使い、無ければ debug 鍵で署名する
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.kumo.browser"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.kumo.browser"
        minSdk = 26
        targetSdk = 35
        versionCode = 10
        versionName = "2.3.3"
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (keystoreProps.isNotEmpty()) signingConfigs.getByName("release")
            else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.media:media:1.7.0")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("com.android.tools.build:apksig:8.7.3")
    implementation("androidx.biometric:biometric:1.1.0")
}

// Bundle the WebAPK template (built from :webapk-template) into the app's assets
val webapkAssetsDir = layout.buildDirectory.dir("generated/webapk-assets")
val copyWebApkTemplate by tasks.registering(Copy::class) {
    dependsOn(":webapk-template:assembleRelease")
    from(project(":webapk-template").layout.buildDirectory.file("outputs/apk/release/webapk-template-release-unsigned.apk"))
    into(webapkAssetsDir)
    rename { "webapk_template.apk" }
}
android.sourceSets["main"].assets.srcDir(webapkAssetsDir)
tasks.named("preBuild") { dependsOn(copyWebApkTemplate) }
