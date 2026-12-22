import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// Release signing comes from a file outside the repository, created by the owner:
//   ~/.forgemind/release-signing.properties  (storeFile, storePassword, keyAlias, keyPassword)
// or another path with -PforgemindReleaseSigning=<file>. Without it a release build stays unsigned.
val releaseSigningProps = Properties().also { props ->
    val path = providers.gradleProperty("forgemindReleaseSigning")
        .orElse(System.getProperty("user.home") + "/.forgemind/release-signing.properties").get()
    val source = File(path)
    if (source.isFile) source.inputStream().use { stream -> props.load(stream) }
}

val isDemoBuild = providers.gradleProperty("forgemindDemo")
    .map { it.equals("true", ignoreCase = true) }.getOrElse(false)

android {
    namespace = "com.forgemind.app"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = providers.gradleProperty("appIdOverride")
            .orElse(if (isDemoBuild) "com.forgemind.app.demo" else "com.forgemind.app").get()
        manifestPlaceholders["appLabel"] = providers.gradleProperty("appNameOverride")
            .orElse(if (isDemoBuild) "ForgeMind Demo" else "@string/app_name").get()
        manifestPlaceholders["a11yServiceLabel"] = if (isDemoBuild) "ForgeMind Demo — Screen control" else "@string/a11y_service_label"
        minSdk = 29
        targetSdk = 36
        buildConfigField("boolean", "TERMUX_PLUGIN", "false")
        val isPlayStoreBuild = providers.gradleProperty("playStoreBuild")
            .map { it.equals("true", ignoreCase = true) }
            .getOrElse(false)
        buildConfigField("boolean", "PLAY_STORE_BUILD", isPlayStoreBuild.toString())
        require(!isDemoBuild || !isPlayStoreBuild) { "Demo is a separate direct build, not the paid Play edition" }
        require(!isDemoBuild || applicationId?.endsWith(".demo") == true) { "Demo must use a separate .demo application ID" }
        require(isDemoBuild || applicationId?.endsWith(".demo") != true) { "A .demo application ID requires forgemindDemo=true" }
        buildConfigField("boolean", "DEMO_BUILD", isDemoBuild.toString())
        // Opt-in private diagnostic APKs only. The trace accepts enums and numbers, never wire data.
        buildConfigField("boolean", "SPEECH_CATALOG_DIAGNOSTICS",
            providers.gradleProperty("forgemindSpeechDiagnostics").map { it.equals("true", true) }.getOrElse(false).toString())
        versionCode = 65
        versionName = if (isDemoBuild) "0.2.61-alpha-demo" else "0.2.61-alpha"

        testInstrumentationRunner = providers.gradleProperty("forgemindTestRunner").orNull ?: if (providers.gradleProperty("bridgeTests").orNull == "true")
            "com.forgemind.app.BridgeClientScenario" else "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        if (releaseSigningProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = file(releaseSigningProps.getProperty("storeFile"))
                storePassword = releaseSigningProps.getProperty("storePassword")
                keyAlias = releaseSigningProps.getProperty("keyAlias")
                keyPassword = releaseSigningProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // Public releases: never debuggable, signed only with the owner's release key.
            isDebuggable = false
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        create("benchmark") {
            initWith(buildTypes.getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            isDebuggable = false
            isProfileable = true
        }
    }

    composeCompiler {
        reportsDestination = layout.buildDirectory.dir("compose_compiler")
        metricsDestination = layout.buildDirectory.dir("compose_compiler")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/DEPENDENCIES"
            excludes += "/META-INF/LICENSE*"
            excludes += "/META-INF/NOTICE*"
            excludes += "/META-INF/INDEX.LIST"
            excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }

    // Keep all 13 bundled app languages inside every Play Store APK split so in-app language switching always works.
    bundle {
        language {
            enableSplit = false
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.incremental", "true")
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation("androidx.work:work-runtime-ktx:2.11.2")
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.security.crypto)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.23.2")
    implementation(project(":local-ai-bridge"))
    implementation(libs.okhttp)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.okhttp.sse)
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1") {
        exclude(group = "com.github.MuntashirAkon.spake2-java", module = "spake2-android")
    }
    implementation(project(":spake2-android"))
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.81")
    implementation(libs.jsoup)
    implementation(libs.mwiede.jsch)
    implementation(libs.pdfbox.android)
    implementation(libs.sora.editor)
    implementation(libs.sora.language.textmate)
    implementation(libs.coil.compose)
    implementation(project(":termux-bridge-api"))
    implementation(project(":terminal-emulator-remote"))
    implementation("com.github.termux.termux-app:terminal-view:v0.118.3") {
        exclude(group = "com.github.termux.termux-app", module = "terminal-emulator")
    }

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
}
