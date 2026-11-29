// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.google.devtools.ksp)
    alias(libs.plugins.jetbrains.kotlin.plugin.serialization)
    alias(libs.plugins.about.libraries)
    alias(libs.plugins.easylauncher)
}

// Release signing credentials live in keystore.properties (gitignored).
val keystorePropertiesFile = file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile
            .inputStream()
            .use { load(it) }
    }
}

// The foss build's own release key, for APKs installed outside Google Play (gitignored).
val fossKeystorePropertiesFile = file("keystore.foss.properties")
val fossKeystoreProperties = Properties().apply {
    if (fossKeystorePropertiesFile.exists()) {
        fossKeystorePropertiesFile
            .inputStream()
            .use { load(it) }
    }
}

val localProperties = Properties().apply {
    val localPropertiesFile = rootProject.file("local.properties")
    if (localPropertiesFile.exists()) {
        localPropertiesFile
            .inputStream()
            .use { load(it) }
    }
}

android {
    namespace = "dev.benica.corvidcontacts"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.benica.corvidcontacts"
        minSdk = 28
        targetSdk = 37
        versionCode = 8
        versionName = "1.0.6"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Account type that owns the mirrored system contacts. Must be unique per installed
        // build, so the debug build overrides it.
        resValue("string", "system_contacts_account_type", "dev.benica.corvidcontacts")
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (keystorePropertiesFile.exists()) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
        if (fossKeystorePropertiesFile.exists()) {
            create("foss") {
                storeFile = file(fossKeystoreProperties.getProperty("storeFile"))
                storePassword = fossKeystoreProperties.getProperty("storePassword")
                keyAlias = fossKeystoreProperties.getProperty("keyAlias")
                keyPassword = fossKeystoreProperties.getProperty("keyPassword")
            }
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        // Google Play build, with the optional Google Places address lookup. Release builds are
        // signed with the Play upload key.
        create("play") {
            dimension = "distribution"
            val placesApiKey = localProperties.getProperty("GOOGLE_PLACES_API_KEY") ?: ""
            buildConfigField("String", "GOOGLE_PLACES_API_KEY", "\"$placesApiKey\"")
            buildConfigField("boolean", "GOOGLE_PLACES_AVAILABLE", "true")
            manifestPlaceholders["googlePlacesApiKey"] = placesApiKey
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        // No Google Play services or Google Places, for devices without Google services. Release
        // builds are signed with their own key, since they're installed outside Play.
        create("foss") {
            dimension = "distribution"
            buildConfigField("boolean", "GOOGLE_PLACES_AVAILABLE", "false")
            if (fossKeystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("foss")
            }
        }
    }

    buildTypes {
        debug {
            enableUnitTestCoverage = true
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".debug"
            resValue("string", "system_contacts_account_type", "dev.benica.corvidcontacts.debug")
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    sourceSets {
        // Room's exported schemas, which the migration tests start old databases from. Robolectric
        // reads assets from the app's own, so they go in the debug build's.
        getByName("debug").assets.srcDir("$projectDir/schemas")
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                // Robolectric loads the app's classes itself, so the coverage agent has to count them anyway.
                it.extensions.configure(org.gradle.testing.jacoco.plugins.JacocoTaskExtension::class.java) {
                    isIncludeNoLocationClasses = true
                    excludes = listOf("jdk.internal.*")
                }
            }
        }
    }

    lint {
        disable += "ShrinkResources"
    }
}

// Badges the debug build's launcher icon so it's not confused with the release one at a glance.
easylauncher {
    buildTypes {
        register("debug") {
            filters(greenRibbonFilter())
        }
        register("release") {
            enable(false)
        }
    }
}

dependencies {
    implementation(libs.glance.preview)
    implementation(libs.glance.appwidget.preview)
    implementation(libs.ez.vcard)
    implementation(libs.about.libraries.core)
    implementation(libs.about.libraries.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.accompanist.permissions)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.compose.adaptive)
    implementation(libs.androidx.compose.adaptive.layout)
    implementation(libs.androidx.compose.adaptive.navigation3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.material3)
    implementation(libs.lightspark.qr.code)
    implementation(libs.reorderable)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.room.runtime)
    implementation(libs.simple.icons)
    implementation(libs.coil.compose)
    implementation(libs.glance.appwidget)
    implementation(libs.glance.material3)
    implementation(libs.libphonenumber.android)
    "playImplementation"(libs.places)
    implementation(libs.converter.moshi)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.core)
    implementation(libs.material)
    implementation(libs.moshi.kotlin)
    implementation(libs.okhttp)
    implementation(libs.retrofit)

    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.core)
    testImplementation(libs.androidx.junit)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.mockwebserver)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.runner)

    debugImplementation(libs.androidx.compose.ui.test.manifest)

    "ksp"(libs.androidx.room.compiler)
    "ksp"(libs.moshi.kotlin.codegen)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}
