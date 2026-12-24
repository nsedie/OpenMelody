plugins {
    alias(libs.plugins.library)
}

android {
    namespace = "dev.openmelody.gestures"
    compileSdk = 37
    defaultConfig {
        minSdk = 28
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core:protocol"))
    implementation(project(":core:transport"))
    implementation(libs.core)
    implementation(libs.coroutines)
    testImplementation(libs.junit)
    testImplementation(libs.json)
}
