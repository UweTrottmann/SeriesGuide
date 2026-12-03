// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright © 2026 Uwe Trottmann <uwe@uwetrottmann.com>

package com.battlelancer.seriesguide.appwidget

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.RequiresApi
import androidx.sqlite.db.SimpleSQLiteQuery
import com.battlelancer.seriesguide.R
import com.battlelancer.seriesguide.provider.SeriesGuideContract.SgShow2Columns
import com.battlelancer.seriesguide.provider.SeriesGuideDatabase.Tables
import com.battlelancer.seriesguide.provider.SgRoomDatabase
import com.battlelancer.seriesguide.settings.AdvancedSettings
import com.battlelancer.seriesguide.settings.DisplaySettings
import com.battlelancer.seriesguide.settings.WidgetSettings
import com.battlelancer.seriesguide.settings.WidgetSettings.WidgetTheme
import com.battlelancer.seriesguide.shows.ShowsDistillationSettings
import com.battlelancer.seriesguide.shows.database.SgEpisode2WithShow
import com.battlelancer.seriesguide.shows.database.SgShow2ForLists
import com.battlelancer.seriesguide.shows.episodes.EpisodeFlags
import com.battlelancer.seriesguide.shows.episodes.EpisodeTools
import com.battlelancer.seriesguide.util.ImageTools
import com.battlelancer.seriesguide.util.TextTools
import com.battlelancer.seriesguide.util.TimeTools
import timber.log.Timber
import java.util.Date

/**
 * Loads the data for the items of a list widget and builds their [RemoteViews].
 *
 * Call [load] before building items. Both do blocking database or disk access, so do not call them
 * on the main thread.
 */
class ListWidgetItems(
    private val context: Context,
    private val appWidgetId: Int
) {

    private val shows = mutableListOf<SgShow2ForLists>()
    private val episodesWithShow = mutableListOf<SgEpisode2WithShow>()
    private var widgetType = 0
    private var theme = WidgetTheme.SYSTEM
    private var isLargeFont = false
    private var isHideWatchButton = false

    /**
     * Loads (or reloads) settings and data of the widget, at most [limit] items.
     */
    @SuppressLint("Recycle") // Cursor close check broken for Kotlin.
    fun load(limit: Int) {
        Timber.d("load for appWidgetId=%d", appWidgetId)

        // Clear any existing data.
        shows.clear()
        episodesWithShow.clear()

        val widgetType = WidgetSettings.getWidgetListType(context, appWidgetId)
        this.widgetType = widgetType
        this.theme = WidgetSettings.getTheme(context, appWidgetId)
        this.isLargeFont = WidgetSettings.isLargeFont(context, appWidgetId)
        this.isHideWatchButton = WidgetSettings.isHideWatchButton(context, appWidgetId)

        when (widgetType) {
            WidgetSettings.Type.SHOWS -> {
                // Exclude hidden and without next episode.
                val selection = StringBuilder(SgShow2Columns.SELECTION_NO_HIDDEN)
                    .append(" AND ").append(SgShow2Columns.SELECTION_HAS_NEXT_EPISODE)

                // Optionally only favorites.
                if (WidgetSettings.isOnlyFavoriteShows(context, appWidgetId)) {
                    selection.append(" AND ").append(SgShow2Columns.SELECTION_FAVORITES)
                }

                // If next episode is in the future and upcoming range is not all,
                // exclude if too far into the future.
                val timeInAnHour = System.currentTimeMillis() + DateUtils.HOUR_IN_MILLIS
                val upcomingLimitInDays = AdvancedSettings.getUpcomingLimitInDays(context)
                if (upcomingLimitInDays != -1) {
                    val maxReleaseDate =
                        (timeInAnHour + upcomingLimitInDays * DateUtils.DAY_IN_MILLIS)
                    selection.append(" AND ")
                        .append(SgShow2Columns.NEXTAIRDATEMS)
                        .append("<=")
                        .append(maxReleaseDate)
                }

                // Sort based on user preference.
                val orderClause = ShowsDistillationSettings.getSortQuery2(
                    WidgetSettings.getWidgetShowsSortOrderId(context, appWidgetId),
                    false,
                    DisplaySettings.isSortOrderIgnoringArticles(context)
                )

                // Run query
                val query = "SELECT * FROM ${Tables.SG_SHOW}" +
                        " WHERE $selection" +
                        " ORDER BY $orderClause" +
                        " LIMIT $limit"
                val results = SgRoomDatabase.getInstance(context).sgShow2Helper()
                    .getShows(SimpleSQLiteQuery(query))
                shows.addAll(results)
            }

            WidgetSettings.Type.RECENT -> getUpcomingElseRecentEpisodes(false, limit)
            WidgetSettings.Type.UPCOMING -> getUpcomingElseRecentEpisodes(true, limit)
            else -> throw UnsupportedOperationException("Widget type not supported")
        }
    }

    private fun getUpcomingElseRecentEpisodes(isUpcomingElseRecent: Boolean, limit: Int) {
        val query = SgEpisode2WithShow.buildEpisodesWithShowQuery(
            context,
            isUpcomingElseRecent,
            isInfiniteCalendar = WidgetSettings.isInfinite(context, appWidgetId),
            isOnlyFavorites = WidgetSettings.isOnlyFavoriteShows(context, appWidgetId),
            isOnlyUnwatched = WidgetSettings.isHidingWatchedEpisodes(context, appWidgetId),
            isOnlyCollected = WidgetSettings.isOnlyCollectedEpisodes(context, appWidgetId),
            isOnlyPremieres = WidgetSettings.isOnlyPremieres(context, appWidgetId)
        )
        val results = SgRoomDatabase.getInstance(context).sgEpisode2Helper()
            .getEpisodesWithShow(SimpleSQLiteQuery("$query LIMIT $limit"))
        episodesWithShow.addAll(results)
    }

    val count: Int
        get() = when (widgetType) {
            WidgetSettings.Type.SHOWS -> shows.size

            WidgetSettings.Type.RECENT,
            WidgetSettings.Type.UPCOMING -> episodesWithShow.size

            else -> throw UnsupportedOperationException("Invalid widget type")
        }

    /**
     * Returns a stable id for the item at [position]: the show id for the shows widget, the
     * episode id otherwise. If there is no data for the position, returns a negative id that can
     * not collide with database ids.
     */
    fun getItemId(position: Int): Long {
        return if (widgetType == WidgetSettings.Type.SHOWS) {
            shows.getOrNull(position)?.id
        } else {
            episodesWithShow.getOrNull(position)?.id
        } ?: (-1L - position)
    }

    fun getRowLayoutResId(): Int {
        return when (theme) {
            WidgetTheme.DARK -> if (isLargeFont) R.layout.appwidget_row_dark_large else R.layout.appwidget_row_dark
            WidgetTheme.LIGHT -> if (isLargeFont) R.layout.appwidget_row_light_large else R.layout.appwidget_row_light
            WidgetTheme.SYSTEM -> if (isLargeFont) R.layout.appwidget_row_day_night_large else R.layout.appwidget_row_day_night
        }
    }

    /**
     * Builds the [RemoteViews] of the item at [position]. If there is no data for the position,
     * returns an empty item.
     */
    fun buildRemoteViewsFor(position: Int): RemoteViews {
//        if (BuildConfig.DEBUG) {
//            Timber.d("buildRemoteViewsFor position=%d", position)
//        }

        // Build a remote views collection item.
        val rv = RemoteViews(context.packageName, getRowLayoutResId())

        if (widgetType == WidgetSettings.Type.SHOWS) {
            val show = shows.getOrNull(position)
                ?: return rv // No data: empty item.

            val hasNextEpisode = show.nextText.isNotEmpty()
            val episodeDescription = show.nextText
            val actualRelease = if (hasNextEpisode) {
                TimeTools.applyUserOffset(context, show.nextAirdateMs)
            } else null
            return bindViewAt(
                rv,
                show.nextEpisode?.toLongOrNull(),
                episodeDescription,
                actualRelease,
                show.network,
                show.title,
                show.posterSmall,
                EpisodeFlags.UNWATCHED // next episode always not watched
            )
        } else {
            val episode = episodesWithShow.getOrNull(position)
                ?: return rv // No data: empty item.

            val titleOrNull = if (DisplaySettings.preventSpoilers(context)
                && EpisodeTools.isUnwatched(episode.watched)) {
                null
            } else {
                episode.episodetitle
            }
            val episodeDescription = TextTools.getNextEpisodeString(
                context,
                episode.season,
                episode.episodenumber,
                titleOrNull
            )
            return bindViewAt(
                rv,
                episode.id,
                episodeDescription,
                actualRelease = TimeTools.applyUserOffset(context, episode.episode_firstairedms),
                episode.network,
                episode.seriestitle,
                episode.series_poster_small,
                episode.watched
            )
        }
    }

    /**
     * Builds all items to set them with [RemoteViews.setRemoteAdapter] instead of using
     * [ListWidgetService]. Call [load] before.
     */
    @RequiresApi(Build.VERSION_CODES.S)
    fun buildRemoteCollectionItems(): RemoteViews.RemoteCollectionItems {
        val builder = RemoteViews.RemoteCollectionItems.Builder()
            .setHasStableIds(true)
            .setViewTypeCount(VIEW_TYPE_COUNT)
        for (position in 0 until count) {
            builder.addItem(getItemId(position), buildRemoteViewsFor(position))
        }
        return builder.build()
    }

    private fun bindViewAt(
        rv: RemoteViews,
        episodeId: Long?,
        episodeDescription: String,
        actualRelease: Date?,
        network: String?,
        showTitle: String,
        posterPath: String?,
        episodeFlag: Int
    ): RemoteViews {
        // Set the fill-in intents for the collection item.
        if (episodeId != null) {
            // Display details
            Bundle().apply {
                putLong(ListWidgetProvider.EXTRA_EPISODE_ID, episodeId)
            }.let {
                Intent().putExtras(it)
            }.let {
                rv.setOnClickFillInIntent(R.id.appwidget_row, it)
            }

            // Change watched flag
            val newEpisodeFlag = if (episodeFlag == EpisodeFlags.WATCHED) {
                EpisodeFlags.UNWATCHED
            } else {
                EpisodeFlags.WATCHED
            }
            Bundle().apply {
                putLong(ListWidgetProvider.EXTRA_EPISODE_ID, episodeId)
                putInt(ListWidgetProvider.EXTRA_EPISODE_FLAG, newEpisodeFlag)
            }.let {
                Intent().putExtras(it)
            }.let {
                rv.setOnClickFillInIntent(R.id.widgetWatchedButton, it)
            }
        }

        // Set watched button image based on watched state
        val isWatched = EpisodeTools.isWatched(episodeFlag)
        rv.setImageViewResource(
            R.id.widgetWatchedButton,
            if (isWatched) R.drawable.ic_watched_24dp else R.drawable.ic_watch_black_24dp
        )
        rv.setContentDescription(
            R.id.widgetWatchedButton,
            context.getString(if (isWatched) R.string.action_unwatched else R.string.action_watched)
        )
        if (isHideWatchButton) {
            rv.setViewVisibility(R.id.widgetWatchedButton, View.GONE)
            rv.setViewPadding(
                R.id.relativeLayoutWidgetText,
                0,
                0,
                context.resources.getDimensionPixelSize(R.dimen.large_padding),
                0
            )
        } else {
            rv.setViewVisibility(R.id.widgetWatchedButton, View.VISIBLE)
            rv.setViewPadding(R.id.relativeLayoutWidgetText, 0, 0, 0, 0)
        }

        // Set episode description.
        rv.setTextViewText(R.id.textViewWidgetEpisode, episodeDescription)

        // Set relative release time.
        val releaseTime = when {
            actualRelease == null -> ""
            DisplaySettings.isDisplayExactDate(context) -> {
                // "Fri Oct 31"
                val day = TimeTools.formatToLocalDay(actualRelease)
                val date = TimeTools.formatToLocalDateShort(context, actualRelease)
                "$day $date"
            }

            else -> {
                // "Fri 2 days ago"
                TimeTools.formatToLocalDayAndRelativeTime(context, actualRelease)
            }
        }
        rv.setTextViewText(R.id.widgetAirtime, releaseTime)

        // Set absolute release time and network (if any).
        val absoluteTime = if (actualRelease != null) {
            TimeTools.formatToLocalTime(context, actualRelease)
        } else {
            ""
        }
        rv.setTextViewText(R.id.widgetNetwork, TextTools.dotSeparate(network, absoluteTime))

        // Set show name.
        rv.setTextViewText(R.id.textViewWidgetShow, showTitle)

        // Set show poster.
        maybeSetPoster(rv, posterPath)

        return rv
    }

    private fun maybeSetPoster(rv: RemoteViews, posterPath: String?) {
        // Note: could use networkPolicy(NetworkPolicy.OFFLINE) to avoid network requests, but this
        // breaks use cases like only using the widget, shows getting added via Cloud, ...
        //
        // Making that work would require fetching missing images in the background. But that would
        // get too complicated. In most cases few images should be fetched. Should this ever take
        // too long, the timeout in ListWidgetProvider will stop waiting and skip the update.
        val poster = try {
            ImageTools.loadWithPicasso(
                context,
                ImageTools.tmdbOrTvdbPosterUrl(posterPath, context)
            )
                .centerCrop()
                .resizeDimen(
                    if (isLargeFont) R.dimen.widget_poster_width_large else R.dimen.widget_poster_width,
                    if (isLargeFont) R.dimen.widget_poster_height_large else R.dimen.widget_poster_height
                )
                .get()
        } catch (e: Exception) {
            Timber.e(e, "maybeSetPoster: failed.")
            null
        }
        if (poster != null) {
            rv.setImageViewBitmap(R.id.widgetPoster, poster)
        } else {
            rv.setImageViewResource(R.id.widgetPoster, R.drawable.ic_photo_gray_24dp)
        }
    }

    companion object {
        /**
         * Different view layout for dark and light theme.
         */
        const val VIEW_TYPE_COUNT = 2
    }
}
