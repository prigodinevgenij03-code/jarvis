package com.jarvis.assistant.voice

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.apache.commons.compress.archivers.ArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Downloads and unpacks the on-device voice models. */
object ModelDownloader {
    private const val MAX_ARCHIVE_BYTES = 512L * 1024 * 1024
    private const val MAX_UNPACKED_BYTES = 512L * 1024 * 1024
    private const val MAX_ARCHIVE_ENTRIES = 20_000
    private val http = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Optional English keyword model for user-defined English wake phrases (about 17 MB). */
    fun downloadWakeWord(context: Context, progress: (Int) -> Unit) {
        download(context, WakeModel.URL, WakeModel.dir(context), progress, ::openTarBz2, WAKE_SHA256)
        prune(WakeModel.dir(context), WakeModel.KEEP_FILES)
    }

    /** Russian offline speech recognition and wake phrase detection (about 123 MB archive, 138 MB unpacked). */
    fun downloadSpeech(context: Context, progress: (Int) -> Unit) {
        download(context, SpeechModel.URL, SpeechModel.dir(context), progress, ::openTarBz2, SPEECH_SHA256)
        prune(SpeechModel.dir(context), SpeechModel.KEEP_FILES)
    }

    /** Deletes everything in [dir] except [keep] (sample audio, unused model variants). */
    internal fun prune(dir: File, keep: Set<String>) =
        dir.walkBottomUp().filter { it != dir && it.name !in keep }.forEach { it.delete() }

    /** Optional English-only Kokoro voice (about 100 MB). It is not used for Russian replies. */
    fun downloadKokoro(context: Context, progress: (Int) -> Unit) =
        download(context, Kokoro.MODEL_URL, Kokoro.modelDir(context), progress, ::openTarBz2, KOKORO_SHA256)

    /**
     * Only HTTPS GitHub release assets are accepted. Redirects are checked one-by-one rather than delegated to
     * OkHttp, so an asset redirect cannot silently downgrade the model download to HTTP or an unrelated host.
     */
    private fun openVerifiedHttpsDownload(address: String): Response {
        var current = address.toHttpUrlOrNull() ?: throw IOException("Invalid model download URL")
        repeat(7) {
            if (!current.isHttps || !trustedReleaseHost(current.host)) {
                throw IOException("Refusing an untrusted model download address")
            }
            val response = http.newCall(
                Request.Builder().url(current).header("User-Agent", "JarvisAssistant").get().build()
            ).execute()
            if (response.code in REDIRECT_CODES) {
                val location = response.header("Location")
                val next = location?.let(current::resolve)
                response.close()
                if (next == null) throw IOException("Invalid model download redirect")
                current = next
                return@repeat
            }
            if (!response.isSuccessful) {
                val code = response.code
                response.close()
                throw IOException("Download failed: HTTP $code")
            }
            if (!response.request.url.isHttps || !trustedReleaseHost(response.request.url.host)) {
                response.close()
                throw IOException("Model download ended on an untrusted address")
            }
            return response
        }
        throw IOException("Too many model download redirects")
    }

    private fun trustedReleaseHost(host: String): Boolean =
        host == "github.com" || host.endsWith(".githubusercontent.com")

    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    private fun download(
        context: Context,
        url: String,
        target: File,
        progress: (Int) -> Unit,
        open: (InputStream) -> ArchiveInputStream<*>,
        expectedSha256: String,
    ) {
        val tmp = File(context.cacheDir, target.name + ".download")
        try {
            openVerifiedHttpsDownload(url).use { resp ->
                val body = resp.body ?: throw IOException("Empty download")
                val total = body.contentLength()
                if (total > MAX_ARCHIVE_BYTES) throw IOException("Model archive is larger than the allowed size.")
                body.byteStream().use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        var last = -1
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            done += n
                            if (done > MAX_ARCHIVE_BYTES) throw IOException("Model archive is larger than the allowed size.")
                            out.write(buf, 0, n)
                            val pct = if (total > 0) (done * 90 / total).toInt().coerceAtMost(90) else 0
                            if (pct != last) { last = pct; progress(pct) }
                        }
                    }
                }
            }
            val actualSha256 = sha256(tmp)
            if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
                throw IOException("Model archive checksum mismatch. The download was discarded.")
            }
            unpack(tmp, target, open)
            target.resolve(VERIFIED_MARKER).writeText(expectedSha256)
        } finally {
            tmp.delete()
        }
        progress(100)
    }

    /** Unpacks [file] into [target], dropping the archive's top-level folder. */
    internal fun unpack(file: File, target: File, open: (InputStream) -> ArchiveInputStream<*>) {
        val staging = File(target.parentFile, target.name + ".new").apply { deleteRecursively(); mkdirs() }
        val root = staging.canonicalPath + File.separator
        try {
            open(file.inputStream()).use { archive ->
                var entries = 0
                var unpacked = 0L
                while (true) {
                    val entry = archive.nextEntry ?: break
                    entries++
                    if (entries > MAX_ARCHIVE_ENTRIES) throw IOException("Model archive contains too many entries.")
                    val relative = entry.name.substringAfter('/', "")
                    if (relative.isEmpty()) continue
                    val destination = File(staging, relative)
                    if (!destination.canonicalPath.startsWith(root)) throw IOException("Bad archive entry")
                    if (entry.isDirectory) {
                        destination.mkdirs()
                    } else {
                        destination.parentFile?.mkdirs()
                        destination.outputStream().use { out ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val n = archive.read(buffer)
                                if (n < 0) break
                                unpacked += n
                                if (unpacked > MAX_UNPACKED_BYTES) throw IOException("Expanded model archive is larger than the allowed size.")
                                out.write(buffer, 0, n)
                            }
                        }
                    }
                }
            }
            target.deleteRecursively()
            if (!staging.renameTo(target)) throw IOException("Could not install model")
        } finally {
            staging.deleteRecursively()
        }
    }

    internal fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    internal const val VERIFIED_MARKER = ".jarvis-model-verified"
    internal const val WAKE_SHA256 = "f170013b4716e41b62b9bfd809687c207cef798ef9bc6534d524e17af9b6561a"
    internal const val SPEECH_SHA256 = "b9c907450e99a6e5049e279bf18368a17db0bdc5e63b7fa978943138debbe3ae"
    internal const val KOKORO_SHA256 = "c9f0dd393615805b0bab050c340834d5e684e732aec91c0e860cd30e982c08bd"

    internal fun isVerified(target: File, requiredFiles: Set<String>, expectedSha256: String): Boolean =
        runCatching {
            target.resolve(VERIFIED_MARKER).isFile &&
                target.resolve(VERIFIED_MARKER).readText().trim().equals(expectedSha256, ignoreCase = true) &&
                requiredFiles.all { target.resolve(it).isFile }
        }.getOrDefault(false)

    internal fun openTarBz2(input: InputStream): ArchiveInputStream<*> =
        TarArchiveInputStream(BZip2CompressorInputStream(input.buffered()))
}
