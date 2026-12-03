/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package suwayomi.tachidesk.graphql.server.subscriptions

import graphql.GraphQLContext
import io.javalin.websocket.WsContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.onCompletion
import org.eclipse.jetty.websocket.core.CloseStatus
import suwayomi.tachidesk.graphql.server.toGraphQLContext
import java.util.concurrent.ConcurrentHashMap

internal class ApolloSubscriptionSessionState {
    // Operations are saved by web socket session id, then operation id: clients choose their operation ids, so two
    // connections can use the same one
    private val activeOperations = ConcurrentHashMap<String, ConcurrentHashMap<String, Job>>()

    // The graphQL context is saved by web socket session id
    private val cachedGraphQLContext = ConcurrentHashMap<String, GraphQLContext>()

    /**
     * Save the context created from the factory and possibly updated in the onConnect hook.
     * This allows us to include some initial state to be used when handling all the messages.
     * This will be removed in [terminateSession].
     */
    fun saveContext(
        context: WsContext,
        graphQLContext: GraphQLContext,
    ) {
        cachedGraphQLContext[context.sessionId()] = graphQLContext
    }

    /**
     * Return the graphQL context for this session.
     */
    fun getGraphQLContext(context: WsContext): GraphQLContext =
        cachedGraphQLContext[context.sessionId()] ?: emptyMap<Any, Any>().toGraphQLContext()

    /**
     * Save the operation that is sending data to the client.
     * This will override values without cancelling the subscription so it is the responsibility of the consumer to cancel.
     * These messages will be stopped on [stopOperation].
     */
    fun saveOperation(
        sessionId: String,
        operationMessage: SubscriptionOperationMessage,
        subscription: Job,
    ) {
        val id = operationMessage.id
        if (id != null) {
            activeOperations.getOrPut(sessionId) { ConcurrentHashMap() }[id] = subscription
        }
    }

    /**
     * Send the [GQL_COMPLETE] message.
     * This can happen when the publisher finishes or if the client manually sends the stop message.
     */
    fun completeOperation(
        sessionId: String,
        operationMessage: SubscriptionOperationMessage,
    ): Flow<SubscriptionOperationMessage> {
        return getCompleteMessage()
            .onCompletion { removeActiveOperation(sessionId, operationMessage.id ?: return@onCompletion) }
    }

    private fun getCompleteMessage(): Flow<SubscriptionOperationMessage> = emptyFlow()

    /**
     * Remove active running subscription from the cache and cancel if needed
     */
    private fun removeActiveOperation(
        sessionId: String,
        id: String,
    ) {
        activeOperations[sessionId]?.remove(id)?.cancel()
    }

    /**
     * Terminate the session, cancelling the keep alive messages and all operations active for this session.
     */
    fun terminateSession(
        context: WsContext,
        code: CloseStatus,
    ) {
        cancelOperations(context.sessionId())
        cachedGraphQLContext.remove(context.sessionId())
        context.closeSession(code)
    }

    fun cancelOperations(sessionId: String) {
        activeOperations.remove(sessionId)?.values?.forEach { it.cancel() }
    }

    /**
     * Looks up the operation for the client, to check if it already exists
     */
    fun doesOperationExist(
        sessionId: String,
        operationMessage: SubscriptionOperationMessage,
    ): Boolean = activeOperations[sessionId]?.containsKey(operationMessage.id ?: return false) == true
}
