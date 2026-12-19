// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright © 2017 Uwe Trottmann <uwe@uwetrottmann.com>

package com.battlelancer.seriesguide.sync

import android.content.Context
import com.battlelancer.seriesguide.SgApp
import com.battlelancer.seriesguide.movies.tools.MovieTools
import com.battlelancer.seriesguide.shows.tools.ShowTools2
import com.battlelancer.seriesguide.traktapi.SgTrakt
import com.battlelancer.seriesguide.traktapi.TraktCredentials
import com.battlelancer.seriesguide.traktapi.TraktSettings
import com.battlelancer.seriesguide.traktapi.TraktSettings.ConnectionIssue
import com.battlelancer.seriesguide.traktapi.TraktTools3
import com.battlelancer.seriesguide.traktapi.TraktTools4
import com.battlelancer.seriesguide.traktapi.TraktTools4.TraktErrorResponse
import com.battlelancer.seriesguide.traktapi.TraktTools4.TraktNonNullResponse
import com.battlelancer.seriesguide.util.Errors
import com.github.michaelbull.result.getOrElse
import com.uwetrottmann.androidutils.AndroidUtils
import com.uwetrottmann.trakt5.TraktV2
import com.uwetrottmann.trakt5.services.Sync
import com.uwetrottmann.trakt5.services.Users
import org.threeten.bp.OffsetDateTime
import retrofit2.Response
import timber.log.Timber

/**
 * Syncs episode watched and collected state, episode ratings, show ratings,
 * watchlist, collection and watched movies and movie ratings with Trakt.
 */
class TraktSync(
    val context: Context,
    val showTools2: ShowTools2,
    val movieTools: MovieTools,
    val trakt: SgTrakt,
    val progress: SyncProgress
) {

    val traktTools = TraktTools4(trakt)

    // Cache services
    val sync: Sync = trakt.sync()
    val users: Users = trakt.users()

    private fun noConnection(): Boolean {
        return if (AndroidUtils.isNetworkConnected(context)) {
            false
        } else {
            progress.recordError()
            true
        }
    }

    /**
     * Syncs episode watched and collected state, episode ratings, show ratings,
     * watchlist, collection and watched movies and movie ratings with Trakt.
     *
     * Does not delete any movies from the database that are no longer on a built-in (or custom)
     * list afterward, this is done in a later sync step.
     *
     * To not conflict with Hexagon sync, can turn on [onlyRatings] so only
     * ratings are synced.
     *
     * Throws [SyncCanceledException] if the sync was canceled.
     */
    @Throws(SyncCanceledException::class)
    fun sync(onlyRatings: Boolean): SgSyncAdapter.UpdateResult {
        progress.publish(SyncProgress.Step.TRAKT)
        // While responses might get returned from the disk cache,
        // this is not desirable when syncing, so frequently check for a network connection.
        // Note: looked into creating a separate HTTP client without cache, but it makes sense
        // to keep one as some of the responses are re-used in other parts of the app.
        if (noConnection()) return SgSyncAdapter.UpdateResult.INCOMPLETE

        // Get last activity timestamps.
        val lastActivity = TraktTools3.getLastActivity(context)
            .getOrElse {
                progress.recordError()
                Timber.e("performTraktSync: last activity download failed")
                return SgSyncAdapter.UpdateResult.INCOMPLETE
            }

        val ratingsSync = TraktRatingsSync(this)
        val tmdbIdsToShowIds = SgApp.getServicesComponent(context).showTools()
            .getTmdbIdsToShowIds()
        if (tmdbIdsToShowIds.isEmpty()) {
            Timber.d("performTraktSync: no local shows, skip shows")
        } else {
            // EPISODES
            if (!onlyRatings) {
                // Download and upload episode watched and collected flags.
                progress.publish(SyncProgress.Step.TRAKT_EPISODES)
                progress.throwIfCanceled()
                if (noConnection()) return SgSyncAdapter.UpdateResult.INCOMPLETE
                if (!syncEpisodes(
                        tmdbIdsToShowIds,
                        lastWatchedAt = lastActivity.episodesLastWatchedAt,
                        lastCollectedAt = lastActivity.episodesLastCollectedAt
                    )) {
                    progress.recordError()
                    return SgSyncAdapter.UpdateResult.INCOMPLETE
                }
            }
            // Download episode ratings.
            progress.publish(SyncProgress.Step.TRAKT_RATINGS)
            progress.throwIfCanceled()
            if (noConnection()) return SgSyncAdapter.UpdateResult.INCOMPLETE
            if (!ratingsSync.downloadForEpisodes(lastActivity.episodesLastRatedAt)) {
                progress.recordError()
                return SgSyncAdapter.UpdateResult.INCOMPLETE
            }

            // SHOWS
            // Download show ratings.
            progress.throwIfCanceled()
            if (noConnection()) return SgSyncAdapter.UpdateResult.INCOMPLETE
            if (!ratingsSync.downloadForShows(lastActivity.showsLastRatedAt)) {
                progress.recordError()
                return SgSyncAdapter.UpdateResult.INCOMPLETE
            }
            // Download notes
            if (!onlyRatings) {
                progress.publish(SyncProgress.Step.TRAKT_NOTES)
                progress.throwIfCanceled()
                if (noConnection()) return SgSyncAdapter.UpdateResult.INCOMPLETE
                if (!TraktNotesSync(this).syncForShows(lastActivity.notesLastUpdatedAt)) {
                    progress.recordError()
                    return SgSyncAdapter.UpdateResult.INCOMPLETE
                }
            }
        }

        // MOVIES
        progress.publish(SyncProgress.Step.TRAKT_MOVIES)
        // Sync watchlist, collection and watched movies.
        if (!onlyRatings) {
            progress.throwIfCanceled()
            if (noConnection()) return SgSyncAdapter.UpdateResult.INCOMPLETE
            if (!TraktMovieSync(this).syncLists(
                    collectedAt = lastActivity.moviesLastCollectedAt,
                    watchlistedAt = lastActivity.moviesLastWatchlistedAt,
                    watchedAt = lastActivity.moviesLastWatchedAt
                )) {
                progress.recordError()
                return SgSyncAdapter.UpdateResult.INCOMPLETE
            }
            // Note: movies not in any list or not watched will be cleaned up as part of a later
            // sync step.
        }
        // Download movie ratings.
        progress.publish(SyncProgress.Step.TRAKT_RATINGS)
        progress.throwIfCanceled()
        if (noConnection()) return SgSyncAdapter.UpdateResult.INCOMPLETE
        if (!ratingsSync.downloadForMovies(lastActivity.moviesLastRatedAt)) {
            progress.recordError()
            return SgSyncAdapter.UpdateResult.INCOMPLETE
        }

        return SgSyncAdapter.UpdateResult.SUCCESS
    }

    /**
     * Downloads and uploads episode watched and collected flags.
     *
     * Do **NOT** call if there are no local shows to avoid unnecessary work.
     */
    private fun syncEpisodes(
        tmdbIdsToShowIds: Map<Int, Long>,
        lastWatchedAt: OffsetDateTime?,
        lastCollectedAt: OffsetDateTime?
    ): Boolean {
        // Download flags.
        // If initial sync, upload any flags missing on Trakt
        // otherwise clear all local flags not on Trakt.
        val isInitialSync = TraktSettings.isInitialSyncEpisodes(context)

        // Watched episodes.
        val episodeSync = TraktEpisodeSync(this)
        if (!episodeSync.syncWatched(tmdbIdsToShowIds, lastWatchedAt, isInitialSync)) {
            return false // failed, give up.
        }

        // Collected episodes.
        if (!episodeSync.syncCollected(tmdbIdsToShowIds, lastCollectedAt, isInitialSync)) {
            return false
        }

        if (isInitialSync) {
            // Success, set initial sync as complete.
            TraktSettings.setInitialSyncEpisodesCompleted(context)
        }
        return true
    }

    /**
     * Reports auth errors, if the account limit was exceeded or the account is locked as a
     * [ConnectionIssue] so syncing is skipped until the user resolves it. Logs and reports other
     * errors.
     *
     * Pass the account [limit] the request could exceed, so the user can be told where the limit
     * was hit.
     */
    fun <T> handleUnsuccessfulResponse(
        response: Response<T>,
        action: String,
        limit: ConnectionIssue.AccountLimit = ConnectionIssue.AccountLimit.Unspecified
    ) {
        if (SgTrakt.isUnauthorized(context, response)) {
            return // Do not report auth errors.
        } else if (TraktV2.isAccountLimitExceeded(response)) {
            // Currently should only occur on initial sync when uploading items to watchlist or
            // collection (notes upload has its own error handling).
            reportConnectionIssue(limit)
        } else if (TraktV2.isAccountLocked(response)) {
            // Note: Even though uploading typically happens after signing in, which should
            // detect locked accounts, it's possible an account becomes locked afterwards.
            reportConnectionIssue(ConnectionIssue.AccountLocked)
        }
        Errors.logAndReport(action, response)
    }

    /**
     * Like [handleUnsuccessfulResponse], but for [TraktTools4] responses that are already logged
     * and reported. Does nothing if [response] is not one of the handled [TraktErrorResponse].
     */
    fun handleErrorResponse(
        response: TraktNonNullResponse<*>,
        limit: ConnectionIssue.AccountLimit = ConnectionIssue.AccountLimit.Unspecified
    ) {
        when (response) {
            is TraktErrorResponse.IsUnauthorized -> {
                TraktCredentials.get(context).reportConnectionIssue(ConnectionIssue.Auth)
            }

            is TraktErrorResponse.IsAccountLimitExceeded -> reportConnectionIssue(limit)

            is TraktErrorResponse.IsAccountLocked -> {
                reportConnectionIssue(ConnectionIssue.AccountLocked)
            }

            // Don't use else to get a compiler error if new types are added.
            is TraktErrorResponse.IsNotVip,
            is TraktErrorResponse.Other,
            is TraktNonNullResponse.Success -> {
            }
        }
    }

    /**
     * Shows the message for the [issue] as the sync status and reports it.
     */
    private fun reportConnectionIssue(issue: ConnectionIssue) {
        val credentials = TraktCredentials.get(context)
        progress.setImportantMessageIfNone(credentials.getConnectionIssueMessage(issue))
        credentials.reportConnectionIssue(issue)
    }

}