// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright © 2026 Uwe Trottmann <uwe@uwetrottmann.com>

package com.battlelancer.seriesguide.traktapi

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.battlelancer.seriesguide.EmptyTestApplication
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Tests migrating the access token from the system account, see
 * `TraktCredentials.migrateAccessToken()`.
 *
 * As the migration runs when [TraktCredentials] is created, tests create new instances instead
 * of using the [TraktCredentials.get] singleton.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = EmptyTestApplication::class)
class TraktCredentialsTest {

    companion object {
        private const val TEST_USERNAME = "username"
        private const val TEST_REFRESH_TOKEN = "refresh-token"
    }

    private val context = ApplicationProvider.getApplicationContext<Context>()

    /**
     * Stores a username like an install where the access token was still stored in the system
     * account. The instance used to store it does not migrate as there is no username, yet.
     */
    private fun storeUsername() {
        TraktCredentials(context).storeUsername(TEST_USERNAME, "Display Name")
    }

    /**
     * Stores only a refresh token like an install where the access token was still stored in the
     * system account.
     */
    private fun storeRefreshToken() {
        context.getSharedPreferences(TraktOAuthSettings.SETTINGS_FILE, Context.MODE_PRIVATE)
            .edit(commit = true) {
                putString(TraktOAuthSettings.KEY_REFRESH_TOKEN, TEST_REFRESH_TOKEN)
            }
    }

    @Test
    fun storeTokens_storesBoth() {
        val credentials = TraktCredentials(context)
        val testAccessToken = "access-token"

        assertThat(credentials.storeTokens(testAccessToken, TEST_REFRESH_TOKEN, 3600)).isTrue()

        assertThat(credentials.accessToken).isEqualTo(testAccessToken)
        assertThat(credentials.refreshToken).isEqualTo(TEST_REFRESH_TOKEN)
        assertThat(credentials.hasCredentials()).isTrue()
    }

    @Test
    fun migrate_usernameAndRefreshToken_storesAccessToken() {
        storeUsername()
        storeRefreshToken()

        val credentials = TraktCredentials(context)

        assertThat(credentials.accessToken).isEqualTo(TraktCredentials.MIGRATED_ACCESS_TOKEN)
        assertThat(credentials.hasCredentials()).isTrue()
        assertThat(credentials.username).isEqualTo(TEST_USERNAME)
        // The refresh token is required to get a new access token, so must not be changed.
        assertThat(TraktOAuthSettings.getRefreshToken(context)).isEqualTo(TEST_REFRESH_TOKEN)
    }

    @Test
    fun migrate_noRefreshToken_doesNothing() {
        storeUsername()

        val credentials = TraktCredentials(context)

        assertThat(credentials.accessToken).isNull()
        assertThat(credentials.hasCredentials()).isFalse()
    }

    @Test
    fun migrate_noUsername_doesNothing() {
        storeRefreshToken()

        val credentials = TraktCredentials(context)

        assertThat(credentials.accessToken).isNull()
        assertThat(credentials.hasCredentials()).isFalse()
    }

    @Test
    fun migrate_hasNewAccessToken_keepsIt() {
        storeUsername()
        val testAccessToken = "access-token"
        TraktOAuthSettings.storeTokens(context, testAccessToken, TEST_REFRESH_TOKEN, 3600)

        val credentials = TraktCredentials(context)

        assertThat(credentials.accessToken).isEqualTo(testAccessToken)
        assertThat(credentials.hasCredentials()).isTrue()
    }

    @Test
    fun migrate_afterRemoveCredentials_doesNothing() {
        storeUsername()
        storeRefreshToken()
        TraktCredentials(context).removeCredentials()

        val credentials = TraktCredentials(context)

        assertThat(credentials.accessToken).isNull()
        assertThat(credentials.hasCredentials()).isFalse()
        assertThat(credentials.username).isNull()
        assertThat(TraktOAuthSettings.getRefreshToken(context)).isNull()
    }

}
