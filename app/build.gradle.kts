import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.roborazzi)
    alias(libs.plugins.test.retry)
}

// Release signing lives OUTSIDE the repo. Point TALARIA_SIGNING at a properties file with
// storeFile, storePassword, keyAlias, keyPassword (default: ~/.config/talaria/signing.properties).
val signingFile = file(
    System.getenv("TALARIA_SIGNING")
        ?: "${System.getProperty("user.home")}/.config/talaria/signing.properties"
)
val signingProps = Properties().apply { if (signingFile.exists()) signingFile.inputStream().use { load(it) } }

android {
    namespace = "app.talaria"
    // Compiled against 37.1 because Compose 1.13 requires it (core 1.19 and lifecycle 2.11 need 37, biometric 1.4 36.1).
    // This only decides which APIs the code can see; how the phone treats the app follows targetSdk.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "app.talaria"
        minSdk = 29
        targetSdk = 36
        versionCode = 72 // always goes up, also when the name started again at 0.0.1: Android updates by this
        versionName = "0.0.2-proof"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (signingProps.isNotEmpty()) {
            create("release") {
                storeFile = file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            buildConfigField("boolean", "ALLOW_LOCAL_HTTP", "false")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
            buildConfigField("boolean", "ALLOW_LOCAL_HTTP", "true")
        }
        // Release code (shrunk by R8) that may also reach a local fake agent over http, for emulator tests.
        create("staging") {
            initWith(getByName("release"))
            applicationIdSuffix = ".staging"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            buildConfigField("boolean", "ALLOW_LOCAL_HTTP", "true")
        }
    }

    // Staging may reach a local fake agent over http as debug may: the same network rules, from one file.
    sourceSets.getByName("staging").res.directories += "src/debug/res"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "2g"
            // Robolectric UI tests wait on real sockets and can miss a timing window under load:
            // retry a failed test up to twice; a test that passes on retry is reported as flaky.
            it.extensions.configure(org.gradle.testretry.TestRetryTaskExtension::class) {
                maxRetries.set(2)
                maxFailures.set(10)
            }
            it.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
            // CI runs the tests in parts side by side: TALARIA_SHARD=3/8 is the third of eight. Each test class is in exactly one part; unset, all run.
            // The classes in test-times.txt are dealt out longest first, each to the part with the least so far; any other goes by its name.
            System.getenv("TALARIA_SHARD")?.takeIf { part -> part.isNotBlank() }?.let { part ->
                val (i, n) = part.split("/").map(String::toInt)
                require(i in 1..n) { "TALARIA_SHARD=$part" }
                val sums = DoubleArray(n)
                val partOf = rootProject.file("scripts/ci/test-times.txt").readLines().map(String::trim).filter { l -> l.isNotEmpty() && !l.startsWith("#") }
                    .map { l -> l.split(Regex("\\s+")).let { w -> w[0] to w[1].toDouble() } }
                    .sortedWith(compareByDescending<Pair<String, Double>> { c -> c.second }.thenBy { c -> c.first })
                    .associate { (name, seconds) -> name to sums.indices.minBy { p -> sums[p] }.also { p -> sums[p] += seconds } }
                it.exclude(Spec<FileTreeElement> { f ->
                    val name = f.path.removeSuffix(".class").substringBefore('$').replace('/', '.')
                    !f.isDirectory && (partOf[name] ?: Math.floorMod(name.hashCode(), n)) != i - 1
                })
            }
            // How many test classes one machine runs at once. More than one on a 2-core machine makes timing tests fail (CI sets it).
            System.getenv("TALARIA_TEST_FORKS")?.toIntOrNull()?.let { forks -> it.maxParallelForks = forks }
        }
    }
    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.datastore.preferences)
    implementation(libs.okhttp)
    implementation(libs.okhttp.sse)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.biometric)
    // MainActivity is a FragmentActivity (BiometricPrompt needs one): named here, not left to what biometric pulls (1.6.2).
    implementation(libs.androidx.fragment)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit)
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

roborazzi {
    outputDir.set(rootProject.file("docs/screenshots"))
}

// Writes the test runtime classpath so FakeHermesMain can run with plain `java` (no Gradle) next to an emulator.
tasks.register("writeFakeClasspath") {
    dependsOn("compileDebugUnitTestKotlin")
    // AGP 9 dropped android.applicationVariants; this is the debug unit tests' runtime classpath by its configuration name.
    // Only the libraries (the app's own classes come from kotlinOut below), each as a plain jar.
    val runtime = configurations.named("debugUnitTestRuntimeClasspath").map { c ->
        c.incoming.artifactView {
            componentFilter { it is org.gradle.api.artifacts.component.ModuleComponentIdentifier }
            attributes { attribute(Attribute.of("artifactType", String::class.java), "android-classes-jar") }
        }.files
    }
    val out = layout.buildDirectory.file("fake-classpath.txt")
    // Where Kotlin put the classes, asked of the compile tasks (AGP 9's built-in Kotlin moved them from tmp/kotlin-classes).
    val kotlinOut = { name: String -> tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>(name).flatMap { it.destinationDirectory } }
    val classes = files(kotlinOut("compileDebugUnitTestKotlin"), kotlinOut("compileDebugKotlin"))
    doLast {
        out.get().asFile.writeText((classes + runtime.get()).files.joinToString(":"))
    }
}

// 1.9.5, run by CI: the release build's network rules, as merged, allow HTTPS only (debug and staging may also reach a local
// fake agent over http). Every network_security_config the release resources hold, and the merged manifest, are read.
androidComponents {
    onVariants(selector().withBuildType("release")) { v ->
        val manifest = v.artifacts.get(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST)
        val configs = v.sources.res!!.all.map { dirs -> dirs.flatten().map { it.file("xml/network_security_config.xml").asFile }.filter { it.isFile } }
        tasks.register("checkReleaseNetwork") {
            inputs.file(manifest)
            inputs.files(configs)
            doLast {
                fun read(f: File) = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(f)
                fun all(d: org.w3c.dom.Document, tag: String) = d.getElementsByTagName(tag).let { n -> (0 until n.length).map { n.item(it) as org.w3c.dom.Element } }
                val android = "http://schemas.android.com/apk/res/android"
                val app = all(read(manifest.get().asFile), "application").single()
                check(app.getAttributeNS(android, "networkSecurityConfig") == "@xml/network_security_config") { "release manifest: no network security config" }
                val off = setOf("", "false") // missing, or plainly false: a resource (@bool/...) can't be read here, so it fails too
                check(app.getAttributeNS(android, "usesCleartextTraffic") in off) { "release manifest: usesCleartextTraffic isn't plainly off" }
                val found = configs.get()
                check(found.isNotEmpty()) { "release: no network_security_config.xml" }
                found.forEach { f ->
                    val d = read(f)
                    val base = all(d, "base-config")
                    check(base.size == 1 && base.single().getAttribute("cleartextTrafficPermitted") == "false") { "release: the base config doesn't forbid cleartext: $f" }
                    check(all(d, "domain-config").all { it.getAttribute("cleartextTrafficPermitted") in off }) { "release: a domain's cleartext isn't plainly off: $f" }
                }
                println("Release network rules: HTTPS only (${found.size} config, merged manifest checked)")
            }
        }
    }
}
