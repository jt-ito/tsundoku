/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package suwayomi.tachidesk.graphql.subscriptions

import com.expediagroup.graphql.generator.annotations.GraphQLDescription
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import suwayomi.tachidesk.graphql.directives.RequireAuth
import suwayomi.tachidesk.manga.impl.extension.ExtensionChanges

class ExtensionSubscription {
    @GraphQLDescription(
        "Emits when the list of extensions changed (installed, updated, uninstalled, or new/changed/removed extensions " +
            "found in the repositories): the \"extensions\" query should be asked again.",
    )
    @RequireAuth
    fun extensionsChanged(): Flow<Boolean> = ExtensionChanges.events.map { true }
}
