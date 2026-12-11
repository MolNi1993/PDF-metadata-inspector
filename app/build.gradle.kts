import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Release signing. Keys and passwords are not part of the sources: they are read from a folder
// (default "signing/" next to this project, or -PsigningDir=/path) that holds
// github.properties (storeFile, storePassword, keyAlias, keyPassword) and the key file.
// Without that folder, release APKs are built unsigned.
val signingDir: File = (findProperty("signingDir") as String?)?.let { File(it) } ?: rootProject.file("signing")
fun props(f: File) = Properties().apply { if (f.exists()) f.inputStream().use { load(it) } }
val githubSigning = props(File(signingDir, "github.properties"))

android {
    namespace = "app.pdfinspector"
    compileSdk = 35

    defaultConfig {
        minSdk = 30
        targetSdk = 35
        versionCode = 2
        versionName = "2.0.0"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    signingConfigs {
        fun config(name: String, p: Properties) {
            val store = p.getProperty("storeFile") ?: return
            create(name) {
                storeFile = File(store).let { if (it.isAbsolute) it else File(signingDir, store) }
                storePassword = p.getProperty("storePassword")
                keyAlias = p.getProperty("keyAlias")
                keyPassword = p.getProperty("keyPassword") ?: p.getProperty("storePassword")
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
        config("github", githubSigning)
    }

    flavorDimensions += "edition"
    productFlavors {
        create("github") {
            dimension = "edition"
            applicationId = "app.pdfinspector"
            resValue("string", "app_name", "PDF inspector")
            buildConfigField("String", "DEFAULT_LANG", "\"en\"")
            buildConfigField("boolean", "FIRST_RUN_LANGUAGE_PICKER", "true")
            signingConfigs.findByName("github")?.let { signingConfig = it }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    androidResources {
        localeFilters += listOf("en", "de", "zh-rCN", "hi", "es", "fr", "ar", "bn", "pt", "ru", "ur")
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.kotlin_module",
                "META-INF/INDEX.LIST",
            )
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "3g"
            it.systemProperty("fixtures.dir", System.getProperty("fixtures.dir") ?: "/tmp/fixtures")
            it.systemProperty("out.dir", System.getProperty("out.dir") ?: "/tmp/inspect-out")
            it.systemProperty("pdfbox.assets", System.getProperty("pdfbox.assets") ?: "/tmp/pdfboxaar/assets")
            it.systemProperty("trust.testroot", System.getProperty("trust.testroot") ?: "0")
            if (File("/tmp/robo").isDirectory) { it.systemProperty("robolectric.offline", "true"); it.systemProperty("robolectric.dependency.dir", "/tmp/robo") }
            it.testLogging { events("passed", "failed", "skipped"); showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
        // %1$s placeholders deliberately receive numbers as well as strings (String.format handles both)
        disable += setOf("StringFormatMatches", "TypographyDashes", "UseKtx", "GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.06.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")

    // PDF parsing/editing (bundles Bouncy Castle 1.72 for CMS/X.509/TSP/OCSP)
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // EXIF/IPTC/XMP of embedded images (pure Java) + Adobe XMP Core
    implementation("com.drewnoakes:metadata-extractor:2.22.0")
    implementation("com.adobe.xmp:xmpcore:6.1.11")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.13") { exclude(group = "org.robolectric", module = "nativeruntime-dist-compat"); exclude(group = "org.bouncycastle") }
    testImplementation("androidx.test:core:1.6.1")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
