package suwayomi.tachidesk.global.impl.solver

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.ensureActive
import suwayomi.tachidesk.graphql.types.ChallengeSolver
import suwayomi.tachidesk.graphql.types.ChallengeSolverPhase
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

internal typealias Report = (phase: ChallengeSolverPhase, fraction: Double?, message: String?) -> Unit

internal data class LaunchSpec(
    val command: List<String>,
    val workDir: File,
    val env: Map<String, String>,
)

/** How one challenge solver is downloaded, set up and started. */
internal interface SolverInstaller {
    val solver: ChallengeSolver
    val displayName: String

    /** the folder in the data folder (`solvers/<dirName>`) */
    val dirName: String
    val repo: String

    /** how long it may take until it answers after it was started (the first start can set things up) */
    val startTimeout: Duration

    /** why this machine can not run it, or null */
    fun unsupportedReason(): String?

    /** Downloads and sets up [release] in [into] (empty); [shared] is a folder that all versions share (caches). */
    suspend fun install(
        release: GithubRelease,
        into: File,
        shared: File,
        report: Report,
    )

    fun launch(
        installDir: File,
        shared: File,
        host: String,
        port: Int,
        version: String,
    ): LaunchSpec
}

private val osName = System.getProperty("os.name").lowercase()
private val osArch = System.getProperty("os.arch").lowercase()
internal val isWindows = osName.contains("win")
private val isMac = osName.contains("mac")
private val isLinux = osName.contains("linux")
private val isX64 = osArch == "amd64" || osArch == "x86_64"
private val isArm64 = osArch == "aarch64" || osArch == "arm64"

/**
 * Runs a command to the end, its output going to [log]; fails with the end of the output when it does not exit with 0.
 * Used for the steps of an installation.
 */
internal suspend fun runStep(
    command: List<String>,
    workDir: File,
    env: Map<String, String>,
    log: File,
) {
    log.parentFile.mkdirs()
    val process =
        ProcessBuilder(command)
            .directory(workDir)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(log))
            .also { it.environment().putAll(env) }
            .start()
    try {
        while (!process.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            coroutineContext.ensureActive()
        }
    } finally {
        if (process.isAlive) {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
        }
    }
    check(process.exitValue() == 0) {
        "'${command.take(2).joinToString(" ")}' failed (exit ${process.exitValue()}): " + log.readLines().takeLast(8).joinToString(" | ")
    }
}

private fun Process.descendants() = toHandle().descendants()

/** FlareSolverr: the release is a self-contained build that includes its Chrome. */
internal object FlareSolverrInstaller : SolverInstaller {
    override val solver = ChallengeSolver.FLARESOLVERR
    override val displayName = "FlareSolverr"
    override val dirName = "flaresolverr"
    override val repo = "FlareSolverr/FlareSolverr"
    override val startTimeout = 3.minutes

    private val assetName: String? =
        when {
            isWindows && isX64 -> "flaresolverr_windows_x64.zip"
            isLinux && isX64 -> "flaresolverr_linux_x64.tar.gz"
            else -> null
        }

    override fun unsupportedReason(): String? =
        if (assetName == null) {
            "FlareSolverr has no download for this system ($osName, $osArch). Run it yourself and set its address."
        } else {
            null
        }

    override suspend fun install(
        release: GithubRelease,
        into: File,
        shared: File,
        report: Report,
    ) {
        val asset =
            release.assets.firstOrNull { it.name == assetName }
                ?: error("The FlareSolverr ${release.tag} release has no $assetName")
        val archive = File(into, asset.name)
        report(ChallengeSolverPhase.DOWNLOADING, 0.0, "Downloading FlareSolverr ${release.version}")
        SolverDownloads.download(asset.url, archive) { report(ChallengeSolverPhase.DOWNLOADING, it, null) }
        report(ChallengeSolverPhase.EXTRACTING, 0.0, "Unpacking FlareSolverr ${release.version}")
        SolverDownloads.extract(archive, into, stripTopFolder = false) { report(ChallengeSolverPhase.EXTRACTING, it, null) }
        archive.delete()
    }

    override fun launch(
        installDir: File,
        shared: File,
        host: String,
        port: Int,
        version: String,
    ): LaunchSpec {
        val exeName = if (isWindows) "flaresolverr.exe" else "flaresolverr"
        val exe =
            installDir.walkTopDown().firstOrNull { it.isFile && it.name == exeName }
                ?: error("$exeName was not found in the FlareSolverr download")
        exe.setExecutable(true, false)
        return LaunchSpec(
            command = listOf(exe.absolutePath),
            workDir = exe.parentFile,
            env = mapOf("HOST" to host, "PORT" to port.toString(), "HEADLESS" to "true", "LOG_LEVEL" to "info"),
        )
    }
}

/**
 * Byparr is a Python program without a build to download: `uv` (one small download) installs the Python it needs and its
 * packages from the lock file of the release, and fetches the browser.
 */
internal object ByparrInstaller : SolverInstaller {
    private val logger = KotlinLogging.logger {}

    override val solver = ChallengeSolver.BYPARR
    override val displayName = "Byparr"
    override val dirName = "byparr"
    override val repo = "ThePhaseless/Byparr"

    // the first start also downloads its GeoIP database before the port opens
    override val startTimeout = 10.minutes

    private val uvTarget: String? =
        when {
            isWindows && isX64 -> "x86_64-pc-windows-msvc.zip"
            isWindows && isArm64 -> "aarch64-pc-windows-msvc.zip"
            isLinux && isX64 -> "x86_64-unknown-linux-gnu.tar.gz"
            isLinux && isArm64 -> "aarch64-unknown-linux-gnu.tar.gz"
            isMac && isX64 -> "x86_64-apple-darwin.tar.gz"
            isMac && isArm64 -> "aarch64-apple-darwin.tar.gz"
            else -> null
        }

    override fun unsupportedReason(): String? =
        if (uvTarget == null) "Byparr can not be set up on this system ($osName, $osArch). Run it yourself and set its address." else null

    private fun env(
        installDir: File,
        shared: File,
    ) = mapOf(
        "UV_CACHE_DIR" to File(shared, "uv-cache").absolutePath,
        "UV_PYTHON_INSTALL_DIR" to File(installDir, "python").absolutePath,
        "UV_PROJECT_ENVIRONMENT" to File(installDir, "venv").absolutePath,
        "UV_LINK_MODE" to "copy",
        // where the browser that is fetched is kept
        "XDG_CACHE_HOME" to File(shared, "cache").absolutePath,
        "PYTHONUNBUFFERED" to "1",
    )

    private fun uvExe(installDir: File): File =
        File(installDir, "uv").walkTopDown().firstOrNull { it.isFile && it.name == (if (isWindows) "uv.exe" else "uv") }
            ?: error("uv was not found in its download")

    override suspend fun install(
        release: GithubRelease,
        into: File,
        shared: File,
        report: Report,
    ) {
        val log = File(into.parentFile, "install.log").also { it.delete() }

        report(ChallengeSolverPhase.DOWNLOADING, 0.0, "Downloading uv")
        val uvRelease = SolverDownloads.latestRelease("astral-sh/uv")
        val uvAsset =
            uvRelease.assets.firstOrNull { it.name == "uv-$uvTarget" } ?: error("uv has no download for this system")
        val uvArchive = File(into, uvAsset.name)
        SolverDownloads.download(uvAsset.url, uvArchive) { report(ChallengeSolverPhase.DOWNLOADING, it?.times(0.3), null) }
        SolverDownloads.extract(uvArchive, File(into, "uv"), stripTopFolder = true) { }
        uvArchive.delete()
        uvExe(into).setExecutable(true, false)

        report(ChallengeSolverPhase.DOWNLOADING, 0.3, "Downloading Byparr ${release.version}")
        val sourceArchive = File(into, "byparr-source.zip")
        SolverDownloads.download(release.sourceZipUrl, sourceArchive) { report(ChallengeSolverPhase.DOWNLOADING, 0.3 + (it ?: 0.0) * 0.7, null) }
        report(ChallengeSolverPhase.EXTRACTING, 0.0, "Unpacking Byparr ${release.version}")
        SolverDownloads.extract(sourceArchive, File(into, "app"), stripTopFolder = true) { report(ChallengeSolverPhase.EXTRACTING, it, null) }
        sourceArchive.delete()

        val uv = uvExe(into).absolutePath
        val app = File(into, "app")
        val env = env(into, shared)
        report(ChallengeSolverPhase.INSTALLING, null, "Installing Python and the packages of Byparr (a few minutes)")
        runStep(listOf(uv, "sync", "--frozen", "--no-dev"), app, env, log)
        report(ChallengeSolverPhase.INSTALLING, null, "Downloading the browser of Byparr (a few minutes)")
        runStep(listOf(uv, "run", "--no-sync", "python", "-m", "invisible_playwright", "fetch"), app, env, log)
        logger.info { "Byparr ${release.version} is set up in $into" }
    }

    override fun launch(
        installDir: File,
        shared: File,
        host: String,
        port: Int,
        version: String,
    ): LaunchSpec =
        LaunchSpec(
            command = listOf(uvExe(installDir).absolutePath, "run", "--no-sync", "main.py"),
            workDir = File(installDir, "app"),
            env = env(installDir, shared) + mapOf("HOST" to host, "PORT" to port.toString(), "VERSION" to version),
        )
}
