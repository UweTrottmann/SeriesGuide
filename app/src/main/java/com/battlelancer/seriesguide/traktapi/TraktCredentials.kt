// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright © 2014 Uwe Trottmann <uwe@uwetrottmann.com>

package com.battlelancer.seriesguide.traktapi

import android.accounts.AccountManager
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
import com.battlelancer.seriesguide.sync.AccountUtils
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
    private var hasCredentials: Boolean

    /**
     * Get the username.
     */
    var username: String?
        private set

    init {
        username = PreferenceManager.getDefaultSharedPreferences(this.context)
            .getString(KEY_USERNAME, null)
        hasCredentials = !TextUtils.isEmpty(accessToken)
    }

    /**
     * If there is a username and access token.
     */
    fun hasCredentials(): Boolean {
        return hasCredentials
    }

    /**
     * If connected, stores the connection [issue] (see [TraktSettings.setConnectionIssue]) and if
     * it changed shows a notification that sends the user to the Trakt connect screen.
     *
     * Keeps the access token and username, so for [ConnectionIssue.Auth] the user can sign in to
     * the same account again.
     */
    @Synchronized
    fun reportConnectionIssue(issue: ConnectionIssue) {
        if (!hasCredentials) {
            return // Not connected, nothing to resolve
        }
        if (!TraktSettings.setConnectionIssue(context, issue)) {
            return // Connection issue already stored, user was already notified
        }

        val message = getConnectionIssueMessage(issue)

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
     * Returns a message that explains the connection [issue] and what to do about it.
     */
    fun getConnectionIssueMessage(issue: ConnectionIssue): String {
        return when (issue) {
            ConnectionIssue.Auth -> context.getString(R.string.trakt_connection_issue_auth)
            ConnectionIssue.AccountLocked -> context.getString(R.string.trakt_error_account_locked)
            is ConnectionIssue.AccountLimit -> {
                val type = when (issue) {
                    ConnectionIssue.AccountLimit.Unspecified -> null
                    ConnectionIssue.AccountLimit.WatchedHistory ->
                        R.string.trakt_connection_issue_limit_history
                    ConnectionIssue.AccountLimit.Watchlist ->
                        R.string.trakt_connection_issue_limit_watchlist
                    ConnectionIssue.AccountLimit.Library ->
                        R.string.trakt_connection_issue_limit_library
                    ConnectionIssue.AccountLimit.Notes ->
                        R.string.trakt_connection_issue_limit_notes
                }
                // All are complete sentences, so they can be translated separately.
                listOfNotNull(
                    R.string.trakt_connection_issue_limit,
                    type,
                    R.string.trakt_connection_issue_limit_generic
                ).joinToString(" ") { context.getString(it) }
            }
        }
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
        hasCredentials = false
        setAccessToken(null)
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
        get() {
            val account = AccountUtils.getAccount(context) ?: return null
            val manager = AccountManager.get(context)
            return manager.getPassword(account)
        }

    /**
     * Stores the given access token.
     */
    @Synchronized
    fun storeAccessToken(accessToken: String) {
        require(!TextUtils.isEmpty(accessToken)) { "Access token is null or empty." }
        hasCredentials = setAccessToken(accessToken)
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

    private fun setAccessToken(accessToken: String?): Boolean {
        var account = AccountUtils.getAccount(context)
        if (account == null) {
            // try to create a new account
            AccountUtils.createAccount(context)
        }

        account = AccountUtils.getAccount(context)
        if (account == null) {
            // give up
            return false
        }

        val manager = AccountManager.get(context)
        manager.setPassword(account, accessToken)

        return true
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
        var accessToken: String? = null
        var refreshToken: String? = null
        var expiresIn: Long = -1
        try {
            val response = trakt.refreshAccessToken(oldRefreshToken)
            val token = response.body()
            if (response.isSuccessful && token != null) {
                accessToken = token.access_token
                refreshToken = token.refresh_token
                expiresIn = token.expires_in?.toLong() ?: 0
            } else {
                if (!TraktV2.isUnauthorized(response)) {
                    Errors.logAndReport("refresh access token", response)
                }
            }
        } catch (e: Exception) {
            Errors.logAndReport("refresh access token", e)
        }

        // Is the returned data valid?
        if (TextUtils.isEmpty(accessToken) || TextUtils.isEmpty(refreshToken) || expiresIn < 1) {
            Timber.e("refreshAccessToken: returned data not valid")
            return false
        }

        // store the new access token, refresh token and expiry date
        if (!setAccessToken(accessToken)
            || !TraktOAuthSettings.storeRefreshData(context, refreshToken!!, expiresIn)) {
            Timber.e("refreshAccessToken: saving failed")
            return false
        }

        Timber.d("refreshAccessToken: success")
        return true
    }

    companion object {
        private const val KEY_USERNAME = "com.battlelancer.seriesguide.traktuser"
        private const val KEY_DISPLAYNAME = "com.battlelancer.seriesguide.traktuser.name"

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
