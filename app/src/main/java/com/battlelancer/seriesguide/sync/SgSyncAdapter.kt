// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright © 2013 Uwe Trottmann <uwe@uwetrottmann.com>

package com.battlelancer.seriesguide.sync

import android.accounts.Account
import android.content.AbstractThreadedSyncAdapter
import android.content.ContentProviderClient
import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.content.SyncResult
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.widget.Toast
import androidx.preference.PreferenceManager
import com.battlelancer.seriesguide.R
import com.battlelancer.seriesguide.SgApp
import com.battlelancer.seriesguide.appwidget.ListWidgetProvider
import com.battlelancer.seriesguide.backend.HexagonTools
import com.battlelancer.seriesguide.backend.settings.HexagonSettings
import com.battlelancer.seriesguide.jobs.NetworkJobProcessor
import com.battlelancer.seriesguide.lists.ListsTools
import com.battlelancer.seriesguide.movies.tools.MovieTools
import com.battlelancer.seriesguide.notifications.NotificationService
import com.battlelancer.seriesguide.provider.SeriesGuideDatabase
import com.battlelancer.seriesguide.settings.UpdateSettings
import com.battlelancer.seriesguide.shows.tools.ShowSync
import com.battlelancer.seriesguide.shows.tools.ShowTools2
import com.battlelancer.seriesguide.sync.SyncOptions.SyncType
import com.battlelancer.seriesguide.traktapi.SgTrakt
import com.battlelancer.seriesguide.traktapi.TraktCredentials
import com.battlelancer.seriesguide.traktapi.TraktSettings
import com.battlelancer.seriesguide.util.TaskManager
import com.uwetrottmann.androidutils.AndroidUtils
import com.uwetrottmann.tmdb2.Tmdb
import dagger.Lazy
import kotlinx.coroutines.runBlocking
import timber.log.Timber
import javax.inject.Inject
import kotlin.math.pow
import kotlin.random.Random

/**
 * [AbstractThreadedSyncAdapter] which updates show and movie data and sends data to
 * or syncs with Trakt and Cloud.
 */
class SgSyncAdapter(context: Context) : AbstractThreadedSyncAdapter(context, true, false) {

    enum class UpdateResult {
        SUCCESS, INCOMPLETE
    }

    @Inject
    lateinit var hexagonTools: Lazy<HexagonTools>

    @Inject
    lateinit var tmdb: Lazy<Tmdb>

    @Inject
    lateinit var trakt: Lazy<SgTrakt>

    @Inject
    lateinit var showTools2: Lazy<ShowTools2>

    @Inject
    lateinit var movieTools: Lazy<MovieTools>

    init {
        Timber.d("Creating sync adapter")
        SgApp.getServicesComponent(context).inject(this)
    }

    /**
     * Set by [onSyncCanceled], which is called from another thread than the sync thread. The sync
     * thread is not interrupted, so sync code must check this (see [SyncProgress.throwIfCanceled]).
     */
    @Volatile
    private var isCanceled = false

    override fun onSyncCanceled() {
        // Don't call super (subclasses may do so, see the [AbstractThreadedSyncAdapter] docs), it
        // would interrupt the sync thread. Using a thread interrupt to handle sync cancellation
        // is complicated, for example:
        // - non-suspending Room API calls just clear the interrupt state and continue,
        // - (OkHttp) network requests clear the interrupt state and throw InterruptedException or
        //   InterruptedIOException depending on in which part of call processing they are,
        // - runBlocking clears the state and throws InterruptedException,
        // - any other APIs, like Tasks.await, that use concurrent APIs may throw
        //   InterruptedException.
        // So instead use a flag and cancel in between steps when feasible.
        isCanceled = true
    }

    override fun onPerformSync(
        account: Account,
        extras: Bundle,
        authority: String,
        provider: ContentProviderClient,
        syncResult: SyncResult
    ) {
        // Safe to reset here as only one sync runs at a time (allowParallelSyncs is false).
        isCanceled = false

        // Determine type of sync
        val options = SyncOptions(extras)
        Timber.i(
            "Syncing: %s%s",
            options.syncType,
            if (options.syncImmediately) "_IMMEDIATE" else "_REGULAR"
        )

        // JOBS
        if (options.syncType == SyncType.JOBS || options.syncType == SyncType.DELTA) {
            // Note: will not process further jobs if one fails, safe to call again to retry.
            NetworkJobProcessor(context).process()
            if (options.syncType == SyncType.JOBS) {
                return  // do nothing else
            }
        }

        // SYNC
        // Unless a sync was forced, don't run for multiple shows if one completed recently.
        val showSync = ShowSync(options.syncType, options.singleShowId)
        val currentTime = System.currentTimeMillis()
        if (!options.syncImmediately && showSync.isSyncMultiple) {
            if (!isTimeForSync(context, currentTime)) {
                Timber.d("Syncing: ABORT_DID_JUST_SYNC")
                return
            }
        }

        // From here on more sophisticated abort handling is needed, so keep track of errors.
        val progress = SyncProgress { isCanceled }
        try {
            sync(showSync, currentTime, progress)
        } catch (e: SyncCanceledException) {
            // The system has decided to cancel the sync (see onSyncCanceled), just try again later.
            // Log the exception to see where the cancel was noticed.
            Timber.d(e, "Sync canceled by system, trying again later.")
            progress.recordError()
            progress.setImportantMessageIfNone("Interrupted by system, trying again later.")
        }
        progress.publishFinished()
    }

    /**
     * Throws [SyncCanceledException] if [SyncProgress.throwIfCanceled] notices the sync was
     * canceled.
     */
    @Throws(SyncCanceledException::class)
    private fun sync(showSync: ShowSync, currentTime: Long, progress: SyncProgress) {
        progress.publish(SyncProgress.Step.TMDB)
        progress.throwIfCanceled()

        // Get latest TMDb configuration.
        val tmdbSync = TmdbSync(context, tmdb.get().configurationService(), movieTools.get())
        tmdbSync.updateConfigurationAndWatchProviders(progress)

        progress.throwIfCanceled()

        // Update show and movie data.
        // If failed for at least one show, do not proceed with other sync steps to avoid
        // syncing with outdated show data. However, renew the search table and trigger the
        // notification service if at least one show was updated.
        // Note: it is still NOT guaranteed show data is up-to-date before syncing with Cloud/Trakt
        // because a show does not get updated if it was recently (see ShowSync selecting which
        // shows to update).
        var hasAddedShows = false
        try {
            var resultCode = showSync.sync(context, currentTime, progress)
            Timber.d("Syncing: TMDB shows...DONE")
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            if (resultCode == null || resultCode == UpdateResult.INCOMPLETE) {
                progress.recordError()
                if (showSync.isSyncMultiple) {
                    updateTimeAndFailedCounter(prefs, resultCode)
                }
                return // Try again later.
            }

            // do some more things if this is not a quick update
            if (showSync.isSyncMultiple) {
                progress.throwIfCanceled()

                // sync with hexagon
                val isHexagonEnabled = HexagonSettings.isEnabled(context)
                if (isHexagonEnabled) {
                    val resultHexagonSync = HexagonSync(
                        context,
                        hexagonTools.get(), movieTools.get(), progress
                    ).sync()
                    hasAddedShows = resultHexagonSync.hasAddedShows
                    // don't overwrite failure
                    if (resultCode == UpdateResult.SUCCESS) {
                        resultCode = if (resultHexagonSync.success) {
                            UpdateResult.SUCCESS
                        } else {
                            UpdateResult.INCOMPLETE
                        }
                    }
                    Timber.d("Syncing: HEXAGON...DONE")
                } else {
                    Timber.d("Syncing: HEXAGON...SKIP")
                }

                progress.throwIfCanceled()

                // Migrate legacy list items
                // Note: might send to Hexagon, so make sure to sync lists with Hexagon before
                ListsTools.migrateTvdbShowListItemsToTmdbIds(context)

                progress.throwIfCanceled()

                // sync with trakt (only ratings if hexagon is enabled)
                if (!TraktCredentials.get(context).hasCredentials()) {
                    Timber.d("Syncing: TRAKT...SKIP")
                } else if (TraktSettings.hasConnectionIssue(context)) {
                    // Until the user resolves the connection issue, syncing would just fail again.
                    // Also, if it occurred during the initial sync, initial down- and uploads would
                    // be repeated over and over.
                    // Don't count as failure to so there is no back off penalty for other parts
                    // (updating show and movie data should still work). Also, so once the issue is
                    // resolved, the next sync happens soon.
                    Timber.d("Syncing: TRAKT...SKIP, has connection issue")
                } else {
                    val resultTraktSync = TraktSync(
                        context,
                        showTools2.get(),
                        movieTools.get(),
                        trakt.get(),
                        progress
                    ).sync(isHexagonEnabled)
                    // don't overwrite failure
                    if (resultCode == UpdateResult.SUCCESS) {
                        resultCode = resultTraktSync
                    }
                    Timber.d("Syncing: TRAKT...DONE")
                }

                progress.throwIfCanceled()

                // update next episodes for all shows
                TaskManager.tryNextEpisodeUpdateTask(context)

                // Movies

                // Add movies that were added to custom lists (by Cloud or a lists only import), but
                // aren't in the database, yet.
                // Delete movies from the database that were removed from custom and built-in lists
                // by Cloud, Trakt or the user deleting a whole list (through DeleteListTask or a
                // lists only import).
                // This is done here once to avoid having to implement this for every component
                // mentioned above. Also, adding a movie may fail due to network or other issues,
                // so this will ensure eventually all movies are added to the database and will
                // appear in custom lists during a next sync. And waiting to delete until here
                // should not have any consequences as movies not in any list aren't displayed in
                // the UI (they would still get exported).
                // This is also done before updating movies to avoid updating a to be deleted movie.
                runBlocking {
                    movieTools.get().updateDatabaseAfterCustomListChange()
                }
                Timber.d("Syncing: updating movie database...DONE")

                progress.throwIfCanceled()

                // Update data of to be released movies
                // It is OK to do this after movies are synced with Cloud or Trakt as all required
                // data exists by default (unlike for shows, where episodes might be missing).
                if (!tmdbSync.updateMovies(progress)) {
                    progress.recordError()
                }
                Timber.d("Syncing: TMDB movies...DONE")

                updateTimeAndFailedCounter(prefs, resultCode)
            }

            Timber.i("Syncing: %s", resultCode.toString())
        } finally {
            // Finish some things even if canceled or failed

            // Renew search table if shows were updated and it will not be renewed by add task,
            // but as this is a little costly only do it when doing the less frequent multiple
            // shows sync.
            if (showSync.isSyncMultiple && showSync.hasUpdatedShows() && !hasAddedShows) {
                SeriesGuideDatabase.rebuildFtsTable(context)
            }
            // There could have been new episodes added after an update
            if (showSync.hasUpdatedShows()) {
                NotificationService.trigger(context)
            }
            // Changes to episode data or syncing with Cloud or Trakt might change episode or show
            // state: update widgets
            ListWidgetProvider.notifyDataChanged(context)
        }
    }

    private fun updateTimeAndFailedCounter(
        prefs: SharedPreferences,
        resultCode: UpdateResult?
    ) {
        // store time of update, set retry counter on failure
        val currentTime = System.currentTimeMillis()
        if (resultCode == UpdateResult.SUCCESS) {
            // we were successful, reset failed counter
            prefs.edit()
                .putLong(UpdateSettings.KEY_LASTUPDATE, currentTime)
                .putInt(UpdateSettings.KEY_FAILED_COUNTER, 0)
                .apply()
        } else {
            val failed = UpdateSettings.getFailedNumberOfUpdates(context) + 1

            val backOffExponent = failed.coerceAtMost(5)
            // Back off by 2**(failures) minutes + random milliseconds
            // (random to have more spread across all installs).
            // Currently: 2min, 4min, 8min, 16min and max. 32min + random ms
            val backOffMinutes = 2.0.pow(backOffExponent).toLong()
            Timber.d("Syncing: backing off for %d minutes", backOffMinutes)
            val backOffMs = backOffMinutes * DateUtils.MINUTE_IN_MILLIS +
                    Random.nextLong(1000)

            /*
             * Purposely set a fake last update time, because the next update will be triggered
             * SYNC_INTERVAL_MINIMUM_MINUTES minutes after the last update time.
             * This will trigger sync earlier/later than the default (5min) interval.
             */
            val fakeLastUpdateTime = currentTime - SYNC_INTERVAL_MINIMUM_MINUTES + backOffMs

            prefs.edit()
                .putLong(UpdateSettings.KEY_LASTUPDATE, fakeLastUpdateTime)
                .putInt(UpdateSettings.KEY_FAILED_COUNTER, failed)
                .apply()
        }
    }

    companion object {
        /** Used when registering the SyncAdapter, see [AccountUtils.createAccount]. */
        const val SYNC_INTERVAL_SECONDS = 24 * 60 * 60 // 1 day (in seconds)

        /** Should never be outside 4-32 so back-off works as expected.  */
        private const val SYNC_INTERVAL_MINIMUM_MINUTES = 5

        /**
         * One of [SyncType].
         */
        const val EXTRA_SYNC_TYPE = "com.battlelancer.seriesguide.sync_type"

        /**
         * If [EXTRA_SYNC_TYPE] is [SyncType.SINGLE], the row id of the show
         * to sync.
         */
        const val EXTRA_SYNC_SHOW_ID = "com.battlelancer.seriesguide.sync_show"

        /**
         * Whether the sync should occur despite time or backoff limits.
         */
        const val EXTRA_SYNC_IMMEDIATE = "com.battlelancer.seriesguide.sync_immediate"

        private fun isTimeForSync(context: Context, currentTime: Long): Boolean {
            val previousUpdateTime = UpdateSettings.getLastAutoUpdateTime(context)
            return currentTime - previousUpdateTime >
                    SYNC_INTERVAL_MINIMUM_MINUTES * DateUtils.MINUTE_IN_MILLIS
        }

        /**
         * Calls [requestSyncIfConnected] if there is no pending sync.
         */
        @JvmStatic
        fun requestSyncIfTime(context: Context) {
            // guard against scheduling too many sync requests
            val account = AccountUtils.getAccount(context)
            if (account == null) {
                Timber.d("Requesting sync: no account, skip.")
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                // On Android 14 (API 34) the sync is always returned as pending
                // after setSyncAutomatically true was called (and remains so even if a sync was
                // completed or setSyncAutomatically false is called).
                // The next best thing to avoid scheduling too many syncs is checking if one
                // is active instead of pending.
                if (ContentResolver.isSyncActive(account, SgApp.CONTENT_AUTHORITY)) {
                    Timber.d("Requesting sync: sync active, skip.")
                    return
                }
            } else {
                if (ContentResolver.isSyncPending(account, SgApp.CONTENT_AUTHORITY)) {
                    Timber.d("Requesting sync: sync pending, skip.")
                    return
                }
            }
            if (!isTimeForSync(context, System.currentTimeMillis())) {
                Timber.d("Requesting sync: did sync recently, skip.")
                return
            }
            requestSyncIfConnected(context, SyncType.DELTA, 0)
        }

        /**
         * Schedules a sync for a single show.
         *
         * @see requestSyncIfConnected
         */
        fun requestSyncSingleIfConnected(context: Context, showId: Long) {
            requestSyncIfConnected(context, SyncType.SINGLE, showId)
        }

        /**
         * Schedules a sync. Will only queue a sync request if there is a network connection and
         * auto-sync is enabled.
         *
         * @param showId If using [SyncType.SINGLE], the row id of a show.
         */
        private fun requestSyncIfConnected(context: Context, syncType: SyncType, showId: Long) {
            if (!AndroidUtils.isNetworkConnected(context) || !isSyncAutomatically(context)) {
                // offline or auto-sync disabled: abort
                Timber.d(("Requesting sync: offline or disabled, skip."))
                return
            }
            val args = Bundle()
            args.putInt(EXTRA_SYNC_TYPE, syncType.id)
            args.putLong(EXTRA_SYNC_SHOW_ID, showId)
            requestSync(context, args)
        }

        fun requestSyncJobsImmediate(context: Context) {
            val args = Bundle()
            args.putBoolean(EXTRA_SYNC_IMMEDIATE, true)
            args.putInt(EXTRA_SYNC_TYPE, SyncType.JOBS.id)

            // ignore sync settings and backoff
            args.putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
            // push to front of sync queue
            args.putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)

            requestSync(context, args)
        }

        /**
         * @see requestSyncImmediate
         */
        fun requestSyncDeltaImmediate(context: Context, showStatusToast: Boolean) {
            requestSyncImmediate(context, SyncType.DELTA, 0, showStatusToast)
        }

        /**
         * @see requestSyncImmediate
         */
        fun requestSyncSingleImmediate(context: Context, showStatusToast: Boolean, showId: Long) {
            requestSyncImmediate(context, SyncType.SINGLE, showId, showStatusToast)
        }

        /**
         * @see requestSyncImmediate
         */
        fun requestSyncFullImmediate(context: Context, showStatusToast: Boolean) {
            requestSyncImmediate(context, SyncType.FULL, 0, showStatusToast)
        }

        /**
         * Schedules an immediate sync even if auto-sync is disabled, it runs as soon as there is a
         * connection.
         *
         * @param showStatusToast If set, shows a status toast and aborts if offline.
         */
        private fun requestSyncImmediate(
            context: Context,
            syncType: SyncType,
            showId: Long,
            showStatusToast: Boolean
        ) {
            if (showStatusToast) {
                if (!AndroidUtils.isNetworkConnected(context)) {
                    // offline: notify and abort
                    Toast.makeText(context, R.string.update_no_connection, Toast.LENGTH_LONG).show()
                    return
                }
                // notify about upcoming sync
                Toast.makeText(context, R.string.update_scheduled, Toast.LENGTH_SHORT).show()
            }

            val args = Bundle()
            args.putBoolean(EXTRA_SYNC_IMMEDIATE, true)
            args.putInt(EXTRA_SYNC_TYPE, syncType.id)
            args.putLong(EXTRA_SYNC_SHOW_ID, showId)

            // ignore sync settings and backoff
            args.putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
            // push to front of sync queue
            args.putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)

            requestSync(context, args)
        }

        /**
         * Schedules a sync with the given arguments.
         */
        private fun requestSync(context: Context, args: Bundle) {
            val account = AccountUtils.getAccount(context) ?: return
            Timber.d("Requesting sync: queueing request!")
            ContentResolver.requestSync(account, SgApp.CONTENT_AUTHORITY, args)
        }

        /**
         * For debugging.
         */
        fun cancelSync(context: Context) {
            val account = AccountUtils.getAccount(context) ?: return
            ContentResolver.cancelSync(account, SgApp.CONTENT_AUTHORITY)
        }

        /**
         * Returns true if there is currently a sync operation for the given account or authority in the
         * pending list, or actively being processed.
         */
        fun isSyncActive(context: Context, isDisplayWarning: Boolean): Boolean {
            val account = AccountUtils.getAccount(context) ?: return false
            val isSyncActive = ContentResolver.isSyncActive(
                account,
                SgApp.CONTENT_AUTHORITY
            )
            if (isSyncActive && isDisplayWarning) {
                Toast.makeText(context, R.string.update_inprogress, Toast.LENGTH_LONG).show()
            }
            return isSyncActive
        }

        /**
         * Check if the provider should be synced when a network tickle is received.
         */
        fun isSyncAutomatically(context: Context): Boolean {
            val account = AccountUtils.getAccount(context)
            return account != null && ContentResolver.getSyncAutomatically(
                account,
                SgApp.CONTENT_AUTHORITY
            )
        }

        /**
         * Set whether or not the provider is synced when it receives a network tickle.
         */
        fun setSyncAutomatically(context: Context, sync: Boolean) {
            val account = AccountUtils.getAccount(context) ?: return
            ContentResolver.setSyncAutomatically(account, SgApp.CONTENT_AUTHORITY, sync)
        }
    }

}