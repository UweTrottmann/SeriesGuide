// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright © 2014 Uwe Trottmann <uwe@uwetrottmann.com>

package com.battlelancer.seriesguide.traktapi

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.text.TextUtils
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.TaskStackBuilder
import androidx.core.content.getSystemService
import androidx.preference.PreferenceManager
import com.battlelancer.seriesguide.R
import com.battlelancer.seriesguide.SgApp
import com.battlelancer.seriesguide.settings.NotificationSettings
import com.battlelancer.seriesguide.traktapi.TraktSettings.ConnectionIssue
import com.battlelancer.seriesguide.ui.ShowsActivity
import com.battlelancer.seriesguide.util.Errors
import com.uwetrottmann.trakt5.TraktV2
import timber.log.Timber

/**
 * Manages the user's Trakt credentials.
 */
class TraktCredentials private constructor(context: Context) {

    private val context: Context = context.applicationContext

    /**
     * Get the username.
     */
    var username: String?
        private set

    init {
        username = PreferenceManager.getDefaultSharedPreferences(this.context)
            .getString(KEY_USERNAME, null)
        migrateAccessToken()
    }

    /**
     * The access token used to be stored as the password of the system account. To avoid using
     * the AccountManager APIs, instead of copying it, store an invalid access token if an account
     * was connected (username and refresh token exist).
     * [com.battlelancer.seriesguide.util.AllApisAuthenticator] then obtains a new access token
     * using the refresh token.
     *
     * If there is no refresh token, does nothing so the user has to connect again.
     */
    private fun migrateAccessToken() {
        if (!accessToken.isNullOrEmpty()
            || username.isNullOrEmpty()
            || TraktOAuthSettings.getRefreshToken(context).isNullOrEmpty()) {
            return
        }
        Timber.i("Migrating access token, storing placeholder to trigger refresh")
        storeAccessToken(MIGRATED_ACCESS_TOKEN)
    }

    /**
     * If there is an access token.
     */
    fun hasCredentials(): Boolean {
        return !accessToken.isNullOrEmpty()
    }

    /**
     * If connected, stores the connection [issue] (see [TraktSettings.setConnectionIssue]) and if
     * it changed shows a notification that sends the user to the Trakt connect screen.
     *
     * Keeps the access token and username, so for [ConnectionIssue.AUTH] the user can sign in to
     * the same account again.
     */
    @Synchronized
    fun reportConnectionIssue(issue: ConnectionIssue) {
        if (!hasCredentials()) {
            return // Not connected, nothing to resolve
        }
        if (!TraktSettings.setConnectionIssue(context, issue)) {
            return // Connection issue already stored, user was already notified
        }

        val message = when (issue) {
            ConnectionIssue.AUTH -> R.string.trakt_connection_issue_auth
            ConnectionIssue.ACCOUNT_LIMIT -> R.string.trakt_connection_issue_limit
            ConnectionIssue.ACCOUNT_LOCKED -> R.string.trakt_error_account_locked
        }.let { context.getString(it) }

        val nb = NotificationCompat.Builder(context, SgApp.NOTIFICATION_CHANNEL_ERRORS)
        NotificationSettings.setDefaultsForChannelErrors(context, nb)

        nb.setSmallIcon(R.drawable.ic_notification)
        nb.setContentTitle(context.getString(R.string.trakt_connection_issue_title))
        nb.setContentText(message)
        nb.setTicker(message)
        nb.setStyle(NotificationCompat.BigTextStyle().bigText(message))

        val intent = TaskStackBuilder.create(context)
            .addNextIntent(Intent(context, ShowsActivity::class.java))
            .addNextIntent(Intent(context, ConnectTraktActivity::class.java))
            .getPendingIntent(
                0,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        nb.setContentIntent(intent)
        nb.setAutoCancel(true)

        val nm = context.getSystemService<NotificationManager>()
        nm?.notify(SgApp.NOTIFICATION_TRAKT_AUTH_ID, nb.build())
    }

    /**
     * Removes any stored [ConnectionIssue] and its notification.
     */
    fun clearConnectionIssue() {
        TraktSettings.clearConnectionIssue(context)
        context.getSystemService<NotificationManager>()?.cancel(SgApp.NOTIFICATION_TRAKT_AUTH_ID)
    }

    /**
     * Only removes the access token, but keeps the username.
     */
    private fun removeAccessToken() {
        TraktOAuthSettings.storeAccessToken(context, null)
    }

    /**
     * Removes the username and access token. Also clears any [ConnectionIssue] as it no longer
     * applies.
     */
    @Synchronized
    fun removeCredentials() {
        removeAccessToken()
        setUsername(null)
        clearConnectionIssue()
    }

    /**
     * Get the optional display name.
     */
    val displayName: String?
        get() = PreferenceManager.getDefaultSharedPreferences(context)
            .getString(KEY_DISPLAYNAME, null)

    /**
     * Get the access token. Avoid keeping this in memory, maybe calling [hasCredentials]
     * is sufficient.
     */
    val accessToken: String?
        get() = TraktOAuthSettings.getAccessToken(context)

    /**
     * Stores the given access token. Returns `false` if storing failed.
     */
    @Synchronized
    fun storeAccessToken(accessToken: String): Boolean {
        require(!TextUtils.isEmpty(accessToken)) { "Access token is null or empty." }
        return TraktOAuthSettings.storeAccessToken(context, accessToken)
    }

    /**
     * Stores the given user name and display name.
     */
    @Synchronized
    fun storeUsername(username: String, displayname: String?): Boolean {
        require(!TextUtils.isEmpty(username)) { "Username is null or empty." }
        return (setUsername(username)
                && !TextUtils.isEmpty(displayname) && setDisplayname(displayname))
    }

    private fun setUsername(username: String?): Boolean {
        this.username = username
        return PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putString(KEY_USERNAME, username)
            .commit()
    }

    private fun setDisplayname(displayname: String?): Boolean {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putString(KEY_DISPLAYNAME, displayname)
            .commit()
    }

    /**
     * Tries to refresh the current access token. Returns `false` on failure.
     *
     * Blocks until the request completes.
     *
     * Note: calls to this must be synchronized, currently
     * [com.battlelancer.seriesguide.util.AllApisAuthenticator] makes sure only one refresh runs
     * at a time.
     */
    fun refreshAccessToken(trakt: TraktV2): Boolean {
        // Is there a refresh token?
        val oldRefreshToken = TraktOAuthSettings.getRefreshToken(context)
        if (oldRefreshToken.isNullOrEmpty()) {
            Timber.d("refreshAccessToken: no refresh token, give up")
            return false
        }
        Timber.d("refreshAccessToken: have refresh token, request to refresh")

        // Try to get a new access token from Trakt
        val (accessToken, refreshToken, expiresIn) = try {
            val response = trakt.refreshAccessToken(oldRefreshToken)
            val token = response.body()
            if (response.isSuccessful && token != null) {
                Triple<String?, String?, Long>(
                    token.access_token,
                    token.refresh_token,
                    token.expires_in?.toLong() ?: EXPIRES_IN_NO_VALUE
                )
            } else {
                if (!TraktV2.isUnauthorized(response)) {
                    Errors.logAndReport("refresh access token", response)
                }
                Triple(null, null, EXPIRES_IN_NO_VALUE)
            }
        } catch (e: Exception) {
            Errors.logAndReport("refresh access token", e)
            Triple(null, null, EXPIRES_IN_NO_VALUE)
        }

        // Is the returned data valid?
        if (accessToken.isNullOrEmpty() || refreshToken.isNullOrEmpty() || expiresIn < 1) {
            Timber.e("refreshAccessToken: returned data not valid")
            return false
        }

        // store the new access token, refresh token and expiry date
        if (!storeAccessToken(accessToken)
            || !TraktOAuthSettings.storeRefreshData(context, refreshToken, expiresIn)) {
            Timber.e("refreshAccessToken: saving failed")
            return false
        }

        Timber.d("refreshAccessToken: success")
        return true
    }

    companion object {
        private const val KEY_USERNAME = "com.battlelancer.seriesguide.traktuser"
        private const val KEY_DISPLAYNAME = "com.battlelancer.seriesguide.traktuser.name"

        /** An access token that is invalid, see [migrateAccessToken]. */
        private const val MIGRATED_ACCESS_TOKEN = "invalid-migrated-token"
        private const val EXPIRES_IN_NO_VALUE = 0L

        @SuppressLint("StaticFieldLeak")
        private var instance: TraktCredentials? = null

        @JvmStatic
        fun get(context: Context): TraktCredentials {
            // double-checked locking
            return instance ?: synchronized(this) {
                instance ?: TraktCredentials(context).also { instance = it }
            }
        }

        /**
         * Checks for existing Trakt credentials. If there aren't any valid ones, launches the Trakt
         * connect flow.
         *
         * @return **true** if credentials are valid, **false** if invalid and launching trakt
         * connect flow.
         */
        @JvmStatic
        fun ensureCredentials(context: Context): Boolean {
            if (!get(context).hasCredentials()) {
                // launch trakt connect flow
                Toast.makeText(context, R.string.trakt_required, Toast.LENGTH_LONG).show()
                context.startActivity(Intent(context, ConnectTraktActivity::class.java))
                return false
            }
            return true
        }
    }

}
