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
 * Tests storing tokens and migrating the access token from the system account, see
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
        private const val TEST_DISPLAY_NAME = "Display Name"
        private const val TEST_ACCESS_TOKEN = "access-token"
        private const val TEST_REFRESH_TOKEN = "refresh-token"
        private const val TEST_EXPIRES_IN = 3600L // 1 hour
    }

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun TraktCredentials.storeTokens(accessToken: String, refreshToken: String) =
        storeTokens(accessToken, refreshToken, TEST_EXPIRES_IN)

    private fun TraktCredentials.storeRefreshedTokens(
        oldRefreshToken: String,
        accessToken: String,
        refreshToken: String
    ) = storeRefreshedTokens(oldRefreshToken, accessToken, refreshToken, TEST_EXPIRES_IN)

    /**
     * Stores a username like an install where the access token was still stored in the system
     * account. The instance used to store it does not migrate as there is no username, yet.
     */
    private fun storeUsername() {
        TraktCredentials(context).storeUsername(TEST_USERNAME, TEST_DISPLAY_NAME)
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
    fun storeUsername_emptyDisplayName_removesPrevious() {
        val credentials = TraktCredentials(context)
        credentials.storeUsername(TEST_USERNAME, TEST_DISPLAY_NAME)
        val otherUsername = "other-username"

        assertThat(credentials.storeUsername(otherUsername, "")).isTrue()

        assertThat(credentials.username).isEqualTo(otherUsername)
        assertThat(credentials.displayName).isNull()
    }

    @Test
    fun storeTokens_storesBoth() {
        val credentials = TraktCredentials(context)

        assertThat(credentials.storeTokens(TEST_ACCESS_TOKEN, TEST_REFRESH_TOKEN)).isTrue()

        assertThat(credentials.accessToken).isEqualTo(TEST_ACCESS_TOKEN)
        assertThat(credentials.refreshToken).isEqualTo(TEST_REFRESH_TOKEN)
        assertThat(credentials.hasCredentials()).isTrue()
    }

    @Test
    fun storeRefreshedTokens_oldRefreshTokenMatches_stores() {
        val credentials = TraktCredentials(context)
        credentials.storeTokens(TEST_ACCESS_TOKEN, TEST_REFRESH_TOKEN)
        val newAccessToken = "new-access-token"
        val newRefreshToken = "new-refresh-token"

        val stored = credentials.storeRefreshedTokens(
            TEST_REFRESH_TOKEN, newAccessToken, newRefreshToken
        )

        assertThat(stored).isTrue()
        assertThat(credentials.accessToken).isEqualTo(newAccessToken)
        assertThat(credentials.refreshToken).isEqualTo(newRefreshToken)
    }

    @Test
    fun storeRefreshedTokens_afterRemoveCredentials_discards() {
        val credentials = TraktCredentials(context)
        credentials.storeTokens(TEST_ACCESS_TOKEN, TEST_REFRESH_TOKEN)
        credentials.removeCredentials()

        val stored = credentials.storeRefreshedTokens(
            TEST_REFRESH_TOKEN, "new-access-token", "new-refresh-token"
        )

        assertThat(stored).isFalse()
        assertThat(credentials.accessToken).isNull()
        assertThat(credentials.refreshToken).isNull()
        assertThat(credentials.hasCredentials()).isFalse()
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
        TraktOAuthSettings.storeTokens(
            context, TEST_ACCESS_TOKEN, TEST_REFRESH_TOKEN, TEST_EXPIRES_IN
        )

        val credentials = TraktCredentials(context)

        assertThat(credentials.accessToken).isEqualTo(TEST_ACCESS_TOKEN)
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
