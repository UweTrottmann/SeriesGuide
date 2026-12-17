// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright © 2018 Uwe Trottmann <uwe@uwetrottmann.com>

package com.battlelancer.seriesguide.shows.search.discover

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.battlelancer.seriesguide.R

enum class DiscoverShowsLink(
    val id: Int,
    @param:StringRes val titleRes: Int,
    /**
     * Use textColorPrimary for icons so they match the title text color.
     */
    @param:DrawableRes val iconRes: Int? = null
) {
    POPULAR(0, R.string.title_popular, R.drawable.ic_popular_primary_24dp),
    NEW_EPISODES(1, R.string.title_new_episodes),
    WATCHED(2, R.string.watched_shows, R.drawable.ic_trakt_primary_24dp),
    COLLECTION(3, R.string.title_library, R.drawable.ic_trakt_primary_24dp),
    WATCHLIST(4, R.string.watchlist, R.drawable.ic_trakt_primary_24dp),
    SEARCH(5, R.string.search, R.drawable.ic_search_primary_24dp);

    companion object {
        /** Guaranteed to not be used as an ID so [fromId] will return `null`. */
        const val NO_LINK_ID = -1

        fun fromId(id: Int): DiscoverShowsLink? = entries.find { it.id == id }
    }
}
