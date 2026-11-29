package suwayomi.tachidesk.global.impl.solver

import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext

data class GithubAsset(
    val name: String,
    val url: String,
    val size: Long,
)

data class GithubRelease(
    val tag: String,
    val assets: List<GithubAsset>,
    /** the source of the tag as a zip */
    val sourceZipUrl: String,
) {
    /** `v3.5.2` -> `3.5.2` */
    val version: String get() = tag.removePrefix("v")
}

@Serializable
private data class GhAsset(
    val name: String,
    @SerialName("browser_download_url") val url: String,
    val size: Long = 0,
)

@Serializable
private data class GhRelease(
    @SerialName("tag_name") val tag: String,
    @SerialName("zipball_url") val zipUrl: String = "",
    val assets: List<GhAsset> = emptyList(),
)

/** Looks up, downloads and unpacks the releases of the solvers. Blocking: call it from an IO dispatcher. */
internal object SolverDownloads {
    private val json = Json { ignoreUnknownKeys = true }
    private val http: HttpClient =
        HttpClient
            .newBuilder()
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .connectTimeout(Duration.ofSeconds(20))
            .build()

    private fun request(url: String): HttpRequest =
        HttpRequest
            .newBuilder(URI(url))
            .header("User-Agent", "tsundoku-server")
            .header("Accept", "application/vnd.github+json, application/octet-stream")
            .timeout(Duration.ofMinutes(2))
            .build()

    /** The newest published release of `owner/name`. */
    fun latestRelease(repo: String): GithubRelease {
        val response = http.send(request("https://api.github.com/repos/$repo/releases/latest"), HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == 200) { "GitHub answered ${response.statusCode()} for the latest release of $repo" }
        val release = json.decodeFromString<GhRelease>(response.body())
        return GithubRelease(
            tag = release.tag,
            assets = release.assets.map { GithubAsset(it.name, it.url, it.size) },
            sourceZipUrl = release.zipUrl,
        )
    }

    /** Whether something answers at [url] at all (any HTTP status). */
    fun isAnswering(url: String): Boolean =
        try {
            val request = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(3)).GET().build()
            http.send(request, HttpResponse.BodyHandlers.discarding())
            true
        } catch (_: Exception) {
            false
        }

    /** Saves [url] to [target]; [onProgress] gets the fraction when the size is known. */
    suspend fun download(
        url: String,
        target: File,
        onProgress: (Double?) -> Unit,
    ) {
        val response = http.send(request(url), HttpResponse.BodyHandlers.ofInputStream())
        check(response.statusCode() == 200) { "Downloading ${target.name} failed: HTTP ${response.statusCode()}" }
        val total = response.headers().firstValueAsLong("Content-Length").orElse(-1)
        var done = 0L
        var lastReport = 0L
        response.body().use { input ->
            target.outputStream().buffered().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    done += read
                    val now = System.nanoTime()
                    if (now - lastReport > 200_000_000L) {
                        lastReport = now
                        onProgress(if (total > 0) done.toDouble() / total else null)
                    }
                }
            }
        }
        onProgress(if (total > 0) 1.0 else null)
    }

    /**
     * Unpacks a `.zip` or `.tar.gz` into [into]. With [stripTopFolder] the single folder that such archives usually
     * start with is left out.
     */
    suspend fun extract(
        archive: File,
        into: File,
        stripTopFolder: Boolean,
        onProgress: (Double) -> Unit,
    ) {
        into.mkdirs()
        val root = into.canonicalFile
        fun targetOf(entryName: String): File? {
            // archives usually start with one folder; some (uv for Windows) are flat
            val name = if (stripTopFolder && '/' in entryName) entryName.substringAfter('/') else entryName
            if (name.isBlank()) return null
            val out = File(root, name).canonicalFile
            // an entry must not leave the folder (zip slip)
            check(out.path == root.path || out.path.startsWith(root.path + File.separator)) { "Unsafe path in the archive: $entryName" }
            return out
        }

        if (archive.name.endsWith(".zip", ignoreCase = true)) {
            ZipFile(archive).use { zip ->
                val entries = zip.entries().toList()
                val total = entries.sumOf { it.size.coerceAtLeast(0) }.coerceAtLeast(1)
                var done = 0L
                for (entry in entries) {
                    coroutineContext.ensureActive()
                    val out = targetOf(entry.name)
                    if (out != null) {
                        if (entry.isDirectory) {
                            out.mkdirs()
                        } else {
                            out.parentFile.mkdirs()
                            zip.getInputStream(entry).use { input -> out.outputStream().buffered().use { input.copyTo(it) } }
                        }
                    }
                    done += entry.size.coerceAtLeast(0)
                    onProgress((done.toDouble() / total).coerceAtMost(1.0))
                }
            }
            return
        }

        // .tar.gz: the progress is how much of the compressed file has been read
        val size = archive.length().coerceAtLeast(1)
        val counting = CountingInputStream(archive.inputStream().buffered())
        TarArchiveInputStream(GzipCompressorInputStream(counting)).use { tar ->
            while (true) {
                coroutineContext.ensureActive()
                val entry = tar.nextEntry ?: break
                val out = targetOf(entry.name) ?: continue
                when {
                    entry.isDirectory -> out.mkdirs()

                    entry.isSymbolicLink -> {
                        out.parentFile.mkdirs()
                        runCatching { Files.createSymbolicLink(out.toPath(), Path.of(entry.linkName)) }
                    }

                    else -> {
                        out.parentFile.mkdirs()
                        out.outputStream().buffered().use { tar.copyTo(it) }
                        if (entry.mode and EXECUTE_BIT != 0) out.setExecutable(true, false)
                    }
                }
                onProgress((counting.count.toDouble() / size).coerceAtMost(1.0))
            }
        }
    }

    private const val EXECUTE_BIT = 0b001_000_000

    private class CountingInputStream(
        input: InputStream,
    ) : FilterInputStream(input) {
        var count = 0L
            private set

        override fun read(): Int = super.read().also { if (it >= 0) count++ }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int = super.read(b, off, len).also { if (it > 0) count += it }
    }
}
