// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright © 2026 Uwe Trottmann <uwe@uwetrottmann.com>

package com.battlelancer.seriesguide.traktapi

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.battlelancer.seriesguide.EmptyTestApplication
import com.battlelancer.seriesguide.traktapi.TraktSettings.ConnectionIssue
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = EmptyTestApplication::class)
class TraktSettingsTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun connectionIssue_noneByDefault() {
        assertThat(TraktSettings.getConnectionIssue(context)).isNull()
        assertThat(TraktSettings.hasConnectionIssue(context)).isFalse()
    }

    @Test
    fun connectionIssue_setAndClear() {
        TraktSettings.setConnectionIssue(context, ConnectionIssue.AccountLocked)
        assertThat(TraktSettings.getConnectionIssue(context))
            .isEqualTo(ConnectionIssue.AccountLocked)
        assertThat(TraktSettings.hasConnectionIssue(context)).isTrue()

        TraktSettings.clearConnectionIssue(context)
        assertThat(TraktSettings.getConnectionIssue(context)).isNull()
        assertThat(TraktSettings.hasConnectionIssue(context)).isFalse()
    }

    @Test
    fun connectionIssue_keepsExisting() {
        assertThat(TraktSettings.setConnectionIssue(context, ConnectionIssue.AccountLimit.Library))
            .isTrue()
        assertThat(TraktSettings.setConnectionIssue(context, ConnectionIssue.AccountLimit.Library))
            .isFalse()
        // Also keeps the first account limit
        assertThat(TraktSettings.setConnectionIssue(context, ConnectionIssue.AccountLimit.Notes))
            .isFalse()
        assertThat(TraktSettings.setConnectionIssue(context, ConnectionIssue.AccountLocked))
            .isFalse()
        assertThat(TraktSettings.getConnectionIssue(context))
            .isEqualTo(ConnectionIssue.AccountLimit.Library)
    }

    @Test
    fun connectionIssue_authReplacesOther() {
        TraktSettings.setConnectionIssue(context, ConnectionIssue.AccountLimit.Unspecified)
        assertThat(TraktSettings.setConnectionIssue(context, ConnectionIssue.Auth)).isTrue()
        assertThat(TraktSettings.getConnectionIssue(context)).isEqualTo(ConnectionIssue.Auth)
    }

    @Test
    fun connectionIssue_authIsNotReplaced() {
        TraktSettings.setConnectionIssue(context, ConnectionIssue.Auth)
        TraktSettings.setConnectionIssue(context, ConnectionIssue.AccountLimit.Unspecified)
        TraktSettings.setConnectionIssue(context, ConnectionIssue.AccountLocked)
        assertThat(TraktSettings.getConnectionIssue(context)).isEqualTo(ConnectionIssue.Auth)
    }

    @Test
    fun connectionIssue_fromValueReturnsSameIssue() {
        val issues = listOf(
            ConnectionIssue.Auth,
            ConnectionIssue.AccountLocked,
            ConnectionIssue.AccountLimit.Unspecified,
            ConnectionIssue.AccountLimit.WatchedHistory,
            ConnectionIssue.AccountLimit.Watchlist,
            ConnectionIssue.AccountLimit.Library,
            ConnectionIssue.AccountLimit.Notes
        )
        for (issue in issues) {
            assertThat(ConnectionIssue.fromValue(issue.value)).isEqualTo(issue)
        }
        assertThat(ConnectionIssue.fromValue("unknown")).isNull()
        assertThat(ConnectionIssue.fromValue(null)).isNull()
    }

    @Test
    fun connectionIssueChanges_emitsCurrentIssue() = runTest {
        assertThat(TraktSettings.connectionIssueChanges(context).first()).isNull()

        TraktSettings.setConnectionIssue(context, ConnectionIssue.Auth)
        assertThat(TraktSettings.connectionIssueChanges(context).first())
            .isEqualTo(ConnectionIssue.Auth)
    }

}
