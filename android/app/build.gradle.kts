import java.io.File
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Properties
import javax.inject.Inject
import javax.naming.ldap.LdapName
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.SAXException
import org.gradle.process.ExecOperations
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

// Local builds use this version. A release tag names its own, with -PorderpadVersionName=X.Y.Z (see
// docs/ANDROID_RELEASES.md). The station inside the app takes the same one.
val appVersionName = providers.gradleProperty("orderpadVersionName").orElse("2.0.0").get().also {
    require(Regex("""(0|[1-9][0-9]*)(\.(0|[1-9][0-9]*)){2}""").matches(it)) {
        "orderpadVersionName has to look like 2.0.1."
    }
}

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

// The tablet runs arm64-v8a and the emulator x86_64. While working, -PorderpadAbis=x86_64 builds one.
val stationAbis = providers.gradleProperty("orderpadAbis").orElse("arm64-v8a,x86_64").get().split(",")

android {
    namespace = "com.madrestacoshop.orderpad"
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    // Builds the station's library. From r28 on, its libraries fit devices with 16 KB pages.
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.madrestacoshop.orderpad"
        minSdk = 29
        targetSdk = 36
        versionCode = providers.gradleProperty("orderpadVersionCode").orNull?.toInt() ?: commitCount
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // The processors the station's library is built for.
        ndk { abiFilters += stationAbis }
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

/** Builds the station in ../server as an Android library, so a tablet can be its own station. */
@CacheableTask
abstract class BuildStationLibrary : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val sources: ConfigurableFileCollection
    @get:Input abstract val abis: ListProperty<String>
    @get:Input abstract val minSdk: Property<Int>
    @get:Input abstract val version: Property<String>
    @get:Input abstract val ndkVersion: Property<String>
    @get:Internal abstract val server: DirectoryProperty
    @get:Internal abstract val sdk: DirectoryProperty
    @get:OutputFile abstract val library: RegularFileProperty
    @get:Inject abstract val processes: ExecOperations

    @TaskAction
    fun build() {
        val module = server.get().asFile
        if (!module.resolve("go.mod").isFile) throw GradleException("The station's source isn't at $module. The app is built from the whole repository.")
        val ndk = sdk.get().asFile.resolve("ndk/${ndkVersion.get()}")
        if (!ndk.isDirectory) {
            throw GradleException("NDK ${ndkVersion.get()} isn't installed. In Android Studio, open SDK Manager > SDK Tools, show package details, and install it.")
        }
        // Both tools come from the station's go.mod, so everyone builds with the same ones.
        val tools = temporaryDir.resolve("bin").apply { mkdirs() }
        try {
            processes.exec {
                workingDir = module
                commandLine("go", "build", "-o", tools.path + File.separator, "golang.org/x/mobile/cmd/gomobile", "golang.org/x/mobile/cmd/gobind")
            }
        } catch (e: Exception) {
            throw GradleException("The station couldn't be built. The app needs Go 1.27 or newer on the PATH; see README.md.", e)
        }
        val names = mapOf("arm64-v8a" to "android/arm64", "x86_64" to "android/amd64")
        val targets = abis.get().map { names[it] ?: throw GradleException("The station isn't built for $it, only for ${names.keys}.") }
        val gomobile = tools.listFiles().orEmpty().first { it.nameWithoutExtension == "gomobile" }
        processes.exec {
            workingDir = module
            // Windows may spell it Path, and a second spelling would be ignored.
            val path = environment.keys.firstOrNull { it.equals("PATH", true) } ?: "PATH"
            environment(path, tools.path + File.pathSeparator + environment[path])
            environment("ANDROID_HOME", sdk.get().asFile.path)
            environment("ANDROID_NDK_HOME", ndk.path)
            commandLine(
                gomobile.path, "bind", "-target=${targets.joinToString(",")}", "-androidapi", minSdk.get().toString(),
                "-javapkg", "com.madrestacoshop.orderpad.go", "-trimpath",
                "-ldflags", "-s -w -X orderpad/mobile.version=${version.get()}",
                "-o", library.get().asFile.path, "./mobile",
            )
        }
    }
}

val stationLibrary = tasks.register<BuildStationLibrary>("buildStationLibrary") {
    group = "build"
    description = "Builds the station for Android from the server folder."
    val module = rootProject.layout.projectDirectory.dir("../server")
    server = module
    sources.from(module.asFileTree.matching {
        include("go.mod", "go.sum", "mobile/**", "internal/**")
        exclude("**/*_test.go")
    })
    abis = stationAbis
    minSdk = android.defaultConfig.minSdk
    // The app's version, without a rebuild for every commit.
    version = android.defaultConfig.versionName
    ndkVersion = android.ndkVersion
    sdk = androidComponents.sdkComponents.sdkDirectory
    library = layout.buildDirectory.file("station/station.aar")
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

/**
 * Takes the privacy policy out of its public page, so that the app shows the same words offline.
 * The asset holds one block on each line: its tag, a tab and its text. Only the article with the ID
 * "policy" is read, and anything in it that wouldn't be shown stops the build.
 */
@CacheableTask
abstract class GeneratePrivacyPolicy : DefaultTask() {
    // A list of one file, so that a missing one is reported below rather than by Gradle.
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE) abstract val source: ConfigurableFileCollection
    @get:OutputDirectory abstract val output: DirectoryProperty

    private val containers = setOf("article", "header", "div", "section")
    private val blocks = setOf("h1", "h2", "p")
    private val inline = setOf("strong", "em", "time")

    @TaskAction
    fun generate() {
        val file = source.singleFile
        if (!file.isFile) fail("$file is missing. The app is built from the whole repository.")
        val factory = DocumentBuilderFactory.newInstance()
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false)
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> throw SAXException("External entities aren't read.") }
        val document = try {
            builder.parse(file)
        } catch (e: SAXException) {
            fail("$file isn't well-formed XML: ${e.message}")
        }
        val articles = document.getElementsByTagName("article")
        val policy = (0 until articles.length).map { articles.item(it) as Element }
            .singleOrNull { it.getAttribute("id") == "policy" }
            ?: fail("$file needs one <article id=\"policy\">.")
        val lines = mutableListOf<String>()
        read(policy, lines)
        if (lines.none { it.startsWith("h1\t") }) fail("The policy in $file has no <h1>.")
        val folder = output.get().asFile
        folder.mkdirs()
        folder.resolve("privacy_policy.txt").writeText(lines.joinToString("\n"))
    }

    private fun children(element: Element): List<Node> =
        (0 until element.childNodes.length).map { element.childNodes.item(it) }

    private fun read(element: Element, lines: MutableList<String>) {
        for (child in children(element)) {
            when {
                child is Element && child.tagName in containers -> read(child, lines)
                // A no-break space stays: only the page's own layout is folded away.
                child is Element && child.tagName in blocks ->
                    lines += child.tagName + "\t" + text(child).replace(Regex("[ \t\r\n]+"), " ").trim(' ')
                child is Element -> fail("The app can't show <${child.tagName}> in <${element.tagName}> of the privacy policy.")
                child.nodeType == Node.TEXT_NODE && child.textContent.isBlank() -> Unit
                child.nodeType == Node.COMMENT_NODE -> Unit
                else -> fail("The privacy policy has text outside a heading or paragraph, in <${element.tagName}>.")
            }
        }
    }

    private fun text(element: Element): String = children(element).joinToString("") { child ->
        when {
            child is Element && child.tagName in inline -> text(child)
            child is Element -> fail("The app can't show <${child.tagName}> in <${element.tagName}> of the privacy policy.")
            child.nodeType == Node.COMMENT_NODE -> ""
            else -> child.textContent
        }
    }

    private fun fail(message: String): Nothing = throw GradleException("The privacy policy can't be packaged. $message")
}

val privacyPolicy = rootProject.layout.projectDirectory.file("../docs/privacy.html")

androidComponents.onVariants { variant ->
    val name = variant.name.replaceFirstChar { it.uppercase() }
    val generate = tasks.register<GeneratePrivacyPolicy>("generate${name}PrivacyPolicy") {
        source.from(privacyPolicy)
    }
    variant.sources.assets?.addGeneratedSourceDirectory(generate, GeneratePrivacyPolicy::output)
    // PrivacyPolicyTest compares what is packaged with the page.
    tasks.withType<Test>().matching { it.name == "test${name}UnitTest" }.configureEach {
        val generated = generate.flatMap { it.output }
        val page = privacyPolicy.asFile
        inputs.files(generated, page).withPathSensitivity(PathSensitivity.RELATIVE)
        jvmArgumentProviders.add(
            CommandLineArgumentProvider {
                listOf("-Dorderpad.policy.page=$page", "-Dorderpad.policy.asset=${generated.get().asFile.resolve("privacy_policy.txt")}")
            },
        )
    }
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
    implementation(files(stationLibrary.flatMap { it.library }))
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
