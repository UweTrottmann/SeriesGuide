// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright © 2021 Uwe Trottmann <uwe@uwetrottmann.com>

package com.battlelancer.seriesguide.traktapi

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.battlelancer.seriesguide.SgApp
import com.battlelancer.seriesguide.jobs.NetworkJobProcessor
import com.battlelancer.seriesguide.util.Errors
import com.uwetrottmann.androidutils.AndroidUtils
import com.uwetrottmann.trakt5.TraktV2
import com.uwetrottmann.trakt5.entities.AccessToken
import com.uwetrottmann.trakt5.entities.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import retrofit2.Response
import retrofit2.awaitResponse
import timber.log.Timber
import java.io.IOException

class TraktAuthActivityModel(application: Application) : AndroidViewModel(application) {

    sealed interface ConnectResult {
        data object Success : ConnectResult
        data object Offline : ConnectResult

        /** The auth code or tokens are invalid, or a request using them was rejected. */
        data class AuthError(val debugMessage: String? = null) : ConnectResult

        /** The Trakt API failed or returned unexpected data. */
        data object ApiError : ConnectResult
        data object AccountLocked : ConnectResult

        /** Signed in again to a different account than the connected one. */
        data object DifferentAccount : ConnectResult

        /** Storing the credentials failed. */
        data class StorageError(val debugMessage: String) : ConnectResult
    }

    var connectInProgress: Boolean = false
    val connectResult = MutableLiveData<ConnectResult>()

    /**
     * Expects a valid Trakt OAuth auth code. Retrieves the access token and username
     * for the associated user. If successful, the credentials and user info are stored.
     *
     * If signing in again to resolve a [TraktSettings.ConnectionIssue], only allows the same
     * account and if it fails restores the previous credentials, so the connection issue remains.
     */
    fun connectTrakt(authCode: String?) = viewModelScope.launch(Dispatchers.Default) {
        connectInProgress = true

        // If signing in again because of a connection issue jobs and sync state should not be
        // cleared so they can resume once the new access token was stored.
        val credentials = TraktCredentials.get(getApplication())
        val isSignInAgain = credentials.hasCredentials()
                && TraktSettings.hasConnectionIssue(getApplication())
        val previousUsername = credentials.username
        val previousAccessToken = if (isSignInAgain) credentials.accessToken else null
        val previousRefreshToken =
            if (isSignInAgain) TraktOAuthSettings.getRefreshToken(getApplication()) else null
        var hasStoredNewTokens = false

        val taskResult: ConnectResult = withContext(Dispatchers.IO) {
            // check for connectivity
            if (!AndroidUtils.isNetworkConnected(getApplication())) {
                return@withContext ConnectResult.Offline
            }

            // check if we have any usable data
            if (authCode.isNullOrEmpty()) {
                Timber.e("Failed because auth code is empty.")
                return@withContext ConnectResult.AuthError()
            }

            val trakt = SgApp.getServicesComponent(getApplication()).trakt()

            // get access token
            var accessToken: String? = null
            var refreshToken: String? = null
            var expiresIn: Long = -1
            try {
                val response: Response<AccessToken> = trakt.exchangeCodeForAccessToken(authCode)
                val body = response.body()
                if (response.isSuccessful && body != null) {
                    accessToken = body.access_token
                    refreshToken = body.refresh_token
                    expiresIn = body.expires_in?.toLong() ?: -1L
                } else {
                    Errors.logAndReport(
                        "get access token", response,
                        SgTrakt.checkForTraktOAuthError(trakt, response)
                    )
                    return@withContext ConnectResult.AuthError(
                        "get access token HTTP " + response.code()
                    )
                }
            } catch (e: IOException) {
                Errors.logAndReport("get access token", e)
            }

            // did we obtain all required data?
            if (accessToken.isNullOrEmpty()) {
                Timber.e("Failed to obtain access token.")
                return@withContext ConnectResult.AuthError()
            } else if (refreshToken.isNullOrEmpty()) {
                Timber.e("Failed to obtain refresh token")
                return@withContext ConnectResult.AuthError()
            } else if (expiresIn < 1) {
                Timber.e("Failed because no valid expiry time.")
                return@withContext ConnectResult.AuthError()
            }

            if (!isSignInAgain) {
                // reset sync state before hasCredentials may return true
                NetworkJobProcessor(getApplication()).removeObsoleteJobs(false)
                TraktSettings.resetToInitialSync(getApplication())
            }

            // store the access token, refresh token and expiry time
            hasStoredNewTokens = true
            TraktCredentials.get(getApplication()).storeAccessToken(accessToken)
            if (!TraktCredentials.get(getApplication()).hasCredentials()) {
                // saving access token failed, abort.
                Timber.e("Failed because access token can not be stored.")
                return@withContext ConnectResult.StorageError("access token not stored")
            }
            if (!TraktOAuthSettings.storeRefreshData(getApplication(), refreshToken, expiresIn)) {
                // saving refresh token failed, abort.
                Timber.e("Failed because refresh data can not be stored.")
                if (!isSignInAgain) {
                    TraktCredentials.get(getApplication()).removeCredentials()
                }
                return@withContext ConnectResult.StorageError("refresh token not stored")
            }

            // get user and display name
            var username: String? = null
            var displayname: String? = null
            try {
                val response: Response<Settings> = trakt.users().settings().awaitResponse()
                val body = response.body()
                if (response.isSuccessful && body != null) {
                    val user = body.user
                    if (user != null) {
                        username = user.username
                        displayname = user.name
                    }
                } else {
                    Errors.logAndReport(
                        "get user settings", response,
                        SgTrakt.checkForTraktError(trakt, response)
                    )
                    return@withContext when {
                        TraktV2.isUnauthorized(response) -> {
                            // access token already is invalid, remove it :(
                            // If signing in again, previous credentials are restored instead.
                            if (!isSignInAgain) {
                                TraktCredentials.get(getApplication()).removeCredentials()
                            }
                            ConnectResult.AuthError()
                        }
                        TraktV2.isAccountLocked(response) -> {
                            ConnectResult.AccountLocked
                        }
                        else -> {
                            ConnectResult.AuthError(
                                "get user settings HTTP " + response.code()
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                Errors.logAndReport("get user settings", e)
                return@withContext if (AndroidUtils.isNetworkConnected(getApplication())) {
                    ConnectResult.ApiError
                } else {
                    ConnectResult.Offline
                }
            }

            // did we obtain a username (display name is not required)?
            if (username.isNullOrEmpty()) {
                Timber.e("Failed because returned user name is empty.")
                return@withContext ConnectResult.ApiError
            }
            if (isSignInAgain && username != previousUsername) {
                // Jobs and sync state are for the connected account, so require to disconnect
                // before connecting a different account.
                // Note: Trakt now does allow to change the username, so to improve detection should
                // switch to comparing UUID in the future.
                Timber.e("Failed because signed in to a different account.")
                return@withContext ConnectResult.DifferentAccount
            }
            TraktCredentials.get(getApplication()).storeUsername(username, displayname)
            // Clear connection issue last, so syncing only resumes once credentials are complete.
            TraktCredentials.get(getApplication()).clearConnectionIssue()

            Timber.i("Successfully connected to Trakt.")
            return@withContext ConnectResult.Success
        }

        if (isSignInAgain && hasStoredNewTokens && taskResult != ConnectResult.Success) {
            restoreCredentials(previousAccessToken, previousRefreshToken)
        }

        connectInProgress = false
        connectResult.postValue(taskResult)
    }

    /**
     * Restores the access and refresh token from before signing in again, so the user can not
     * accidentally use another account or a broken sign-in, and the connection issue remains.
     */
    private fun restoreCredentials(accessToken: String?, refreshToken: String?) {
        Timber.i("Restoring previous Trakt credentials.")
        val credentials = TraktCredentials.get(getApplication())
        if (accessToken.isNullOrEmpty()) {
            credentials.removeCredentials() // Should not happen, but do not keep new token.
        } else {
            credentials.storeAccessToken(accessToken)
        }
        // The access token is invalid anyhow, so no need to restore expiry time.
        TraktOAuthSettings.storeRefreshData(getApplication(), refreshToken ?: "", 0)
    }

}