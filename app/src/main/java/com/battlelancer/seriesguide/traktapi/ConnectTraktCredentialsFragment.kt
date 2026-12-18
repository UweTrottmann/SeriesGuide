// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright © 2012 Uwe Trottmann <uwe@uwetrottmann.com>

package com.battlelancer.seriesguide.traktapi

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isGone
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.battlelancer.seriesguide.R
import com.battlelancer.seriesguide.backend.settings.HexagonSettings
import com.battlelancer.seriesguide.databinding.FragmentConnectTraktCredentialsBinding
import com.battlelancer.seriesguide.shows.ShowsActivityImpl
import com.battlelancer.seriesguide.sync.SgSyncAdapter
import com.battlelancer.seriesguide.sync.SyncProgress
import com.battlelancer.seriesguide.traktapi.TraktSettings.ConnectionIssue
import com.battlelancer.seriesguide.ui.ShowsActivity
import com.battlelancer.seriesguide.ui.widgets.FeatureStatusView.FeatureState
import com.battlelancer.seriesguide.util.ThemeUtils
import com.battlelancer.seriesguide.util.ViewTools.openUriOnClick
import com.uwetrottmann.androidutils.AndroidUtils
import kotlinx.coroutines.launch

/**
 * Interface connect or disconnect Trakt, also shows features not supported while Cloud is signed in.
 */
class ConnectTraktCredentialsFragment : Fragment() {

    private var binding: FragmentConnectTraktCredentialsBinding? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val binding = FragmentConnectTraktCredentialsBinding.inflate(inflater, container, false)
            .also { binding = it }
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = binding ?: return

        ThemeUtils.applyBottomPaddingForNavigationBar(binding.scrollViewTraktCredentials)

        val hexagonEnabled = HexagonSettings.isEnabled(requireContext())
        val state = if (hexagonEnabled) FeatureState.DISABLED else FeatureState.SUPPORTED
        binding.featureStatusTraktCheckIn.setFeatureState(state)
        binding.featureStatusTraktSync.setFeatureState(state)
        binding.featureStatusTraktSyncShows.setFeatureState(state)
        binding.featureStatusTraktSyncMovies.setFeatureState(state)

        // library button
        binding.buttonTraktLibrary.setOnClickListener {
            // Show discover tab, will now have links to trakt lists
            startActivity(
                ShowsActivity.newIntent(requireContext(), ShowsActivityImpl.Tab.DISCOVER.index)
            )
        }
        binding.buttonTraktDeleteAccount.openUriOnClick(getString(R.string.url_trakt_delete_account))

        viewLifecycleOwner.lifecycleScope.launch {
            // Only update while views are shown.
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                SyncProgress.latestEventReadOnly.collect {
                    binding.syncStatusTrakt.setProgress(it)
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                TraktSettings.connectionIssueChanges(requireContext()).collect {
                    updateConnectionIssueViews(it)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        updateViews()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        binding = null
    }

    private fun updateViews() {
        val binding = binding ?: return
        val traktCredentials = TraktCredentials.get(requireContext())
        val hasCredentials = traktCredentials.hasCredentials()
        if (hasCredentials) {
            var username = traktCredentials.username
            val displayName = traktCredentials.displayName
            if (!displayName.isNullOrEmpty() && username != displayName) {
                if (AndroidUtils.isRtlLayout) {
                    username = "($displayName) $username"
                } else {
                    username = "$username ($displayName)"
                }
            }
            binding.textViewTraktUser.text = username
        } else {
            binding.textViewTraktUser.text = null
        }
        setAccountButtonState(!hasCredentials)
        binding.buttonTraktLibrary.isGone = !hasCredentials
    }

    /**
     * Shows details about the connection [issue] and an action to resolve it. The account button
     * stays available, so the user can always disconnect instead.
     */
    private fun updateConnectionIssueViews(issue: ConnectionIssue?) {
        val binding = binding ?: return
        val textView = binding.textViewTraktConnectionIssue
        val button = binding.buttonTraktConnectionIssueAction
        if (issue == null) {
            textView.isGone = true
            button.isGone = true
            return
        }

        val message = when (issue) {
            ConnectionIssue.AUTH -> R.string.trakt_connection_issue_auth
            ConnectionIssue.ACCOUNT_LIMIT -> R.string.trakt_connection_issue_limit
            ConnectionIssue.ACCOUNT_LOCKED -> R.string.trakt_error_account_locked
        }.let { getString(it) }
        // While there is a connection issue, jobs are not processed, so also not sent to Cloud
        textView.text = if (HexagonSettings.isEnabled(requireContext())) {
            "$message\n\n${getString(R.string.trakt_connection_issue_cloud)}"
        } else {
            message
        }
        textView.isGone = false

        button.isEnabled = true
        if (issue == ConnectionIssue.AUTH) {
            button.setText(R.string.trakt_action_sign_in)
            button.setOnClickListener {
                // Like connecting, but clears the connection issue only for the same account
                it.isEnabled = false
                startActivity(Intent(activity, TraktAuthActivity::class.java))
            }
        } else {
            button.setText(R.string.action_try_again)
            button.setOnClickListener {
                // User says the connection issue is resolved, if not syncing will report it again
                TraktCredentials.get(requireContext()).clearConnectionIssue()
                SgSyncAdapter.requestSyncDeltaImmediate(requireContext(), true)
            }
        }
        button.isGone = false
    }

    private fun connect() {
        val binding = binding ?: return
        binding.buttonTraktConnect.isEnabled = false
        startActivity(Intent(activity, TraktAuthActivity::class.java))
    }

    private fun disconnect() {
        TraktCredentials.get(requireContext()).removeCredentials()
        updateViews()
    }

    private fun setAccountButtonState(connectEnabled: Boolean) {
        val buttonAccount = binding?.buttonTraktConnect ?: return
        buttonAccount.isEnabled = true
        buttonAccount.setText(if (connectEnabled) R.string.connect else R.string.disconnect)
        if (connectEnabled) {
            buttonAccount.setOnClickListener { connect() }
        } else {
            buttonAccount.setOnClickListener { disconnect() }
        }
    }
}