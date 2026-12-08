plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "poc.mesh"
    compileSdk = 35
    defaultConfig {
        applicationId = "poc.mesh"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        // Measure with release: debuggable builds run slower in ART and would inflate the CPU numbers.
        release { signingConfig = signingConfigs.getByName("debug") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    // The automerge jar carries ~48 MB of desktop JNI libs (used by unit tests); Android gets its .so from androidnative.
    packaging { resources { excludes += "native/**" } }
}

// SyncBenchTest length in simulated hours: ./gradlew :app:testDebugUnitTest -PbenchHours=4
tasks.withType<Test>().configureEach {
    systemProperty("bench.hours", providers.gradleProperty("benchHours").getOrElse("1"))
}

dependencies {
    implementation("org.automerge:automerge:0.0.9")
    implementation("org.automerge:androidnative:0.0.9")
    implementation("io.getstream:stream-webrtc-android:1.3.10")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
