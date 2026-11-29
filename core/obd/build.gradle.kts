import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Car link core (design §4.3 B): the read-only guard, command types, the polling session,
// the command log and the simulated car. Pure Kotlin, so every safety rule is unit tested on
// the JVM and the build breaks if one fails (lock 2). The Bluetooth part is :core:obd-ble.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
}

// The source-scan test (lock 2) looks at the whole repository.
tasks.withType<Test>().configureEach {
    systemProperty("ajnav.repoRoot", rootProject.projectDir.absolutePath)
}
