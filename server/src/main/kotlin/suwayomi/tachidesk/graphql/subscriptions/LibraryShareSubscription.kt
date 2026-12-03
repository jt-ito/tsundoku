/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package suwayomi.tachidesk.graphql.subscriptions

import com.expediagroup.graphql.generator.annotations.GraphQLDescription
import graphql.schema.DataFetchingEnvironment
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import suwayomi.tachidesk.graphql.directives.RequireAuth
import suwayomi.tachidesk.graphql.server.getAttribute
import suwayomi.tachidesk.graphql.types.LibraryShareEventKind
import suwayomi.tachidesk.graphql.types.LibraryShareEventType
import suwayomi.tachidesk.manga.impl.LibraryShare
import suwayomi.tachidesk.server.JavalinSetup.Attribute
import suwayomi.tachidesk.server.user.requireUser

class LibraryShareSubscription {
    @GraphQLDescription("What happens to the library shares the current account sent or received. Other accounts' shares are never sent.")
    @RequireAuth
    fun libraryShareChanged(dataFetchingEnvironment: DataFetchingEnvironment): Flow<LibraryShareEventType> {
        val userId = dataFetchingEnvironment.getAttribute(Attribute.TachideskUser).requireUser()
        return LibraryShare.events
            .filter { it.userId == userId }
            .map {
                LibraryShareEventType(
                    kind = LibraryShareEventKind.valueOf(it.kind.name),
                    shareId = it.shareId,
                    username = it.username,
                    own = it.own,
                    addedMangas = it.addedMangas,
                    removedMangas = it.removedMangas,
                )
            }
    }
}
