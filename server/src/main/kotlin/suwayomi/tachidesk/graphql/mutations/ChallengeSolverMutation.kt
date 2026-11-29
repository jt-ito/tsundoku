@file:Suppress("RedundantNullableReturnType", "unused")

package suwayomi.tachidesk.graphql.mutations

import graphql.schema.DataFetchingEnvironment
import suwayomi.tachidesk.global.impl.solver.ChallengeSolverManager
import suwayomi.tachidesk.graphql.directives.RequireAuth
import suwayomi.tachidesk.graphql.server.getAttribute
import suwayomi.tachidesk.graphql.types.ChallengeSolverStatusType
import suwayomi.tachidesk.server.JavalinSetup.Attribute
import suwayomi.tachidesk.server.user.requireAdmin

class ChallengeSolverMutation {
    data class ChallengeSolverInput(
        val clientMutationId: String? = null,
    )

    data class ChallengeSolverPayload(
        val clientMutationId: String?,
        val status: ChallengeSolverStatusType,
    )

    /** Looks for a newer version of the selected solver (the answer is in the status a moment later). */
    @RequireAuth
    fun checkChallengeSolverUpdate(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: ChallengeSolverInput,
    ): ChallengeSolverPayload {
        dataFetchingEnvironment.getAttribute(Attribute.TachideskUser).requireAdmin()
        if (!ChallengeSolverManager.status.value.isWorking) ChallengeSolverManager.requestCheck()
        return ChallengeSolverPayload(input.clientMutationId, ChallengeSolverManager.status.value)
    }

    /** Installs the newest version of the selected solver now. */
    @RequireAuth
    fun updateChallengeSolver(
        dataFetchingEnvironment: DataFetchingEnvironment,
        input: ChallengeSolverInput,
    ): ChallengeSolverPayload {
        dataFetchingEnvironment.getAttribute(Attribute.TachideskUser).requireAdmin()
        if (!ChallengeSolverManager.status.value.isWorking) ChallengeSolverManager.requestUpdate()
        return ChallengeSolverPayload(input.clientMutationId, ChallengeSolverManager.status.value)
    }
}
