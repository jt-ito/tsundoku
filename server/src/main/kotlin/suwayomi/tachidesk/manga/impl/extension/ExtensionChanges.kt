package suwayomi.tachidesk.manga.impl.extension

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import suwayomi.tachidesk.manga.model.table.ExtensionTable
import java.util.concurrent.atomic.AtomicReference

/**
 * Tells the clients (see `ExtensionSubscription`) when the list of extensions changed in a way that shows: an extension
 * was installed, updated or uninstalled, or a fetch of the repositories found new, removed or updated ones. A client
 * that is not looking at the list (another tab, another user) then knows to ask again, e.g. for its count of updates.
 *
 * It compares what a client can see before and after, so a fetch that found nothing new sends nothing.
 */
object ExtensionChanges {
    private val mutableEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<Unit> = mutableEvents.asSharedFlow()

    private val lastState = AtomicReference<Int?>(null)

    fun notifyIfChanged() {
        val state =
            transaction {
                ExtensionTable
                    .selectAll()
                    .map {
                        listOf(
                            it[ExtensionTable.pkgName],
                            it[ExtensionTable.versionCode],
                            it[ExtensionTable.isInstalled],
                            it[ExtensionTable.hasUpdate],
                            it[ExtensionTable.isObsolete],
                            it[ExtensionTable.storeIndexUrl],
                        )
                    }.sortedBy { it[0] as String }
                    .hashCode()
            }

        if (lastState.getAndSet(state) != state) {
            mutableEvents.tryEmit(Unit)
        }
    }
}
