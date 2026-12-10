import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val localKeystorePropsFile = rootProject.file("keystore/keystore.properties")
val localKeystoreProps = Properties().apply {
    if (localKeystorePropsFile.exists()) {
        localKeystorePropsFile.inputStream().use { load(it) }
    }
}
val releaseStorePath = System.getenv("POTRET_KEYSTORE_PATH")
    ?: localKeystoreProps.getProperty("storeFile")?.let { rootProject.file("keystore/$it").absolutePath }
val releaseStorePassword = System.getenv("POTRET_KEYSTORE_PASSWORD")
    ?: localKeystoreProps.getProperty("storePassword")
val releaseKeyAlias = System.getenv("POTRET_KEY_ALIAS")
    ?: localKeystoreProps.getProperty("keyAlias")
val releaseKeyPassword = System.getenv("POTRET_KEY_PASSWORD")
    ?: localKeystoreProps.getProperty("keyPassword")
val hasReleaseSigning = !releaseStorePath.isNullOrBlank() &&
    file(releaseStorePath).exists() &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()

android {
    namespace = "com.potret.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.potret.app"
        minSdk = 33
        targetSdk = 35
        versionCode = 23
        versionName = "0.9.1"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStorePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.exifinterface)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.onnxruntime.android)
}

tasks.matching { it.name == "check" }.configureEach {
    dependsOn(rootProject.tasks.named("checkNoComments"))
}
