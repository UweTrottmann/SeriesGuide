// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2012-2025 Uwe Trottmann

package com.battlelancer.seriesguide.appwidget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import com.battlelancer.seriesguide.R
import com.battlelancer.seriesguide.ui.BaseThemeActivity
import com.battlelancer.seriesguide.ui.SinglePaneActivity
import com.battlelancer.seriesguide.util.commitReorderingAllowed

/**
 * Hosts a [ListWidgetPreferenceFragment] to allow changing settings of the associated app
 * widget.
 *
 * Does specifically NOT extend [com.battlelancer.seriesguide.ui.BaseActivity] to avoid
 * triggering update and backup mechanisms.
 */
class ListWidgetPreferenceActivity : BaseThemeActivity() {

    private var appWidgetId = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SinglePaneActivity.onCreateFor(this)
        setupActionBar()

        // Get given app widget id, or finish if none.
        val extras = intent.extras
        if (extras == null) {
            finish()
            return
        }
        appWidgetId = extras.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        )
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        // If the user backs out, do not add widget.
        setWidgetResult(Activity.RESULT_CANCELED)

        if (savedInstanceState == null) {
            supportFragmentManager.commitReorderingAllowed {
                add(R.id.content_frame, ListWidgetPreferenceFragment.newInstance(appWidgetId))
            }
        }
    }

    /**
     * Called by [ListWidgetPreferenceFragment] to update a widget once preferences have changed.
     */
    fun updateWidget() {
        // Not bound to this activity, so finishing it does not cancel the update.
        ListWidgetProvider.updateWidgets(this, intArrayOf(appWidgetId))

        setWidgetResult(Activity.RESULT_OK)
        finish()
    }

    private fun setWidgetResult(resultCode: Int) {
        setResult(
            resultCode,
            Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        )
    }
}