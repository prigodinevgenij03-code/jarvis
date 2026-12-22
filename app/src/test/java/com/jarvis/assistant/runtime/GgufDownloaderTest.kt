package com.jarvis.assistant.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class GgufDownloaderTest {
    private val body: ByteArray = ByteArray(700_000).also { java.util.Random(1).nextBytes(it); "GGUF".toByteArray().copyInto(it) }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** A tiny HTTP server: HEAD/GET, Range, optional redirect, optional connection cut, custom checksum header. */
    private class Server(
        val data: ByteArray,
        val linkedSha: String?,
        var cutFirstGetAfter: Long = -1,
        val redirect: Boolean = false,
        val redirectLocation: String? = null,
        var metadataFailuresRemaining: Int = 0,
    ) {
        val ss = ServerSocket(0)
        val requests = CopyOnWriteArrayList<String>()
        private var gets = 0
        val base get() = "http://127.0.0.1:${ss.localPort}"

        init {
            thread(isDaemon = true) {
                while (!ss.isClosed) {
                    try { ss.accept().use { handle(it) } } catch (_: Exception) { }
                }
            }
        }

        private fun handle(s: java.net.Socket) {
            val r = s.getInputStream().bufferedReader()
            val line = r.readLine() ?: return
            val headers = HashMap<String, String>()
            while (true) { val h = r.readLine() ?: break; if (h.isEmpty()) break; headers[h.substringBefore(':').lowercase()] = h.substringAfter(':').trim() }
            val (method, path) = line.split(' ').let { it[0] to it[1] }
            requests += "$method $path ${headers["range"].orEmpty()}".trim()
            val out = s.getOutputStream()
            if (redirect && path == "/model.gguf") {
                out.write("HTTP/1.1 302 Found\r\nLocation: ${redirectLocation ?: "/cdn/model.gguf"}\r\nContent-Length: 0\r\nConnection: close\r\n".toByteArray())
                if (linkedSha != null) out.write("X-Linked-Size: ${data.size}\r\nX-Linked-ETag: \"$linkedSha\"\r\n".toByteArray())
                out.write("\r\n".toByteArray()); out.flush(); return
            }
            val rangeHeader = headers["range"]
            if (rangeHeader == "bytes=0-0" && metadataFailuresRemaining > 0) {
                metadataFailuresRemaining--
                out.write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
                return
            }
            val from = rangeHeader?.substringAfter("bytes=")?.substringBefore('-')?.toLongOrNull() ?: 0L
            val requestedEnd = rangeHeader?.substringAfter('-')?.toLongOrNull()
            val end = requestedEnd?.coerceAtMost(data.size.toLong() - 1) ?: (data.size.toLong() - 1)
            val slice = data.copyOfRange(from.toInt(), (end + 1).toInt())
            val status = if (rangeHeader != null) "206 Partial Content" else "200 OK"
            val sb = StringBuilder("HTTP/1.1 $status\r\nContent-Length: ${slice.size}\r\nConnection: close\r\n")
            if (rangeHeader != null) sb.append("Content-Range: bytes $from-$end/${data.size}\r\n")
            if (linkedSha != null && !redirect) sb.append("X-Linked-Size: ${data.size}\r\nX-Linked-ETag: \"$linkedSha\"\r\n")
            sb.append("\r\n")
            out.write(sb.toString().toByteArray())
            if (method == "HEAD") { out.flush(); return }
            // The one-byte metadata probe must not count as a model download attempt.
            if (rangeHeader == "bytes=0-0") { out.write(slice); out.flush(); return }
            gets++
            if (gets == 1 && cutFirstGetAfter >= 0) { out.write(slice, 0, cutFirstGetAfter.toInt()); out.flush(); return }
            out.write(slice); out.flush()
        }

        fun close() = ss.close()
    }

    private fun tmp(): File = File.createTempFile("gguf", "dir").let { it.delete(); it.mkdirs(); it }

    /** Test-only loopback transport with an independently pinned fixture checksum. */
    private fun downloader(
        url: String,
        dest: File,
        expectedSha256: String = sha(body),
        expectedSize: Long? = body.size.toLong(),
        freeSpace: () -> Long = { dest.absoluteFile.parentFile?.usableSpace ?: 0L },
    ) = GgufDownloader(
        url = url,
        dest = dest,
        expectedSha256 = expectedSha256,
        expectedSize = expectedSize,
        freeSpace = freeSpace,
        retryPauseMs = 10,
        allowInsecureLocalhostForTests = true,
    )

    @Test fun acceptsOfficialHuggingFaceCdnSuffixesButRejectsLookalikes() {
        listOf(
            "huggingface.co",
            "models.huggingface.co",
            "cdn-lfs-us-1.hf.co",
            "us.aws.cdn.hf.co",
            "cas-server.xethub.hf.co",
            "transfer.xethub-eu.hf.co",
        ).forEach { host ->
            assertTrue("$host must be a trusted Hugging Face model host", isTrustedModelDownloadHost(host))
        }
        listOf(
            "example.com",
            "hf.co.attacker.example",
            "huggingface.co.attacker.example",
            "evil-hf.co",
        ).forEach { host ->
            assertFalse("$host must not be trusted", isTrustedModelDownloadHost(host))
        }
    }

    @Test fun downloadsVerifiesAndNeverDownloadsTwice() {
        val srv = Server(body, sha(body)); val dir = tmp()
        try {
            val d = downloader("${srv.base}/model.gguf", File(dir, "m.gguf"))
            val progress = ArrayList<Long>()
            val r = d.download({ done, _ -> progress += done })
            assertTrue(r.toString(), r is GgufDownloader.Result.Ok && !(r as GgufDownloader.Result.Ok).alreadyPresent)
            assertTrue("model download must not use HEAD: ${srv.requests}", srv.requests.none { it.startsWith("HEAD") })
            assertTrue("pinned size must skip the separate metadata probe: ${srv.requests}", srv.requests.none { "bytes=0-0" in it })
            assertEquals(sha(body), GgufDownloader.sha256Of(File(dir, "m.gguf")))
            assertTrue(progress.isNotEmpty() && progress.last() == body.size.toLong())
            val gets = srv.requests.count { it.startsWith("GET") }
            val again = downloader("${srv.base}/model.gguf", File(dir, "m.gguf")).download()
            assertTrue(again is GgufDownloader.Result.Ok && (again as GgufDownloader.Result.Ok).alreadyPresent)
            assertEquals(gets, srv.requests.count { it.startsWith("GET") })
        } finally { srv.close() }
    }

    @Test fun retriesTemporaryFailuresDuringMetadataLookup() {
        val srv = Server(body, sha(body), metadataFailuresRemaining = 2)
        val dir = tmp()
        try {
            val r = downloader(
                "${srv.base}/model.gguf",
                File(dir, "m.gguf"),
                expectedSize = null,
            ).download()
            assertTrue(r.toString(), r is GgufDownloader.Result.Ok)
            val probes = srv.requests.filter { "bytes=0-0" in it }
            assertEquals("metadata should be retried twice before succeeding: ${srv.requests}", 3, probes.size)
            assertEquals(sha(body), GgufDownloader.sha256Of(File(dir, "m.gguf")))
        } finally { srv.close() }
    }

    @Test fun resumesAfterTheConnectionDrops() {
        val srv = Server(body, sha(body), cutFirstGetAfter = 250_000); val dir = tmp()
        try {
            val r = downloader("${srv.base}/model.gguf", File(dir, "m.gguf")).download()
            assertTrue(r.toString(), r is GgufDownloader.Result.Ok)
            assertEquals(sha(body), GgufDownloader.sha256Of(File(dir, "m.gguf")))
            val ranged = srv.requests.filter { it.startsWith("GET") && "bytes=" in it && !it.endsWith("bytes=0-0") }
            assertTrue("expected a resumed Range request, got ${srv.requests}", ranged.isNotEmpty())
            assertTrue(ranged.first().substringAfter("bytes=").substringBefore('-').toLong() in 1..body.size.toLong())
        } finally { srv.close() }
    }

    @Test fun aCorruptFileIsRejectedAndRemoved() {
        val srv = Server(body, sha("different".toByteArray())); val dir = tmp()
        try {
            val r = downloader("${srv.base}/model.gguf", File(dir, "m.gguf"), expectedSha256 = sha("different".toByteArray())).download()
            assertTrue(r.toString(), r is GgufDownloader.Result.Failed && (r as GgufDownloader.Result.Failed).retryable)
            assertFalse(File(dir, "m.gguf").exists())
            assertFalse(File(dir, "m.gguf.part").exists())
        } finally { srv.close() }
    }

    @Test fun notEnoughStorageStopsBeforeDownloading() {
        val srv = Server(body, sha(body)); val dir = tmp()
        try {
            val r = downloader("${srv.base}/model.gguf", File(dir, "m.gguf"), freeSpace = { 10_000L }).download()
            assertTrue(r.toString(), r is GgufDownloader.Result.Failed && !(r as GgufDownloader.Result.Failed).retryable)
            assertTrue((r as GgufDownloader.Result.Failed).reason.contains("storage"))
            assertEquals(0, srv.requests.count { it.startsWith("GET") && "bytes=" !in it })
        } finally { srv.close() }
    }

    @Test fun aFileThatIsNotAModelIsRejected() {
        val junk = ByteArray(300_000) { 7 }
        val srv = Server(junk, sha(junk)); val dir = tmp()
        try {
            val r = downloader("${srv.base}/model.gguf", File(dir, "m.gguf"), expectedSha256 = sha(junk), expectedSize = junk.size.toLong()).download()
            assertTrue(r.toString(), r is GgufDownloader.Result.Failed)
            assertFalse(File(dir, "m.gguf").exists())
        } finally { srv.close() }
    }

    @Test fun followsRedirectsAndReadsTheChecksumFromTheFirstResponse() {
        val srv = Server(body, sha(body), redirect = true); val dir = tmp()
        try {
            val r = downloader("${srv.base}/model.gguf", File(dir, "m.gguf")).download()
            assertTrue(r.toString(), r is GgufDownloader.Result.Ok)
            assertTrue(srv.requests.any { it.contains("/cdn/model.gguf") })
        } finally { srv.close() }
    }

    @Test fun cancelKeepsThePartialFileForLater() {
        val srv = Server(body, sha(body)); val dir = tmp()
        try {
            val d = downloader("${srv.base}/model.gguf", File(dir, "m.gguf"))
            val r = d.download({ done, _ -> if (done > 100_000) d.cancel() })
            assertEquals(GgufDownloader.Result.Cancelled, r)
            assertTrue(File(dir, "m.gguf.part").length() > 0)
            assertFalse(File(dir, "m.gguf").exists())
            val done = downloader("${srv.base}/model.gguf", File(dir, "m.gguf")).download()
            assertTrue(done.toString(), done is GgufDownloader.Result.Ok)
            assertEquals(sha(body), GgufDownloader.sha256Of(File(dir, "m.gguf")))
        } finally { srv.close() }
    }

    @Test fun refusesRedirectToUntrustedHost() {
        val srv = Server(
            body,
            sha(body),
            redirect = true,
            redirectLocation = "https://example.com/model.gguf",
        )
        val dir = tmp()
        try {
            val r = downloader("${srv.base}/model.gguf", File(dir, "m.gguf")).download()
            assertTrue(r.toString(), r is GgufDownloader.Result.Failed)
            assertFalse(File(dir, "m.gguf").exists())
            assertTrue(
                "the downloader must refuse the redirect before contacting the target: ${srv.requests}",
                srv.requests.all { it.startsWith("GET /model.gguf") },
            )
        } finally { srv.close() }
    }

    @Test fun refusesTrustedHostOnUnexpectedPort() {
        val srv = Server(
            body,
            sha(body),
            redirect = true,
            redirectLocation = "https://huggingface.co:444/model.gguf",
        )
        val dir = tmp()
        try {
            val r = downloader("${srv.base}/model.gguf", File(dir, "m.gguf")).download()
            assertTrue(r.toString(), r is GgufDownloader.Result.Failed)
            assertFalse(File(dir, "m.gguf").exists())
            assertTrue(
                "the downloader must reject a trusted hostname on a nonstandard port: ${srv.requests}",
                srv.requests.all { it.startsWith("GET /model.gguf") },
            )
        } finally { srv.close() }
    }

    @Test fun refusesRedirectThatDowngradesTrustedHostToHttp() {
        val srv = Server(
            body,
            sha(body),
            redirect = true,
            redirectLocation = "http://huggingface.co/model.gguf",
        )
        val dir = tmp()
        try {
            val r = downloader("${srv.base}/model.gguf", File(dir, "m.gguf")).download()
            assertTrue(r.toString(), r is GgufDownloader.Result.Failed)
            assertFalse(File(dir, "m.gguf").exists())
            assertTrue(
                "the downloader must reject an HTTPS-to-HTTP redirect: ${srv.requests}",
                srv.requests.all { it.startsWith("GET /model.gguf") },
            )
        } finally { srv.close() }
    }

    @Test fun plainHttpToARemoteHostIsRefused() {
        val r = GgufDownloader("http://example.com/model.gguf", File(tmp(), "m.gguf"), expectedSha256 = sha(body), retryPauseMs = 10).download()
        assertTrue(r.toString(), r is GgufDownloader.Result.Failed)
    }
}
