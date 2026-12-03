package suwayomi.tachidesk.graphql.server.subscriptions

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ApolloSubscriptionSessionStateTest {
    private val state = ApolloSubscriptionSessionState()
    private val message = SubscriptionOperationMessage(type = "subscribe", id = "1")

    @Test
    fun `connections that use the same operation id do not affect each other`() =
        runBlocking {
            val first = Job()
            val second = Job()
            state.saveOperation("first", message, first)
            assertFalse(state.doesOperationExist("second", message))
            state.saveOperation("second", message, second)

            state.completeOperation("second", message).collect()
            assertTrue(second.isCancelled)
            assertTrue(first.isActive)
            assertTrue(state.doesOperationExist("first", message))

            state.cancelOperations("first")
            assertTrue(first.isCancelled)
            assertFalse(state.doesOperationExist("first", message))
        }
}
