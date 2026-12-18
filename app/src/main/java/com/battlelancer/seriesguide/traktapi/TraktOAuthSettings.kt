// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright © 2015 Uwe Trottmann <uwe@uwetrottmann.com>

package com.battlelancer.seriesguide.traktapi

import android.content.Context
import android.content.SharedPreferences
import android.text.format.DateUtils

object TraktOAuthSettings {

    private const val KEY_REFRESH_TOKEN = "trakt.refresh_token"
    private const val KEY_ACCESS_TOKEN_EXPIRY_DATE = "trakt.access_token_expiry"
    private const val SETTINGS_FILE = "trakt-oauth-settings"

    /**
     * Returns the refresh token or `null` if there is none.
     */
    fun getRefreshToken(context: Context): String? =
        getSettings(context).getString(KEY_REFRESH_TOKEN, null)

    /**
     * @param refreshToken The trakt refresh token.
     * @param expiresIn The trakt access token expires duration in seconds.
     * @return Returns true if the new values were successfully written to persistent storage.
     */
    fun storeRefreshData(context: Context, refreshToken: String, expiresIn: Long): Boolean =
        getSettings(context).edit()
            .putString(KEY_REFRESH_TOKEN, refreshToken)
            .putLong(
                KEY_ACCESS_TOKEN_EXPIRY_DATE,
                System.currentTimeMillis() + expiresIn * DateUtils.SECOND_IN_MILLIS
            )
            .commit()

    private fun getSettings(context: Context): SharedPreferences =
        context.getSharedPreferences(SETTINGS_FILE, Context.MODE_PRIVATE)
}
