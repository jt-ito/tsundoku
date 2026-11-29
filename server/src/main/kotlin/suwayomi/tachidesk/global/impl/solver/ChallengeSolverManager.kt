package suwayomi.tachidesk.global.impl.solver

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import suwayomi.tachidesk.graphql.types.ChallengeSolver
import suwayomi.tachidesk.graphql.types.ChallengeSolverPhase
import suwayomi.tachidesk.graphql.types.ChallengeSolverStatusType
import suwayomi.tachidesk.server.ApplicationDirs
import suwayomi.tachidesk.server.serverConfig
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/**
 * Keeps the selected challenge solver (FlareSolverr or Byparr) installed, up to date and running, so choosing one in the
 * settings is all it takes. Everything it downloads is in `<data folder>/solvers/<name>/<version>` and stays there
 * between starts; an update is installed next to the old version, which is deleted once the new one runs.
 *
 * It does nothing when the solver is run elsewhere: an address that is not on this machine, or something that already
 * answers there.
 */
object ChallengeSolverManager {
    private val logger = KotlinLogging.logger {}
    private val applicationDirs: ApplicationDirs by injectLazy()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val installers = listOf(FlareSolverrInstaller, ByparrInstaller)
    private val installerBySolver = installers.associateBy { it.solver }

    private val _status = MutableStateFlow(ChallengeSolverStatusType.OFF)
    val status: StateFlow<ChallengeSolverStatusType> = _status

    @Volatile private var process: Process? = null
    private var watchdog: Job? = null
    private var work: Job? = null
    private val crashes = ArrayDeque<Long>()

    private val rootDir get() = File(applicationDirs.dataRoot, "solvers")

    private fun dirOf(installer: SolverInstaller) = File(rootDir, installer.dirName)

    private fun sharedDirOf(installer: SolverInstaller) = File(dirOf(installer), "shared")

    private fun installedVersion(installer: SolverInstaller): String? {
        val version = File(dirOf(installer), "version.txt").takeIf { it.isFile }?.readText()?.trim().orEmpty()
        return version.takeIf { it.isNotEmpty() && File(dirOf(installer), version).isDirectory }
    }

    /** the address the user gave for the solver they run themselves */
    private fun configuredUrlOf(solver: ChallengeSolver) =
        when (solver) {
            ChallengeSolver.BYPARR -> serverConfig.byparrUrl.value
            else -> serverConfig.flareSolverrUrl.value
        }

    /** Whether the server downloads and runs the solver itself (the user asked for it); else it is the user's own. */
    private fun isManaged() = serverConfig.challengeSolverManaged.value

    /** where the selected solver is: on this machine at the chosen port when the server runs it, else the given address */
    fun baseUrl(solver: ChallengeSolver): String =
        if (isManaged()) "http://127.0.0.1:${serverConfig.challengeSolverPort.value}" else configuredUrlOf(solver)

    /** Called once when the server starts. */
    fun start() {
        installers.forEach { killStale(it) }
        // the first value too: what was selected before the server was stopped is started again
        serverConfig.subscribeTo(
            combine(
                serverConfig.challengeSolver,
                serverConfig.challengeSolverManaged,
                serverConfig.challengeSolverPort,
                serverConfig.flareSolverrUrl,
                serverConfig.byparrUrl,
            ) { solver, _, _, _, _ ->
                // what matters: the solver, whether the server runs it and where; changes of the other solver's address do not
                Triple(solver, isManaged(), baseUrl(solver))
            },
            { (solver, _, _) -> runExclusive { apply(solver) } },
            ignoreInitialValue = false,
        )
        // the setting that lets the server install updates by itself is checked when the time comes
        scope.launch {
            while (isActive) {
                delay(CHECK_INTERVAL)
                if (status.value.solver != ChallengeSolver.OFF && status.value.isManaged && !status.value.isWorking) {
                    runExclusive { checkForUpdate(installIfNewer = serverConfig.challengeSolverAutoUpdate.value) }
                }
            }
        }
        Runtime.getRuntime().addShutdownHook(Thread { stopProcess() })
    }

    /** Looks for a newer version now (what "check for update" does). */
    fun requestCheck() = runExclusive { checkForUpdate(installIfNewer = false) }

    /** Installs the newest version now (what clicking "update" does). */
    fun requestUpdate() = runExclusive { checkForUpdate(installIfNewer = true) }

    // one job at a time; a new one cancels the one before it (e.g. choosing Off while it downloads)
    private fun runExclusive(block: suspend () -> Unit) {
        synchronized(this) {
            val previous = work
            work =
                scope.launch {
                    previous?.cancel()
                    previous?.join()
                    try {
                        block()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.error(e) { "Challenge solver: ${e.message}" }
                        _status.value = _status.value.copy(phase = ChallengeSolverPhase.ERROR, message = e.message ?: e.javaClass.simpleName, progress = null)
                    }
                }
        }
    }

    private suspend fun apply(solver: ChallengeSolver) {
        stopProcess()
        crashes.clear()
        if (solver == ChallengeSolver.OFF) {
            _status.value = ChallengeSolverStatusType.OFF
            return
        }
        val installer = installerBySolver.getValue(solver)
        val url = baseUrl(solver)
        val base = ChallengeSolverStatusType(solver, ChallengeSolverPhase.CHECKING, installedVersion = installedVersion(installer))

        if (!isManaged()) {
            logger.info { "${installer.displayName} is run by you at $url, the server will not download it" }
            _status.value = base.copy(phase = ChallengeSolverPhase.RUNNING, installedVersion = null, isManaged = false)
            return
        }
        if (SolverDownloads.isAnswering(url)) {
            logger.info { "Something already answers at $url, the server will use it instead of downloading ${installer.displayName}" }
            _status.value =
                base.copy(
                    phase = ChallengeSolverPhase.RUNNING,
                    installedVersion = null,
                    isManaged = false,
                    message = "Something already answers at $url: it is used, nothing is downloaded. Choose another port to let the server run its own.",
                )
            return
        }
        installer.unsupportedReason()?.let {
            _status.value = base.copy(phase = ChallengeSolverPhase.ERROR, message = it, isManaged = false)
            return
        }

        _status.value = base.copy(message = "Looking for ${installer.displayName}")
        var version = base.installedVersion
        if (version == null) {
            val release = SolverDownloads.latestRelease(installer.repo)
            install(installer, release)
            version = release.version
        }
        startProcess(installer, version)
        checkForUpdate(installIfNewer = serverConfig.challengeSolverAutoUpdate.value)
    }

    /** Downloads and sets up [release]; the version stays unselected until [select] is called. */
    private suspend fun install(
        installer: SolverInstaller,
        release: GithubRelease,
    ) {
        val target = File(dirOf(installer), release.version)
        target.deleteRecursively()
        target.mkdirs()
        sharedDirOf(installer).mkdirs()
        val solver = installer.solver
        try {
            installer.install(release, target, sharedDirOf(installer)) { phase, fraction, message ->
                // downloading is the first 85% of the bar, unpacking the rest; setting up has no known length
                val overall =
                    when (phase) {
                        ChallengeSolverPhase.DOWNLOADING -> fraction?.times(0.85)
                        ChallengeSolverPhase.EXTRACTING -> fraction?.let { 0.85 + it * 0.15 }
                        else -> null
                    }
                _status.value = _status.value.copy(solver = solver, phase = phase, progress = overall, message = message ?: _status.value.message, latestVersion = release.version)
            }
        } catch (e: Exception) {
            target.deleteRecursively()
            throw e
        }
        select(installer, release.version)
    }

    private fun select(
        installer: SolverInstaller,
        version: String,
    ) {
        File(dirOf(installer), "version.txt").writeText(version)
    }

    private suspend fun checkForUpdate(installIfNewer: Boolean) {
        val solver = serverConfig.challengeSolver.value
        val installer = installerBySolver[solver] ?: return
        val current = _status.value
        val installed = current.installedVersion
        if (!current.isManaged || installed == null) return

        val release =
            try {
                SolverDownloads.latestRelease(installer.repo)
            } catch (e: Exception) {
                logger.warn { "Could not check for a new ${installer.displayName}: ${e.message}" }
                _status.value = _status.value.copy(updateCheckFailed = true)
                return
            }
        _status.value = _status.value.copy(latestVersion = release.version, updateCheckFailed = false)
        if (release.version == installed || !installIfNewer) return

        logger.info { "Updating ${installer.displayName} $installed -> ${release.version}" }
        val oldDir = File(dirOf(installer), installed)
        try {
            install(installer, release)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // the old version is untouched: keep it running
            logger.error(e) { "Updating ${installer.displayName} failed" }
            _status.value = _status.value.copy(phase = ChallengeSolverPhase.RUNNING, progress = null, message = "Update failed: ${e.message}")
            return
        }
        stopProcess()
        try {
            startProcess(installer, release.version)
            oldDir.deleteRecursively()
        } catch (e: Exception) {
            // the new version does not start: back to the old one
            logger.error(e) { "${installer.displayName} ${release.version} does not start, going back to $installed" }
            File(dirOf(installer), release.version).deleteRecursively()
            select(installer, installed)
            startProcess(installer, installed)
            _status.value = _status.value.copy(message = "Update failed: ${e.message}")
        }
    }

    private suspend fun startProcess(
        installer: SolverInstaller,
        version: String,
    ) {
        val url = baseUrl(installer.solver)
        val installDir = File(dirOf(installer), version)
        _status.value =
            ChallengeSolverStatusType(
                installer.solver,
                ChallengeSolverPhase.STARTING,
                message = "Starting ${installer.displayName}",
                installedVersion = version,
                latestVersion = _status.value.latestVersion,
            )
        val spec = installer.launch(installDir, sharedDirOf(installer), "127.0.0.1", serverConfig.challengeSolverPort.value, version)
        val log = File(dirOf(installer), "solver.log")
        log.parentFile.mkdirs()
        if (log.length() > MAX_LOG_BYTES) log.delete()
        val started =
            ProcessBuilder(spec.command)
                .directory(spec.workDir)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log))
                .also { it.environment().putAll(spec.env) }
                .start()
        process = started
        File(dirOf(installer), "pid").writeText(started.pid().toString())

        val deadline = System.nanoTime() + installer.startTimeout.inWholeNanoseconds
        while (!SolverDownloads.isAnswering(url)) {
            check(started.isAlive) { "${installer.displayName} stopped right after it was started: " + log.readLines().takeLast(5).joinToString(" | ") }
            check(System.nanoTime() < deadline) { "${installer.displayName} did not answer at $url in ${installer.startTimeout}" }
            delay(1.seconds)
        }
        logger.info { "${installer.displayName} $version is running at $url" }
        _status.value = _status.value.copy(phase = ChallengeSolverPhase.RUNNING, progress = null, message = null)
        watch(installer)
    }

    // starts it again when it stops by itself; gives up after it did three times in ten minutes
    private fun watch(installer: SolverInstaller) {
        watchdog?.cancel()
        val watched = process ?: return
        watchdog =
            scope.launch {
                while (isActive && watched.isAlive) delay(WATCH_INTERVAL)
                if (!isActive || process !== watched) return@launch
                val now = System.currentTimeMillis()
                crashes.addLast(now)
                while (crashes.isNotEmpty() && now - crashes.first() > 10 * 60_000L) crashes.removeFirst()
                if (crashes.size > 3) {
                    logger.error { "${installer.displayName} keeps stopping, the server will not start it again" }
                    _status.value = _status.value.copy(phase = ChallengeSolverPhase.ERROR, message = "${installer.displayName} keeps stopping (see ${File(dirOf(installer), "solver.log")})")
                    return@launch
                }
                logger.warn { "${installer.displayName} stopped, starting it again" }
                runExclusive {
                    val version = installedVersion(installer) ?: return@runExclusive
                    startProcess(installer, version)
                }
            }
    }

    private fun stopProcess() {
        watchdog?.cancel()
        watchdog = null
        val running = process ?: return
        process = null
        running.toHandle().descendants().forEach { it.destroyForcibly() }
        running.destroyForcibly()
        runCatching { running.waitFor(15, TimeUnit.SECONDS) }
        installers.forEach { File(dirOf(it), "pid").delete() }
    }

    // a process that survived a forced stop of the server would keep the port
    private fun killStale(installer: SolverInstaller) {
        val pidFile = File(dirOf(installer), "pid")
        val pid = pidFile.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull() ?: return
        ProcessHandle.of(pid).ifPresent { handle ->
            // only what was started from the solvers folder
            if (handle.info().command().map { it.startsWith(rootDir.path) }.orElse(false)) {
                logger.info { "Stopping ${installer.displayName} (pid $pid) that was left running" }
                handle.descendants().forEach { it.destroyForcibly() }
                handle.destroyForcibly()
            }
        }
        pidFile.delete()
    }

    private val CHECK_INTERVAL = 12.hours
    private val WATCH_INTERVAL = 5.seconds
    private const val MAX_LOG_BYTES = 5L * 1024 * 1024
}
