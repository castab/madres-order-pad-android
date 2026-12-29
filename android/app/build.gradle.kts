import java.io.File
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Properties
import javax.naming.ldap.LdapName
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

// The release key stays outside the repository. Its four values come together from the
// environment if any is defined there, and otherwise from android/keystore.properties (see
// the README). Problems found here only stop release packaging, in checkReleaseSigning.
val signingNames = listOf(
    "ORDERPAD_KEYSTORE",
    "ORDERPAD_KEYSTORE_PASSWORD",
    "ORDERPAD_KEY_ALIAS",
    "ORDERPAD_KEY_PASSWORD",
)
val signingEnvironment = signingNames.associateWith { providers.environmentVariable(it).orNull }
val signingFromEnvironment = signingEnvironment.values.any { it != null }
// Null if there is no such file, and a failure if it can't be read or parsed.
val signingFile: Result<Properties?> = if (signingFromEnvironment) Result.success(null) else runCatching {
    val file = rootProject.layout.projectDirectory.file("keystore.properties")
    providers.fileContents(file).asBytes.orNull?.let { bytes ->
        Properties().apply { bytes.inputStream().reader().use { load(it) } }
    }
}
val signingValues = signingNames.mapNotNull { name ->
    val value = if (signingFromEnvironment) signingEnvironment[name] else signingFile.getOrNull()?.getProperty(name)
    value?.takeIf { it.isNotBlank() }?.let { name to it }
}.toMap()
// A relative path starts at the android folder. Null if the text can't be a path at all.
val signingKeystore = signingValues["ORDERPAD_KEYSTORE"]?.let { path ->
    runCatching { rootDir.toPath().resolve(path).toFile() }.getOrNull()
}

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
        if (signingValues.size == signingNames.size && signingKeystore != null) {
            create("release") {
                storeFile = signingKeystore
                storePassword = signingValues["ORDERPAD_KEYSTORE_PASSWORD"]
                keyAlias = signingValues["ORDERPAD_KEY_ALIAS"]
                keyPassword = signingValues["ORDERPAD_KEY_PASSWORD"]
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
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

/** Fails unless the settings name a private key that can be opened, has a certificate, and isn't a debug key. */
@UntrackedTask(because = "It must check the key again on every build, and has no output.")
abstract class CheckReleaseSigning : DefaultTask() {
    @get:Internal abstract val source: Property<String>
    @get:Internal abstract val fileUnreadable: Property<Boolean>
    @get:Internal abstract val missing: ListProperty<String>
    @get:Internal abstract val keystore: Property<File>
    @get:Internal abstract val keystorePassword: Property<String>
    @get:Internal abstract val keyAlias: Property<String>
    @get:Internal abstract val keyPassword: Property<String>

    // Messages name settings, never their values, and leave out causes that might.
    @TaskAction
    fun check() {
        if (fileUnreadable.get()) {
            fail("invalid", "android/keystore.properties can't be read as a properties file.", "In paths, use forward slashes.")
        }
        if (missing.get().isNotEmpty()) {
            fail(
                "incomplete",
                "Missing: ${missing.get().joinToString()}",
                "Supply all four ORDERPAD_* signing variables, or unset all four",
                "and configure android/keystore.properties.",
            )
        }
        val file = keystore.orNull
        if (file == null || !file.isFile || !file.canRead()) {
            fail("invalid", "ORDERPAD_KEYSTORE doesn't name a readable file. Use an absolute path with forward slashes.")
        }
        val store = runCatching { KeyStore.getInstance(file, keystorePassword.get().toCharArray()) }.getOrNull()
            ?: fail("invalid", "The keystore can't be opened. Check ORDERPAD_KEYSTORE and ORDERPAD_KEYSTORE_PASSWORD.")
        val alias = keyAlias.get()
        // isKeyEntry is also true of a secret key, such as an AES one, which can't sign an app.
        if (!store.entryInstanceOf(alias, KeyStore.PrivateKeyEntry::class.java)) {
            val problem = when {
                store.isKeyEntry(alias) -> "ORDERPAD_KEY_ALIAS names a secret key, or a private key that has no certificate."
                store.isCertificateEntry(alias) -> "ORDERPAD_KEY_ALIAS names a certificate that has no private key."
                else -> "The keystore has no private key named by ORDERPAD_KEY_ALIAS."
            }
            fail("invalid", problem, "Name a private key that has its certificate, such as keytool -genkeypair makes.")
        }
        runCatching { store.getKey(alias, keyPassword.get().toCharArray()) as? PrivateKey }.getOrNull()
            ?: fail("invalid", "The private key can't be opened. Check ORDERPAD_KEY_PASSWORD.")
        val certificate = store.getCertificate(alias) as? X509Certificate
            ?: fail("invalid", "The certificate of the key named by ORDERPAD_KEY_ALIAS isn't an X.509 certificate.")
        // Every debug key the Android tools make has this name, whatever its file is called.
        val owner = LdapName(certificate.subjectX500Principal.name)
        if (owner.rdns.any { it.type.equals("CN", true) && it.value.toString().equals("Android Debug", true) }) {
            fail("invalid", "This is an Android debug key, which can't sign a release.")
        }
    }

    private fun fail(state: String, vararg details: String): Nothing = throw GradleException(
        (listOf("Release signing is $state.", "Selected source: ${source.get()}") + details + "See README.md.")
            .joinToString("\n"),
    )
}

val checkReleaseSigning = tasks.register<CheckReleaseSigning>("checkReleaseSigning") {
    group = "verification"
    description = "Checks the key that signs release builds."
    source = when {
        signingFromEnvironment -> "environment"
        signingFile.isFailure || signingFile.getOrNull() != null -> "android/keystore.properties"
        else -> "none"
    }
    fileUnreadable = signingFile.isFailure
    missing = signingNames - signingValues.keys
    keystore = signingKeystore
    keystorePassword = signingValues["ORDERPAD_KEYSTORE_PASSWORD"]
    keyAlias = signingValues["ORDERPAD_KEY_ALIAS"]
    keyPassword = signingValues["ORDERPAD_KEY_PASSWORD"]
}

// Without a key the Android plugin would package an unsigned release. Everything that makes
// a release APK or bundle goes through these tasks; tools/CheckReleaseSigning.java tries it.
val releasePackaging = setOf("validateSigningRelease", "packageRelease", "packageReleaseBundle", "signReleaseBundle")
tasks.configureEach {
    if (name in releasePackaging) dependsOn(checkReleaseSigning)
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
