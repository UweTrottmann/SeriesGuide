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
        TraktSettings.setConnectionIssue(context, ConnectionIssue.ACCOUNT_LOCKED)
        assertThat(TraktSettings.getConnectionIssue(context))
            .isEqualTo(ConnectionIssue.ACCOUNT_LOCKED)
        assertThat(TraktSettings.hasConnectionIssue(context)).isTrue()

        TraktSettings.clearConnectionIssue(context)
        assertThat(TraktSettings.getConnectionIssue(context)).isNull()
        assertThat(TraktSettings.hasConnectionIssue(context)).isFalse()
    }

    @Test
    fun connectionIssue_keepsExisting() {
        assertThat(TraktSettings.setConnectionIssue(context, ConnectionIssue.ACCOUNT_LIMIT))
            .isTrue()
        assertThat(TraktSettings.setConnectionIssue(context, ConnectionIssue.ACCOUNT_LIMIT))
            .isFalse()
        assertThat(TraktSettings.setConnectionIssue(context, ConnectionIssue.ACCOUNT_LOCKED))
            .isFalse()
        assertThat(TraktSettings.getConnectionIssue(context))
            .isEqualTo(ConnectionIssue.ACCOUNT_LIMIT)
    }

    @Test
    fun connectionIssue_authReplacesOther() {
        TraktSettings.setConnectionIssue(context, ConnectionIssue.ACCOUNT_LIMIT)
        assertThat(TraktSettings.setConnectionIssue(context, ConnectionIssue.AUTH)).isTrue()
        assertThat(TraktSettings.getConnectionIssue(context)).isEqualTo(ConnectionIssue.AUTH)
    }

    @Test
    fun connectionIssue_authIsNotReplaced() {
        TraktSettings.setConnectionIssue(context, ConnectionIssue.AUTH)
        TraktSettings.setConnectionIssue(context, ConnectionIssue.ACCOUNT_LIMIT)
        TraktSettings.setConnectionIssue(context, ConnectionIssue.ACCOUNT_LOCKED)
        assertThat(TraktSettings.getConnectionIssue(context)).isEqualTo(ConnectionIssue.AUTH)
    }

    @Test
    fun connectionIssueChanges_emitsCurrentIssue() = runTest {
        assertThat(TraktSettings.connectionIssueChanges(context).first()).isNull()

        TraktSettings.setConnectionIssue(context, ConnectionIssue.AUTH)
        assertThat(TraktSettings.connectionIssueChanges(context).first())
            .isEqualTo(ConnectionIssue.AUTH)
    }

}
