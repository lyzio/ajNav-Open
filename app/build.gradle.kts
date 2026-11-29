import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.kapt)
    alias(libs.plugins.hilt)
}

// Version code (design v1.6.1, D46): never reused. CI sets 1000 + its run number, so every
// build gets a new, higher code. Local builds get 5 and are never uploaded to Play.
val ciVersionCode: Int? = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()?.let { 1000 + it }

android {
    namespace = "io.github.lyzio.ajnav"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.lyzio.ajnav"
        minSdk = 26
        targetSdk = 36
        versionCode = ciVersionCode ?: 5
        versionName = "0.4"
    }

    // Play upload key (v0.2.1). CI writes the keystore from GitHub secrets; it is never committed.
    val uploadKeystore = System.getenv("ANDROID_UPLOAD_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (uploadKeystore != null) {
            create("upload") {
                storeFile = uploadKeystore
                storeType = "PKCS12"
                storePassword = System.getenv("ANDROID_UPLOAD_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_UPLOAD_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_UPLOAD_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (uploadKeystore != null) signingConfig = signingConfigs.getByName("upload")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

kapt { correctErrorTypes = true }

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:security"))
    implementation(project(":feature:navigation"))
    implementation(project(":feature:charging"))
    implementation(project(":feature:vehicles"))
    implementation(project(":core:obd"))
    implementation(project(":core:obd-ble"))

    implementation(libs.mapbox.navigation)
    implementation(libs.mapbox.maps.androidauto)
    implementation(libs.androidx.car.app)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    kapt(libs.hilt.compiler)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.datastore.preferences)
}
