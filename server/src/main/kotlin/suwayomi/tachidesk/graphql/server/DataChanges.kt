package suwayomi.tachidesk.graphql.server

import graphql.ExecutionResult
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters
import graphql.language.Field
import graphql.language.OperationDefinition
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Tells the clients (see `DataChangedSubscription`) that a mutation changed the library or the settings, so that other
 * tabs and devices can ask again. It listens to the mutations as they finish, so it covers each one without every
 * mutation having to say so.
 */
object DataChanges {
    private fun flow() = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private val library = flow()
    private val settings = flow()

    val libraryEvents: SharedFlow<Unit> = library.asSharedFlow()
    val settingsEvents: SharedFlow<Unit> = settings.asSharedFlow()

    private val libraryMutations =
        setOf(
            "updateManga",
            "updateMangas",
            "updateMangaCategories",
            "updateMangasCategories",
            "createCategory",
            "updateCategory",
            "updateCategories",
            "updateCategoryOrder",
            "deleteCategory",
            "updateChapter",
            "updateChapters",
            "fetchChapters",
            "fetchManga",
            "fetchMangaAndChapters",
            "restoreBackup",
        )
    private val settingsMutations = setOf("updateSettings", "setSettings", "resetSettings")

    // reading a page saves the page (updateChapter) and the other tabs do not need to hear about that every time
    private val readingProgressMutations = setOf("updateChapter", "updateChapters")
    private val readingProgressKeys = setOf("isRead", "isBookmarked")

    private fun mentionsKey(
        value: Any?,
        keys: Set<String>,
    ): Boolean =
        when (value) {
            is Map<*, *> -> value.any { (k, v) -> k in keys || mentionsKey(v, keys) }
            is Iterable<*> -> value.any { mentionsKey(it, keys) }
            else -> false
        }

    internal fun onMutation(
        fields: Set<String>,
        variables: Map<String, Any?>,
    ) {
        val libraryFields = fields.intersect(libraryMutations)
        val onlyProgress = libraryFields.isNotEmpty() && libraryFields.all { it in readingProgressMutations }
        // with the values written into the query itself (no variables) there is nothing to tell the two apart: tell
        if (libraryFields.isNotEmpty() && (!onlyProgress || variables.isEmpty() || mentionsKey(variables, readingProgressKeys))) {
            library.tryEmit(Unit)
        }
        if (fields.any { it in settingsMutations }) {
            settings.tryEmit(Unit)
        }
    }

    class Instrumentation : SimplePerformantInstrumentation() {
        override fun beginExecuteOperation(
            parameters: InstrumentationExecuteOperationParameters,
            state: InstrumentationState?,
        ) = parameters.executionContext.let { context ->
            val operation = context.operationDefinition
            if (operation.operation == OperationDefinition.Operation.MUTATION) {
                val fields =
                    operation.selectionSet.selections
                        .filterIsInstance<Field>()
                        .map { it.name }
                        .toSet()
                val variables = context.coercedVariables.toMap()
                graphql.execution.instrumentation.SimpleInstrumentationContext
                    .whenCompleted<ExecutionResult> { result, error ->
                        if (error == null && result?.errors.isNullOrEmpty()) {
                            onMutation(fields, variables)
                        }
                    }
            } else {
                super.beginExecuteOperation(parameters, state)
            }
        }
    }
}
