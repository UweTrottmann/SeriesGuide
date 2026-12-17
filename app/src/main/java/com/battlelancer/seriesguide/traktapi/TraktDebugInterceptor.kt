// SPDX-License-Identifier: GPL-3.0-or-later
// SPDX-FileCopyrightText: Copyright © 2026 Uwe Trottmann <uwe@uwetrottmann.com>

package com.battlelancer.seriesguide.traktapi

import com.battlelancer.seriesguide.BuildConfig
import com.uwetrottmann.trakt5.TraktV2
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import timber.log.Timber

/**
 * For debug builds, can answer requests to the Trakt API with an error response instead of sending
 * them, to test how the app handles them. The [mode] is only kept in memory, so it resets to
 * [Mode.OFF] when the app process restarts.
 *
 * For [Mode.ACCOUNT_LIMIT_EXCEEDED], requests for last activities are still sent (as the real API
 * method shouldn't respond with this status code), so a sync gets to its downloads and uploads.
 */
object TraktDebugInterceptor : Interceptor {

    enum class Mode(val code: Int, val message: String) {
        OFF(0, ""),
        ACCOUNT_LIMIT_EXCEEDED(420, "Account Limit Exceeded"),
        ACCOUNT_LOCKED(423, "Locked User Account")
    }

    @Volatile
    var mode: Mode = Mode.OFF
        set(value) {
            if (BuildConfig.DEBUG) field = value
        }

    fun nextMode(): Mode {
        val entries = Mode.entries
        mode = entries[(mode.ordinal + 1) % entries.size]
        return mode
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val mode = mode
        if (mode == Mode.OFF
            || request.url.host != TraktV2.API_HOST
            || (mode == Mode.ACCOUNT_LIMIT_EXCEEDED
                    && request.url.encodedPath.endsWith(LAST_ACTIVITIES_PATH))) {
            return chain.proceed(request)
        }

        Timber.w("Simulating HTTP %d for %s %s", mode.code, request.method, request.url)
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(mode.code)
            .message(mode.message)
            .body("".toResponseBody(null))
            .build()
    }

    private const val LAST_ACTIVITIES_PATH = "/sync/last_activities"
}
