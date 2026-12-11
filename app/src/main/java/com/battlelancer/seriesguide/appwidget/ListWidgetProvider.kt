// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2011-2025 Uwe Trottmann

package com.battlelancer.seriesguide.appwidget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.format.DateUtils
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.TaskStackBuilder
import androidx.core.content.getSystemService
import com.battlelancer.seriesguide.R
import com.battlelancer.seriesguide.SgApp
import com.battlelancer.seriesguide.appwidget.ListWidgetProvider.Companion.UPDATE_TIMEOUT_MS
import com.battlelancer.seriesguide.settings.WidgetSettings
import com.battlelancer.seriesguide.settings.WidgetSettings.WidgetTheme
import com.battlelancer.seriesguide.shows.ShowsActivityImpl
import com.battlelancer.seriesguide.shows.episodes.EpisodeTools
import com.battlelancer.seriesguide.shows.episodes.EpisodesActivity
import com.battlelancer.seriesguide.ui.ShowsActivity
import com.battlelancer.seriesguide.util.AndroidTools
import com.battlelancer.seriesguide.util.PendingIntentCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.Random
import kotlin.time.Duration.Companion.milliseconds

/**
 * [AppWidgetProvider] for the list widget handles general widget layout and theme
 * and scheduling updates.
 *
 * Useful commands for testing:
 *
 * Dump alarms: `adb shell dumpsys alarm > alarms.txt`
 *
 * Note: Doze mode and App Standby should have no effect on the alarm. Instead turn off the
 * device screen.
 *
 * https://developer.android.com/training/monitoring-device-state/doze-standby.html
 */
class ListWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) {
            // Check for null as super.onReceive does not,
            // only guard here as other methods are only called by super.onReceive.
            return
        }

        if (ACTION_DATA_CHANGED == intent.action) {
            // Trigger refresh of list widgets.
            Timber.d("onReceive: widget DATA_CHANGED action.")

            val appWidgetManager = AppWidgetManager.getInstance(context) ?: return
            val appWidgetIds = appWidgetManager.getAppWidgetIds(
                ComponentName(context, ListWidgetProvider::class.java)
            ) ?: return
            if (appWidgetIds.isEmpty()) {
                return
            }
            // Just rebuild all RemoteViews, not just those of collection items. The scroll position
            // is kept, so usability should also be fine.
            onUpdate(context, appWidgetManager, appWidgetIds)
        } else if (ACTION_CLICK_ITEM == intent.action) {
            if (intent.extras?.containsKey(EXTRA_EPISODE_FLAG) == true) {
                // Change watched flag
                val episodeId = intent.getLongExtra(EXTRA_EPISODE_ID, -1)
                val episodeFlag = intent.getIntExtra(EXTRA_EPISODE_FLAG, -1)
                if (episodeId != -1L && EpisodeTools.isValidEpisodeFlag(episodeFlag)) {
                    EpisodeTools.episodeWatched(context, episodeId, episodeFlag)
                }
            } else {
                // Display episode details
                val showsTabIndex = intent.getIntExtra(EXTRA_SHOWS_TAB_INDEX, -1)
                val episodeId = intent.getLongExtra(EXTRA_EPISODE_ID, -1)

                if (showsTabIndex != -1 && episodeId != -1L) {
                    val appLaunchIntent = ShowsActivity.newIntent(context, showsTabIndex)
                    TaskStackBuilder.create(context).run {
                        addNextIntent(appLaunchIntent)
                        addNextIntent(
                            Intent(context, EpisodesActivity::class.java)
                                .putExtra(EpisodesActivity.EXTRA_LONG_EPISODE_ID, episodeId)
                        )
                        startActivities()
                    }
                }
            }
        } else {
            super.onReceive(context, intent)
        }
    }

    override fun onDisabled(context: Context) {
        // Remove the update alarm if the last widget is gone.
        val am: AlarmManager? = context.getSystemService()
        if (am != null) {
            val pendingIntent = buildDataChangedPendingIntent(context)
            am.cancel(pendingIntent)
            Timber.d("onDisabled: canceled widget UPDATE alarm.")
        }
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        // Keep the receiver alive while updating in the background.
        val pendingResult = goAsync()
        updateWidgets(context, appWidgetIds) { pendingResult.finish() }
        scheduleWidgetsUpdateAlarm(context)
    }

    private fun scheduleWidgetsUpdateAlarm(context: Context) {
        // Set an alarm to update widgets every x mins if the device is awake.
        // Use one-shot alarm as repeating alarms get batched while the device is asleep
        // and are then *all* delivered.
        val am: AlarmManager? = context.getSystemService()
        if (am != null) {
            val pendingIntent = buildDataChangedPendingIntent(context)
            am.set(
                AlarmManager.ELAPSED_REALTIME,
                SystemClock.elapsedRealtime() + REPETITION_INTERVAL,
                pendingIntent
            )
            Timber.d("scheduled widget UPDATE alarm.")
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle?
    ) {
        Timber.i("onAppWidgetOptionsChanged")
        // Keep the receiver alive while updating in the background.
        val pendingResult = goAsync()
        updateWidgets(context, intArrayOf(appWidgetId)) { pendingResult.finish() }
    }

    private fun buildDataChangedPendingIntent(context: Context): PendingIntent {
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            buildDataChangedIntent(context),
            // Mutable because used to schedule alarm.
            PendingIntentCompat.flagMutable or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    companion object {
        const val ACTION_DATA_CHANGED = "com.battlelancer.seriesguide.appwidget.UPDATE"
        const val ACTION_CLICK_ITEM = "seriesguide.appwidget.ACTION_CLICK_ITEM"
        const val EXTRA_SHOWS_TAB_INDEX = "SHOWS_TAB_INDEX"
        const val EXTRA_EPISODE_ID = "EPISODE_ID"
        const val EXTRA_EPISODE_FLAG = "EPISODE_FLAG"
        const val REQUEST_CODE = 195

        private const val REPETITION_INTERVAL = 5 * DateUtils.MINUTE_IN_MILLIS
        private const val DIP_THRESHOLD_COMPACT_LAYOUT = 80

        private val USE_NONCE_WORKAROUND =
            Build.VERSION.SDK_INT == Build.VERSION_CODES.O && AndroidTools.isManufacturerHuawei
        private val random = Random()

        /**
         * Whether to prebuild collection items and set them with the widget [RemoteViews] instead
         * of providing them through [ListWidgetService].
         *
         * On Google's version of Android 16 and up, how the system updates collection widgets has
         * significantly changed (and as a result been broken):
         *
         * - [AppWidgetManager.updateAppWidget] also loads *all* collection items (through
         *   [ListWidgetRemoteViewsFactory.getViewAt]), not just the visible ones, and immediately,
         *   not just when returning to the home screen.
         * - [AppWidgetManager.notifyAppWidgetViewDataChanged] does not update bitmaps. For example
         *   when marking an episode watched and its item is replaced with the next episode of
         *   another show, the show poster isn't replaced.
         *
         * Samsung's version of Android had and still has a custom implementation that updates
         * widgets, which seems not affected by these issues. So keep using the service there as it
         * only loads visible items.
         *
         * Not rewriting for Jetpack Glance as it's just a wrapper around the RemoteViews APIs.
         * If at all, wait for the Remote Compose APIs to stabilize and use them instead.
         * https://developer.android.com/jetpack/androidx/releases/compose-remote
         * https://github.com/android/platform-samples/tree/main/samples/user-interface/appwidgets
         */
        val usePrebuiltItems = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA
                && !AndroidTools.isManufacturerSamsung

        /**
         * Limit the number of widget items if [usePrebuiltItems].
         *
         * Then *all* items (including their poster bitmaps) are built and sent with every widget
         * update. So pick a smaller number than [ListWidgetRemoteViewsFactory] to reduce lag,
         * for example after marking an episode on the widget watched. But still large enough so a
         * widget at full height on a portrait tablet screen has some items to scroll.
         *
         * Android 17+ caps the bitmap memory of a widget at 6 * screen width * screen height bytes.
         * https://developer.android.com/about/versions/17/behavior-changes-17#memory-limit-widget
         * A large font poster (30x44 dp, ARGB_8888) uses 4 * 30 * 44 * density^2 = 5280 * density^2
         * bytes. Even on the smallest supported screen (320x480 dp) about 174 posters fit
         * (6 * 320 * 480 / 5280), regardless of the screen density.
         */
        private const val PREBUILT_ITEMS_LIMIT = 50

        /**
         * Run updates one after another, so they finish in the order they were requested.
         */
        private val updateDispatcher = Dispatchers.IO.limitedParallelism(1)

        /**
         * The system expects broadcasts to finish within worst case 10 seconds (typically longer
         * when using goAsync, but don't risk it, also would delay other broadcasts). So stop
         * waiting for the update job in a little less time. See [updateWidgets].
         */
        private const val UPDATE_TIMEOUT_MS = 8 * DateUtils.SECOND_IN_MILLIS

        /**
         * Send broadcast to update lists of all list widgets.
         */
        @JvmStatic
        fun notifyDataChanged(context: Context) {
            context.applicationContext.sendBroadcast(buildDataChangedIntent(context))
        }

        /**
         * Updates the given widgets including their collection items in the background.
         *
         * Calls [onFinished] once done or, if updating takes longer than [UPDATE_TIMEOUT_MS], once
         * that time has passed (updating continues as long as the process isn't ended).
         */
        fun updateWidgets(
            context: Context,
            appWidgetIds: IntArray,
            onFinished: (() -> Unit)? = null
        ) {
            val appContext = context.applicationContext
            val appWidgetManager = AppWidgetManager.getInstance(appContext)
            SgApp.coroutineScope.launch {
                try {
                    val updateJob = launch(updateDispatcher) {
                        for (appWidgetId in appWidgetIds) {
                            try {
                                updateWidget(appContext, appWidgetManager, appWidgetId)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Timber.e(e, "Failed to update widget %d", appWidgetId)
                            }
                        }
                    }
                    // Finish the broadcast before the system might trigger an ANR. The update job
                    // continues to run, so an update is only lost if the system ends the process.
                    if (withTimeoutOrNull(UPDATE_TIMEOUT_MS.milliseconds) { updateJob.join() } == null) {
                        Timber.w("updateWidgets: not finished after %d ms", UPDATE_TIMEOUT_MS)
                    }
                } finally {
                    onFinished?.invoke()
                }
            }
        }

        /**
         * Updates the [RemoteViews] of the given widget and its collection items.
         *
         * Does blocking database and disk access, so do not call on the main thread.
         */
        private suspend fun updateWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int
        ) {
            val items = if (usePrebuiltItems) {
                ListWidgetItems(context, appWidgetId).run {
                    load(PREBUILT_ITEMS_LIMIT)
                    buildRemoteCollectionItems()
                }
            } else null
            val rv = buildRemoteViews(context, appWidgetManager, appWidgetId, items)
            appWidgetManager.updateAppWidget(appWidgetId, rv)

            if (!usePrebuiltItems) {
                // Update collection items through ListWidgetService.
                // Note: broken for API 25 Google stock launcher if called right away,
                // so delay notify there.
                // https://code.google.com/p/android/issues/detail?id=228575
                if (Build.VERSION.SDK_INT == Build.VERSION_CODES.N_MR1) {
                    delay(300.milliseconds)
                }
                @Suppress("DEPRECATION")
                appWidgetManager.notifyAppWidgetViewDataChanged(appWidgetId, R.id.list_view)
            }
        }

        /**
         * Builds the [RemoteViews] of the widget. If [usePrebuiltItems], [items] must be given.
         */
        private fun buildRemoteViews(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
            items: RemoteViews.RemoteCollectionItems?
        ): RemoteViews {
            // Set up intent pointing to RemoteViewsService providing the views for the collection.
            // Note: also used to make the item click template unique for each widget.
            val intent = Intent(context, ListWidgetService::class.java)
            intent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            /*
            Huawei EMUI 8.0 devices seem to have broken caching for widgets with collections.
            This leads to the widget not updating after a while. Adding a changing Intent when updating
            the widget seems to fix the issue as the remote adapter appears to change every time.
            This causes increased battery usage as the widget redraws even if no data has changed,
            so only enable this on Huawei devices running Android 8.0 (EMUI 8.0).
            https://github.com/UweTrottmann/SeriesGuide/issues/549
             */
            if (USE_NONCE_WORKAROUND) {
                intent.putExtra("nonce", random.nextInt())
            }
            // When intents are compared, the extras are ignored, so embed
            // the extras into the data so if extras change intents will not be equal.
            intent.data = Uri.parse(intent.toUri(Intent.URI_INTENT_SCHEME))

            // Determine layout (current size) and theme (user pref).
            val isCompactLayout = isCompactLayout(appWidgetManager, appWidgetId)
            val theme = WidgetSettings.getTheme(context, appWidgetId)
            val layoutResId = when (theme) {
                WidgetTheme.DARK -> {
                    if (isCompactLayout) R.layout.appwidget_compact_dark else R.layout.appwidget_dark
                }

                WidgetTheme.LIGHT -> {
                    if (isCompactLayout) R.layout.appwidget_compact_light else R.layout.appwidget_light
                }

                WidgetTheme.SYSTEM -> {
                    if (isCompactLayout) R.layout.appwidget_compact_day_night else R.layout.appwidget_day_night
                }
            }

            // On Android S (SDK 31) the launcher provides a reconfigure button on long-press
            // (android:widgetFeatures="reconfigurable"), so hide the one in the widget.
            val displaySettingsButton = Build.VERSION.SDK_INT < Build.VERSION_CODES.S

            // Build widget views.
            val rv = RemoteViews(context.packageName, layoutResId).also {
                if (usePrebuiltItems) {
                    it.setRemoteAdapter(R.id.list_view, requireNotNull(items))
                } else {
                    // Keep using existing adapter-based APIs where possible,
                    // the new widget API requires to build all items upfront.
                    @Suppress("DEPRECATION")
                    it.setRemoteAdapter(R.id.list_view, intent)
                }
                // The empty view is displayed when the collection has no items. It
                // should be a sibling of the collection view.
                it.setEmptyView(R.id.list_view, R.id.empty_view)

                if (theme != WidgetTheme.SYSTEM) {
                    // Set the background colors of the whole widget.
                    val bgColor = WidgetSettings.getWidgetBackgroundColor(
                        context,
                        appWidgetId,
                        theme == WidgetTheme.LIGHT
                    )
                    it.setInt(R.id.container, "setBackgroundColor", bgColor)
                }

                if (!displaySettingsButton) {
                    it.setViewVisibility(R.id.widget_settings, View.GONE)
                }
            }

            // Determine type specific values.
            val widgetType = WidgetSettings.getWidgetListType(context, appWidgetId)
            val showsTabIndex: Int
            val titleResId: Int
            val emptyResId: Int
            when (widgetType) {
                WidgetSettings.Type.SHOWS -> {
                    // Shows.
                    showsTabIndex = ShowsActivityImpl.Tab.SHOWS.index
                    titleResId = R.string.shows
                    emptyResId = R.string.no_nextepisode
                }

                WidgetSettings.Type.RECENT -> {
                    showsTabIndex = ShowsActivityImpl.Tab.RECENT.index
                    titleResId = R.string.recent
                    emptyResId = R.string.norecent
                }

                else -> {
                    // Upcoming is the default.
                    showsTabIndex = ShowsActivityImpl.Tab.UPCOMING.index
                    titleResId = R.string.upcoming
                    emptyResId = R.string.noupcoming
                }
            }

            // Change title and empty view based on type.
            rv.setTextViewText(R.id.empty_view, context.getString(emptyResId))
            if (!isCompactLayout) {
                // Note: compact layout has no title.
                rv.setTextViewText(R.id.widgetTitle, context.getString(titleResId))
            }

            // Set up app launch button.
            val appLaunchIntent = ShowsActivity.newIntent(context, showsTabIndex)
            TaskStackBuilder.create(context)
                .addNextIntent(appLaunchIntent)
                .getPendingIntent(
                    appWidgetId,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                ).let {
                    rv.setOnClickPendingIntent(R.id.widget_title, it)
                }

            // Set up item intent template.
            Intent(context, ListWidgetProvider::class.java).apply {
                action = ACTION_CLICK_ITEM
                // When intents are compared, the extras are ignored, so embed
                // the extras into the data so if extras change intents will not be equal.
                data = Uri.parse(intent.toUri(Intent.URI_INTENT_SCHEME))
                putExtra(EXTRA_SHOWS_TAB_INDEX, showsTabIndex)
            }.let {
                PendingIntent.getBroadcast(
                    context,
                    1,
                    it,
                    // The system fills in the template, so must be mutable.
                    PendingIntentCompat.flagMutable or PendingIntent.FLAG_UPDATE_CURRENT
                )
            }.let {
                rv.setPendingIntentTemplate(R.id.list_view, it)
            }

            // Set up settings button.
            if (displaySettingsButton) {
                Intent(context, ListWidgetPreferenceActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                }.let {
                    rv.setOnClickPendingIntent(
                        R.id.widget_settings,
                        PendingIntent.getActivity(
                            context,
                            appWidgetId,
                            it,
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                        )
                    )
                }
            }

            return rv
        }

        /**
         * Based on the widget size determines whether to use a compact layout.
         */
        private fun isCompactLayout(
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int
        ): Boolean {
            val options = appWidgetManager.getAppWidgetOptions(appWidgetId)
            val minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
            return minHeight < DIP_THRESHOLD_COMPACT_LAYOUT
        }

        private fun buildDataChangedIntent(context: Context): Intent {
            // Use explicit intent to work around implicit broadcast restrictions on O+.
            return Intent(context, ListWidgetProvider::class.java).apply {
                action = ACTION_DATA_CHANGED
            }
        }
    }
}