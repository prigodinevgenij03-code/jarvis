import java.io.IOException
import java.net.URI
import java.net.HttpURLConnection
import java.io.RandomAccessFile
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.jarvis.assistant"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.jarvis.assistant"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    splits {
        abi {
            isEnable = true
            reset()
            // Target device: modern 64-bit ARM. Omitting other ABIs shortens the native build and APK size.
            include("arm64-v8a")
            isUniversalApk = false
        }
    }

    // Release signing comes from environment variables (set by the release workflow from repository
    // secrets). Without them, release builds are unsigned and only debug builds can be installed.
    val keystore = System.getenv("JARVIS_KEYSTORE")
    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore)
                storePassword = System.getenv("JARVIS_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("JARVIS_KEY_ALIAS")
                keyPassword = System.getenv("JARVIS_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "BUNDLED_QWEN", "false")
        }
        release {
            isMinifyEnabled = false
            buildConfigField("boolean", "BUNDLED_QWEN", "false")
            if (keystore != null) signingConfig = signingConfigs.getByName("release")
        }
        // Large, self-contained distribution. Build with: ./gradlew assemblePreloaded
        create("preloaded") {
            initWith(getByName("release"))
            // CI pull-request builds stay directly installable with the debug key. A tagged release
            // uses the same permanent keystore as the regular APK so both variants can update in place.
            signingConfig = if (keystore != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            matchingFallbacks += listOf("release")
            buildConfigField("boolean", "BUNDLED_QWEN", "true")
        }
    }
    // Lists the app's languages so Android 13+ offers Jarvis under Settings > Apps > Language.
    androidResources {
        generateLocaleConfig = true
        noCompress += "gguf"
    }

    // Generated at build time: the 1.12 GB model is not committed to git.
    sourceSets.getByName("preloaded").assets.srcDir(layout.buildDirectory.dir("generated/preloaded/assets"))

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "3g"
            if (project.hasProperty("real")) {
                // ./gradlew testDebugUnitTest -Preal : run the app's voice code on the real sherpa-onnx
                // engine (Linux build) with real models. See test-native/README.md.
                val native = rootProject.file("test-native")
                val lib = native.resolve("sherpa-onnx-v1.13.8-linux-x64-jni/lib").absolutePath
                it.systemProperty("jarvis.nativeDir", native.absolutePath)
                it.environment("LD_LIBRARY_PATH", lib)
                it.systemProperty("java.library.path", lib)
                it.filter.includeTestsMatching("*RealEngineTest*")
            } else {
                // The normal suite simulates phones where the native engine can't load at all.
                it.exclude("**/RealEngineTest*")
            }
        }
    }
    packaging {
        jniLibs {
            excludes += "**/x86/*.so" // The speech AAR also contains 32-bit x86.
            useLegacyPackaging = true // compress native libraries: much smaller APK to sideload
        }
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*",
                "META-INF/INDEX.LIST", "META-INF/*.kotlin_module", "META-INF/versions/**",
            )
        }
    }
}


// The optional self-contained APK contains Qwen before it is installed on the phone.
// The model is pinned to an immutable Hub revision and verified before it enters the APK.
val qwenRevision = "91cad51170dc346986eccefdc2dd33a9da36ead9"
val qwenFileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf"
val qwenDownloadUrl = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/$qwenRevision/$qwenFileName"
val qwenExpectedSize = 1_117_320_736L
val qwenExpectedSha256 = "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e"
val qwenAssets = layout.buildDirectory.dir("generated/preloaded/assets")
val qwenAssetFile = qwenAssets.map { it.file("models/$qwenFileName") }
val qwenLicenseFile = qwenAssets.map { it.file("licenses/QWEN-APACHE-2.0.txt") }

private fun openTrustedQwenConnection(
    initialUrl: String,
    rangeFrom: Long? = null,
    readTimeoutMs: Int = 120_000,
): HttpURLConnection {
    var current = URI(initialUrl)
    repeat(6) {
        val host = current.host?.lowercase()
            ?: throw GradleException("Qwen server redirect has no hostname.")
        // Hugging Face model content is served by huggingface.co and official hf.co CDN/storage hosts.
        val trustedHost = host == "huggingface.co" || host.endsWith(".huggingface.co") ||
            host == "hf.co" || host.endsWith(".hf.co")
        if (!current.scheme.equals("https", ignoreCase = true) ||
            current.rawUserInfo != null || (current.port != -1 && current.port != 443) || !trustedHost) {
            throw GradleException("Refusing an untrusted Qwen download redirect.")
        }

        val connection = current.toURL().openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 30_000
        connection.readTimeout = readTimeoutMs
        connection.setRequestProperty("User-Agent", "Jarvis-Android-Build")
        connection.setRequestProperty("Accept-Encoding", "identity")
        if (rangeFrom != null && rangeFrom > 0) {
            connection.setRequestProperty("Range", "bytes=$rangeFrom-")
        }

        val code = connection.responseCode
        if (code in setOf(301, 302, 303, 307, 308)) {
            val location = connection.getHeaderField("Location")
                ?: throw GradleException("Qwen server returned a redirect without a location.")
            connection.disconnect()
            current = try {
                current.resolve(location)
            } catch (error: Exception) {
                throw GradleException("Qwen server returned an invalid redirect URL.", error)
            }
            return@repeat
        }
        if (code !in 200..299) {
            connection.disconnect()
            throw GradleException("Qwen server returned HTTP $code.")
        }
        return connection
    }
    throw GradleException("Qwen server exceeded the redirect limit.")
}

fun sha256File(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val buffer = ByteArray(1024 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

val preparePreloadedQwen by tasks.registering {
    group = "distribution"
    description = "Downloads and verifies the pinned Qwen GGUF for the self-contained APK."
    // Invalidate a cached model when its immutable revision or expected digest changes.
    inputs.property("qwenRevision", qwenRevision)
    inputs.property("qwenExpectedSize", qwenExpectedSize)
    inputs.property("qwenExpectedSha256", qwenExpectedSha256)
    outputs.files(qwenAssetFile, qwenLicenseFile)

    doLast {
        val target = qwenAssetFile.get().asFile
        val license = qwenLicenseFile.get().asFile
        target.parentFile.mkdirs()
        license.parentFile.mkdirs()

        if (!target.isFile || target.length() != qwenExpectedSize || sha256File(target) != qwenExpectedSha256) {
            val part = File(target.parentFile, "$qwenFileName.part")
            if (part.isFile && part.length() > qwenExpectedSize) part.delete()
            // A previous runner may have left a full-length but corrupt partial file.
            // Remove it now so this build retries from byte zero instead of failing once.
            if (part.isFile && part.length() == qwenExpectedSize && sha256File(part) != qwenExpectedSha256) {
                logger.warn("Cached Qwen partial file has the wrong checksum; restarting the download.")
                part.delete()
            }
            var attempt = 0
            var lastError: Exception? = null
            while (attempt < 8 && (!part.isFile || part.length() < qwenExpectedSize)) {
                attempt++
                val offset = if (part.isFile) part.length() else 0L
                var connection: HttpURLConnection? = null
                try {
                    val conn = openTrustedQwenConnection(qwenDownloadUrl, offset.takeIf { it > 0 })
                    connection = conn
                    val code = conn.responseCode

                    if (offset > 0 && code == HttpURLConnection.HTTP_OK) {
                        // This host ignored Range; restart from byte zero rather than append a duplicate body.
                        part.delete()
                        continue
                    }
                    if (offset > 0 && code != HttpURLConnection.HTTP_PARTIAL) {
                        throw GradleException("Qwen server did not resume the file (HTTP $code).")
                    }
                    if (offset == 0L && code !in 200..299) {
                        throw GradleException("Qwen server returned HTTP $code.")
                    }
                    if (code == HttpURLConnection.HTTP_PARTIAL) {
                        val match = Regex("""^bytes (\d+)-(\d+)/(\d+)$""")
                            .matchEntire(conn.getHeaderField("Content-Range").orEmpty())
                            ?: throw GradleException("Qwen server returned an invalid Content-Range.")
                        val rangeStart = match.groupValues[1].toLong()
                        val rangeEnd = match.groupValues[2].toLong()
                        val rangeTotal = match.groupValues[3].toLong()
                        if (rangeStart != offset || rangeEnd < rangeStart ||
                            rangeEnd >= qwenExpectedSize || rangeTotal != qwenExpectedSize) {
                            throw GradleException("Qwen server resumed from the wrong byte offset.")
                        }
                    }

                    RandomAccessFile(part, "rw").use { output ->
                        output.seek(if (code == HttpURLConnection.HTTP_PARTIAL) offset else 0L)
                        conn.inputStream.use { input ->
                            val buffer = ByteArray(1024 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                                if (output.filePointer > qwenExpectedSize) {
                                    throw GradleException("Qwen download is larger than the pinned file size.")
                                }
                            }
                        }
                    }
                    if (part.length() == qwenExpectedSize) break
                    throw IOException("Qwen download ended at ${part.length()} of $qwenExpectedSize bytes.")
                } catch (e: Exception) {
                    lastError = e
                    logger.warn("Qwen download attempt $attempt failed: ${e.message}")
                    if (attempt < 8) Thread.sleep(2_000L * attempt)
                } finally {
                    connection?.disconnect()
                }
            }

            if (!part.isFile || part.length() != qwenExpectedSize) {
                throw GradleException("Could not download the complete Qwen model after 8 attempts.", lastError)
            }
            val digest = sha256File(part)
            if (digest != qwenExpectedSha256) {
                part.delete()
                throw GradleException("Qwen SHA-256 mismatch: expected $qwenExpectedSha256, got $digest.")
            }
            if (target.exists() && !target.delete()) throw GradleException("Could not replace old Qwen model asset.")
            if (!part.renameTo(target)) throw GradleException("Could not place verified Qwen model in generated assets.")
        }

        // Preserve the model's Apache 2.0 license in the APK alongside the weights.
        if (!license.isFile || license.length() < 5_000L) {
            val licenseUrl = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/$qwenRevision/LICENSE"
            val temporary = File(license.parentFile, "QWEN-APACHE-2.0.txt.part")
            val licenseConnection = openTrustedQwenConnection(licenseUrl, readTimeoutMs = 45_000)
            try {
                licenseConnection.inputStream.use { input ->
                    temporary.outputStream().buffered().use { output -> input.copyTo(output) }
                }
            } finally {
                licenseConnection.disconnect()
            }
            if (temporary.length() < 5_000L) throw GradleException("Could not fetch the Qwen Apache 2.0 license.")
            if (license.exists()) license.delete()
            if (!temporary.renameTo(license)) throw GradleException("Could not save Qwen license.")
        }
        logger.lifecycle("Verified bundled Qwen model: ${target.length()} bytes, SHA-256 $qwenExpectedSha256")
    }
}

// Only the preloaded variant downloads Qwen; normal debug/release builds stay small.
tasks.configureEach {
    // The asset merger and every AGP lint task for the preloaded variant read this generated directory.
    // Declare the producer dependency for each consumer to satisfy Gradle's task validation.
    val taskName = name.lowercase()
    if (name == "mergePreloadedAssets" ||
        (taskName.contains("preloaded") && taskName.contains("lint"))) {
        dependsOn(preparePreloadedQwen)
    }
}

val sherpaVersion = "1.13.8"
val sherpaAar = file("libs/sherpa-onnx-$sherpaVersion.aar")
val sherpaSha256 = "633c24321e06b1fe79feafa03ea16cbc0f8a286641e2da3559bac91bdb13bd96"

val fetchSherpaOnnx by tasks.registering {
    description = "Downloads the sherpa-onnx Android library from its GitHub releases."
    outputs.file(sherpaAar)
    onlyIf { !sherpaAar.exists() }
    doLast {
        val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaVersion/sherpa-onnx-$sherpaVersion.aar"
        logger.lifecycle("Downloading $url")
        val part = File(sherpaAar.path + ".part")
        sherpaAar.parentFile.mkdirs()
        URI(url).toURL().openStream().use { input -> part.outputStream().use { input.copyTo(it) } }
        val digest = MessageDigest.getInstance("SHA-256").digest(part.readBytes())
            .joinToString("") { "%02x".format(it) }
        if (digest != sherpaSha256) {
            part.delete()
            throw GradleException("sherpa-onnx download is corrupt (sha256 $digest)")
        }
        part.renameTo(sherpaAar)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.1")
    // Claude (official Anthropic Java SDK)
    implementation("com.anthropic:anthropic-java:2.34.0")
    // Kokoro voice, "Hey Jarvis" and offline speech recognition: the official sherpa-onnx Android build,
    // downloaded on the first build (too big to keep in git).
    implementation(files(sherpaAar).builtBy(fetchSherpaOnnx))
    implementation("org.apache.commons:commons-compress:1.27.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.1")
}
