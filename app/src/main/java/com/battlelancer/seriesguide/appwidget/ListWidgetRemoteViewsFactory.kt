// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright © 2020 Uwe Trottmann <uwe@uwetrottmann.com>

package com.battlelancer.seriesguide.appwidget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.RemoteViewsService

/**
 * [RemoteViewsService.RemoteViewsFactory] that supplies the actual item contents and layouts
 * to [ListWidgetService] using [ListWidgetItems].
 */
class ListWidgetRemoteViewsFactory(
    private val context: Context,
    intent: Intent
) : RemoteViewsService.RemoteViewsFactory {

    private val items = ListWidgetItems(
        context,
        intent.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        )
    )

    override fun onCreate() {
        // Since data is loaded in onDataSetChanged()
        // which gets called immediately after onCreate(),
        // there is nothing to do here.
    }

    override fun onDestroy() {
        // No resources to clean up.
    }

    override fun getCount(): Int = items.count

    override fun getViewAt(position: Int): RemoteViews = items.buildRemoteViewsFor(position)

    // Create a custom loading view (returning null uses default loading view).
    override fun getLoadingView(): RemoteViews =
        RemoteViews(context.packageName, items.getRowLayoutResId())

    override fun getViewTypeCount(): Int = ListWidgetItems.VIEW_TYPE_COUNT

    override fun getItemId(position: Int): Long = items.getItemId(position)

    override fun hasStableIds(): Boolean = true

    // This is triggered when you call AppWidgetManager.notifyAppWidgetViewDataChanged()
    // on the collection view corresponding to this factory.
    // You can do heaving lifting in here, synchronously.
    // For example, if you need to process an image, fetch something
    // from the network, etc., it is ok to do it here, synchronously.
    // The widget will remain in its current state while work is
    // being done here, so you don't need to worry about locking up the widget.
    override fun onDataSetChanged() = items.load(WIDGET_ITEMS_LIMIT)

    companion object {
        /**
         * Limit the number of widget items to reduce memory consumption and improve performance.
         */
        private const val WIDGET_ITEMS_LIMIT = 100
    }
}
