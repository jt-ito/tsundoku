package suwayomi.tachidesk.graphql.types

enum class ChallengeSolverPhase {
    /** nothing is selected */
    IDLE,
    CHECKING,
    DOWNLOADING,
    EXTRACTING,

    /** setting up what it needs to run (for Byparr: Python, its packages and the browser) */
    INSTALLING,
    STARTING,
    RUNNING,
    ERROR,
}

/** What the server does to keep the selected challenge solver (FlareSolverr or Byparr) installed and running. */
data class ChallengeSolverStatusType(
    val solver: ChallengeSolver,
    val phase: ChallengeSolverPhase,
    /** 0 to 1 while downloading and unpacking; null when it can not be told (setting up, starting) */
    val progress: Double? = null,
    /** what is going on, or what went wrong */
    val message: String? = null,
    /** the version the server downloaded; null when it did not (it is run elsewhere, or not yet downloaded) */
    val installedVersion: String? = null,
    val latestVersion: String? = null,
    /** false when the server uses an instance you run yourself, then it neither downloads nor updates anything */
    val isManaged: Boolean = true,
    val updateCheckFailed: Boolean = false,
) {
    val isUpdateAvailable: Boolean
        get() = installedVersion != null && latestVersion != null && installedVersion != latestVersion

    /** downloading, unpacking or setting up */
    val isWorking: Boolean
        get() =
            phase == ChallengeSolverPhase.CHECKING ||
                phase == ChallengeSolverPhase.DOWNLOADING ||
                phase == ChallengeSolverPhase.EXTRACTING ||
                phase == ChallengeSolverPhase.INSTALLING

    companion object {
        val OFF = ChallengeSolverStatusType(ChallengeSolver.OFF, ChallengeSolverPhase.IDLE)
    }
}
