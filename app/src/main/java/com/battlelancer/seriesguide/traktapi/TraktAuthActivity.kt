// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright © 2014 Uwe Trottmann <uwe@uwetrottmann.com>

package com.battlelancer.seriesguide.traktapi

import android.os.Bundle
import androidx.activity.viewModels
import androidx.core.text.HtmlCompat
import com.battlelancer.seriesguide.R
import com.battlelancer.seriesguide.SgApp.Companion.getServicesComponent
import com.battlelancer.seriesguide.sync.SgSyncAdapter
import com.battlelancer.seriesguide.traktapi.TraktAuthActivityModel.ConnectResult
import com.battlelancer.seriesguide.util.Errors
import timber.log.Timber
import java.math.BigInteger
import java.security.SecureRandom

/**
 * A [BaseOAuthActivity] for Trakt.
 */
class TraktAuthActivity : BaseOAuthActivity() {

    private var state: String? = null
    private val model by viewModels<TraktAuthActivityModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        model.connectResult.observe(this) {
            handleTraktConnectResult(it)
        }

        if (savedInstanceState != null) {
            // restore state on recreation
            // (e.g. if launching external browser dropped us out of memory)
            state = savedInstanceState.getString(KEY_STATE)
        }
    }

    override fun setupActionBar() {
        super.setupActionBar()
        setTitle(R.string.connect_trakt)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_STATE, state)
    }

    override val authorizationUrl: String?
        get() {
            val state = BigInteger(130, SecureRandom()).toString(32).also {
                this.state = it
            }
            return getServicesComponent(this).trakt().buildAuthorizationUrl(state)
        }

    override val authErrorMessage: String
        get() = getString(R.string.trakt_error_credentials)

    override fun fetchTokensAndFinish(authCode: String?, state: String?) {
        activateFallbackButtons()

        if (model.connectInProgress) {
            // connect task is still running
            setMessage(getString(R.string.waitplease), true)
            return
        }

        // if state does not match what we sent, drop the auth code
        val currentState = this.state
        if (currentState == null || currentState != state) {
            // log trakt OAuth failures
            Errors.logAndReportNoBend(
                ACTION_FETCHING_TOKENS,
                TraktOAuthError(ACTION_FETCHING_TOKENS, ERROR_DESCRIPTION_STATE_MISMATCH)
            )
            setMessage(
                authErrorMessage + if (currentState == null) {
                    "\n\n(State is null.)"
                } else {
                    "\n\n(State does not match. Cross-site request forgery detected.)"
                }
            )
            return
        }

        if (authCode.isNullOrEmpty()) {
            // no valid auth code, remain in activity and show fallback buttons
            Timber.e("Failed because no auth code returned.")
            setMessage("$authErrorMessage\n\n(No auth code returned.)")
            return
        }

        // fetch access token with given OAuth auth code
        setMessage(getString(R.string.waitplease), true)
        model.connectTrakt(authCode)
    }

    private fun handleTraktConnectResult(event: ConnectResult) {
        val errorMessage: String
        val debugMessage: String?
        // Do not use else, so new results cause a compile error until handled here.
        when (event) {
            ConnectResult.Success -> {
                // Credentials were stored successfully: trigger a sync, notifies user via toast.
                SgSyncAdapter.requestSyncDeltaImmediate(this, true)
                finish()
                return
            }

            ConnectResult.Offline -> {
                errorMessage = getString(R.string.offline)
                debugMessage = null
            }

            ConnectResult.ApiError -> {
                errorMessage = getString(R.string.api_error_generic, getString(R.string.trakt))
                debugMessage = null
            }

            ConnectResult.AccountLocked -> {
                errorMessage = getString(R.string.trakt_error_account_locked)
                debugMessage = null
            }

            ConnectResult.DifferentAccount -> {
                errorMessage = getString(R.string.trakt_error_different_account)
                debugMessage = null
            }

            is ConnectResult.AuthError -> {
                errorMessage = getString(R.string.trakt_error_credentials)
                debugMessage = event.debugMessage
            }

            is ConnectResult.StorageError -> {
                errorMessage = getString(R.string.trakt_error_credentials)
                debugMessage = event.debugMessage
            }
        }

        val errorText: CharSequence = if (debugMessage != null) {
            HtmlCompat.fromHtml(
                "<p>$errorMessage</p><p><i>$debugMessage</i></p>",
                HtmlCompat.FROM_HTML_MODE_COMPACT
            )
        } else {
            errorMessage
        }

        setMessage(errorText)
        activateFallbackButtons()
    }

    companion object {
        private const val KEY_STATE = "state"
        private const val ACTION_FETCHING_TOKENS = "fetching tokens"
        private const val ERROR_DESCRIPTION_STATE_MISMATCH =
            "invalid_state, State is null or does not match."
    }
}