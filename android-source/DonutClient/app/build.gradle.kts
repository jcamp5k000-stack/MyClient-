plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Smaller APK: removes unused code and resources (no renaming). If the app ever crashes on start after a build,
// set this to false, rebuild, and tell me.
val shrinkApk = true

android {
    namespace = "dev.myclient.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.myclient.app"
        minSdk = 28
        targetSdk = 35
        versionCode = 95
        versionName = "8.11"
    }

    // One fixed signing key for every build (GitHub Actions otherwise makes a new random one each run, and Android refuses to
    // install a differently-signed build over the old one: you have to uninstall first, which wipes the app's data).
    // Debug builds keep the old fixed key. Public releases are signed with YOUR private release key, which GitHub Actions
    // reads from repository secrets (see .github/workflows/release.yml). Never commit that key file.
    val releaseKeystore: String? = System.getenv("RELEASE_KEYSTORE")
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("RELEASE_STORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = shrinkApk
            isShrinkResources = shrinkApk
            proguardFiles(getDefaultProguardFile("proguard-android.txt"), "proguard-rules.pro")
        }
        release {
            isMinifyEnabled = shrinkApk
            isShrinkResources = shrinkApk
            proguardFiles(getDefaultProguardFile("proguard-android.txt"), "proguard-rules.pro")
            signingConfig = if (releaseKeystore != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildFeatures { compose = true }
    packaging {
        resources.pickFirsts += setOf(
            "META-INF/INDEX.LIST",
            "META-INF/io.netty.versions.properties",
            "META-INF/DEPENDENCIES"
        )
        jniLibs.useLegacyPackaging = true
    }
}

kotlin { jvmToolchain(21) }

// A release build must be signed with YOUR release key. Without it Gradle used to fall back to the public debug key, and anyone could
// then sign an "update" that Android would accept over yours. Debug builds are not affected.
gradle.taskGraph.whenReady {
    val wantsRelease = allTasks.any { it.project.path == ":app" && it.name in setOf("assembleRelease", "bundleRelease", "packageRelease") }
    if (wantsRelease && System.getenv("RELEASE_KEYSTORE") == null) {
        throw GradleException(
            "Release build needs the release signing key: set RELEASE_KEYSTORE, RELEASE_STORE_PASSWORD, RELEASE_KEY_ALIAS and " +
                "RELEASE_KEY_PASSWORD (GitHub: repository secrets, see .github/workflows/release.yml). Use :app:assembleDebug for test builds."
        )
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.material3)
    implementation(libs.kotlinx.coroutines.android)
}
