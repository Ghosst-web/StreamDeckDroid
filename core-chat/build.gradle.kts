plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}
android {
    namespace = "io.streamdeckdroid.chat"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
kotlin { jvmToolchain(17) }
dependencies {
    api(libs.coroutines.core)
    api(project(":core-accounts"))
    api(libs.okhttp) // OkHttpClient aparece en un constructor público
    testImplementation(libs.junit)
    testImplementation(libs.json) // en el teléfono org.json ya viene con Android
}
