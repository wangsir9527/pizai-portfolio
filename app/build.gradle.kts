import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.kapt")
}

// Release signing: reads a properties file kept OUTSIDE the repo
// (storeFile / storePassword / keyAlias / keyPassword). Override the path with
// the JEV_KEYSTORE_PROPS env var. Without it, release builds are unsigned.
val releaseProps = Properties().apply {
    val f = file(System.getenv("JEV_KEYSTORE_PROPS") ?: "H:/android/keys/jev-release.properties")
    if (f.exists()) FileInputStream(f).use { load(it) }
}

android {
    namespace = "com.jev.probe"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.jev.probe"
        minSdk = 30
        targetSdk = 35
        versionCode = 5
        versionName = "1.4"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        manifestPlaceholders["accessibilityServiceClass"] =
            "com.google.android.accessibility.selecttospeak.SelectToSpeakService"
        manifestPlaceholders["accessibilityServiceConfig"] = "@xml/config_disguised"
        javaCompileOptions {
            annotationProcessorOptions {
                arguments["room.schemaLocation"] = "$projectDir/schemas"
            }
        }

        // ML Kit's bundled Chinese recognizer ships native libs for every ABI.
        // The target phone (and every phone this can run on: minSdk 30) is
        // arm64, so keep only that one — the other three are dead weight.
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        if (releaseProps.isNotEmpty()) {
            create("release") {
                storeFile = file(releaseProps.getProperty("storeFile"))
                storePassword = releaseProps.getProperty("storePassword")
                keyAlias = releaseProps.getProperty("keyAlias")
                keyPassword = releaseProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
        val probes = listOf(
            Triple("A", "com.jev.probe.probe.PlainAccessibilityService", false),
            Triple("B", "com.jev.probe.probe.PlainAccessibilityService", true),
            Triple("C", "com.google.android.accessibility.selecttospeak.SelectToSpeakService", false),
            Triple("D", "com.google.android.accessibility.selecttospeak.SelectToSpeakService", true)
        )
        probes.forEach { (group, serviceClass, isTool) ->
            create("probe$group") {
                initWith(getByName("debug"))
                signingConfig = signingConfigs.getByName("debug")
                versionNameSuffix = "-probe-${group.lowercase()}"
                manifestPlaceholders["accessibilityServiceClass"] = serviceClass
                manifestPlaceholders["accessibilityServiceConfig"] = "@xml/accessibility_probe"
                resValue("string", "probe_group", group)
                resValue("string", "probe_service_class", serviceClass)
                resValue("bool", "probe_is_accessibility_tool", isTool.toString())
            }
        }
    }

    sourceSets {
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
        getByName("debug").java.srcDir("src/productionShell/java")
        getByName("release").java.srcDir("src/productionShell/java")
        listOf("probeA", "probeB", "probeC", "probeD").forEach { variant ->
            getByName(variant).apply {
                java.srcDir("src/probeShared/java")
                manifest.srcFile("src/probeShared/AndroidManifest.xml")
            }
        }
        listOf("probeC", "probeD").forEach { variant ->
            getByName(variant).java.srcDir("src/probeCompat/java")
        }
        listOf("testProbeA", "testProbeB", "testProbeC", "testProbeD").forEach { variant ->
            maybeCreate(variant).java.srcDir("src/testProbe/java")
        }
    }

    // Uncompressed, page-aligned .so files: required for the 16 KB page-size
    // devices Android 15+ ships, and it lets the loader mmap the ML Kit natives
    // instead of unpacking them at install time.
    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation(files("libs/sherpa-onnx-1.13.8.aar"))
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    kapt("androidx.room:room-compiler:2.6.1")
    androidTestImplementation("androidx.room:room-testing:2.6.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test:runner:1.6.1")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    // On-device OCR. The *bundled* Chinese model (not the play-services variant):
    // it works on phones with no Google Play services and needs no model download.
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
}

tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    if (name.startsWith("testProbe") && name.endsWith("UnitTest")) {
        systemProperty("probeVariant", name.removePrefix("test").removeSuffix("UnitTest")
            .replaceFirstChar { it.lowercase() })
    }
}
