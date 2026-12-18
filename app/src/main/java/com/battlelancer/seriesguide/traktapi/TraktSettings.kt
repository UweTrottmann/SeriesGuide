// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright © 2013 Uwe Trottmann <uwe@uwetrottmann.com>

package com.battlelancer.seriesguide.traktapi

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.battlelancer.seriesguide.util.TimeTools
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import org.threeten.bp.OffsetDateTime
import timber.log.Timber

/**
 * Settings related to Trakt integration.
 */
object TraktSettings {

    /**
     * Unused, but kept for reference.
     *
     * Replaced by type specific last activity timestamps.
     */
    private const val KEY_LAST_ACTIVITY_DOWNLOAD
            : String = "com.battlelancer.seriesguide.lasttraktupdate"

    const val KEY_LAST_SHOWS_RATED_AT
            : String = "trakt.last_activity.shows.rated"

    const val KEY_LAST_EPISODES_WATCHED_AT
            : String = "trakt.last_activity.episodes.watched"

    const val KEY_LAST_EPISODES_COLLECTED_AT
            : String = "trakt.last_activity.episodes.collected"

    const val KEY_LAST_EPISODES_RATED_AT
            : String = "trakt.last_activity.episodes.rated"

    private const val KEY_LAST_MOVIES_WATCHLISTED_AT
            : String = "trakt.last_activity.movies.watchlisted"

    private const val KEY_LAST_MOVIES_COLLECTED_AT
            : String = "trakt.last_activity.movies.collected"

    const val KEY_LAST_MOVIES_RATED_AT
            : String = "trakt.last_activity.movies.rated"

    private const val KEY_LAST_MOVIES_WATCHED_AT
            : String = "trakt.last_activity.movies.watched"

    private const val KEY_LAST_NOTES_UPDATED_AT
            : String = "trakt.last_activity.notes.updated"

    /**
     * Unused, but kept for reference.
     *
     * Replaced by [KEY_LAST_EPISODES_WATCHED_AT] and [KEY_LAST_EPISODES_COLLECTED_AT].
     */
    private const val KEY_LAST_FULL_EPISODE_SYNC
            : String = "com.battlelancer.seriesguide.trakt.lastfullsync"

    /**
     * Unused, but kept for reference.
     */
    private const val KEY_AUTO_ADD_TRAKT_SHOWS
            : String = "com.battlelancer.seriesguide.autoaddtraktshows"

    private const val KEY_HAS_MERGED_EPISODES
            : String = "com.battlelancer.seriesguide.trakt.mergedepisodes"

    private const val KEY_HAS_MERGED_MOVIES
            : String = "com.battlelancer.seriesguide.trakt.mergedmovies"

    private const val KEY_HAS_MERGED_SHOW_NOTES
            : String = "trakt.notes.shows.merged"

    /**
     * Used in settings_basic.xml.
     */
    private const val KEY_QUICK_CHECKIN
            : String = "com.battlelancer.seriesguide.trakt.quickcheckin"

    private const val KEY_CONNECTION_ISSUE
            : String = "trakt.connection_issue"

    private const val KEY_USERNAME
            : String = "com.battlelancer.seriesguide.traktuser"

    private const val KEY_DISPLAY_NAME
            : String = "com.battlelancer.seriesguide.traktuser.name"

    /**
     * An issue with the Trakt connection that the user has to resolve. While there is one, syncing
     * with Trakt and sending network jobs is skipped. The [value] is stored, so do not change it.
     */
    enum class ConnectionIssue(val value: String) {
        /** The access token is invalid, the user has to sign in again. */
        AUTH("auth"),

        /** An account limit (list or item count, ...) was exceeded. */
        ACCOUNT_LIMIT("account_limit"),

        /** The account is locked, the user has to contact Trakt support. */
        ACCOUNT_LOCKED("account_locked");

        companion object {
            fun fromValue(value: String?): ConnectionIssue? =
                entries.find { it.value == value }
        }
    }

    /**
     * The last time show ratings have changed or 0 if no value exists.
     */
    fun getLastShowsRatedAt(context: Context): Long {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getLong(KEY_LAST_SHOWS_RATED_AT, 0)
    }

    /**
     * The last time watched flags for episodes have changed.
     */
    fun getLastEpisodesWatchedAt(context: Context): Long {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getLong(KEY_LAST_EPISODES_WATCHED_AT, 0)
    }

    /**
     * The last time collected flags for episodes have changed.
     */
    fun getLastEpisodesCollectedAt(context: Context): Long {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getLong(KEY_LAST_EPISODES_COLLECTED_AT, 0)
    }

    /**
     * The last time episode ratings have changed or 0 if no value exists.
     */
    fun getLastEpisodesRatedAt(context: Context): Long {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getLong(KEY_LAST_EPISODES_RATED_AT, 0)
    }

    /**
     * The last time watched flags for movies have changed.
     */
    fun getLastMoviesWatchlistedAt(context: Context): Long {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getLong(KEY_LAST_MOVIES_WATCHLISTED_AT, 0)
    }

    /**
     * The last time collected flags for movies have changed.
     */
    fun getLastMoviesCollectedAt(context: Context): Long {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getLong(KEY_LAST_MOVIES_COLLECTED_AT, 0)
    }

    /**
     * The last time movie ratings have changed or 0 if no value exists.
     */
    fun getLastMoviesRatedAt(context: Context): Long {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getLong(KEY_LAST_MOVIES_RATED_AT, 0)
    }

    /**
     * The last time movie watched flags have changed or 0 if no value exists.
     */
    fun getLastMoviesWatchedAt(context: Context): Long {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getLong(KEY_LAST_MOVIES_WATCHED_AT, 0)
    }

    /**
     * The last time notes were updated or 0 if no value exists.
     */
    fun getLastNotesUpdatedAt(context: Context): Long {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getLong(KEY_LAST_NOTES_UPDATED_AT, 0)
    }

    fun storeLastNotesUpdatedAt(context: Context, updatedAt: OffsetDateTime) {
        PreferenceManager.getDefaultSharedPreferences(context).edit {
            putLong(KEY_LAST_NOTES_UPDATED_AT, updatedAt.toInstant().toEpochMilli())
        }
    }

    /**
     * If either collection, watchlist or watched list have changes newer than last stored.
     */
    fun isMovieListsChanged(
        context: Context,
        collectedAt: OffsetDateTime,
        watchlistedAt: OffsetDateTime,
        watchedAt: OffsetDateTime
    ): Boolean {
        return (TimeTools.isAfterMillis(collectedAt, getLastMoviesCollectedAt(context))
                || TimeTools.isAfterMillis(watchlistedAt, getLastMoviesWatchlistedAt(context))
                || TimeTools.isAfterMillis(watchedAt, getLastMoviesWatchedAt(context)))
    }

    /**
     * Store last collected, watchlisted and watched timestamps.
     */
    fun storeLastMoviesChangedAt(
        context: Context,
        collectedAt: OffsetDateTime,
        watchlistedAt: OffsetDateTime,
        watchedAt: OffsetDateTime
    ) {
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putLong(
                KEY_LAST_MOVIES_COLLECTED_AT,
                collectedAt.toInstant().toEpochMilli()
            )
            .putLong(
                KEY_LAST_MOVIES_WATCHLISTED_AT,
                watchlistedAt.toInstant().toEpochMilli()
            )
            .putLong(
                KEY_LAST_MOVIES_WATCHED_AT,
                watchedAt.toInstant().toEpochMilli()
            )
            .apply()
    }

    /**
     * Reset [KEY_LAST_MOVIES_RATED_AT] to 0 so all movie ratings will be downloaded the next
     * time a sync runs.
     */
    @JvmStatic
    fun resetMoviesLastRatedAt(context: Context): Boolean {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putLong(KEY_LAST_MOVIES_RATED_AT, 0)
            .commit()
    }

    /**
     * Remove [KEY_LAST_MOVIES_WATCHED_AT] so all watched movies will be downloaded the
     * next time a sync runs.
     */
    fun resetMoviesLastWatchedAt(context: Context): Boolean {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .remove(KEY_LAST_MOVIES_WATCHED_AT)
            .commit()
    }

    /**
     * Returns if episodes have not been synced with the current Trakt account.
     */
    fun isInitialSyncEpisodes(context: Context): Boolean {
        return !PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(KEY_HAS_MERGED_EPISODES, false)
    }

    fun setInitialSyncEpisodesCompleted(context: Context) {
        PreferenceManager.getDefaultSharedPreferences(context).edit {
            putBoolean(KEY_HAS_MERGED_EPISODES, true)
        }
    }

    /**
     * Returns if movies have not been synced with the current Trakt account.
     */
    fun isInitialSyncMovies(context: Context): Boolean {
        return !PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(KEY_HAS_MERGED_MOVIES, false)
    }

    fun setInitialSyncMoviesCompleted(context: Context) {
        PreferenceManager.getDefaultSharedPreferences(context).edit {
            putBoolean(KEY_HAS_MERGED_MOVIES, true)
        }
    }

    /**
     * Returns if show notes have not been synced with the current Trakt account.
     */
    fun isInitialSyncShowNotes(context: Context): Boolean {
        return !PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(KEY_HAS_MERGED_SHOW_NOTES, false)
    }

    fun setInitialSyncShowNotesCompleted(context: Context) {
        PreferenceManager.getDefaultSharedPreferences(context).edit {
            putBoolean(KEY_HAS_MERGED_SHOW_NOTES, true)
        }
    }


    fun resetToInitialSync(context: Context) {
        PreferenceManager.getDefaultSharedPreferences(context).edit {
            putBoolean(KEY_HAS_MERGED_EPISODES, false)
            putBoolean(KEY_HAS_MERGED_MOVIES, false)
            putBoolean(KEY_HAS_MERGED_SHOW_NOTES, false)
            // Not actually necessary, but also reset timestamps for episodes and movies
            putLong(KEY_LAST_EPISODES_WATCHED_AT, 0)
            putLong(KEY_LAST_EPISODES_COLLECTED_AT, 0)
            putLong(KEY_LAST_MOVIES_WATCHED_AT, 0)

            // Reset timestamps for ratings so they are downloaded immediately
            putLong(KEY_LAST_SHOWS_RATED_AT, 0)
            putLong(KEY_LAST_EPISODES_RATED_AT, 0)
            putLong(KEY_LAST_MOVIES_RATED_AT, 0)
        }
    }

    /**
     * Whether the check-in dialog should not wait for the user to enter a message, but immediately
     * start the check-in.
     */
    fun useQuickCheckin(context: Context): Boolean {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(KEY_QUICK_CHECKIN, false)
    }

    /**
     * Returns the username of the connected Trakt account, or null if there is none.
     *
     * Use [TraktCredentials.username] instead.
     */
    fun getUsername(context: Context): String? {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getString(KEY_USERNAME, null)
    }

    /**
     * Returns the display name of the connected Trakt account, or null if there is none.
     */
    fun getDisplayName(context: Context): String? {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getString(KEY_DISPLAY_NAME, null)
    }

    /**
     * Stores the username and display name of the connected Trakt account, removes them if null.
     *
     * Use [TraktCredentials.storeUsername] or [TraktCredentials.removeCredentials] instead, they
     * keep their cached username up to date.
     *
     * @return If the values were successfully written to persistent storage.
     */
    fun storeUser(context: Context, username: String?, displayName: String?): Boolean {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .edit()
            .putString(KEY_USERNAME, username)
            .putString(KEY_DISPLAY_NAME, displayName)
            .commit()
    }

    /**
     * Returns the [ConnectionIssue] the user has to resolve, or null if there is none.
     */
    fun getConnectionIssue(context: Context): ConnectionIssue? {
        val value = PreferenceManager.getDefaultSharedPreferences(context)
            .getString(KEY_CONNECTION_ISSUE, null)
        return ConnectionIssue.fromValue(value)
    }

    fun hasConnectionIssue(context: Context): Boolean = getConnectionIssue(context) != null

    /**
     * Stores the [issue] until the user resolves it, see [clearConnectionIssue].
     *
     * If there already is one, keeps it, unless [issue] is [ConnectionIssue.AUTH] as nothing
     * works without valid auth.
     *
     * Use [TraktCredentials.reportConnectionIssue] instead to also notify the user.
     *
     * @return If the stored connection issue was changed.
     */
    @Synchronized
    fun setConnectionIssue(context: Context, issue: ConnectionIssue): Boolean {
        val currentIssue = getConnectionIssue(context)
        if (currentIssue == issue) return false
        if (currentIssue != null && issue != ConnectionIssue.AUTH) return false
        Timber.w("Trakt connection issue: %s", issue)
        PreferenceManager.getDefaultSharedPreferences(context).edit {
            putString(KEY_CONNECTION_ISSUE, issue.value)
        }
        return true
    }

    /**
     * Removes any stored [ConnectionIssue].
     *
     * Use [TraktCredentials.clearConnectionIssue] instead to also remove its notification.
     */
    @Synchronized
    fun clearConnectionIssue(context: Context) {
        if (!hasConnectionIssue(context)) return
        Timber.i("Trakt connection issue cleared")
        PreferenceManager.getDefaultSharedPreferences(context).edit {
            remove(KEY_CONNECTION_ISSUE)
        }
    }

    /**
     * Emits the current [ConnectionIssue] (or null if there is none) and then each time it
     * changes. Stops listening for changes once collection is canceled.
     */
    fun connectionIssueChanges(context: Context): Flow<ConnectionIssue?> = callbackFlow {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
        // Keep a reference to the listener, SharedPreferences only holds a weak one
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { sharedPrefs, key ->
            if (key == KEY_CONNECTION_ISSUE) {
                val value = sharedPrefs.getString(KEY_CONNECTION_ISSUE, null)
                trySend(ConnectionIssue.fromValue(value))
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        // Register before reading the current value to not miss a change
        trySend(getConnectionIssue(context))
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()
}
