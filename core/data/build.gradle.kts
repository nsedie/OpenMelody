plugins {
    alias(libs.plugins.library)
    alias(libs.plugins.ksp)
}

android {
    namespace = "dev.openmelody.data"
    compileSdk = 37
    defaultConfig {
        minSdk = 28
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    implementation(libs.core)
    implementation(libs.coroutines)
    implementation(libs.room)
    implementation(libs.datastore)
    ksp(libs.roomCompiler)
    testImplementation(libs.junit)
    testImplementation(libs.json)
}
