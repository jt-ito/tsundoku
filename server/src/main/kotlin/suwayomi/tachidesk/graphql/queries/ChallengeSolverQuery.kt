package suwayomi.tachidesk.graphql.queries

import suwayomi.tachidesk.global.impl.solver.ChallengeSolverManager
import suwayomi.tachidesk.graphql.directives.RequireAuth
import suwayomi.tachidesk.graphql.types.ChallengeSolverStatusType

class ChallengeSolverQuery {
    /** What the server is doing for the selected challenge solver: downloading, updating, running... */
    @RequireAuth
    fun challengeSolverStatus(): ChallengeSolverStatusType = ChallengeSolverManager.status.value
}
