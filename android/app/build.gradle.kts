import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Each commit is a newer version, so an older build is never installed over a newer one by
// mistake. Without Git history the build still works, as version 1.
val commitCount = runCatching {
    providers.exec {
        commandLine("git", "rev-list", "--count", "HEAD")
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim().toInt()
}.getOrDefault(1)

// The release key stays outside the repository, named in the Gradle properties of
// whoever builds (see the README). Without it the release APK gets this computer's debug key.
val releaseKey = listOf(
    "ORDERPAD_KEYSTORE",
    "ORDERPAD_KEYSTORE_PASSWORD",
    "ORDERPAD_KEY_ALIAS",
    "ORDERPAD_KEY_PASSWORD",
).mapNotNull { providers.gradleProperty(it).orNull }.takeIf { it.size == 4 }

android {
    namespace = "com.madrestacoshop.orderpad"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.madrestacoshop.orderpad"
        minSdk = 29
        targetSdk = 36
        versionCode = providers.gradleProperty("orderpadVersionCode").orNull?.toInt() ?: commitCount
        versionName = "2.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        releaseKey?.let { (store, storePass, alias, keyPass) ->
            create("release") {
                storeFile = file(store)
                storePassword = storePass
                keyAlias = alias
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // The fake station serves both the JVM tests and the screen tests.
    sourceSets {
        getByName("test") { kotlin.srcDir("src/sharedTest/java") }
        getByName("androidTest") { kotlin.srcDir("src/sharedTest/java") }
    }

    lint {
        abortOnError = true
        checkDependencies = true
        // Versions are pinned on purpose; upgrades are a deliberate change.
        disable += listOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.okhttp)
    implementation(libs.okhttp.sse)
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.coroutines.test)
}
