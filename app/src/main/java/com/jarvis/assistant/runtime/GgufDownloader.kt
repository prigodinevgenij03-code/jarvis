package com.jarvis.assistant.runtime

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Hugging Face serves model bytes from huggingface.co and its official hf.co CDN/storage hosts.
 * Only these HTTPS host suffixes are trusted; transport and port are checked separately.
 */
internal fun isTrustedModelDownloadHost(host: String): Boolean {
    val normalized = host.lowercase()
    return normalized == "huggingface.co" || normalized.endsWith(".huggingface.co") ||
        normalized == "hf.co" || normalized.endsWith(".hf.co")
}

/**
 * Downloads one large model file (a GGUF) safely: checks free storage first, resumes an interrupted download from
 * where it stopped, follows only trusted HTTPS redirects, and requires an independently pinned SHA-256 plus a GGUF
 * header before the file is put in place. Server-supplied ETags are not trusted as integrity hashes.
 * No Android classes, so it is unit-tested on the JVM. Call [download] from a background thread.
 */
class GgufDownloader(
    private val url: String,
    private val dest: File,
    /** Overrides what the server reports. */
    private val expectedSha256: String? = null,
    private val expectedSize: Long? = null,
    // Android callers must inject StorageManager#getAllocatableBytes; the JVM-only fallback is not used by production.
    private val freeSpace: () -> Long = { Long.MAX_VALUE },
    private val connectTimeoutMs: Int = 25_000,
    private val readTimeoutMs: Int = 90_000,
    private val maxAttempts: Int = 7,
    private val retryPauseMs: Long = 2_000L,
    /** Allows loopback HTTP only in JVM tests. Production downloads must use trusted HTTPS hosts. */
    internal val allowInsecureLocalhostForTests: Boolean = false,
) {
    sealed interface Result {
        data class Ok(val file: File, val alreadyPresent: Boolean) : Result
        data class Failed(val reason: String, val retryable: Boolean) : Result
        data object Cancelled : Result
    }

    private class Remote(val size: Long?)

    @Volatile private var cancelled = false
    fun cancel() { cancelled = true }

    private val part = File(dest.path + ".part")
    private val marker = File(dest.path + ".ok")

    /** True only when the file still matches the pinned checksum recorded by this app. */
    fun isComplete(): Boolean {
        val sha = expectedSha256?.lowercase()?.takeIf { SHA256_PATTERN.matches(it) } ?: return false
        if (!dest.isFile || !marker.isFile) return false
        val length = dest.length()
        if (length <= 0 || (expectedSize != null && length != expectedSize) ||
            marker.readText().trim() != "$length:$sha" || !hasGgufHeader(dest)) return false
        val stamp = "$length:${dest.lastModified()}:${marker.lastModified()}:$sha"
        val path = dest.absolutePath
        if (verifiedFiles[path] == stamp) return true
        if (sha256Of(dest) != sha) {
            marker.delete()
            verifiedFiles.remove(path)
            return false
        }
        verifiedFiles[path] = stamp
        return true
    }

    fun download(onProgress: (done: Long, total: Long) -> Unit = { _, _ -> }, onPhase: (String) -> Unit = {}): Result {
        cancelled = false
        if (isComplete()) return Result.Ok(dest, alreadyPresent = true)
        dest.absoluteFile.parentFile?.mkdirs()

        val sha = expectedSha256?.lowercase()?.takeIf { SHA256_PATTERN.matches(it) }
            ?: return Result.Failed("This model source has no valid pinned SHA-256 checksum.", false)

        // A pinned size avoids a separate network round-trip before a 1+ GB download.
        // For generic models without a pinned size, metadata lookup itself is retried.
        onPhase("Checking the download")
        val remote = if (expectedSize == null) {
            try {
                fetchRemoteWithRetry(onPhase)
            } catch (e: IOException) {
                return Result.Failed("Can't reach the download server after retries: ${e.message}", true)
            }
        } else null
        if (cancelled) return Result.Cancelled
        val total = expectedSize ?: remote?.size ?: return Result.Failed("The server did not say how big the file is.", true)
        if (total <= 0 || total > MAX_MODEL_BYTES) {
            return Result.Failed("The model file size is outside the allowed limit.", false)
        }

        val have = if (part.isFile) part.length() else 0L
        if (have > total) part.delete()
        val needed = total - (if (part.isFile) part.length() else 0L) + SPACE_MARGIN
        if (freeSpace() < needed) {
            return Result.Failed("Not enough storage: about ${needed / 1_000_000} MB free space is needed.", false)
        }

        var attempt = 0
        var lastError = "unknown error"
        while (attempt < maxAttempts) {
            if (cancelled) return Result.Cancelled
            attempt++
            onPhase("Downloading")
            try {
                if (!fetchInto(part, total, onProgress)) return Result.Cancelled
                break
            } catch (e: IOException) {
                lastError = e.message ?: e.javaClass.simpleName
                if (attempt >= maxAttempts) return Result.Failed("The download was interrupted ($lastError). It will resume from where it stopped.", true)
                onPhase("Connection lost, retrying")
                if (!pause(retryPauseMs * attempt)) return Result.Cancelled
            }
        }

        onPhase("Verifying")
        onProgress(total, total)
        if (part.length() != total) {
            part.delete()
            return Result.Failed("The downloaded file has the wrong size.", true)
        }
        if (!hasGgufHeader(part)) {
            part.delete()
            return Result.Failed("The downloaded file is not a model file.", true)
        }
        if (sha256Of(part) != sha) {
            part.delete()
            return Result.Failed("The downloaded file is corrupted (checksum mismatch). Please try again.", true)
        }
        marker.delete()
        verifiedFiles.remove(dest.absolutePath)
        if (dest.exists() && !dest.delete()) return Result.Failed("Could not replace the old model file.", false)
        if (!part.renameTo(dest)) return Result.Failed("Could not save the model file.", false)
        marker.writeText("${dest.length()}:$sha")
        verifiedFiles[dest.absolutePath] = "${dest.length()}:${dest.lastModified()}:${marker.lastModified()}:$sha"
        return Result.Ok(dest, alreadyPresent = false)
    }

    // ---- network ----

    private fun open(target: String, method: String, rangeFrom: Long?, forceRange: Boolean = false): HttpURLConnection {
        var current = target
        repeat(MAX_REDIRECTS) {
            val uri = runCatching { URI(current) }.getOrElse { throw IOException("Invalid model download URL") }
            val host = uri.host?.lowercase() ?: throw IOException("Model download URL has no host")
            // The model source and its file-serving redirects must stay on standard HTTPS.
            // A trusted hostname on an arbitrary port is not part of the pinned download origin.
            val trustedHttps = uri.scheme.equals("https", true) &&
                (uri.port == -1 || uri.port == 443) && trustedDownloadHost(host)
            val testLoopback = allowInsecureLocalhostForTests && uri.scheme.equals("http", true) &&
                host in setOf("localhost", "127.0.0.1", "::1")
            if (uri.rawUserInfo != null || (!trustedHttps && !testLoopback)) {
                throw IOException("Refusing an untrusted model download address")
            }
            val c = URL(current).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = connectTimeoutMs
            c.readTimeout = readTimeoutMs
            c.requestMethod = method
            c.setRequestProperty("User-Agent", "JarvisAssistant")
            if (rangeFrom != null && (rangeFrom > 0 || forceRange)) c.setRequestProperty("Range", if (rangeFrom == 0L) "bytes=0-0" else "bytes=$rangeFrom-")
            val code = c.responseCode
            if (code in REDIRECT_CODES) {
                val location = c.getHeaderField("Location") ?: throw IOException("Redirect without a location")
                c.disconnect()
                current = runCatching { uri.resolve(location).toString() }
                    .getOrElse { throw IOException("Invalid model download redirect") }
                return@repeat
            }
            if (code !in 200..299) {
                c.disconnect()
                throw IOException("The server answered HTTP $code")
            }
            return c
        }
        throw IOException("Too many redirects")
    }

    /**
     * Resolve the final file size with a one-byte ranged GET. Some Hugging Face/Xet
     * endpoints reject HEAD or omit Content-Length on redirected responses, while
     * a ranged GET is supported by the actual file-serving path.
     */
    private fun fetchRemoteWithRetry(onPhase: (String) -> Unit): Remote? {
        var lastError: IOException? = null
        for (attempt in 1..maxAttempts) {
            if (cancelled) return null
            try {
                return fetchRemote()
            } catch (e: IOException) {
                lastError = e
                if (attempt == maxAttempts) break
                onPhase("Connection lost, retrying")
                if (!pause(retryPauseMs * attempt)) return null
            }
        }
        throw lastError ?: IOException("Unable to read model size")
    }

    private fun fetchRemote(): Remote {
        val c = open(url, "GET", 0L, forceRange = true)
        return try {
            val contentRange = Regex("""^bytes\s+\d+-\d+/(\d+)$""", RegexOption.IGNORE_CASE)
                .matchEntire(c.getHeaderField("Content-Range").orEmpty())
                ?.groupValues?.get(1)?.toLongOrNull()
            val size = contentRange
                ?: c.getHeaderField("X-Linked-Size")?.toLongOrNull()
                ?: c.getHeaderField("Content-Length")?.toLongOrNull()?.takeIf { c.responseCode == 200 }
            Remote(size)
        } finally {
            c.disconnect()
        }
    }

    private fun trustedDownloadHost(host: String): Boolean = isTrustedModelDownloadHost(host)

    /** Returns false if cancelled. Throws IOException when the connection drops. */
    private fun fetchInto(target: File, total: Long, onProgress: (Long, Long) -> Unit): Boolean {
        var done = if (target.isFile) target.length() else 0L
        if (done == total) return true
        val c = open(url, "GET", done)
        try {
            val code = c.responseCode
            if (code == 200 && done > 0) { target.delete(); done = 0 } // server ignored the Range header: start over
            else if (code != 200 && code != 206) throw IOException("The server answered $code")
            if (code == 206) {
                val range = Regex("""^bytes (\d+)-(\d+)/(\d+)$""")
                    .matchEntire(c.getHeaderField("Content-Range").orEmpty())
                    ?: throw IOException("The server returned an invalid Content-Range header")
                val start = range.groupValues[1].toLong()
                val end = range.groupValues[2].toLong()
                val reportedTotal = range.groupValues[3].toLong()
                if (start != done || reportedTotal != total || end < start || end >= total) {
                    throw IOException("The server resumed from the wrong place")
                }
            }
            RandomAccessFile(target, "rw").use { out ->
                out.seek(done)
                c.inputStream.use { input ->
                    val buf = ByteArray(64 * 1024)
                    var lastReport = 0L
                    while (true) {
                        if (cancelled) return false
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (done - lastReport >= 256 * 1024 || done == total) { lastReport = done; onProgress(done, total) }
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        if (done < total) throw IOException("Connection closed early")
        return true
    }

    private fun pause(ms: Long): Boolean {
        var waited = 0L
        while (waited < ms) {
            if (cancelled) return false
            Thread.sleep(50)
            waited += 50
        }
        return true
    }

    companion object {
        private const val MAX_REDIRECTS = 6
        private const val SPACE_MARGIN = 64L * 1024 * 1024
        private const val MAX_MODEL_BYTES = 2L * 1024 * 1024 * 1024
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val SHA256_PATTERN = Regex("[0-9a-f]{64}")
        private val verifiedFiles = ConcurrentHashMap<String, String>()

        fun hasGgufHeader(f: File): Boolean = try {
            f.inputStream().use { s -> val h = ByteArray(4); s.read(h) == 4 && String(h, Charsets.US_ASCII) == "GGUF" }
        } catch (_: IOException) {
            false
        }

        fun sha256Of(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { s ->
                val buf = ByteArray(1 shl 20)
                while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
