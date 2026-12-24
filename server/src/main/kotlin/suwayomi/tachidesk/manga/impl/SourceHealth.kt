package suwayomi.tachidesk.manga.impl

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import suwayomi.tachidesk.manga.impl.util.source.GetSource
import uy.kohesive.injekt.injectLazy
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Tells which sources' sites are not answering, so the reader knows before opening them. */
object SourceHealth {
    private const val CACHE_MS = 10 * 60_000L
    private const val TIMEOUT_SECONDS = 10L

    private val network: NetworkHelper by injectLazy()
    private val results = ConcurrentHashMap<Long, Pair<Long, Boolean>>()

    // without the Cloudflare solver: a challenge page already means the site is there
    private val client by lazy {
        network.client
            .newBuilder()
            .apply { interceptors().removeAll { it is CloudflareInterceptor } }
            .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    suspend fun getDownSourceIds(sourceIds: List<Long>): List<Long> =
        coroutineScope {
            sourceIds
                .distinct()
                .map { id -> async { id.takeIf { isDown(id) } } }
                .awaitAll()
                .filterNotNull()
        }

    /** A server error counts, except Cloudflare's 503 challenge page. */
    fun isDownResponse(
        code: Int,
        server: String?,
    ): Boolean = code >= 500 && !(code == 503 && server?.startsWith("cloudflare") == true)

    private suspend fun isDown(sourceId: Long): Boolean {
        val now = System.currentTimeMillis()
        results[sourceId]?.let { (checkedAt, down) -> if (now - checkedAt < CACHE_MS) return down }

        val down =
            try {
                val source = GetSource.getSourceOrNull(sourceId) as? HttpSource ?: return false
                client.newCall(GET(source.baseUrl, source.headers)).await().use {
                    isDownResponse(it.code, it.header("Server"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                true
            } catch (e: Exception) {
                // e.g. an extension without a usable address: nothing known about its site
                false
            }
        results[sourceId] = now to down
        return down
    }
}
