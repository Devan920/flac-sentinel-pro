import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.flacsentinel.pro"
    compileSdk = 35
    ndkVersion = "28.2.13676358"

    val propVersionCode = providers.gradleProperty("versionCode").orNull?.toIntOrNull()
        ?: System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
        ?: 1
    val propVersionName = providers.gradleProperty("versionName").orNull?.takeIf { it.isNotBlank() }
        ?: System.getenv("VERSION_NAME")?.takeIf { it.isNotBlank() }
        ?: if (System.getenv("GITHUB_RUN_NUMBER") != null) "1.0.$propVersionCode" else "1.0.0"
    val propGithubOwner = providers.gradleProperty("githubOwner").orNull?.takeIf { it.isNotBlank() }
        ?: System.getenv("GITHUB_REPOSITORY_OWNER")?.takeIf { it.isNotBlank() }
        ?: "Devan920"
    val propGithubRepo = providers.gradleProperty("githubRepo").orNull?.takeIf { it.isNotBlank() }
        ?: System.getenv("GITHUB_REPOSITORY")?.substringAfter('/')?.takeIf { it.isNotBlank() }
        ?: "flac-sentinel-pro"

    defaultConfig {
        applicationId = "com.flacsentinel.pro"
        minSdk = 34
        targetSdk = 35
        versionCode = propVersionCode
        versionName = propVersionName

        buildConfigField("String", "GITHUB_OWNER", "\"${propGithubOwner}\"")
        buildConfigField("String", "GITHUB_REPO", "\"${propGithubRepo}\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }

        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++17", "-O3", "-fexceptions", "-frtti")
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
                )
            }
        }
    }

    val keystorePropsFile = rootProject.file("keystore.properties")
    val keystoreProps = Properties().apply {
        if (keystorePropsFile.exists()) {
            val content = keystorePropsFile.readText(Charsets.UTF_8).removePrefix("\uFEFF")
            content.reader().use(::load)
        }
    }
    val propStoreFilePath = keystoreProps.getProperty("storeFile")?.takeIf { it.isNotBlank() }
        ?: providers.gradleProperty("RELEASE_STORE_FILE").orNull
        ?: System.getenv("ANDROID_KEYSTORE_PATH")
    val releaseKeystoreFile = propStoreFilePath?.let { path ->
        val f = file(path)
        if (f.exists()) f else rootProject.file(path)
    }?.takeIf { it.exists() }

    signingConfigs {
        if (releaseKeystoreFile != null) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = keystoreProps.getProperty("storePassword")?.takeIf { it.isNotBlank() }
                    ?: providers.gradleProperty("RELEASE_STORE_PASSWORD").orNull
                    ?: System.getenv("ANDROID_KEYSTORE_PASSWORD").orEmpty()
                keyAlias = keystoreProps.getProperty("keyAlias")?.takeIf { it.isNotBlank() }
                    ?: providers.gradleProperty("RELEASE_KEY_ALIAS").orNull
                    ?: System.getenv("ANDROID_KEY_ALIAS").orEmpty()
                keyPassword = keystoreProps.getProperty("keyPassword")?.takeIf { it.isNotBlank() }
                    ?: providers.gradleProperty("RELEASE_KEY_PASSWORD").orNull
                    ?: System.getenv("ANDROID_KEY_PASSWORD").orEmpty()
            }
        }
    }

    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        getByName("debug") {
            isMinifyEnabled = false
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

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.1.2"
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

composeCompiler {
    stabilityConfigurationFile.set(layout.projectDirectory.file("compose_stability.conf"))
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.sqlite.bundled)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.documentfile)

    implementation(libs.coil.compose)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
