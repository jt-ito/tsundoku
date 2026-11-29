/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package suwayomi.tachidesk.graphql.subscriptions

import com.expediagroup.graphql.generator.annotations.GraphQLDescription
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import suwayomi.tachidesk.graphql.directives.RequireAuth
import suwayomi.tachidesk.graphql.server.DataChanges

class DataChangedSubscription {
    @OptIn(FlowPreview::class)
    @GraphQLDescription(
        "Emits \"library\" when a mutation changed the library (a manga, its categories, the categories or the read " +
            "state of chapters) and \"settings\" when the server settings changed, so that a client that is showing " +
            "that data asks for it again.",
    )
    @RequireAuth
    fun dataChanged(): Flow<String> =
        merge(
            DataChanges.libraryEvents.debounce(1000).map { "library" },
            DataChanges.settingsEvents.debounce(500).map { "settings" },
        )
}
