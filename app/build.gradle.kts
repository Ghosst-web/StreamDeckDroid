plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}
val useRootEncoder = providers.gradleProperty("streamdeck.rootencoder").getOrElse("false").toBoolean()

android {
    namespace = "io.streamdeckdroid.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "io.streamdeckdroid"
        minSdk = 26
        targetSdk = 36
        versionCode = 5
        versionName = "0.5.0"
        buildConfigField("boolean", "SIMULATED_TRANSPORT", (!useRootEncoder).toString())
    }
    buildFeatures { compose = true; buildConfig = true }
    // Cada variante de backend aporta su propio TransportModule.
    sourceSets["main"].java.srcDir(if (useRootEncoder) "src/rootencoder/kotlin" else "src/faketransport/kotlin")
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
kotlin { jvmToolchain(17) }
dependencies {
    implementation(project(":core-media"))
    implementation(project(":core-chat"))
    implementation(project(":core-accounts"))
    implementation(project(":feature-studio"))
    implementation(project(":feature-overlays"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.compose)
    implementation(libs.coroutines.android)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    if (useRootEncoder) {
        implementation(libs.rootencoder.rtmp)
        implementation(libs.rootencoder.srt)
        implementation(libs.rootencoder.common)
    }
}
