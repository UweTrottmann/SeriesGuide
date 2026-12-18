// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright © 2015 Uwe Trottmann <uwe@uwetrottmann.com>

package com.battlelancer.seriesguide.traktapi

import android.content.Context
import android.content.SharedPreferences
import android.text.format.DateUtils
import androidx.annotation.VisibleForTesting

/**
 * Stores the Trakt OAuth tokens.
 *
 * Only [TraktCredentials] should use this, it makes sure writes are synchronized.
 *
 * Note: this settings file is included in Auto Backup and device transfer on purpose, so Trakt
 * stays connected after restoring or moving to a new device.
 */
object TraktOAuthSettings {

    private const val KEY_ACCESS_TOKEN = "trakt.access_token"

    @VisibleForTesting
    internal const val KEY_REFRESH_TOKEN = "trakt.refresh_token"
    private const val KEY_ACCESS_TOKEN_EXPIRY_DATE = "trakt.access_token_expiry"

    @VisibleForTesting
    internal const val SETTINGS_FILE = "trakt-oauth-settings"

    /**
     * Returns the access token or `null` if there is none.
     */
    fun getAccessToken(context: Context): String? =
        getSettings(context).getString(KEY_ACCESS_TOKEN, null)

    /**
     * Stores the access token, refresh token and expiry date at once, so the stored tokens always
     * belong together.
     *
     * @param expiresIn The access token expires duration in seconds.
     * @return Returns true if the new values were successfully written to persistent storage.
     */
    fun storeTokens(
        context: Context,
        accessToken: String,
        refreshToken: String,
        expiresIn: Long
    ): Boolean =
        getSettings(context).edit()
            .putString(KEY_ACCESS_TOKEN, accessToken)
            .putString(KEY_REFRESH_TOKEN, refreshToken)
            .putLong(
                KEY_ACCESS_TOKEN_EXPIRY_DATE,
                System.currentTimeMillis() + expiresIn * DateUtils.SECOND_IN_MILLIS
            )
            .commit()

    /**
     * Removes the access token, refresh token and expiry date.
     *
     * @return Returns true if the values were successfully removed from persistent storage.
     */
    fun clear(context: Context): Boolean =
        getSettings(context).edit()
            .remove(KEY_ACCESS_TOKEN)
            .remove(KEY_REFRESH_TOKEN)
            .remove(KEY_ACCESS_TOKEN_EXPIRY_DATE)
            .commit()

    /**
     * Returns the refresh token or `null` if there is none.
     */
    fun getRefreshToken(context: Context): String? =
        getSettings(context).getString(KEY_REFRESH_TOKEN, null)

    private fun getSettings(context: Context): SharedPreferences =
        context.getSharedPreferences(SETTINGS_FILE, Context.MODE_PRIVATE)
}
