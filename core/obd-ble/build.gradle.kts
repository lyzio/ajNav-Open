import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Bluetooth LE link to the OBDLink CX (design §4.3 A). The only code in the app that may write to
// the adapter; every write passes ReadOnlyObdGuard first (lock 1, checked by the lock-2 tests).
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "io.github.lyzio.ajnav.core.obd.ble"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(project(":core:obd"))
    // api, not implementation: ObdBleManager extends Nordic's BleManager, so :app must see that supertype.
    api(libs.nordic.ble.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
}
