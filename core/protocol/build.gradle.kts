plugins { alias(libs.plugins.jvm) }

kotlin { jvmToolchain(17) }

dependencies { testImplementation(libs.junit) }
